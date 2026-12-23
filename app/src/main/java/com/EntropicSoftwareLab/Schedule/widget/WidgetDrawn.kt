package com.EntropicSoftwareLab.Schedule.widget

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.provider.Settings
import com.EntropicSoftwareLab.Schedule.data.calendar.EventInstance
import kotlinx.coroutines.delay
import java.security.MessageDigest
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/**
 * What each widget last drew, so a refresh that would draw the same thing can be skipped.
 *
 * Every push of a widget costs Xiaomi's HyperOS launcher seconds (3-4 s for the month widget) and
 * lags the whole home screen while it works (measured 2026-12-20), and [refreshWidgets] runs on every
 * calendar provider change, most of which change nothing a widget shows. A fingerprint
 * ([monthFingerprint], [AgendaModel.fingerprint]) reduces what a frame is drawn from to a hash;
 * [recordDrawn] stores it per widget and [lastDrawn] reads it back. One store serves every widget:
 * app widget ids are unique across providers, so the keys can't collide (the file keeps its first
 * name, from when only the month widget used it).
 *
 * The month fingerprint covers the month, today, every event field the widget draws (identity, title,
 * times, all-day, calendar and the three colour inputs) and the colour overrides. It leaves out
 * location and notes: the widget never draws them, so an edit to either is not a reason to push.
 */
internal object WidgetDrawn {

    private const val PREFS = "month_widget_drawn"
    private const val FIELD = '\u0001'
    private const val EVENT = '\u0002'

    /** Records older than this are ignored. */
    private const val MAX_RECORD_AGE_MS = 6 * 60 * 60_000L

    /** How long a frame is given to reach the launcher before it is recorded. */
    private const val PUSH_SETTLE_MS = 3_000L

    /**
     * App widget id to how many compositions of its session are live in this process. Under
     * `SizeMode.Exact` Glance composes the content once per size, so one instance ending must not
     * mark the widget as not live while another still is.
     */
    private val live = ConcurrentHashMap<Int, Int>()

    /** Widgets whose last frame failed to draw in this session. */
    private val failed: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    fun enterSession(appWidgetId: Int) {
        failed.remove(appWidgetId)
        live.merge(appWidgetId, 1, Int::plus)
    }

    fun leaveSession(appWidgetId: Int) {
        live.computeIfPresent(appWidgetId) { _, n -> if (n <= 1) null else n - 1 }
    }

    fun isLive(appWidgetId: Int): Boolean = live.containsKey(appWidgetId)

    fun monthFingerprint(
        month: YearMonth,
        today: LocalDate,
        eventsByDate: Map<LocalDate, List<EventInstance>>,
        overrides: Map<Long, Int>,
        zone: ZoneId,
    ): String {
        val text = StringBuilder()
        text.append(month).append('\n').append(today).append('\n').append(zone.id).append('\n')
        for (date in eventsByDate.keys.sorted()) {
            text.append(date)
            for (e in eventsByDate.getValue(date)) {
                text.append(EVENT)
                    .append(e.eventId).append(FIELD)
                    .append(e.instanceId).append(FIELD)
                    .append(e.title).append(FIELD)
                    .append(e.startMillis).append(FIELD)
                    .append(e.endMillis).append(FIELD)
                    .append(e.allDay).append(FIELD)
                    .append(e.calendarId).append(FIELD)
                    .append(e.displayColor).append(FIELD)
                    .append(e.eventColorKey).append(FIELD)
                    .append(e.eventColor)
            }
            text.append('\n')
        }
        text.append("overrides")
        for (key in overrides.keys.sorted()) {
            text.append(FIELD).append(key).append('=').append(overrides.getValue(key))
        }
        return hash(text.toString())
    }

    /** Whether a frame with fingerprint [next] is the recorded [last] one. A null [next] never is. */
    fun isUnchanged(next: String?, last: String?): Boolean = next != null && next == last

    /** SHA-256 of [text], in hex. */
    fun hash(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * What changes what a widget shows without changing its data: theme, font size, language, density,
     * from API 31 the wallpaper colours, and the boot count, because a reboot drops the widget's views
     * while the record survives. Part of a fingerprint, so such a change still redraws.
     */
    fun environment(context: Context): String {
        val configuration = context.resources.configuration
        val parts = mutableListOf<Any>(
            configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK,
            configuration.fontScale,
            configuration.locales.toLanguageTags(),
            configuration.densityDpi,
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            parts += context.getColor(android.R.color.system_accent1_600)
            parts += context.getColor(android.R.color.system_neutral1_500)
        }
        return parts.joinToString("|")
    }

    /**
     * The fingerprint last recorded for the widget, or null when there is none, it is malformed, or it
     * is too old. The age limit bounds any drift between the record and the screen (a frame cancelled
     * mid-translation, say), at the cost of at most one push every 6 h.
     */
    fun lastDrawn(context: Context, appWidgetId: Int, nowMillis: Long = System.currentTimeMillis()): String? =
        parseRecord(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("w$appWidgetId", null),
            nowMillis,
        )

    private fun recordDrawn(
        context: Context,
        appWidgetId: Int,
        fingerprint: String,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("w$appWidgetId", "$fingerprint@$nowMillis")
            .apply()
    }

    /**
     * Records [fingerprint] once the frame has had time to reach the launcher. Glance 1.1.1 has no
     * callback after a push, so the record waits; a process killed in between then leaves none, and
     * the next refresh pushes. The old record is dropped first, so data changing back to the old
     * state can't match it.
     */
    suspend fun recordOncePushed(context: Context, appWidgetId: Int, fingerprint: String) {
        forget(context, appWidgetId)
        delay(PUSH_SETTLE_MS)
        if (appWidgetId in failed) return
        recordDrawn(context, appWidgetId, fingerprint)
    }

    /**
     * Drops the record of a frame that failed to draw. A translation error does not end the Glance
     * session, so a record still pending has to be stopped by the flag.
     */
    fun drawFailed(context: Context, appWidgetId: Int) {
        failed.add(appWidgetId)
        forget(context, appWidgetId)
    }

    /** Drops the record, so the next refresh pushes. */
    fun forget(context: Context, appWidgetId: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("w$appWidgetId").apply()
    }

    internal fun parseRecord(value: String?, nowMillis: Long): String? {
        val at = value?.lastIndexOf('@') ?: return null
        if (at < 0) return null
        val stamp = value.substring(at + 1).toLongOrNull() ?: return null
        val age = nowMillis - stamp
        if (age < 0 || age >= MAX_RECORD_AGE_MS) return null
        return value.substring(0, at)
    }
}
