package com.EntropicSoftwareLab.Schedule.widget

import com.EntropicSoftwareLab.Schedule.data.calendar.EventInstance
import com.EntropicSoftwareLab.Schedule.data.task.Task
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

class DayGlanceModelTest {

    private val zone: ZoneId = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 22)

    private fun millis(hour: Int, minute: Int = 0) =
        today.atTime(hour, minute).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun event(
        id: Long,
        from: Long,
        to: Long,
        title: String = "E$id",
        color: Int = 5,
        notes: String? = null,
    ) = EventInstance(
        eventId = id,
        instanceId = id,
        title = title,
        location = null,
        startMillis = from,
        endMillis = to,
        allDay = false,
        calendarId = 1,
        displayColor = color,
        notes = notes,
    )

    private fun task(hour: Int, minute: Int = 0, done: Boolean = false) = Task(
        id = (hour * 60 + minute).toLong(),
        title = "T",
        due = today,
        dueTime = LocalTime.of(hour, minute),
        notes = null,
        done = done,
    )

    private fun model(events: List<EventInstance> = emptyList(), tasks: List<Task> = emptyList()) =
        dayGlanceModel(today, events, emptyMap(), tasks, zone)

    @Test
    fun `a bar is joined across hours`() {
        val morning = model(listOf(event(1, millis(9, 30), millis(11, 30)))).halves[0]
        val bar = morning.lanes.single().single()
        assertEquals(9.5f, bar.start, 0.001f)
        assertEquals(11.5f, bar.end, 0.001f)
        assertEquals("E1", bar.title)
    }

    @Test
    fun `a clash gives a second lane only in its half`() {
        val result = model(
            listOf(event(1, millis(9), millis(11)), event(2, millis(10), millis(11))),
        )
        assertEquals(2, result.halves[0].lanes.size)
        assertEquals(1, result.halves[1].lanes.size)
    }

    @Test
    fun `a day with nothing is the empty model`() {
        assertEquals(DayGlanceModel.EMPTY, model())
    }

    @Test
    fun `ten or more clashes keep ten lanes`() {
        val events = (1L..12L).map { event(it, millis(9), millis(10)) }
        assertEquals(10, model(events).halves[0].lanes.size)
    }

    @Test
    fun `ticks sit at their deadline and near-duplicates are dropped`() {
        val result = model(tasks = listOf(task(9, 30), task(9, 31), task(14)))
        assertEquals(listOf(9.5f, 9f + 31 / 60f), result.halves[0].ticks.map { it.at })
        assertEquals(listOf(2f), result.halves[1].ticks.map { it.at })

        // Cell 9 starts at 108px, so 9:30 is x = 113 and its 3px tick starts at 112.
        val drawn = ticksPx(result.halves[0].ticks, 10, 2, 3, 1.5f)
        assertEquals(1, drawn.size)
        assertEquals(Math.round(113f - 1.5f), drawn.single().left)
    }

    @Test
    fun `bars keep a minimum width and never overlap`() {
        val bars = listOf(
            DayBar(9f, 9.05f, 0, ""),
            DayBar(9.1f, 9.15f, 0, ""),
            DayBar(9.15f, 11f, 0, ""),
        )
        val spans = barsPx(bars, 10, 2, 6)
        assertEquals(BarPx(108, 114), spans[0])
        assertTrue(spans.zipWithNext().all { (a, b) -> b.left >= a.right })
        assertTrue(spans.all { it.right - it.left >= 6 })
    }

    @Test
    fun `an event crossing noon has a bar in both halves and one title`() {
        val result = model(listOf(event(1, millis(11), millis(13))))
        assertEquals(11f, result.halves[0].lanes.single().single().start, 0.001f)
        assertEquals(1f, result.halves[1].lanes.single().single().end, 0.001f)
        assertEquals(listOf("E1"), result.titles)
    }

    @Test
    fun `all-day events are absent`() {
        val allDay = event(1, millis(0), millis(0) + 86_400_000L).copy(allDay = true)
        assertEquals(DayGlanceModel.EMPTY, model(listOf(allDay)))
    }

    private fun frame(
        title: String = "E",
        color: Int = 5,
        done: Boolean = false,
        day: LocalDate = today,
        frameToday: LocalDate = today,
        hour: Int = 9,
        notes: String? = null,
    ) = DayGlanceFrame(
        frameToday,
        day,
        hour,
        model(
            listOf(event(1, millis(9), millis(10), title = title, color = color, notes = notes)),
            listOf(task(14, done = done)),
        ),
    )

    @Test
    fun `equal inputs give equal frames and fingerprints`() {
        assertEquals(frame(), frame())
        assertEquals(frame().fingerprint("env"), frame().fingerprint("env"))
    }

    @Test
    fun `everything drawn changes the fingerprint`() {
        val base = frame().fingerprint("env")
        val changed = listOf(
            frame(day = today.plusDays(1)),
            frame(frameToday = today.minusDays(1)),
            frame(hour = 10),
            frame(title = "F"),
            frame(color = 6),
            frame(done = true),
            frame().copy(model = null),
        )
        changed.forEach { assertNotEquals(it.toString(), base, it.fingerprint("env")) }
        assertNotEquals(base, frame().fingerprint("other"))
    }

    @Test
    fun `bar edges, tick position and lane count each change the fingerprint`() {
        fun print(
            start: Float = 9f,
            end: Float = 10f,
            tick: Float = 2f,
            extraLanes: Int = 0,
        ): String {
            val half = DayHalf(
                lanes = listOf(listOf(DayBar(start, end, 5, "E"))) + List(extraLanes) { emptyList() },
                ticks = listOf(DayTick(tick, done = false)),
            )
            val model = DayGlanceModel(listOf(half), listOf("E"))
            return DayGlanceFrame(today, today, 9, model).fingerprint("env")
        }

        val base = print()
        assertNotEquals(base, print(start = 9.5f))
        assertNotEquals(base, print(end = 10.5f))
        assertNotEquals(base, print(tick = 2.5f))
        assertNotEquals(base, print(extraLanes = 1))
    }

    @Test
    fun `a notes-only change gives an equal model`() {
        assertEquals(frame().model, frame(notes = "bring slides").model)
    }
}
