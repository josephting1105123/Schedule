package com.EntropicSoftwareLab.Schedule.data.task

import android.util.Log
import com.EntropicSoftwareLab.Schedule.data.calendar.CalendarInfo
import com.EntropicSoftwareLab.Schedule.data.calendar.CalendarRepository
import com.EntropicSoftwareLab.Schedule.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import java.util.UUID

/**
 * Runs one two-way sync between the stored tasks and the "Tasks" calendar the user picked
 * ([TaskSyncConsent]). The decisions are
 * [TaskSyncPlan]'s; this class only gathers the inputs, applies the result, and works out what to
 * remember afterwards.
 *
 * What it remembers is the set of syncIds that made it to both sides ([TaskRepository.setKnown]),
 * and every rule below serves one end: that set must never claim a task reached a side it didn't.
 * A task wrongly believed synced and then missing from one side is read as *deleted there* by the
 * next pass, and deleted here to match.
 */
class TaskSync(
    private val tasks: TaskRepository,
    private val calendar: CalendarRepository,
    private val settings: SettingsRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    /** Consecutive insert failures per syncId and when the last one happened. Memory only, and
     *  only touched inside [mutex]. */
    private val insertFailures = mutableMapOf<String, Pair<Int, Long>>()

    /**
     * Never throws: no calendar permission, a missing provider or a half-failed pass all end here
     * as a failed [Result], and whatever was left undone is planned again next time. Calls queue
     * rather than overlap, since two passes reading the same state would each insert the same task.
     */
    suspend fun sync(): Result<Unit> = mutex.withLock {
        try {
            Result.success(syncOnce())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /** Stores the user's pick, null meaning don't sync. Waits for a running pass to finish. */
    suspend fun choose(c: CalendarInfo?) = mutex.withLock {
        settings.setTaskCalendarChoice(c?.let(TaskSyncConsent::key) ?: TaskSyncConsent.OFF)
    }

    private suspend fun syncOnce() {
        val choice = settings.taskCalendarChoice.first()
        val cal = TaskSyncConsent.choose(calendar.taskCalendars(), choice, tasks.lastSyncCalendarId())
            ?: return
        // An install from before the setting: keep what it was already syncing with.
        if (choice == null) settings.setTaskCalendarChoice(TaskSyncConsent.key(cal))
        // Null means the query failed. Reading that as "no tasks" would, with a stale known set,
        // look like every task having been deleted on the other side.
        val rows = calendar.taskEventRows(cal.id) ?: return
        val zone = ZoneId.systemDefault()
        val decoded = rows.map { it to TaskEventFormat.decode(it, zone) }
        val remote = decoded.mapNotNull { it.second }
        // Rows that say they are tasks but can't be read. They are present, not missing: see
        // TaskSyncPlan.plan.
        val unreadable = decoded.filter { it.second == null }
            .mapNotNull { TaskEventFormat.claimedSyncId(it.first) }.toSet()

        // Null is a damaged local blob. Reading it as "no tasks" would delete everything from the
        // calendar, so it is repaired first (which also forgets the sync history) and read again.
        val state = tasks.syncState() ?: run {
            tasks.repairDamaged()
            tasks.syncState()
        } ?: return
        val (local, knownStored, knownCalendar) = state
        // A different calendar than last time (deleted and recreated, or another account's) has no
        // shared history with the stored ids.
        val known = if (knownCalendar == cal.id) knownStored else emptySet()

        var nextLocalId = maxOf((local.maxOfOrNull { it.id } ?: 0L) + 1, clock())
        val plan = TaskSyncPlan.plan(
            local = local,
            remote = remote,
            known = known,
            unreadable = unreadable,
            zone = zone,
            now = clock(),
            newSyncId = { UUID.randomUUID().toString().replace("-", "") },
            newLocalId = { nextLocalId++ },
        )

        val applied = tasks.applyLocal(plan.localWrites)
        val toRun = TaskSyncOutcome.runnable(plan, remote, applied)

        val failedInserts = mutableSetOf<String>()
        val failedDeletes = mutableSetOf<Long>()
        var remoteOps = 0

        for (task in toRun.remoteInserts) {
            val syncId = task.syncId
            val failure = syncId?.let { insertFailures[it] }
            if (failure != null && insertBackedOff(failure.first, failure.second, clock())) {
                // Handled exactly like a failed insert (not confirmed, not known), but it isn't
                // work done, so it neither counts towards requestSync nor logs again.
                failedInserts += syncId
                continue
            }
            remoteOps++
            val id = runCatching {
                calendar.insertTaskEvent(cal.id, TaskEventFormat.fields(task, zone))
            }.onFailure { Log.w(TAG, "Inserting the calendar event failed for task $syncId", it) }
                .getOrNull()
            if (id == null) {
                if (syncId != null) {
                    failedInserts += syncId
                    insertFailures[syncId] = ((failure?.first ?: 0) + 1) to clock()
                }
            } else if (syncId != null) {
                insertFailures.remove(syncId)
            }
        }

        for ((eventId, task) in toRun.remoteUpdates) {
            remoteOps++
            // A failure leaves the id known: both sides do hold the task, and the merge reruns.
            runCatching { calendar.updateTaskEvent(eventId, TaskEventFormat.fields(task, zone)) }
                .onFailure { Log.w(TAG, "Updating the calendar event failed for task ${task.syncId}", it) }
        }

        for (eventId in toRun.remoteDeletes) {
            remoteOps++
            val ok = runCatching { calendar.deleteTaskEvent(eventId) }
                .onFailure { Log.w(TAG, "Deleting calendar event $eventId failed", it) }
                .getOrDefault(false)
            if (!ok) failedDeletes += eventId
        }

        tasks.setKnown(cal.id, TaskSyncOutcome.knownAfter(plan, remote, applied, failedInserts, failedDeletes))
        if (remoteOps > 0) {
            // A deleted row is no longer DIRTY to the upload check, so a delete asks every account.
            if (toRun.remoteDeletes.isNotEmpty()) runCatching { calendar.requestSync() }
            else runCatching { calendar.requestUploadSync() }
        }
    }

    companion object {
        private const val TAG = "TaskSync"
        private const val BASE_BACKOFF_MILLIS = 20_000L
        private const val MAX_BACKOFF_MILLIS = 30 * 60_000L

        /** True while [now] is inside the backoff after a failure at [lastFailure]. A clock that
         *  went backwards (now before the failure) counts as expired, so a jump can't stall a task. */
        internal fun insertBackedOff(failures: Int, lastFailure: Long, now: Long): Boolean =
            now >= lastFailure && now < lastFailure + insertBackoffMillis(failures)

        /** How long to leave a task alone after [failures] consecutive failed inserts. */
        internal fun insertBackoffMillis(failures: Int): Long {
            if (failures < 1) return 0L
            // 20 s * 2^11 already exceeds the cap; clamping the shift avoids overflow.
            val shift = (failures - 1).coerceAtMost(11)
            return (BASE_BACKOFF_MILLIS shl shift).coerceAtMost(MAX_BACKOFF_MILLIS)
        }
    }
}
