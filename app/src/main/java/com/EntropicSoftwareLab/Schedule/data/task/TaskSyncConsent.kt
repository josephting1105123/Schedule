package com.EntropicSoftwareLab.Schedule.data.task

import com.EntropicSoftwareLab.Schedule.data.calendar.CalendarInfo

/**
 * Which "Tasks" calendar, if any, the user has agreed to copy tasks into. Anyone can share a
 * calendar named Tasks with someone, so the name is not consent: tasks and their notes go only to
 * a calendar picked in Settings.
 *
 * The stored choice is null on an install from before the setting existed, [OFF] when the user
 * turned sync off, and otherwise a [key].
 */
object TaskSyncConsent {
    const val OFF = ""

    /**
     * Google's owner address is the calendar's own, so there the key survives the calendar being
     * re-added under a new row id. Other accounts may give every calendar the same owner (often the
     * account name), so there the row id is part of the key too. A row id reused by a calendar with the
     * same account and owner can't be told apart.
     */
    fun key(c: CalendarInfo): String {
        val identity =
            if (c.accountType == "com.google" && c.ownerAccount.isNotBlank()) c.ownerAccount else "${c.ownerAccount}\nid:${c.id}"
        return listOf(c.accountType, c.accountName, identity).joinToString("\n")
    }

    /**
     * The calendar in [found] to sync with, or null for none. With no [stored] choice, only the
     * calendar synced last time ([lastCalendarId]) carries on, and only with owner access.
     */
    fun choose(found: List<CalendarInfo>, stored: String?, lastCalendarId: Long?): CalendarInfo? =
        when (stored) {
            null -> found.firstOrNull { it.id == lastCalendarId && it.isOwner }
            OFF -> null
            else -> found.firstOrNull { key(it) == stored }
        }
}
