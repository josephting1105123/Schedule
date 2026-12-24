package com.EntropicSoftwareLab.Schedule.data.task

import com.EntropicSoftwareLab.Schedule.data.calendar.CalendarInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TaskSyncConsentTest {

    private fun cal(id: Long, owner: String = "owner$id@group", isOwner: Boolean = true) = CalendarInfo(
        id = id,
        displayName = "Tasks",
        accountName = "me@example.com",
        accountType = "com.google",
        color = 0,
        isPrimary = false,
        isWritable = true,
        ownerAccount = owner,
        isOwner = isOwner,
    )

    @Test
    fun upgradeKeepsTheOwnedCalendarSyncedLastTime() {
        val last = cal(2)
        assertEquals(last, TaskSyncConsent.choose(listOf(cal(1), last), null, 2))
    }

    @Test
    fun upgradeStopsForACalendarNotOwned() {
        assertNull(TaskSyncConsent.choose(listOf(cal(2, isOwner = false)), null, 2))
    }

    @Test
    fun upgradeIgnoresACalendarNotSyncedLastTime() {
        assertNull(TaskSyncConsent.choose(listOf(cal(1)), null, 2))
    }

    @Test
    fun noChoiceAndNoHistorySyncsNothing() {
        assertNull(TaskSyncConsent.choose(listOf(cal(1)), null, null))
    }

    @Test
    fun offSyncsNothing() {
        assertNull(TaskSyncConsent.choose(listOf(cal(1)), TaskSyncConsent.OFF, 1))
    }

    @Test
    fun storedChoiceWinsOverALowerId() {
        val second = cal(9)
        assertEquals(second, TaskSyncConsent.choose(listOf(cal(1), second), TaskSyncConsent.key(second), 1))
    }

    @Test
    fun storedChoiceThatIsGoneSyncsNothing() {
        assertNull(TaskSyncConsent.choose(listOf(cal(1)), TaskSyncConsent.key(cal(9)), 1))
    }

    @Test
    fun blankOwnerFallsBackToTheRowId() {
        val second = cal(9, owner = "")
        val found = listOf(cal(1, owner = ""), second)
        assertEquals(second, TaskSyncConsent.choose(found, TaskSyncConsent.key(second), null))
    }

    private fun davCal(id: Long) = cal(id, owner = "me@example.com").copy(accountType = "bitfire.at.davdroid")

    @Test
    fun sharedOwnerOutsideGoogleStillPicksTheChosenCalendar() {
        val second = davCal(9)
        val found = listOf(davCal(1), second)
        assertEquals(second, TaskSyncConsent.choose(found, TaskSyncConsent.key(second), null))
    }

    @Test
    fun sharedOwnerOutsideGoogleDoesNotStandInForAGoneCalendar() {
        assertNull(TaskSyncConsent.choose(listOf(davCal(1)), TaskSyncConsent.key(davCal(9)), null))
    }

    @Test
    fun reusedRowIdWithAnotherOwnerOutsideGoogleSyncsNothing() {
        val stored = TaskSyncConsent.key(davCal(9))
        assertNull(TaskSyncConsent.choose(listOf(davCal(9).copy(ownerAccount = "other@example.com")), stored, null))
    }

    @Test
    fun googleCalendarReAddedUnderANewIdStillMatches() {
        val readded = cal(12, owner = "tasks@group")
        val stored = TaskSyncConsent.key(cal(3, owner = "tasks@group"))
        assertEquals(readded, TaskSyncConsent.choose(listOf(readded), stored, null))
    }
}
