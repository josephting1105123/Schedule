package com.EntropicSoftwareLab.Schedule.data.calendar

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class CutMillisTest {
    private val cut = LocalDateTime.of(2026, 3, 10, 0, 30)

    @Test
    fun `a timed series is cut at the local instant`() {
        assertEquals(
            Instant.parse("2026-03-09T16:30:00Z").toEpochMilli(),
            cutMillis(cut, ZoneId.of("Asia/Kuala_Lumpur"), allDay = false),
        )
    }

    @Test
    fun `an all-day series is cut at UTC midnight of the date in any zone`() {
        val expected = Instant.parse("2026-03-10T00:00:00Z").toEpochMilli()
        for (zone in listOf("Asia/Kuala_Lumpur", "America/Los_Angeles")) {
            assertEquals(expected, cutMillis(cut, ZoneId.of(zone), allDay = true))
        }
    }
}
