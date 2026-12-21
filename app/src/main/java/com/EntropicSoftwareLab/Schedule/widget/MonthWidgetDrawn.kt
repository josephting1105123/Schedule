package com.EntropicSoftwareLab.Schedule.widget

import android.content.Context
import com.EntropicSoftwareLab.Schedule.data.calendar.EventInstance
import java.security.MessageDigest
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/**
 * What the month widget last drew, so a refresh that would draw the same thing can be skipped.
 *
 * Every push of the month widget costs Xiaomi's HyperOS launcher 3-4 s and lags the whole home
 * screen while it works (measured 2026-12-20), and [refreshWidgets] runs on every calendar provider
 * change, most of which change nothing this widget shows. [fingerprint] reduces what a frame is
 * drawn from to a hash; [recordDrawn] stores it per widget and [lastDrawn] reads it back.
 *
 * The fingerprint covers the month, today, every event field the widget draws (identity, title,
 * times, all-day, calendar and the three colour inputs) and the colour overrides. It leaves out
 * location and notes: the widget never draws them, so an edit to either is not a reason to push.
 */
internal object MonthWidgetDrawn {

    private const val PREFS = "month_widget_drawn"
    private const val FIELD = '\u0001'
    private const val EVENT = '\u0002'

    /** Records older than this are ignored. */
    private const val MAX_RECORD_AGE_MS = 6 * 60 * 60_000L

    /**
     * App widget id to how many compositions of its session are live in this process. Under
     * `SizeMode.Exact` Glance composes the content once per size, so one instance ending must not
     * mark the widget as not live while another still is.
     */
    private val live = ConcurrentHashMap<Int, Int>()

    fun enterSession(appWidgetId: Int) {
        live.merge(appWidgetId, 1, Int::plus)
    }

    fun leaveSession(appWidgetId: Int) {
        live.computeIfPresent(appWidgetId) { _, n -> if (n <= 1) null else n - 1 }
    }

    fun isLive(appWidgetId: Int): Boolean = live.containsKey(appWidgetId)

    fun fingerprint(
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
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toString().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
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

    fun recordDrawn(
        context: Context,
        appWidgetId: Int,
        fingerprint: String,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("w$appWidgetId", "$fingerprint@$nowMillis")
            .apply()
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
