package com.EntropicSoftwareLab.Schedule.widget

import androidx.compose.ui.graphics.toArgb
import com.EntropicSoftwareLab.Schedule.data.appearance.EventColorResolver
import com.EntropicSoftwareLab.Schedule.data.calendar.EventInstance
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val MAX_ROWS_PER_DAY = 99_000

/** One event row as drawn. [startText] and [endText] are both null for an all-day event. */
internal data class AgendaRowModel(
    val title: String,
    val argb: Int,
    val startText: String?,
    val endText: String?,
)

/** One day section as drawn. [emptyMessage] is non-null exactly when [rows] is empty. */
internal data class AgendaDayModel(
    val date: LocalDate,
    val rows: List<AgendaRowModel>,
    val emptyMessage: String?,
)

/**
 * Exactly what the Agenda widget draws, so an equal model means an identical frame: a live session
 * doesn't recompose on it, and a refresh can skip the push.
 */
internal data class AgendaModel(
    val today: LocalDate,
    val is24Hour: Boolean,
    val days: List<AgendaDayModel>,
) {
    /** A hash of every field, plus [environment] for what changes the drawing but not the data. */
    fun fingerprint(environment: String): String {
        val text = StringBuilder()
        // Strings carry their length, so no title can fake a boundary; "-" is null, distinct from "".
        fun put(value: String?) {
            if (value == null) text.append('-') else text.append(value.length).append(':').append(value)
            text.append('|')
        }
        put(environment)
        put(today.toString())
        put(is24Hour.toString())
        for (day in days) {
            put(day.date.toString())
            put(day.rows.size.toString())
            for (row in day.rows) {
                put(row.title)
                put(row.argb.toString())
                put(row.startText)
                put(row.endText)
            }
            put(day.emptyMessage)
        }
        return WidgetDrawn.hash(text.toString())
    }
}

/**
 * [date]'s section from its [events]: all-day first by title, then timed by start. On [today] a timed
 * event that has ended by [nowMillis] is left out. Times are clamped to the day, so an event crossing
 * midnight shows only its part of it.
 */
internal fun agendaDay(
    date: LocalDate,
    today: LocalDate,
    events: List<EventInstance>,
    colors: Map<Long, Int>,
    zone: ZoneId,
    nowMillis: Long,
    timeFormat: DateTimeFormatter,
): AgendaDayModel {
    val isToday = date == today
    val allDay = events.filter { it.allDay }.sortedBy { it.title }
    val timed = events.filterNot { it.allDay }.sortedBy { it.startMillis }
    val remainingTimed = if (isToday) timed.filter { it.endMillis > nowMillis } else timed
    val rows = (allDay + remainingTimed).take(MAX_ROWS_PER_DAY).map { event ->
        val start = if (event.allDay) null else maxOf(event.localStart(zone), date.atStartOfDay())
        val end = if (event.allDay) null else minOf(event.localEnd(zone), date.plusDays(1).atStartOfDay())
        AgendaRowModel(
            title = event.title,
            argb = EventColorResolver.argbFor(event, colors).orBrand().toArgb(),
            startText = start?.format(timeFormat),
            endText = end?.format(timeFormat),
        )
    }
    val emptyMessage = when {
        rows.isNotEmpty() -> null
        isToday && timed.isNotEmpty() -> "Nothing left today"
        else -> "Nothing scheduled"
    }
    return AgendaDayModel(date = date, rows = rows, emptyMessage = emptyMessage)
}
