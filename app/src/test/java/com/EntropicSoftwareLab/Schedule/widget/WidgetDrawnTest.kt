package com.EntropicSoftwareLab.Schedule.widget

import com.EntropicSoftwareLab.Schedule.data.calendar.EventInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

class WidgetDrawnTest {

    private val month = YearMonth.of(2026, 12)
    private val today = LocalDate.of(2026, 12, 20)
    private val d1 = LocalDate.of(2026, 12, 1)
    private val d2 = LocalDate.of(2026, 12, 2)

    private fun event(
        id: Long = 1,
        title: String = "E",
        location: String? = null,
        start: Long = 1000,
        color: Int = 5,
        notes: String? = null,
        eventColor: Int? = null,
    ) = EventInstance(
        eventId = id,
        instanceId = id,
        title = title,
        location = location,
        startMillis = start,
        endMillis = start + 10,
        allDay = false,
        calendarId = 1,
        displayColor = color,
        notes = notes,
        eventColor = eventColor,
    )

    private fun fp(
        events: Map<LocalDate, List<EventInstance>> = mapOf(d1 to listOf(event())),
        m: YearMonth = month,
        t: LocalDate = today,
        overrides: Map<Long, Int> = emptyMap(),
        zone: ZoneId = ZoneId.of("UTC"),
    ) = WidgetDrawn.monthFingerprint(m, t, events, overrides, zone)

    @Test
    fun `equal inputs give equal fingerprints`() {
        assertEquals(fp(), fp())
    }

    @Test
    fun `map insertion order does not matter`() {
        val a = linkedMapOf(d1 to listOf(event(1)), d2 to listOf(event(2)))
        val b = linkedMapOf(d2 to listOf(event(2)), d1 to listOf(event(1)))
        assertEquals(fp(a), fp(b))
    }

    @Test
    fun `drawn fields change the fingerprint`() {
        val base = fp()
        assertNotEquals(base, fp(mapOf(d1 to listOf(event(title = "F")))))
        assertNotEquals(base, fp(mapOf(d1 to listOf(event(start = 2000)))))
        assertNotEquals(base, fp(mapOf(d1 to listOf(event(color = 6)))))
        assertNotEquals(base, fp(mapOf(d1 to listOf(event(eventColor = 7)))))
        assertNotEquals(base, fp(t = today.plusDays(1)))
        assertNotEquals(base, fp(m = month.plusMonths(1)))
        assertNotEquals(base, fp(mapOf(d1 to listOf(event(), event(2)))))
        assertNotEquals(base, fp(zone = ZoneId.of("Asia/Kuala_Lumpur")))
        assertNotEquals(fp(overrides = mapOf(1L to 1)), fp(overrides = mapOf(1L to 2)))
    }

    @Test
    fun `location and notes are not drawn so they do not matter`() {
        val base = fp()
        assertEquals(base, fp(mapOf(d1 to listOf(event(location = "Room 4")))))
        assertEquals(base, fp(mapOf(d1 to listOf(event(notes = "bring laptop")))))
    }

    @Test
    fun `a title holding separators cannot fake a boundary`() {
        val two = fp(mapOf(d1 to listOf(event(title = "a"), event(title = "b"))))
        val one = fp(mapOf(d1 to listOf(event(title = "a\u0002b"))))
        assertNotEquals(two, one)
        val split = fp(mapOf(d1 to listOf(event(title = "a\u0001b"))))
        assertNotEquals(fp(mapOf(d1 to listOf(event(title = "a")))), split)
    }

    @Test
    fun `isUnchanged needs a next fingerprint equal to the last`() {
        assertEquals(true, WidgetDrawn.isUnchanged("a", "a"))
        assertEquals(false, WidgetDrawn.isUnchanged("a", "b"))
        assertEquals(false, WidgetDrawn.isUnchanged(null, "a"))
        assertEquals(false, WidgetDrawn.isUnchanged("a", null))
        assertEquals(false, WidgetDrawn.isUnchanged(null, null))
    }

    private val hour = 60 * 60_000L

    @Test
    fun `parseRecord returns the fingerprint only when fresh`() {
        val now = 100 * hour
        assertEquals("abc", WidgetDrawn.parseRecord("abc@${now - hour}", now))
        assertEquals(null, WidgetDrawn.parseRecord("abc@${now - 6 * hour}", now))
        assertEquals(null, WidgetDrawn.parseRecord("abc@${now + 1}", now))
        assertEquals(null, WidgetDrawn.parseRecord("garbage", now))
        assertEquals(null, WidgetDrawn.parseRecord("abc@xyz", now))
        assertEquals(null, WidgetDrawn.parseRecord(null, now))
    }
}
