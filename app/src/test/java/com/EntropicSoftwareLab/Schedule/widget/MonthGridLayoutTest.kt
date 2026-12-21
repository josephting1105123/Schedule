package com.EntropicSoftwareLab.Schedule.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class MonthGridLayoutTest {

    @Test
    fun columnEdgesAreEightIncreasingAndSpanTheWidth() {
        for (width in listOf(7, 140, 455, 700, 1132, 1157)) {
            val edges = MonthGridLayout.columnEdgesPx(width)
            assertEquals(8, edges.size)
            assertEquals(0, edges.first())
            assertEquals(width, edges.last())
            edges.zipWithNext().forEach { (a, b) -> assertTrue("width $width: $a !< $b", a < b) }
        }
    }

    @Test
    fun weekTopsStartUnderTheWeekdayRowAndEndAtTheHeight() {
        for ((height, row) in listOf(390 to 65, 1274 to 65, 600 to 20, 130 to 20)) {
            val tops = (0..6).map { MonthGridLayout.weekTopPx(it, height, row) }
            assertEquals(row, tops.first())
            assertEquals(height, tops.last())
            tops.zipWithNext().forEach { (a, b) -> assertTrue("height $height: $a !< $b", a < b) }
        }
    }

    @Test
    fun bitmapScaleIsOneWithinBudgetAndShrinksBeyondIt() {
        assertEquals(1f, MonthGridLayout.bitmapScale(1000, 1000, 1280, 2772), 0f)
        val scale = MonthGridLayout.bitmapScale(2000, 2500, 1280, 2772)
        assertTrue(scale < 1f)
        val bytes = 2000 * scale * 2500 * scale * 4
        assertTrue(bytes <= 1.5 * 1280 * 2772 * 1.01)
    }

    private val monday = LocalDate.of(2026, 12, 21)

    @Test
    fun descriptionWithNoEventsIsTheDateAlone() {
        assertEquals("Monday 21 December", MonthGridLayout.dayDescription(monday, emptyList(), Locale.ENGLISH))
    }

    @Test
    fun descriptionNamesOneEvent() {
        assertEquals(
            "Monday 21 December. Lunch",
            MonthGridLayout.dayDescription(monday, listOf("Lunch"), Locale.ENGLISH),
        )
    }

    @Test
    fun descriptionNamesThreeEventsWithoutAMoreClause() {
        assertEquals(
            "Monday 21 December. A, B, C",
            MonthGridLayout.dayDescription(monday, listOf("A", "B", "C"), Locale.ENGLISH),
        )
    }

    @Test
    fun descriptionCountsTheRestPastThree() {
        assertEquals(
            "Monday 21 December. A, B, C and 2 more",
            MonthGridLayout.dayDescription(monday, listOf("A", "B", "C", "D", "E"), Locale.ENGLISH),
        )
    }

    @Test
    fun descriptionCallsABlankTitleUntitled() {
        assertEquals(
            "Monday 21 December. Untitled event",
            MonthGridLayout.dayDescription(monday, listOf("  "), Locale.ENGLISH),
        )
    }

    private val edges = MonthGridLayout.columnEdgesPx(700)
    private fun band(start: Int, span: Int, before: Boolean = false, after: Boolean = false) =
        ChipBand(start, span, before, after)

    @Test
    fun emptyRowPlansNothing() {
        val plan = MonthGridLayout.planChipRow(emptyList(), emptySet(), emptySet())
        assertTrue(plan.bands.isEmpty() && plan.covered.isEmpty() && plan.more.isEmpty() && plan.dots.isEmpty())
    }

    @Test
    fun bandBeatsMoreAndDotsAndMoreBeatsDots() {
        val plan = MonthGridLayout.planChipRow(listOf(band(1, 2)), setOf(0, 1, 4), setOf(1, 2, 3, 4))
        assertEquals(setOf(1, 2), plan.covered)
        assertEquals(listOf(0, 4), plan.more)
        assertEquals(listOf(3), plan.dots)
    }

    @Test
    fun spanIsClampedAtColumnSix() {
        val plan = MonthGridLayout.planChipRow(listOf(band(5, 5)), emptySet(), emptySet())
        assertEquals(5, plan.bands.single().first)
        assertEquals(6, plan.bands.single().last)
        assertEquals(setOf(5, 6), plan.covered)
    }

    @Test
    fun badBandsAreIgnored() {
        val plan = MonthGridLayout.planChipRow(listOf(band(2, 0), band(7, 1), band(-1, 2)), setOf(2), emptySet())
        assertTrue(plan.bands.isEmpty())
        assertEquals(listOf(2), plan.more)
    }

    @Test
    fun realEndsFollowContinuation() {
        val plan = MonthGridLayout.planChipRow(
            listOf(band(0, 1), band(1, 1, before = true), band(2, 1, after = true), band(3, 1, true, true)),
            emptySet(),
            emptySet(),
        )
        assertEquals(listOf(true to true, false to true, true to false, false to false), plan.bands.map { it.realStart to it.realEnd })
    }

    @Test
    fun ltrInsetIsOnlyAtRealEnds() {
        val inset = 4f
        assertEquals(
            (edges[1] + inset) to (edges[3] - inset),
            MonthGridLayout.bandPixels(edges, 1, 2, true, true, false, inset),
        )
        assertEquals(
            edges[1].toFloat() to (edges[3] - inset),
            MonthGridLayout.bandPixels(edges, 1, 2, false, true, false, inset),
        )
        assertEquals(
            (edges[1] + inset) to edges[3].toFloat(),
            MonthGridLayout.bandPixels(edges, 1, 2, true, false, false, inset),
        )
        assertEquals(
            edges[1].toFloat() to edges[3].toFloat(),
            MonthGridLayout.bandPixels(edges, 1, 2, false, false, false, inset),
        )
    }

    @Test
    fun rtlMirrorsEdgesAndInsetsTheRealStartOnTheRight() {
        val inset = 4f
        // Columns 1..2 sit where columns 5..4 would be: edges[4]..edges[6].
        assertEquals(
            (edges[4] + inset) to (edges[6] - inset),
            MonthGridLayout.bandPixels(edges, 1, 2, true, true, true, inset),
        )
        // Real start only: inset on the right.
        assertEquals(
            edges[4].toFloat() to (edges[6] - inset),
            MonthGridLayout.bandPixels(edges, 1, 2, true, false, true, inset),
        )
        // Real end only: inset on the left.
        assertEquals(
            (edges[4] + inset) to edges[6].toFloat(),
            MonthGridLayout.bandPixels(edges, 1, 2, false, true, true, inset),
        )
        assertEquals(
            edges[4].toFloat() to edges[6].toFloat(),
            MonthGridLayout.bandPixels(edges, 1, 2, false, false, true, inset),
        )
    }

    @Test
    fun bandPixelsIsNullWhenTheInsetsEatTheBand() {
        assertEquals(null, MonthGridLayout.bandPixels(edges, 0, 0, true, true, false, 60f))
    }
}
