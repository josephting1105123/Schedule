package com.EntropicSoftwareLab.Schedule.data.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class SeriesExDatesTest {

    private val kl: ZoneId = ZoneId.of("Asia/Kuala_Lumpur")

    // 2026-07-20 is a Monday.
    private val at9: LocalDateTime = LocalDateTime.of(2026, 7, 20, 9, 0)

    private fun utc(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0): Long =
        LocalDateTime.of(y, m, d, h, min).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun at(local: LocalDateTime, zone: ZoneId = kl): Long =
        local.atZone(zone).toInstant().toEpochMilli()

    private fun details(allDay: Boolean = false, timeZone: String = kl.id) = EventDetails(
        eventId = 1L,
        calendarId = 10L,
        title = "Lecture",
        description = null,
        location = null,
        allDay = allDay,
        instanceStart = at9,
        instanceStartMillis = 0L,
        instanceEnd = at9.plusHours(1),
        seriesStart = at9,
        rrule = "FREQ=WEEKLY",
        eventColor = null,
        eventColorKey = null,
        timeZone = timeZone,
        isWritable = true,
    )

    private fun moves(old: String, new: String, start: LocalDateTime = at9) =
        movesPattern(details().copy(rrule = old), new, start, false, kl)

    @Test
    fun `another time on the same day moves nothing`() {
        assertFalse(moves("FREQ=WEEKLY", "FREQ=WEEKLY", at9.withHour(15)))
    }

    @Test
    fun `another day moves the pattern`() {
        assertTrue(moves("FREQ=DAILY", "FREQ=DAILY", at9.plusDays(1)))
        assertTrue(moves("FREQ=WEEKLY", "FREQ=WEEKLY", at9.plusWeeks(1)))
    }

    @Test
    fun `the end and week start are not part of the pattern`() {
        assertFalse(moves("FREQ=WEEKLY;COUNT=10;WKST=SU", "FREQ=WEEKLY;BYDAY=MO;COUNT=4"))
        assertFalse(moves("RRULE:FREQ=DAILY;UNTIL=20260801T000000Z", "FREQ=DAILY"))
        assertFalse(
            moves("FREQ=WEEKLY;BYDAY=MO,WE;COUNT=10", "FREQ=WEEKLY;BYDAY=MO,WE;COUNT=6;WKST=MO"),
        )
    }

    @Test
    fun `a weekly rule with no BYDAY falls on the start day`() {
        assertFalse(moves("FREQ=WEEKLY", "FREQ=WEEKLY;BYDAY=MO"))
        assertTrue(moves("FREQ=WEEKLY", "FREQ=WEEKLY;BYDAY=TU"))
    }

    @Test
    fun `another frequency, interval or custom rule moves the pattern`() {
        assertTrue(moves("FREQ=WEEKLY", "FREQ=MONTHLY;BYMONTHDAY=20"))
        assertTrue(moves("FREQ=WEEKLY", "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO"))
        assertTrue(moves("FREQ=WEEKLY;BYDAY=MO,WE", "FREQ=WEEKLY;BYDAY=MO,FR"))
    }

    /** A London series, opened on its Monday 20:00, which is Tuesday 03:00 here. */
    private fun movesToAllDay(rule: String, newRule: String, day: LocalDate): Boolean {
        val opened = LocalDateTime.of(2026, 10, 20, 3, 0)
        val london = details(timeZone = "Europe/London").copy(instanceStart = opened, rrule = rule)
        return movesPattern(london, newRule, day.atStartOfDay(), true, kl)
    }

    @Test
    fun `turning all-day onto another phone date moves the pattern`() {
        assertTrue(
            movesToAllDay(
                "FREQ=WEEKLY;BYDAY=MO",
                "FREQ=WEEKLY;BYDAY=MO",
                LocalDate.of(2026, 10, 19),
            ),
        )
    }

    @Test
    fun `turning all-day on the same phone date moves nothing`() {
        assertFalse(movesToAllDay("FREQ=DAILY", "FREQ=DAILY", LocalDate.of(2026, 10, 20)))
    }

    @Test
    fun `rewriting from the first occurrence refuses only what it would undo`() {
        val edited = EventWrite.EditedLater
        val rejected = EventWrite.Rejected

        // Title or place only.
        assertNull(wholeSeriesRefusal(edited, false, timingChanged = false, movesPattern = false))
        assertNull(wholeSeriesRefusal(rejected, false, timingChanged = false, movesPattern = false))
        assertNull(wholeSeriesRefusal(null, true, timingChanged = false, movesPattern = false))
        // A time change.
        assertEquals(edited, wholeSeriesRefusal(edited, false, true, movesPattern = false))
        assertEquals(rejected, wholeSeriesRefusal(rejected, false, true, movesPattern = false))
        assertNull(wholeSeriesRefusal(null, true, timingChanged = true, movesPattern = false))
        // Another day or repeat.
        assertEquals(
            EventWrite.CancelledLater,
            wholeSeriesRefusal(null, true, timingChanged = true, movesPattern = true),
        )
        assertNull(wholeSeriesRefusal(null, false, timingChanged = true, movesPattern = true))
    }

    @Test
    fun `parses every stored form`() {
        assertEquals(listOf(utc(2026, 7, 27)), parseExDates("20260727"))
        assertEquals(
            listOf(utc(2026, 7, 27, 1), utc(2026, 8, 3, 1)),
            parseExDates("20260727T010000Z,20260803T010000Z"),
        )
        assertEquals(listOf(utc(2026, 7, 27, 9)), parseExDates("20260727T090000"))
        assertEquals(
            listOf(utc(2026, 7, 27, 1), utc(2026, 8, 3, 2)),
            parseExDates("Asia/Kuala_Lumpur;20260727T090000\n20260803T020000Z"),
        )
    }

    @Test
    fun `one unreadable item fails the whole value`() {
        assertNull(parseExDates("20260727T010000Z,soon"))
        assertNull(parseExDates("2026-07-27"))
        assertNull(parseExDates("Nowhere/City;20260727T090000"))
        assertNull(parseExDates("20260727,"))
    }

    @Test
    fun `removed dates in range count once towards COUNT`() {
        // 2 is in both lists, 4 is removed only, 0 and 9 are outside the range.
        assertEquals(4, countedStarts(listOf(1L, 2L, 3L), listOf(0L, 2L, 4L, 9L), 1L, 4L))
        assertEquals(2, countedStarts(listOf(1L, 2L), emptyList(), 1L, 4L))
    }

    @Test
    fun `nothing cancelled means no EXDATE`() {
        assertNull(tailExDates(emptyList(), details(), at9, false, kl))
    }

    @Test
    fun `a time change keeps the date and takes the new time`() {
        val result = tailExDates(
            listOf(at(at9.plusWeeks(2)), at(at9.plusWeeks(1))),
            details(),
            at9.withHour(11),
            false,
            kl,
        )

        assertEquals("20260727T030000Z,20260803T030000Z", result)
    }

    @Test
    fun `a date landing on the tail's own start is not excluded`() {
        val next = at9.plusDays(1)

        assertNull(tailExDates(listOf(at(next)), details(), next, false, kl))
        assertEquals(
            "20260722T010000Z",
            tailExDates(
                listOf(at(next), at(next.plusDays(1))),
                details(),
                next,
                false,
                kl,
            ),
        )
    }

    @Test
    fun `turning all-day reads the dates on the phone's clock`() {
        val london = ZoneId.of("Europe/London")
        // Monday 20:00 in London is Tuesday 03:00 here.
        val replaced = LocalDateTime.of(2026, 10, 20, 3, 0)
        val cancelled = at(LocalDateTime.of(2026, 10, 26, 20, 0), london)

        val result = tailExDates(
            listOf(cancelled),
            details(timeZone = london.id),
            replaced.toLocalDate().atStartOfDay(),
            true,
            kl,
        )

        assertEquals("20261027", result)
    }

    @Test
    fun `a removed first date stays out when a later occurrence is saved`() {
        val saved = at9.plusWeeks(2).withHour(11)

        val result = tailExDates(
            listOf(at(at9)),
            details(),
            at9.withHour(11),
            false,
            kl,
            saved = saved,
        )

        assertEquals("20260720T030000Z", result)
    }

    @Test
    fun `an all-day series gives dates`() {
        val midnight = LocalDate.of(2026, 7, 20).atStartOfDay()

        val result = tailExDates(
            listOf(utc(2026, 7, 27)),
            details(allDay = true),
            midnight,
            true,
            kl,
        )

        assertEquals("20260727", result)
    }

    @Test
    fun `the dates and time are read in the event's zone`() {
        val london = ZoneId.of("Europe/London")
        // Monday 20:00 in London, in summer time, is Tuesday 03:00 here.
        val start = LocalDateTime.of(2026, 10, 20, 3, 0)
        // Monday 2 November 20:00 in London, after the clocks went back.
        val cancelled = at(LocalDateTime.of(2026, 11, 2, 20, 0), london)

        val result = tailExDates(
            listOf(cancelled),
            details(timeZone = london.id),
            start,
            false,
            kl,
        )

        assertEquals("20261102T200000Z", result)
    }
}
