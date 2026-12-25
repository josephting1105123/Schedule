package com.EntropicSoftwareLab.Schedule.data.calendar

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Locale

/*
 * What a saved repeating event's RRULE should be. An ordinary save keeps the stored text; only a
 * changed time, date or repeat touches it, and then only the parts that have to follow.
 *
 * "Wall" below is a device-local value read on the clock of [ruleZone], which is what the provider
 * expands the rule against. An all-day value is a date, so it is used as it is.
 */

/** The zone the row's rule is expanded in: its own, or the device's when it has none usable. */
internal fun ruleZone(details: EventDetails, device: ZoneId): ZoneId {
    val id = details.timeZone
    if (details.allDay || id.isNullOrBlank()) return device
    return runCatching { ZoneId.of(id, ZoneId.SHORT_IDS) }.getOrDefault(device)
}

/** Whether the series row differs from the one [details] was read from. */
internal fun changedSinceRead(
    details: EventDetails,
    rrule: String?,
    dtStart: Long,
    device: ZoneId,
): Boolean {
    val start =
        if (details.allDay) utcMidnightToLocalDate(dtStart).atStartOfDay()
        else Instant.ofEpochMilli(dtStart).atZone(device).toLocalDateTime()
    return rrule?.takeIf { it.isNotBlank() } != details.rrule || start != details.seriesStart
}

/**
 * The rule the editor hands on for an existing event: the stored text when neither the repeat nor
 * the all-day switch changed, else a rebuilt one. An end the user didn't change stays the stored
 * UNTIL text, even when the all-day switch needs the other form: [ruleWithShiftedUntil] recognises
 * it by that text and converts and shifts it, which differs per scope.
 */
internal fun editedRule(
    details: EventDetails,
    repeat: RepeatSelection,
    start: LocalDateTime,
    allDay: Boolean,
    device: ZoneId,
): String? {
    val before = parseRepeat(details.rrule, device)
    if (repeat == before && allDay == details.allDay) return details.rrule

    val built = when (repeat) {
        RepeatSelection.None -> return null
        is RepeatSelection.Unsupported -> repeat.rrule
        is RepeatSelection.Simple ->
            repeat.rule.toRRule(wall(start, details, allDay, device), device, allDay)
    }

    val stored = untilOf(details.rrule) ?: return built
    val endKept = repeat == before || sameEndDate(repeat, before)
    return if (endKept) withUntil(built, stored) else built
}

/** [rule] with its BYDAY or BYMONTHDAY, when it has one, following a start moved to another day. */
internal fun reanchoredRule(
    rule: String,
    details: EventDetails,
    from: LocalDateTime,
    to: LocalDateTime,
    allDay: Boolean,
    device: ZoneId,
): String {
    if (allDay != details.allDay) return rule
    if (parseRepeat(rule, device) !is RepeatSelection.Simple) return rule
    val fromDate: LocalDate = wall(from, details, allDay, device).toLocalDate()
    val toDate: LocalDate = wall(to, details, allDay, device).toLocalDate()
    if (fromDate == toDate) return rule
    return rule.split(';').joinToString(";") { part ->
        when (keyOf(part)) {
            "BYDAY" -> part.substringBefore('=') + "=" + byDayCode(toDate.dayOfWeek)
            "BYMONTHDAY" -> part.substringBefore('=') + "=" + toDate.dayOfMonth
            else -> part
        }
    }
}

/**
 * [rule] with its UNTIL moved as far as the start moved, so the same occurrences stay in and a
 * removed one stays out. An UNTIL that isn't the stored one is an end the user just picked.
 * Switching all-day also changes its form.
 */
internal fun ruleWithShiftedUntil(
    rule: String,
    details: EventDetails,
    from: LocalDateTime,
    to: LocalDateTime,
    allDay: Boolean,
    device: ZoneId,
): String {
    val until = untilOf(rule) ?: return rule
    if (until != untilOf(details.rrule)) return rule
    val instant = parseUntilUtc(until) ?: return rule
    if (allDay != details.allDay) {
        return withUntil(rule, switchedUntil(instant, details, from, to, allDay, device))
    }

    if (allDay) {
        val days = ChronoUnit.DAYS.between(from.toLocalDate(), to.toLocalDate())
        if (days == 0L) return rule
        val moved = instant.plusDays(days)
        val text = until.trim()
        val formatter = when {
            text.endsWith("Z") -> UNTIL_UTC
            text.length == 8 -> UNTIL_DATE
            else -> UNTIL_LOCAL
        }
        return withUntil(rule, moved.format(formatter))
    }

    val delta = Duration.between(
        wall(from, details, allDay, device),
        wall(to, details, allDay, device),
    )
    if (delta.isZero) return rule
    // Added on the event zone's clock, so a clock change between start and end costs nothing.
    val zone = ruleZone(details, device)
    val moved = instant.atZone(ZoneOffset.UTC).withZoneSameInstant(zone).toLocalDateTime()
        .plus(delta)
        .atZone(zone)
        .withZoneSameInstant(ZoneOffset.UTC)
    return withUntil(rule, moved.format(UNTIL_UTC))
}

/** A stored UNTIL in its other form, once the all-day switch has turned the occurrence [from] into [to]. */
private fun switchedUntil(
    instant: LocalDateTime,
    details: EventDetails,
    from: LocalDateTime,
    to: LocalDateTime,
    allDay: Boolean,
    device: ZoneId,
): String {
    if (!allDay) {
        val days = ChronoUnit.DAYS.between(from.toLocalDate(), to.toLocalDate())
        return untilValue(instant.toLocalDate().plusDays(days), device, false)
    }
    // The last start the end allows, found on the event zone's clock, where the start time doesn't
    // change with DST. A DATE is inclusive, so it is the last day kept.
    val zone = ruleZone(details, device)
    val replaced = wall(from, details, false, device)
    val end = instant.atZone(ZoneOffset.UTC).withZoneSameInstant(zone).toLocalDateTime()
    val last = if (end.toLocalTime().isBefore(replaced.toLocalTime())) {
        end.toLocalDate().minusDays(1)
    } else {
        end.toLocalDate()
    }
    // From the event zone's date to the phone's, plus the days the start moved.
    val days = ChronoUnit.DAYS.between(replaced.toLocalDate(), to.toLocalDate())
    return last.plusDays(days).format(UNTIL_DATE)
}

/** [shiftedToSeries], with the rule's weekday, month day and end following the shift. */
internal fun wholeSeriesEdit(details: EventDetails, edit: EventEdit, device: ZoneId): EventEdit {
    val shifted = shiftedToSeries(details, edit)
    val rule = shifted.rrule
    if (!details.isRecurring || rule.isNullOrBlank()) return shifted
    val anchored =
        reanchoredRule(rule, details, details.instanceStart, edit.start, edit.allDay, device)
    // A switched all-day series takes its weekday from the edited occurrence, so its end does too.
    val switched = edit.allDay != details.allDay
    return shifted.copy(
        rrule = ruleWithShiftedUntil(
            anchored,
            details,
            if (switched) details.instanceStart else details.seriesStart,
            if (switched) edit.start else shifted.start,
            edit.allDay,
            device,
        ),
    )
}

internal fun wall(
    local: LocalDateTime,
    details: EventDetails,
    allDay: Boolean,
    device: ZoneId,
): LocalDateTime =
    if (allDay) local
    else local.atZone(device).withZoneSameInstant(ruleZone(details, device)).toLocalDateTime()

private fun sameEndDate(a: RepeatSelection, b: RepeatSelection): Boolean {
    val end = (a as? RepeatSelection.Simple)?.rule?.end
    return end is RecurrenceEnd.OnDate && end == (b as? RepeatSelection.Simple)?.rule?.end
}

private fun keyOf(part: String): String =
    part.substringBefore('=').trim().uppercase(Locale.US)

private fun untilOf(rule: String?): String? =
    rule?.split(';')?.firstOrNull { keyOf(it) == "UNTIL" }?.substringAfter('=', "")

private fun withUntil(rule: String, value: String): String =
    rule.split(';').joinToString(";") { part ->
        if (keyOf(part) == "UNTIL") part.substringBefore('=') + "=" + value else part
    }

/**
 * An UNTIL as the provider reads it, in UTC: a DATE-TIME with no Z is UTC, and a bare DATE is its
 * midnight. Null when unreadable.
 */
private fun parseUntilUtc(value: String): LocalDateTime? {
    val text = value.trim()
    return runCatching {
        when {
            text.endsWith("Z") -> LocalDateTime.parse(text, UNTIL_UTC)
            text.length == 8 -> LocalDate.parse(text, UNTIL_DATE).atStartOfDay()
            else -> LocalDateTime.parse(text, UNTIL_LOCAL)
        }
    }.getOrNull()
}
