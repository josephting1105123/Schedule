package com.EntropicSoftwareLab.Schedule.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.updateAll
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
 * [WidgetRefreshWorker]. The month widget is skipped when what it would draw is unchanged, or
 * when a live session will reload by itself.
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
 * Every widget, each in its own `runCatching`: one failing must not skip the others, and a widget
 * type nobody has placed on a launcher still throws from `updateAll` on some hosts. One function
 * rather than one call per widget at each site, so a new write path can't refresh half of them.
 *
 * The month widget is the exception to "update everything": it is skipped when what it would draw
 * matches what it last drew ([MonthWidgetDrawn]), because each push costs Xiaomi's launcher seconds
 * and most provider changes touch nothing it shows.
 */
suspend fun refreshWidgets(context: Context) {
    // Before any update: a refresh means the calendar may have changed, and the month widget
    // would otherwise redraw from the neighbour months it warmed before the change.
    MonthWidgetCache.clear()
    runCatching { TodayWidget().updateAll(context) }
        .onFailure { if (it is CancellationException) throw it }
    runCatching { DayGlanceWidget().updateAll(context) }
        .onFailure { if (it is CancellationException) throw it }
    runCatching { refreshMonthWidgets(context) }
        .onFailure { if (it is CancellationException) throw it }
}

/**
 * Runs [refreshMonthWidgets] alone after a month widget session closed before catching up with a
 * refresh that skipped it. It must not clear the cache or push the other widgets.
 */
internal class MonthWidgetCatchUpWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        try {
            refreshMonthWidgets(applicationContext)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Stale until the next refresh; nothing to retry.
        }
        return Result.success()
    }
}

/**
 * Updates each placed month widget whose drawn frame would change. A widget with a live session is
 * left alone: the session reloads on the generation bump [MonthWidgetCache.clear] just made and
 * pushes only if the data differs.
 */
internal suspend fun refreshMonthWidgets(context: Context) {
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
    val manager = GlanceAppWidgetManager(context)
    for (glanceId in manager.getGlanceIds(MonthWidget::class.java)) {
        runCatching {
            val appWidgetId = manager.getAppWidgetId(glanceId)
            if (MonthWidgetDrawn.isLive(appWidgetId)) return@runCatching
            val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
            val month = MonthWidgetState.monthFor(
                today,
                prefs[MonthWidgetKeys.OFFSET] ?: 0,
                prefs[MonthWidgetKeys.OFFSET_DAY] ?: 0L,
            )
            val data = loadMonth(context, month, zone, firstDayOfWeek)
            if (data != null &&
                MonthWidgetDrawn.fingerprint(month, today, data, overrides, zone) ==
                MonthWidgetDrawn.lastDrawn(context, appWidgetId)
            ) {
                return@runCatching
            }
            MonthWidget().update(context, glanceId)
        }.onFailure { if (it is CancellationException) throw it }
    }
}
