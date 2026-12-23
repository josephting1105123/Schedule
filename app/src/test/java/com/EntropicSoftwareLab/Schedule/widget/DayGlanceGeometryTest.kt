package com.EntropicSoftwareLab.Schedule.widget

import androidx.compose.ui.unit.Dp
import com.EntropicSoftwareLab.Schedule.data.calendar.EventInstance
import com.EntropicSoftwareLab.Schedule.data.calendar.HourGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where a time lands along one half-day row of the Day at a glance widget. 10px cells with a 2px
 * gap put cell `n` at `12 * n`, so every expected value below can be read off by hand.
 */
class DayGlanceGeometryTest {

    private fun x(t: Float, isEnd: Boolean = false): Float = hourOffsetPx(t, 10, 2, isEnd)

    private fun assertDp(expected: Float, actual: Dp) = assertEquals(expected, actual.value, 0.001f)

    @Test
    fun `start of the row is zero`() {
        assertEquals(0f, x(0f), 0.001f)
        assertEquals(0f, x(0f, isEnd = true), 0.001f)
    }

    @Test
    fun `a time inside an hour lands partway across that cell`() {
        // Cell 3 starts at 36px; half of a 10px cell is 5px.
        assertEquals(41f, x(3.5f), 0.001f)
        assertEquals(41f, x(3.5f, isEnd = true), 0.001f)
    }

    @Test
    fun `a whole hour start is the left edge of that cell`() {
        assertEquals(60f, x(5f), 0.001f)
    }

    @Test
    fun `a whole hour end is the right edge of the cell before it`() {
        // Left edge of cell 5 is 60px; the end of a bar through cell 4 is 48 + 10 = 58px, which
        // leaves the 2px gap clear instead of reaching into cell 5.
        assertEquals(58f, x(5f, isEnd = true), 0.001f)
    }

    @Test
    fun `the end of the row is the right edge of the last cell`() {
        // Cell 11 starts at 132px and is 10px wide.
        assertEquals(142f, x(12f), 0.001f)
        assertEquals(142f, x(12f, isEnd = true), 0.001f)
    }

    @Test
    fun `isEnd only changes whole hours`() {
        assertEquals(x(7.25f), x(7.25f, isEnd = true), 0.001f)
    }

    @Test
    fun `cellGeometryPx gives whole-pixel cells and gaps that fit inside the width`() {
        val cases = listOf(
            383.29f to 2.8125f, // Pixel 9 Pro 1280px case
            320f to 2.625f,
            360f to 2.75f,
            250f to 3f,
        )
        for ((innerW, density) in cases) {
            val innerPx = Math.round(innerW * density)
            val (cellPx, gapPx) = cellGeometryPx(innerPx, density)

            assertTrue("gapPx >= 1 ($innerW @ $density)", gapPx >= 1)
            val rowPx = 12 * cellPx + 11 * gapPx
            assertTrue("row ($rowPx) <= inner ($innerPx)", rowPx <= innerPx)
            assertTrue("row uses all available cell pixels ($rowPx vs $innerPx)", innerPx - rowPx < 12)
        }
    }

    @Test
    fun `cellGeometryPx honours the 10dp cell floor on degenerate widths`() {
        val density = 2.8125f
        val (cellPx, gapPx) = cellGeometryPx(Math.round(40f * density), density)
        assertEquals(Math.round(10f * density), cellPx)
        assertTrue(gapPx >= 1)
    }

    @Test
    fun `noBreakTitle replaces spaces and line breaks with no-break spaces`() {
        assertEquals("Team\u00A0meeting", noBreakTitle("Team meeting"))
        assertEquals("a\u00A0\u00A0b", noBreakTitle("a  b"))
        val converted = noBreakTitle("x\ny\tz")
        assertEquals("x\u00A0y\u00A0z", converted)
        assertTrue('\n' !in converted && '\t' !in converted)
        assertEquals("x\u00A0y", noBreakTitle("x\ry"))
        assertEquals("", noBreakTitle(""))
    }

    @Test
    fun `halfHeight adds 22dp for each clash lane beyond lane 0`() {
        assertDp(40f, halfHeight(1))
        assertDp(62f, halfHeight(2))
        assertDp(84f, halfHeight(3))
    }

    @Test
    fun `fitTitle returns longest character-boundary prefix that fits within maxWidthPx`() {
        val measure: (String) -> Float = { it.length * 10f }
        assertEquals("Team meeting", fitTitle("Team meeting", 1000f, measure))
        assertEquals("Team m", fitTitle("Team meeting", 65f, measure))
        assertEquals("", fitTitle("Dentist", 5f, measure))
        assertEquals("", fitTitle("Dentist", 0f, measure))
        assertEquals("", fitTitle("", 50f, measure))
        assertEquals("Team\u00A0", fitTitle("Team\u00A0meeting", 55f, measure))
    }

    @Test
    fun `fitTitle never splits an emoji surrogate pair`() {
        val measure: (String) -> Float = { it.length * 10f }
        // "Hi 😀 there": "Hi " is 3 UTF-16 code units (30f), "😀" is 2 surrogates at indices 3..4 (50f).
        // Width 40f or 45f would cut between the high and low surrogate if slicing by UTF-16 index.
        val beforeEmoji = fitTitle("Hi 😀 there", 40f, measure)
        assertEquals("Hi ", beforeEmoji)
        assertFalse(beforeEmoji.last().isHighSurrogate())

        val midPairBudget = fitTitle("Hi 😀 there", 45f, measure)
        assertEquals("Hi ", midPairBudget)
        assertFalse(midPairBudget.last().isHighSurrogate())

        val withEmoji = fitTitle("Hi 😀 there", 50f, measure)
        assertEquals("Hi 😀", withEmoji)
        assertFalse(withEmoji.last().isHighSurrogate())
    }

    @Test
    fun `visibleLanes keeps lane 0 always, filters inactive clash lanes per half, and caps at 10`() {
        val emptyMorning = visibleLanes(emptyList(), 0 until 12)
        val emptyAfternoon = visibleLanes(emptyList(), 12 until 24)
        assertEquals(1, emptyMorning.size)
        assertTrue(emptyMorning.single().all { it.isEmpty() })
        assertEquals(1, emptyAfternoon.size)

        val morningClashOnly = listOf(
            laneWithHours(9, 10, 14),
            laneWithHours(9, 10),
        )
        assertEquals(2, visibleLanes(morningClashOnly, 0 until 12).size)
        assertEquals(1, visibleLanes(morningClashOnly, 12 until 24).size)

        val twelveActive = List(12) { laneWithHours(9, 15) }
        assertEquals(10, visibleLanes(twelveActive, 0 until 12).size)
        assertEquals(10, visibleLanes(twelveActive, 12 until 24).size)
    }

    private fun laneWithHours(vararg activeHours: Int): List<List<HourGrid.HourSlice>> {
        val active = activeHours.toSet()
        val slice = HourGrid.HourSlice(
            event = EventInstance(
                eventId = 1L,
                instanceId = 1L,
                title = "Event",
                location = null,
                startMillis = 0L,
                endMillis = 3_600_000L,
                allDay = false,
                calendarId = 1L,
                displayColor = 0,
            ),
            startFraction = 0f,
            endFraction = 1f,
        )
        return List(HourGrid.HOURS_PER_DAY) { hour ->
            if (hour in active) listOf(slice) else emptyList()
        }
    }
}
