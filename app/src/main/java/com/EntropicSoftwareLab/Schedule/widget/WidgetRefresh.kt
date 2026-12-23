package com.EntropicSoftwareLab.Schedule.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import com.EntropicSoftwareLab.Schedule.data.appearance.EventColorRepository
import com.EntropicSoftwareLab.Schedule.data.calendar.MonthWidgetState
import com.EntropicSoftwareLab.Schedule.data.calendar.WeekPaging
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.ZoneId
import android.provider.CalendarContract
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.EntropicSoftwareLab.Schedule.ScheduleApp
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Keeps the widgets honest.
 *
 * Glance can't hold a ContentObserver — the widget process isn't alive between updates — so freshness
 * comes from two places: a periodic worker for the slow drift (an event added on the web, the day
 * rolling over), and an immediate push after anything this app writes.
 */
class WidgetRefreshWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        return try {
            refreshWidgets(applicationContext)
            Result.success()
        } catch (e: CancellationException) {
            // Cancelled work must stay cancelled, not be reported as a finished refresh.
            throw e
        } catch (e: Exception) {
            // A failed refresh just means stale data until the next run; retrying forever would
            // burn battery for no gain.
            Result.success()
        }
    }

    companion object {
        private const val WORK_NAME = "today_widget_refresh"

        /**
         * 30 minutes keeps battery use low: a calendar widget doesn't need fresher data than that,
         * since [CalendarChangeWorker] already redraws on every real change, and [DayChangeReceiver]
         * redraws at midnight and on clock or time-zone changes. (WorkManager's own floor is 15 minutes.)
         */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<WidgetRefreshWorker>(30, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}

/**
 * Redraws all three widgets (Agenda, Day at a glance, Month) whenever the calendar provider
 * changes — a Google sync, another calendar app, this app — without waiting for the 30-minute
 * [WidgetRefreshWorker]. Each widget is skipped when what it would draw is unchanged, or when a
 * live session will reload by itself.
 *
 * A content-URI trigger fires once and is spent, so each run arms the next before it returns.
 * `APPEND_OR_REPLACE` rather than `REPLACE`: this run is itself the unique work, and replacing it
 * would cancel the run doing the enqueueing. The delays batch a sync's burst of row writes into one
 * redraw instead of dozens.
 */
class CalendarChangeWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // Re-arm first: a CancellationException from refreshWidgets is rethrown and would skip it.
        runCatching { enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE) }
            .onFailure { if (it is CancellationException) throw it }
        runCatching { refreshWidgets(applicationContext) }
            .onFailure { if (it is CancellationException) throw it }
        // Records only: a finished upload shows up as a provider change, and asking for a sync here
        // would loop. The container may not exist yet when WorkManager starts this before
        // Application.onCreate has set it; skip then.
        runCatching {
            (applicationContext as? ScheduleApp)?.container?.recordUploadTiming()
        }.onFailure { if (it is CancellationException) throw it }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "calendar_change_watch"

        fun watch(context: Context) = enqueue(context, ExistingWorkPolicy.KEEP)

        private fun enqueue(context: Context, policy: ExistingWorkPolicy) {
            val constraints = Constraints.Builder()
                .addContentUriTrigger(CalendarContract.CONTENT_URI, true)
                .setTriggerContentUpdateDelay(2, TimeUnit.SECONDS)
                .setTriggerContentMaxDelay(10, TimeUnit.SECONDS)
                .build()
            val request = OneTimeWorkRequestBuilder<CalendarChangeWorker>()
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request)
        }
    }
}

/**
 * Push an update now — call after any write so no widget contradicts the app.
 *
 * Every widget, each in its own `runCatching`: one failing must not skip the others. One function
 * rather than one call per widget at each site, so a new write path can't refresh half of them.
 *
 * All three widgets are skipped when what they would draw matches what they last drew
 * ([WidgetDrawn]), because each push costs Xiaomi's launcher seconds and most provider changes
 * touch nothing they show.
 */
suspend fun refreshWidgets(context: Context) {
    // Before any update: a refresh means the calendar may have changed, and the widgets would
    // otherwise redraw from the months warmed before the change.
    MonthWidgetCache.clear()
    refreshPlacedWidgets(context)
}

/** [refreshWidgets] without clearing the cache, of one widget when [onlyAppWidgetId] is set. */
internal suspend fun refreshPlacedWidgets(context: Context, onlyAppWidgetId: Int? = null) {
    runCatching { refreshAgendaWidgets(context, onlyAppWidgetId) }
        .onFailure { if (it is CancellationException) throw it }
    runCatching { refreshDayGlanceWidgets(context, onlyAppWidgetId) }
        .onFailure { if (it is CancellationException) throw it }
    runCatching { refreshMonthWidgets(context, onlyAppWidgetId) }
        .onFailure { if (it is CancellationException) throw it }
}

/**
 * Refreshes the widget whose session closed before catching up with a refresh that skipped it (all
 * widgets when the input names none). It must not clear the cache.
 */
internal class WidgetCatchUpWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // A failure means stale until the next refresh; nothing to retry.
        val appWidgetId = inputData
            .getInt(KEY_APP_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            .takeIf { it != AppWidgetManager.INVALID_APPWIDGET_ID }
        refreshPlacedWidgets(applicationContext, appWidgetId)
        return Result.success()
    }

    companion object {
        const val KEY_APP_WIDGET_ID = "appWidgetId"
    }
}

/**
 * Updates each placed [widget] whose drawn frame would change. A widget with a live session is left
 * alone: the session reloads on the generation bump [MonthWidgetCache.clear] just made and pushes
 * only if the data differs. A null [fingerprint] (the read failed) always updates. With
 * [onlyAppWidgetId] set, every other widget is left alone.
 */
internal suspend fun refreshIfChanged(
    context: Context,
    widget: GlanceAppWidget,
    onlyAppWidgetId: Int? = null,
    fingerprint: suspend (GlanceId) -> String?,
) {
    val manager = GlanceAppWidgetManager(context)
    for (glanceId in manager.getGlanceIds(widget.javaClass)) {
        runCatching {
            val appWidgetId = manager.getAppWidgetId(glanceId)
            if (onlyAppWidgetId != null && appWidgetId != onlyAppWidgetId) return@runCatching
            if (WidgetDrawn.isLive(appWidgetId)) return@runCatching
            val next = fingerprint(glanceId)
            if (WidgetDrawn.isUnchanged(next, WidgetDrawn.lastDrawn(context, appWidgetId))) {
                return@runCatching
            }
            widget.update(context, glanceId)
        }.onFailure { if (it is CancellationException) throw it }
    }
}

internal suspend fun refreshAgendaWidgets(context: Context, onlyAppWidgetId: Int? = null) {
    refreshIfChanged(context, TodayWidget(), onlyAppWidgetId) {
        loadAgenda(context, LocalDate.now())?.fingerprint(WidgetDrawn.environment(context))
    }
}

internal suspend fun refreshDayGlanceWidgets(context: Context, onlyAppWidgetId: Int? = null) {
    refreshIfChanged(context, DayGlanceWidget(), onlyAppWidgetId) {
        loadTodayFrame(context)?.fingerprint(WidgetDrawn.environment(context))
    }
}

internal suspend fun refreshMonthWidgets(context: Context, onlyAppWidgetId: Int? = null) {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now()
    val firstDayOfWeek = WeekPaging.FIRST_DAY
    val overrides = try {
        EventColorRepository(context).overrides.first()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyMap()
    }
    refreshIfChanged(context, MonthWidget(), onlyAppWidgetId) { glanceId ->
        val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
        val month = MonthWidgetState.monthFor(
            today,
            prefs[MonthWidgetKeys.OFFSET] ?: 0,
            prefs[MonthWidgetKeys.OFFSET_DAY] ?: 0L,
        )
        loadMonth(context, month, zone, firstDayOfWeek)
            ?.let { WidgetDrawn.monthFingerprint(month, today, it, overrides, zone) }
    }
}
