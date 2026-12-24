package com.EntropicSoftwareLab.Schedule.data.calendar

import java.time.Duration

/** Why an event can't be moved to another calendar. */
enum class MoveBlock { Guests, NotOrganizer, ExtraDates, Unsynced }

/** What the editor needs to know before it offers a move. */
data class MoveCheck(
    val block: MoveBlock?,
    val seriesHasChanges: Boolean,
    /** A repeating event with no sync id, so one occurrence can't be taken out of it. */
    val seriesUnsynced: Boolean = false,
)

/** How a move ended. Anything but [Moved] means nothing was written. */
sealed interface MoveResult {
    data object Moved : MoveResult
    data class Blocked(val block: MoveBlock) : MoveResult
    data object SeriesChanged : MoveResult
    data object TimingChanged : MoveResult
    data object SeriesUnsynced : MoveResult
    data object Stale : MoveResult
    data object Failed : MoveResult
}

/**
 * A copy in another calendar loses the guest list and the organiser, so an event with anyone else on
 * it, or one somebody else organises, is refused. [ownEmails] are the source calendar's owner and
 * account names. A null [isOrganizer] does not block: a local calendar's row has none.
 *
 * A row with [rdate] and no [rrule] repeats on hand-picked dates. It reads as a one-off everywhere
 * else, so a copy would keep one date and deleting the original would lose the rest.
 */
internal fun moveBlock(
    isOrganizer: Int?,
    attendeeEmails: List<String?>,
    ownEmails: Set<String>,
    rrule: String? = null,
    rdate: String? = null,
): MoveBlock? {
    if (isOrganizer == 0) return MoveBlock.NotOrganizer
    val someoneElse = attendeeEmails.any { raw ->
        val email = raw?.trim()
        // A room or a row with no address can't be shown to be the user.
        email.isNullOrEmpty() || ownEmails.none { it.equals(email, ignoreCase = true) }
    }
    if (someoneElse) return MoveBlock.Guests
    return if (rrule.isNullOrBlank() && !rdate.isNullOrBlank()) MoveBlock.ExtraDates else null
}

/**
 * [edit], made on the occurrence in [details], as it applies to the series row. Unchanged for a
 * one-off, or when the edit turns the series into a one-off.
 */
internal fun shiftedToSeries(details: EventDetails, edit: EventEdit): EventEdit {
    // Applying the edit as a shift is what keeps "all events" from meaning "move the series to
    // the day I happened to open". The delta is measured on the occurrence the user edited and
    // applied to the series anchor.
    return if (details.isRecurring && !edit.rrule.isNullOrBlank()) {
        val delta = Duration.between(details.instanceStart, edit.start)
        val length = Duration.between(edit.start, edit.end)
        val newStart = details.seriesStart.plus(delta)
        edit.copy(start = newStart, end = newStart.plus(length))
    } else {
        edit
    }
}

/**
 * Whether the start, all-day switch and repeat in [edit] are the ones [details] was opened with. A
 * series can only move whole when they are: its rule is copied as written, not rebuilt.
 */
internal fun timingUnchanged(details: EventDetails, edit: EventEdit): Boolean =
    edit.start == details.instanceStart &&
        edit.allDay == details.allDay &&
        edit.rrule == details.rrule

/**
 * The timezone the moved copy is written in, or null for the device's, which is all an all-day event
 * has. A timed one keeps the source's: its rule's weekday is written for that zone.
 */
internal fun moveTimeZone(details: EventDetails): String? =
    details.timeZone.takeUnless { details.allDay }

/**
 * Why a move can't write an exception on a series the provider has no sync id for, or null. Without
 * one, CalendarProvider2 drops every occurrence's instances when an exception is inserted and brings
 * back an unedited original when a changed occurrence is cancelled.
 */
internal fun unsyncedBlock(
    isException: Boolean,
    originalSyncId: String?,
    isSeries: Boolean,
    syncId: String?,
    seriesHasChanges: Boolean,
): MoveBlock? = when {
    isException -> if (originalSyncId.isNullOrBlank()) MoveBlock.Unsynced else null
    isSeries && syncId.isNullOrBlank() && seriesHasChanges -> MoveBlock.Unsynced
    else -> null
}
