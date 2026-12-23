package com.EntropicSoftwareLab.Schedule.widget

import com.EntropicSoftwareLab.Schedule.data.calendar.EventInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class AgendaModelTest {

    private val zone: ZoneId = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 22)
    private val tomorrow = today.plusDays(1)
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")

    private fun millis(date: LocalDate, hour: Int) =
        date.atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun timed(
        title: String,
        start: Long = millis(today, 14),
        end: Long = millis(today, 15),
        color: Int = 5,
        location: String? = null,
        notes: String? = null,
    ) = EventInstance(
        eventId = 1,
        instanceId = 1,
        title = title,
        location = location,
        startMillis = start,
        endMillis = end,
        allDay = false,
        calendarId = 1,
        displayColor = color,
        notes = notes,
    )

    private fun allDay(title: String) =
        timed(title, start = millis(today, 0), end = millis(tomorrow, 0)).copy(allDay = true)

    private fun day(events: List<EventInstance>, date: LocalDate = today) =
        agendaDay(date, today, events, emptyMap(), zone, millis(today, 9), timeFormat)

    private fun model(
        events: List<EventInstance> = listOf(timed("E")),
        date: LocalDate = today,
        modelToday: LocalDate = today,
        is24Hour: Boolean = true,
    ) = AgendaModel(modelToday, is24Hour, listOf(day(events, date)))

    private fun fp(model: AgendaModel = model(), environment: String = "env") = model.fingerprint(environment)

    @Test
    fun `all-day events come first by title then timed events by start`() {
        val rows = day(
            listOf(
                timed("late", start = millis(today, 16), end = millis(today, 17)),
                allDay("b"),
                timed("early", start = millis(today, 10), end = millis(today, 11)),
                allDay("a"),
            ),
        ).rows
        assertEquals(listOf("a", "b", "early", "late"), rows.map { it.title })
        assertNull(rows.first().startText)
        assertNull(rows.first().endText)
        assertEquals("10:00", rows[2].startText)
        assertEquals("11:00", rows[2].endText)
    }

    @Test
    fun `ended events are dropped only on today`() {
        val ended = timed("done", start = millis(today, 7), end = millis(today, 8))
        assertEquals(emptyList<AgendaRowModel>(), day(listOf(ended)).rows)
        assertEquals(1, day(listOf(ended), date = tomorrow).rows.size)
    }

    @Test
    fun `empty messages tell an ended day from a free one`() {
        val ended = timed("done", start = millis(today, 7), end = millis(today, 8))
        assertEquals("Nothing left today", day(listOf(ended)).emptyMessage)
        assertEquals("Nothing scheduled", day(emptyList()).emptyMessage)
        assertEquals("Nothing scheduled", day(emptyList(), date = tomorrow).emptyMessage)
        assertNull(day(listOf(timed("E"))).emptyMessage)
    }

    @Test
    fun `an event crossing midnight is clamped on both days`() {
        val night = timed("night", start = millis(today, 22), end = millis(tomorrow, 2))
        val first = day(listOf(night)).rows.single()
        assertEquals("22:00" to "00:00", first.startText to first.endText)
        val second = day(listOf(night), date = tomorrow).rows.single()
        assertEquals("00:00" to "02:00", second.startText to second.endText)
    }

    @Test
    fun `equal models give equal fingerprints`() {
        assertEquals(model(), model())
        assertEquals(fp(), fp())
    }

    @Test
    fun `each drawn input changes the fingerprint`() {
        val base = fp()
        assertNotEquals(base, fp(model(listOf(timed("F")))))
        assertNotEquals(base, fp(model(listOf(timed("E", color = 6)))))
        assertNotEquals(base, fp(model(listOf(timed("E", end = millis(today, 16))))))
        assertNotEquals(base, fp(model(date = tomorrow)))
        assertNotEquals(base, fp(model(modelToday = tomorrow)))
        assertNotEquals(base, fp(model(is24Hour = false)))
        assertNotEquals(base, fp(environment = "other"))
    }

    @Test
    fun `a start time change alone changes the fingerprint`() {
        assertNotEquals(fp(), fp(model(listOf(timed("E", start = millis(today, 13))))))
    }

    @Test
    fun `a title holding the separator cannot fake a boundary`() {
        val two = model(listOf(allDay("a"), allDay("b")))
        val argb = two.days.single().rows.first().argb.toString()
        val one = model(listOf(allDay("a|${argb.length}:$argb|-|-|1:b")))
        assertNotEquals(fp(two), fp(one))
    }

    @Test
    fun `notes and location are not drawn so the model is equal`() {
        val changed = model(listOf(timed("E", location = "Room 4", notes = "bring laptop")))
        assertEquals(model(), changed)
        assertEquals(fp(), fp(changed))
    }
}
