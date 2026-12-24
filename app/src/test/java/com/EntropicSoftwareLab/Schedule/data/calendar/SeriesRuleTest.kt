package com.EntropicSoftwareLab.Schedule.data.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class SeriesRuleTest {

    private val zone = ZoneId.of("Asia/Kuala_Lumpur")

    // Cut by "this and following" on 27 Jul 09:00: UNTIL is 27 Jul 08:59:59 here.
    private val cutRule = "FREQ=WEEKLY;UNTIL=20260727T005959Z"

    private fun at(month: Int, day: Int, hour: Int = 9) = LocalDateTime.of(2026, month, day, hour, 0)

    private fun series(
        rrule: String?,
        start: LocalDateTime = at(7, 6),
        opened: LocalDateTime = start,
        timeZone: String? = "Asia/Kuala_Lumpur",
        allDay: Boolean = false,
    ) = EventDetails(
        eventId = 1L,
        calendarId = 2L,
        title = "Lecture",
        description = null,
        location = null,
        allDay = allDay,
        instanceStart = opened,
        instanceStartMillis = 0L,
        instanceEnd = opened.plusHours(1),
        seriesStart = start,
        rrule = rrule,
        eventColor = null,
        timeZone = timeZone,
        isWritable = true,
    )

    private fun edit(start: LocalDateTime, rrule: String?, allDay: Boolean = false) = EventEdit(
        title = "Lecture",
        start = start,
        end = start.plusHours(1),
        allDay = allDay,
        rrule = rrule,
    )

    /** An "all events" save that only changes the start. */
    private fun moved(details: EventDetails, to: LocalDateTime) =
        wholeSeriesEdit(details, edit(to, details.rrule, details.allDay), zone).rrule

    private fun repeatOf(details: EventDetails) = parseRepeat(details.rrule, zone)

    /** The rule an "all events" save writes when only the all-day switch and the start change. */
    private fun switched(details: EventDetails, to: LocalDateTime): String? {
        val allDay = !details.allDay
        val rule = editedRule(details, repeatOf(details), to, allDay, zone)
        return wholeSeriesEdit(details, edit(to, rule, allDay), zone).rrule
    }

    private fun simple(
        freq: RecurrenceFreq,
        end: RecurrenceEnd = RecurrenceEnd.Never,
    ) = RepeatSelection.Simple(RecurrenceRule(freq, 1, end))

    @Test
    fun `the rule zone is the row's, or the device's when it has none usable`() {
        assertEquals(
            ZoneId.of("Europe/London"),
            ruleZone(series(cutRule, timeZone = "Europe/London"), zone),
        )
        assertEquals(zone, ruleZone(series(cutRule, timeZone = null), zone))
        assertEquals(zone, ruleZone(series(cutRule, timeZone = " "), zone))
        assertEquals(zone, ruleZone(series(cutRule, timeZone = "Mars/Olympus"), zone))
        assertEquals(zone, ruleZone(series(cutRule, timeZone = "UTC", allDay = true), zone))
    }

    @Test
    fun `an untouched repeat is the stored text even with a new start`() {
        val rule = "FREQ=WEEKLY;WKST=SU;UNTIL=20260727T005959Z"
        val details = series(rule)

        assertEquals(rule, editedRule(details, repeatOf(details), at(7, 8, 7), false, zone))
    }

    @Test
    fun `does not repeat gives no rule`() {
        assertNull(editedRule(series(cutRule), RepeatSelection.None, at(7, 6), false, zone))
    }

    @Test
    fun `an earlier start moves UNTIL earlier, so the cut week stays out`() {
        assertEquals("FREQ=WEEKLY;UNTIL=20260726T225959Z", moved(series(cutRule), at(7, 6, 7)))
    }

    @Test
    fun `a later start moves UNTIL later, so the last week stays in`() {
        assertEquals("FREQ=WEEKLY;UNTIL=20260727T025959Z", moved(series(cutRule), at(7, 6, 11)))
    }

    @Test
    fun `a move from Monday to Wednesday takes the weekday and UNTIL with it`() {
        val details = series("FREQ=WEEKLY;BYDAY=MO;UNTIL=20260727T005959Z")

        assertEquals("FREQ=WEEKLY;BYDAY=WE;UNTIL=20260729T005959Z", moved(details, at(7, 8)))
    }

    @Test
    fun `a monthly rule follows the new day of the month`() {
        val details = series("FREQ=MONTHLY;BYMONTHDAY=6")

        assertEquals("FREQ=MONTHLY;BYMONTHDAY=8", moved(details, at(7, 8)))
    }

    @Test
    fun `a rule with no BYDAY gains none`() {
        assertEquals("FREQ=WEEKLY", moved(series("FREQ=WEEKLY"), at(7, 8)))
    }

    @Test
    fun `a COUNT never changes with the start`() {
        val details = series("FREQ=WEEKLY;BYDAY=MO;COUNT=5")

        assertEquals("FREQ=WEEKLY;BYDAY=WE;COUNT=5", moved(details, at(7, 8)))
    }

    @Test
    fun `a clock change before UNTIL keeps UNTIL on the same clock time`() {
        // Mondays 09:00 London. UNTIL is 08:59:59 there on 2 Nov, after the clocks went back.
        val details = series(
            "FREQ=WEEKLY;UNTIL=20261102T085959Z",
            start = at(10, 12, 16),
            timeZone = "Europe/London",
        )

        // An hour earlier: 07:59:59 London, still on winter time.
        assertEquals("FREQ=WEEKLY;UNTIL=20261102T075959Z", moved(details, at(10, 12, 15)))
    }

    @Test
    fun `the weekday is read in the event's zone`() {
        // Monday 20:00 in London is Tuesday 04:00 here.
        val start = at(12, 8, 4)
        val details = series("FREQ=WEEKLY;BYDAY=MO", start = start, timeZone = "Europe/London")

        assertEquals("FREQ=WEEKLY;BYDAY=MO", moved(details, start))
        assertEquals("FREQ=WEEKLY;BYDAY=TU", moved(details, start.plusHours(5)))
    }

    @Test
    fun `a changed frequency keeps the stored end`() {
        val details = series(cutRule)
        val daily = simple(RecurrenceFreq.Daily, RecurrenceEnd.OnDate(LocalDate.of(2026, 7, 27)))

        assertEquals(
            "FREQ=DAILY;UNTIL=20260727T005959Z",
            editedRule(details, daily, at(7, 6), false, zone),
        )
    }

    @Test
    fun `a new end date is the last second of that day and is not shifted`() {
        val details = series(cutRule)
        val picked = simple(RecurrenceFreq.Weekly, RecurrenceEnd.OnDate(LocalDate.of(2026, 8, 30)))

        val rule = editedRule(details, picked, at(7, 6, 7), false, zone)!!
        val saved = wholeSeriesEdit(details, edit(at(7, 6, 7), rule), zone).rrule

        assertEquals("FREQ=WEEKLY;BYDAY=MO;UNTIL=20260830T155959Z", saved)
    }

    @Test
    fun `a one-off that gains a repeat takes the weekday in the event's zone`() {
        val details = series(null, start = at(12, 8, 4), timeZone = "Europe/London")

        assertEquals(
            "FREQ=WEEKLY;BYDAY=MO",
            editedRule(details, simple(RecurrenceFreq.Weekly), at(12, 8, 4), false, zone),
        )
    }

    @Test
    fun `a custom rule only moves its UNTIL`() {
        val details = series("FREQ=WEEKLY;BYDAY=MO,WE;UNTIL=20260727T005959Z")

        assertEquals("FREQ=WEEKLY;BYDAY=MO,WE;UNTIL=20260729T005959Z", moved(details, at(7, 8)))
    }

    @Test
    fun `a bare DATE and a DATE-TIME without Z are shifted as UTC`() {
        assertEquals(
            "FREQ=WEEKLY;UNTIL=20260726T220000Z",
            moved(series("FREQ=WEEKLY;UNTIL=20260727"), at(7, 6, 7)),
        )
        assertEquals(
            "FREQ=WEEKLY;UNTIL=20260726T225959Z",
            moved(series("FREQ=WEEKLY;UNTIL=20260727T005959"), at(7, 6, 7)),
        )
    }

    @Test
    fun `an unreadable UNTIL is left alone`() {
        val rule = "FREQ=WEEKLY;UNTIL=soon"

        assertEquals(rule, moved(series(rule), at(7, 6, 7)))
    }

    @Test
    fun `switching a cut series to all-day leaves the cut day out`() {
        val details = series(cutRule)

        assertEquals(
            "FREQ=WEEKLY;BYDAY=MO;UNTIL=20260726",
            switched(details, at(7, 6, 0)),
        )
    }

    @Test
    fun `switching to all-day compares the clock in the event's zone across a clock change`() {
        // London Mondays 20:00, opened in August (03:00 here), cut at 3 Nov 04:00 here.
        val details = series(
            "FREQ=WEEKLY;UNTIL=20261102T195959Z",
            start = at(7, 7, 3),
            opened = at(8, 4, 3),
            timeZone = "Europe/London",
        )

        assertEquals(
            "FREQ=WEEKLY;BYDAY=TU;UNTIL=20261102",
            switched(details, at(8, 4, 0)),
        )
    }

    @Test
    fun `switching to all-day keeps the cut day out when the clock change crosses midnight`() {
        // London Mondays 16:30: Monday 23:30 here in July, Tuesday 00:30 from November.
        val details = series(
            "FREQ=WEEKLY;UNTIL=20261102T162959Z",
            start = LocalDateTime.of(2026, 7, 6, 23, 30),
            timeZone = "Europe/London",
        )

        assertEquals(
            "FREQ=WEEKLY;BYDAY=MO;UNTIL=20261101",
            switched(details, at(7, 6, 0)),
        )
    }

    @Test
    fun `switching to all-day keeps the last event of a picked end date`() {
        // 3 Nov 23:59:59 here; the London 20:00 start that day is 3 Nov 04:00 here.
        val details = series(
            "FREQ=WEEKLY;UNTIL=20261103T155959Z",
            start = at(7, 7, 3),
            opened = at(8, 4, 3),
            timeZone = "Europe/London",
        )

        assertEquals(
            "FREQ=WEEKLY;BYDAY=TU;UNTIL=20261103",
            switched(details, at(8, 4, 0)),
        )
    }

    @Test
    fun `a series whose rule or start changed elsewhere is stale`() {
        val details = series(cutRule)
        val start = at(7, 6).atZone(zone).toInstant().toEpochMilli()

        assertEquals(false, changedSinceRead(details, cutRule, start, zone))
        assertEquals(true, changedSinceRead(details, "FREQ=WEEKLY;BYDAY=TU", start, zone))
        assertEquals(true, changedSinceRead(details, null, start, zone))
        assertEquals(true, changedSinceRead(details, cutRule, start + 3_600_000L, zone))
    }

    @Test
    fun `an all-day series start is compared as a UTC date`() {
        val details = series("FREQ=WEEKLY", start = at(7, 6, 0), allDay = true)
        val start = localDateToUtcMidnight(LocalDate.of(2026, 7, 6))

        assertEquals(false, changedSinceRead(details, "FREQ=WEEKLY", start, zone))
        assertEquals(true, changedSinceRead(details, "FREQ=WEEKLY", start + 86_400_000L, zone))
    }

    @Test
    fun `switching an all-day series to timed ends on the same day`() {
        val details = series("FREQ=WEEKLY;UNTIL=20260727", start = at(7, 6, 0), allDay = true)

        assertEquals(
            "FREQ=WEEKLY;BYDAY=MO;UNTIL=20260727T155959Z",
            switched(details, at(7, 6)),
        )
    }

    @Test
    fun `an all-day UNTIL moves by whole days and stays a DATE`() {
        val details = series("FREQ=WEEKLY;UNTIL=20260727", start = at(7, 6, 0), allDay = true)

        assertEquals("FREQ=WEEKLY;UNTIL=20260729", moved(details, at(7, 8, 0)))
    }

    @Test
    fun `an edit from a later occurrence shifts from the series start`() {
        // Opened on the second week and moved two days and two hours earlier.
        val details = series("FREQ=WEEKLY;BYDAY=MO;UNTIL=20260727T005959Z", opened = at(7, 13))

        val saved = wholeSeriesEdit(details, edit(at(7, 11, 7), details.rrule), zone)

        assertEquals(at(7, 4, 7), saved.start)
        assertEquals("FREQ=WEEKLY;BYDAY=SA;UNTIL=20260724T225959Z", saved.rrule)
    }

    @Test
    fun `switching to all-day and moving earlier takes UNTIL along`() {
        assertEquals("FREQ=WEEKLY;BYDAY=SU;UNTIL=20260725", switched(series(cutRule), at(7, 5, 0)))
    }

    @Test
    fun `switching to all-day and moving later takes UNTIL along`() {
        assertEquals("FREQ=WEEKLY;BYDAY=WE;UNTIL=20260728", switched(series(cutRule), at(7, 8, 0)))
    }

    @Test
    fun `switching to timed and moving earlier takes UNTIL along`() {
        val details = series("FREQ=WEEKLY;UNTIL=20260726", start = at(7, 6, 0), allDay = true)

        assertEquals("FREQ=WEEKLY;BYDAY=SU;UNTIL=20260725T155959Z", switched(details, at(7, 5)))
    }

    @Test
    fun `switching to timed and moving later takes UNTIL along`() {
        val details = series("FREQ=WEEKLY;UNTIL=20260726", start = at(7, 6, 0), allDay = true)

        assertEquals("FREQ=WEEKLY;BYDAY=WE;UNTIL=20260728T155959Z", switched(details, at(7, 8)))
    }

    @Test
    fun `a switch from a later occurrence shifts UNTIL by that occurrence's move`() {
        val details = series(cutRule, opened = at(7, 20))
        val to = at(7, 19, 0)
        val rule = editedRule(details, repeatOf(details), to, true, zone)

        val saved = wholeSeriesEdit(details, edit(to, rule, true), zone)

        assertEquals(at(7, 5, 0), saved.start)
        assertEquals("FREQ=WEEKLY;BYDAY=SU;UNTIL=20260725", saved.rrule)
    }

    @Test
    fun `a tail switched and moved back shifts UNTIL from the replaced occurrence`() {
        val details = series(cutRule, opened = at(7, 20))
        val to = at(7, 12, 0)
        val rule = editedRule(details, repeatOf(details), to, true, zone)!!

        assertEquals(
            "FREQ=WEEKLY;BYDAY=SU;UNTIL=20260725",
            ruleWithShiftedUntil(rule, details, at(7, 13), to, true, zone),
        )
    }

    @Test
    fun `an end picked along with the switch is written as picked`() {
        val details = series(cutRule)
        val picked = simple(RecurrenceFreq.Weekly, RecurrenceEnd.OnDate(LocalDate.of(2026, 7, 26)))
        val to = at(7, 5, 0)
        val rule = editedRule(details, picked, to, true, zone)

        assertEquals(
            "FREQ=WEEKLY;BYDAY=SU;UNTIL=20260726",
            wholeSeriesEdit(details, edit(to, rule, true), zone).rrule,
        )
    }

    @Test
    fun `a custom rule keeps its days when switched and moved`() {
        val details = series("FREQ=WEEKLY;BYDAY=MO,WE;UNTIL=20260727T005959Z")

        assertEquals("FREQ=WEEKLY;BYDAY=MO,WE;UNTIL=20260728", switched(details, at(7, 8, 0)))
    }
}
