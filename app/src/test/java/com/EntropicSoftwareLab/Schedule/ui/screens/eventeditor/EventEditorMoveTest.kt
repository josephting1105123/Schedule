package com.EntropicSoftwareLab.Schedule.ui.screens.eventeditor

import com.EntropicSoftwareLab.Schedule.R
import com.EntropicSoftwareLab.Schedule.data.calendar.EventColorOption
import com.EntropicSoftwareLab.Schedule.data.calendar.EventDetails
import com.EntropicSoftwareLab.Schedule.data.calendar.EventWrite
import com.EntropicSoftwareLab.Schedule.data.calendar.MoveBlock
import com.EntropicSoftwareLab.Schedule.data.calendar.MoveCheck
import com.EntropicSoftwareLab.Schedule.data.calendar.MoveResult
import com.EntropicSoftwareLab.Schedule.data.calendar.RepeatSelection
import com.EntropicSoftwareLab.Schedule.data.calendar.parseRepeat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class EventEditorMoveTest {

    private val zone = ZoneId.of("Asia/Kuala_Lumpur")
    private val red = 0xFFD50000.toInt()
    private val blue = 0xFF039BE5.toInt()

    private fun details(color: Int? = null, key: String? = null) = EventDetails(
        eventId = 1L,
        calendarId = 10L,
        title = "Lecture",
        description = null,
        location = null,
        allDay = false,
        instanceStart = LocalDateTime.of(2026, 12, 1, 9, 0),
        instanceStartMillis = 0L,
        instanceEnd = LocalDateTime.of(2026, 12, 1, 10, 0),
        seriesStart = LocalDateTime.of(2026, 12, 1, 9, 0),
        rrule = null,
        eventColor = color,
        eventColorKey = key,
        timeZone = zone.id,
        isWritable = true,
    )

    private fun editing(details: EventDetails? = details()) = EventEditorUiState(
        editing = true,
        details = details,
        title = "Lecture",
        selectedCalendarId = 10L,
        selectedColor = details?.eventColor,
        moveCheck = MoveCheck(block = null, seriesHasChanges = false),
    )

    private fun option(key: String, argb: Int) = EventColorOption(key = key, argb = argb, name = null)

    @Test
    fun `picking another calendar is a move`() {
        assertTrue(editing().copy(selectedCalendarId = 20L).isMove)
    }

    @Test
    fun `the event's own calendar is not a move`() {
        assertFalse(editing().isMove)
        assertFalse(editing().copy(selectedCalendarId = 20L).copy(selectedCalendarId = 10L).isMove)
    }

    @Test
    fun `a new event is never a move`() {
        assertFalse(EventEditorUiState(selectedCalendarId = 20L).isMove)
    }

    @Test
    fun `a new event can choose its calendar`() {
        assertTrue(EventEditorUiState().canChangeCalendar)
    }

    @Test
    fun `an existing event can change calendar once the check allows it`() {
        assertTrue(editing().canChangeCalendar)
        assertFalse(editing().copy(moveCheck = null).canChangeCalendar)
    }

    @Test
    fun `a blocked event cannot change calendar`() {
        MoveBlock.entries.forEach { block ->
            val state = editing().copy(moveCheck = MoveCheck(block, seriesHasChanges = false))
            assertFalse(state.canChangeCalendar)
        }
    }

    @Test
    fun `a changed series can still change calendar`() {
        val state = editing().copy(moveCheck = MoveCheck(null, seriesHasChanges = true))
        assertTrue(state.canChangeCalendar)
    }

    @Test
    fun `read-only and saving both lock the calendar`() {
        assertFalse(editing().copy(readOnly = true).canChangeCalendar)
        assertFalse(editing().copy(saving = true).canChangeCalendar)
        assertFalse(EventEditorUiState(saving = true).canChangeCalendar)
    }

    @Test
    fun `an unchanged colour takes the target's key, not the source's`() {
        val state = editing(details(color = red, key = "source-red")).copy(
            selectedCalendarId = 20L,
            colorOptions = listOf(option("target-blue", blue), option("target-red", red)),
        )

        val edit = state.toMoveEdit(zone)

        assertEquals("target-red", edit.eventColorKey)
        assertEquals(red, edit.eventColor)
        // The normal save keeps the source's key, which is why a move can't use it.
        assertEquals("source-red", state.toEventEdit(zone).eventColorKey)
    }

    @Test
    fun `a colour the target cannot set becomes its nearest one`() {
        val cherry = 0xFFD81B60.toInt()
        val state = editing(details(color = cherry, key = "source-cherry")).copy(
            selectedCalendarId = 20L,
            colorOptions = listOf(option("target-blue", blue), option("target-red", red)),
        )

        assertEquals("target-red", state.toMoveEdit(zone).eventColorKey)
    }

    @Test
    fun `an uncoloured event stays uncoloured`() {
        val state = editing().copy(
            selectedCalendarId = 20L,
            colorOptions = listOf(option("target-red", red)),
        )

        val edit = state.toMoveEdit(zone)

        assertNull(edit.eventColor)
        assertNull(edit.eventColorKey)
    }

    @Test
    fun `form edits made with the move are carried`() {
        val edit = editing().copy(selectedCalendarId = 20L, title = " Seminar ", notes = "Bring notes")
            .toMoveEdit(zone)

        assertEquals("Seminar", edit.title)
        assertEquals("Bring notes", edit.description)
    }

    /** The form as loadForEditing fills it from a series. */
    private fun series(rrule: String, start: LocalDateTime, timeZone: String = zone.id) =
        details().copy(
            instanceStart = start,
            instanceEnd = start.plusHours(1),
            seriesStart = start,
            rrule = rrule,
            timeZone = timeZone,
        ).let {
            editing(it).copy(
                selectedCalendarId = 20L,
                startDate = start.toLocalDate(),
                startTime = start.toLocalTime(),
                endDate = start.toLocalDate(),
                endTime = start.toLocalTime().plusHours(1),
                repeat = parseRepeat(rrule, zone),
            )
        }

    @Test
    fun `an untouched rule cut by this-and-following is moved as written`() {
        val rule = "FREQ=WEEKLY;UNTIL=20260727T005959Z"

        val state = series(rule, LocalDateTime.of(2026, 7, 6, 9, 0))

        assertEquals(rule, state.toMoveEdit(zone).rrule)
    }

    @Test
    fun `an untouched rule from another timezone is moved as written`() {
        val rule = "FREQ=WEEKLY;BYDAY=MO"

        // Monday 20:00 in London is Tuesday 04:00 here.
        val state = series(rule, LocalDateTime.of(2026, 12, 8, 4, 0), "Europe/London")

        assertEquals(rule, state.toMoveEdit(zone).rrule)
    }

    @Test
    fun `a repeat changed with the move is written as chosen`() {
        val state = series("FREQ=WEEKLY", LocalDateTime.of(2026, 7, 6, 9, 0))
            .copy(repeat = RepeatSelection.None)

        assertNull(state.toMoveEdit(zone).rrule)
    }

    private fun cutSeries() =
        series("FREQ=WEEKLY;UNTIL=20260727T005959Z", LocalDateTime.of(2026, 7, 6, 9, 0))

    @Test
    fun `a title edit keeps the UNTIL of a cut series`() {
        val rule = "FREQ=WEEKLY;UNTIL=20260727T005959Z"

        val state = cutSeries().copy(selectedCalendarId = 10L, title = "Seminar")

        assertEquals(rule, state.toEventEdit(zone).rrule)
    }

    @Test
    fun `a title edit keeps the weekday of a series from another timezone`() {
        val rule = "FREQ=WEEKLY;BYDAY=MO"

        // Monday 20:00 in London is Tuesday 04:00 here.
        val state = series(rule, LocalDateTime.of(2026, 12, 8, 4, 0), "Europe/London")
            .copy(selectedCalendarId = 10L, title = "Seminar")

        assertEquals(rule, state.toEventEdit(zone).rrule)
    }

    @Test
    fun `title, notes and end changes keep the series timing`() {
        val state = cutSeries()

        assertFalse(state.moveTimingDiffers(zone))
        assertFalse(
            state.copy(title = "Seminar", notes = "Bring notes", endTime = LocalTime.of(12, 0))
                .moveTimingDiffers(zone),
        )
    }

    @Test
    fun `a changed start, all-day switch or repeat differs`() {
        val state = cutSeries()
        val weekly = state.repeat as RepeatSelection.Simple

        assertTrue(state.copy(startTime = LocalTime.of(7, 0)).moveTimingDiffers(zone))
        val nextDay = state.startDate.plusDays(1)
        assertTrue(state.copy(startDate = nextDay, endDate = nextDay).moveTimingDiffers(zone))
        assertTrue(state.copy(allDay = true).moveTimingDiffers(zone))
        assertTrue(
            state.copy(repeat = RepeatSelection.Simple(weekly.rule.copy(interval = 2)))
                .moveTimingDiffers(zone),
        )
        assertTrue(state.copy(repeat = RepeatSelection.None).moveTimingDiffers(zone))
    }

    @Test
    fun `a start changed and put back does not differ`() {
        val state = cutSeries()

        val restored = state.copy(startTime = LocalTime.of(7, 0)).copy(startTime = state.startTime)

        assertFalse(restored.moveTimingDiffers(zone))
    }

    @Test
    fun `a move refused for its timing stays open and says why`() {
        val after = editing().copy(selectedCalendarId = 20L, saving = true)
            .afterMove(MoveResult.TimingChanged)

        assertFalse(after.finished)
        assertFalse(after.saving)
        assertEquals(R.string.editor_move_timing_changed, after.errorRes)
    }

    @Test
    fun `a refused series stops offering all events`() {
        val state = editing().copy(selectedCalendarId = 20L, saving = true)

        val after = state.afterMove(MoveResult.SeriesChanged)

        assertEquals(true, after.moveCheck?.seriesHasChanges)
        assertFalse(after.finished)
        assertFalse(after.saving)
    }

    private fun EventEditorUiState.synced(changed: Boolean, unsynced: Boolean) =
        copy(moveCheck = MoveCheck(null, seriesHasChanges = changed, seriesUnsynced = unsynced))

    @Test
    fun `a move offers only the scopes that are safe`() {
        fun scopes(unsynced: Boolean, changed: Boolean, timing: Boolean) =
            cutSeries().synced(changed, unsynced).copy(moveTimingChanged = timing).moveScopes()

        assertEquals(
            MoveScopes(false, false, R.string.editor_move_unsynced),
            scopes(unsynced = true, changed = true, timing = false),
        )
        assertEquals(
            MoveScopes(false, false, R.string.editor_move_unsynced_timing),
            scopes(unsynced = true, changed = false, timing = true),
        )
        assertEquals(
            MoveScopes(false, true, R.string.editor_scope_move_only_all),
            scopes(unsynced = true, changed = false, timing = false),
        )
        assertEquals(
            MoveScopes(true, false, R.string.editor_scope_move_only_this),
            scopes(unsynced = false, changed = true, timing = false),
        )
        assertEquals(
            MoveScopes(true, false, R.string.editor_move_timing_changed),
            scopes(unsynced = false, changed = false, timing = true),
        )
        assertEquals(
            MoveScopes(true, true, null),
            scopes(unsynced = false, changed = false, timing = false),
        )
    }

    @Test
    fun `save opens the dialog unless nothing can move`() {
        val unsynced = cutSeries().synced(changed = false, unsynced = true)

        val asOpened = unsynced.askScope(zone)
        assertEquals(PendingWrite.Save, asOpened.pendingWrite)
        assertNull(asOpened.errorRes)

        val moved = unsynced.copy(startTime = LocalTime.of(7, 0)).askScope(zone)
        assertNull(moved.pendingWrite)
        assertEquals(R.string.editor_move_unsynced_timing, moved.errorRes)

        val restored = moved.copy(startTime = unsynced.startTime).askScope(zone)
        assertEquals(PendingWrite.Save, restored.pendingWrite)
        assertNull(restored.errorRes)

        val synced = cutSeries().synced(changed = false, unsynced = false)
            .copy(startTime = LocalTime.of(7, 0))
            .askScope(zone)
        assertEquals(PendingWrite.Save, synced.pendingWrite)

        val ownCalendar = unsynced.copy(selectedCalendarId = 10L, startTime = LocalTime.of(7, 0))
            .askScope(zone)
        assertEquals(PendingWrite.Save, ownCalendar.pendingWrite)
        assertNull(ownCalendar.errorRes)
    }

    @Test
    fun `a move refused as unsynced then offers only all events`() {
        val after = editing().copy(selectedCalendarId = 20L, saving = true)
            .afterMove(MoveResult.SeriesUnsynced)

        assertFalse(after.finished)
        assertFalse(after.saving)
        assertEquals(R.string.editor_scope_move_only_all, after.errorRes)
        assertEquals(true, after.moveCheck?.seriesUnsynced)
    }

    @Test
    fun `a finished write closes the editor`() {
        val after = editing().copy(saving = true).afterWrite(EventWrite.Done, "Rejected")

        assertTrue(after.finished)
        assertFalse(after.saving)
        assertNull(after.error)
        assertNull(after.errorRes)
    }

    @Test
    fun `a rejected write stays open with the given sentence`() {
        val after = editing().copy(saving = true).afterWrite(EventWrite.Rejected, "Rejected")

        assertFalse(after.finished)
        assertFalse(after.saving)
        assertEquals("Rejected", after.error)
        assertNull(after.errorRes)
    }

    @Test
    fun `a stale write says to reopen the event`() {
        val after = editing().copy(saving = true).afterWrite(EventWrite.Stale, "Rejected")

        assertFalse(after.finished)
        assertFalse(after.saving)
        assertNull(after.error)
        assertEquals(R.string.editor_move_stale, after.errorRes)
    }

    @Test
    fun `a write refused as unsynced says why and stops offering this event`() {
        val after = cutSeries().copy(saving = true).afterWrite(EventWrite.Unsynced, "Rejected")

        assertFalse(after.finished)
        assertFalse(after.saving)
        assertNull(after.error)
        assertEquals(R.string.editor_scope_unsynced_this, after.errorRes)
        assertEquals(true, after.moveCheck?.seriesUnsynced)
        assertNull(
            cutSeries().copy(moveCheck = null).afterWrite(EventWrite.Unsynced, "Rejected").moveCheck,
        )
    }

    @Test
    fun `a split refused for guests says why`() {
        val after = editing().copy(saving = true).afterWrite(EventWrite.Guests, "Rejected")

        assertFalse(after.finished)
        assertFalse(after.saving)
        assertNull(after.error)
        assertEquals(R.string.editor_scope_guests, after.errorRes)
    }

    @Test
    fun `a split refused for a changed later date says why`() {
        val after = editing().copy(saving = true).afterWrite(EventWrite.EditedLater, "Rejected")

        assertFalse(after.finished)
        assertFalse(after.saving)
        assertNull(after.error)
        assertEquals(R.string.editor_scope_edited_later, after.errorRes)
    }

    @Test
    fun `a split refused for cancelled later dates says why`() {
        val after = editing().copy(saving = true).afterWrite(EventWrite.CancelledLater, "Rejected")

        assertFalse(after.finished)
        assertFalse(after.saving)
        assertNull(after.error)
        assertEquals(R.string.editor_scope_cancelled_later, after.errorRes)
    }

    @Test
    fun `an unsynced series has no this event, except where a move decides`() {
        val unsynced = cutSeries().synced(changed = false, unsynced = true)
        val own = unsynced.copy(selectedCalendarId = 10L)
        val reason = R.string.editor_scope_unsynced_this

        assertEquals(reason, own.noSingleReason(PendingWrite.Save))
        assertEquals(reason, own.noSingleReason(PendingWrite.Delete))
        assertEquals(reason, unsynced.noSingleReason(PendingWrite.Delete))
        assertNull(unsynced.noSingleReason(PendingWrite.Save))

        val synced = cutSeries().synced(changed = false, unsynced = false)
        assertNull(synced.noSingleReason(PendingWrite.Delete))
        assertNull(synced.copy(selectedCalendarId = 10L).noSingleReason(PendingWrite.Save))
        assertNull(own.copy(moveCheck = null).noSingleReason(PendingWrite.Save))
        assertNull(own.copy(moveCheck = null).noSingleReason(PendingWrite.Delete))
    }
}
