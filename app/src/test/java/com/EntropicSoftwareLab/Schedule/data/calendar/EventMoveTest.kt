package com.EntropicSoftwareLab.Schedule.data.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class EventMoveTest {

    private val own = setOf("me@example.com", "owner@group.calendar.google.com")

    @Test
    fun `an event somebody else organises is refused`() {
        assertEquals(MoveBlock.NotOrganizer, moveBlock(0, emptyList(), own))
    }

    @Test
    fun `not organiser wins over guests`() {
        assertEquals(MoveBlock.NotOrganizer, moveBlock(0, listOf("you@example.com"), own))
    }

    @Test
    fun `no guests does not block`() {
        assertNull(moveBlock(1, emptyList(), own))
    }

    @Test
    fun `a row with no organiser flag does not block`() {
        assertNull(moveBlock(null, emptyList(), own))
    }

    @Test
    fun `the user as the only guest is allowed, in any case and with spaces`() {
        assertNull(
            moveBlock(1, listOf(" ME@Example.com ", "Owner@Group.Calendar.Google.com"), own),
        )
    }

    @Test
    fun `another guest blocks, even beside the user`() {
        assertEquals(
            MoveBlock.Guests,
            moveBlock(1, listOf("me@example.com", "you@example.com"), own),
        )
        assertEquals(MoveBlock.Guests, moveBlock(null, listOf("you@example.com"), own))
    }

    @Test
    fun `a guest row with no email blocks`() {
        assertEquals(MoveBlock.Guests, moveBlock(1, listOf(null), own))
        assertEquals(MoveBlock.Guests, moveBlock(1, listOf(""), own))
        assertEquals(MoveBlock.Guests, moveBlock(1, listOf("   "), own))
    }

    private fun at(day: Int, hour: Int) = LocalDateTime.of(2026, 9, day, hour, 0)

    private fun details(rrule: String?) = EventDetails(
        eventId = 1L,
        calendarId = 2L,
        title = "Lecture",
        description = null,
        location = null,
        allDay = false,
        instanceStart = at(15, 10),
        instanceStartMillis = 0L,
        instanceEnd = at(15, 11),
        seriesStart = if (rrule == null) at(15, 10) else at(1, 10),
        rrule = rrule,
        eventColor = null,
        timeZone = "UTC",
        isWritable = true,
    )

    private fun edit(start: LocalDateTime, end: LocalDateTime, rrule: String?) =
        EventEdit(title = "Lecture", start = start, end = end, allDay = false, rrule = rrule)

    @Test
    fun `extra dates without a rule block the move`() {
        val dates = "20261001T100000Z"
        assertEquals(MoveBlock.ExtraDates, moveBlock(1, emptyList(), own, rrule = null, rdate = dates))
        assertNull(moveBlock(1, emptyList(), own, rrule = "FREQ=WEEKLY", rdate = dates))
        assertNull(moveBlock(1, emptyList(), own, rrule = null, rdate = null))
    }

    @Test
    fun `a one-off is left as edited`() {
        val edit = edit(at(16, 12), at(16, 13), null)
        assertEquals(edit, shiftedToSeries(details(null), edit))
    }

    @Test
    fun `an hour's shift on one occurrence moves the series anchor by an hour`() {
        val rule = "FREQ=WEEKLY;COUNT=5"
        val shifted = shiftedToSeries(details(rule), edit(at(15, 11), at(15, 13), rule))
        assertEquals(edit(at(1, 11), at(1, 13), rule), shifted)
    }

    @Test
    fun `timing is unchanged only with the same start, all-day switch and repeat`() {
        val rule = "FREQ=WEEKLY;COUNT=5"
        val details = details(rule)
        val asOpened = edit(at(15, 10), at(15, 11), rule)

        assertTrue(timingUnchanged(details, asOpened))
        assertTrue(
            timingUnchanged(details, asOpened.copy(title = "Seminar", description = "Notes", end = at(15, 13))),
        )
        assertFalse(timingUnchanged(details, asOpened.copy(start = at(15, 7))))
        assertFalse(timingUnchanged(details, asOpened.copy(allDay = true)))
        assertFalse(timingUnchanged(details, asOpened.copy(rrule = "FREQ=DAILY")))
        assertFalse(timingUnchanged(details, asOpened.copy(rrule = null)))
    }

    @Test
    fun `the copy keeps the source's timezone except for all-day`() {
        val rule = "FREQ=WEEKLY"

        assertEquals("UTC", moveTimeZone(details(rule)))
        assertEquals("UTC", moveTimeZone(details(null)))
        assertNull(moveTimeZone(details(rule).copy(allDay = true)))
    }

    @Test
    fun `a series turned into a one-off keeps the edited date`() {
        val edit = edit(at(15, 11), at(15, 12), null)
        assertEquals(edit, shiftedToSeries(details("FREQ=WEEKLY;COUNT=5"), edit))
    }

    @Test
    fun `a one-off with no sync ids is not blocked`() {
        assertNull(unsyncedBlock(false, null, false, null, false))
    }

    @Test
    fun `a synced series with changes is not blocked`() {
        assertNull(unsyncedBlock(false, null, true, "abc", true))
    }

    @Test
    fun `an unsynced series with changes is blocked`() {
        assertEquals(MoveBlock.Unsynced, unsyncedBlock(false, null, true, null, true))
        assertEquals(MoveBlock.Unsynced, unsyncedBlock(false, null, true, " ", true))
    }

    @Test
    fun `an unsynced series with no changes is not blocked`() {
        assertNull(unsyncedBlock(false, null, true, null, false))
        assertNull(unsyncedBlock(false, null, true, " ", false))
    }

    @Test
    fun `an exception is blocked only without its original sync id`() {
        assertEquals(MoveBlock.Unsynced, unsyncedBlock(true, null, false, null, false))
        assertEquals(MoveBlock.Unsynced, unsyncedBlock(true, " ", false, null, false))
        assertNull(unsyncedBlock(true, "abc", false, null, false))
    }
}
