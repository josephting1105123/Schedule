package com.EntropicSoftwareLab.Schedule.data.calendar

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/*
 * The dates removed from a series, carried over to the tail of a "this and following" split as its
 * EXDATE.
 */

/**
 * The instants in a provider EXDATE value: lines of "TZID;list" or just "list", comma-separated. A
 * DATE is UTC midnight; a DATE-TIME with no Z is in the line's zone, else UTC. Null when any item
 * is unreadable.
 */
internal fun parseExDates(exdate: String): List<Long>? = runCatching {
    exdate.split('\n').filter { it.isNotBlank() }.flatMap { line ->
        val zone = if (';' in line) {
            ZoneId.of(line.substringBefore(';').trim(), ZoneId.SHORT_IDS)
        } else {
            ZoneOffset.UTC
        }
        line.substringAfter(';').split(',').map { item -> exDateInstant(item.trim(), zone) }
    }
}.getOrNull()

/**
 * How many distinct occurrence starts there are from [fromMillis] to [toMillis] inclusive, among
 * the [starts] the provider knows and the [excluded] ones in the row's EXDATE.
 */
internal fun countedStarts(
    starts: List<Long>,
    excluded: List<Long>,
    fromMillis: Long,
    toMillis: Long,
): Int = (starts + excluded.filter { it in fromMillis..toMillis }).distinct().size

private fun exDateInstant(text: String, zone: ZoneId): Long {
    val moment = when {
        text.length == 8 -> LocalDate.parse(text, UNTIL_DATE).atStartOfDay(ZoneOffset.UTC)
        text.endsWith("Z") -> LocalDateTime.parse(text, UNTIL_UTC).atZone(ZoneOffset.UTC)
        else -> LocalDateTime.parse(text, UNTIL_LOCAL).atZone(zone)
    }
    return moment.toInstant().toEpochMilli()
}

/**
 * Why a save that rewrites the whole series must be refused, or null. [later] is what reading the
 * removed and changed dates reported; a save that leaves the timing alone undoes nothing there, so
 * it goes through regardless.
 */
internal fun wholeSeriesRefusal(
    later: EventWrite?,
    hasCancelled: Boolean,
    timingChanged: Boolean,
    movesPattern: Boolean,
): EventWrite? = when {
    timingChanged && later != null -> later
    hasCancelled && movesPattern -> EventWrite.CancelledLater
    else -> null
}

/**
 * Whether saving [rule] from [start] moves the series to another day or another repeat, compared
 * with the opened occurrence in [details]. A time change on the same day doesn't.
 */
internal fun movesPattern(
    details: EventDetails,
    rule: String,
    start: LocalDateTime,
    allDay: Boolean,
    device: ZoneId,
): Boolean {
    val opened = wall(details.instanceStart, details, details.allDay, device).toLocalDate()
    // A series turning all-day is compared on the dates the phone showed, as tailExDates keeps them.
    val before =
        if (allDay && !details.allDay) details.instanceStart.toLocalDate() else opened
    val after = wall(start, details, allDay, device).toLocalDate()
    // A stored rule with no BYDAY takes its weekday from the event's zone.
    val ruleDay = opened.dayOfWeek
    return before != after ||
        pattern(details.rrule, ruleDay, device) != pattern(rule, ruleDay, device)
}

/**
 * What of [rrule] decides which days it falls on, leaving out its end and week start: frequency,
 * interval and weekdays, or for a rule this app can't model, its other parts as text. A weekly rule
 * with no BYDAY falls on [startDay].
 */
private fun pattern(rrule: String?, startDay: DayOfWeek, device: ZoneId): Any? {
    val parts = rrule.orEmpty().trim().removePrefix("RRULE:").split(';')
        .map { it.trim().uppercase(Locale.US) }
        .filter { it.isNotEmpty() }
        .filterNot { it.substringBefore('=').trim() in setOf("COUNT", "UNTIL", "WKST") }
    val parsed = parseRepeat(parts.joinToString(";"), device) as? RepeatSelection.Simple
        ?: return parts.toSet()
    val weekdays = if (parsed.rule.freq != RecurrenceFreq.Weekly) {
        null
    } else {
        parts.firstOrNull { it.startsWith("BYDAY=") }?.substringAfter('=') ?: byDayCode(startDay)
    }
    return Triple(parsed.rule.freq, parsed.rule.interval, weekdays)
}

/**
 * The EXDATE for the [cancelled] original starts of the old series, on the tail of a split or a
 * rewritten row, or null when there is nothing to exclude.
 *
 * Each keeps its date and takes the time of the new series' [start], which is device-local;
 * [details] holds the old all-day form and [allDay] the new one. One that lands on [saved], the
 * occurrence being saved, is dropped, or it would not show.
 */
internal fun tailExDates(
    cancelled: List<Long>,
    details: EventDetails,
    start: LocalDateTime,
    allDay: Boolean,
    device: ZoneId,
    saved: LocalDateTime = start,
): String? {
    val zone = ruleZone(details, device)
    // A series turning all-day becomes the dates the phone showed, not the event zone's.
    val dateZone = if (allDay) device else zone
    val time = wall(start, details, allDay, device).toLocalTime()

    fun utcText(moment: Instant) = moment.atZone(ZoneOffset.UTC).format(UNTIL_UTC)
    val own =
        if (allDay) saved.toLocalDate().format(UNTIL_DATE)
        else utcText(saved.atZone(device).toInstant())

    return cancelled.map { original ->
        val date =
            if (details.allDay) utcMidnightToLocalDate(original)
            else Instant.ofEpochMilli(original).atZone(dateZone).toLocalDate()
        if (allDay) date.format(UNTIL_DATE)
        else utcText(date.atTime(time).atZone(zone).toInstant())
    }
        .filter { it != own }
        .distinct()
        .sorted()
        .takeIf { it.isNotEmpty() }
        ?.joinToString(",")
}
