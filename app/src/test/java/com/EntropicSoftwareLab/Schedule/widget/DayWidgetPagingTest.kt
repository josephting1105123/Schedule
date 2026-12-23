package com.EntropicSoftwareLab.Schedule.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

class DayWidgetPagingTest {

    private val today = LocalDate.of(2026, 11, 24)

    @Test
    fun `dayFor honours a fresh offset`() {
        val d = today.toEpochDay()
        assertEquals(today, DayWidgetPaging.dayFor(today, offset = 0, offsetDay = d))
        assertEquals(LocalDate.of(2026, 11, 27), DayWidgetPaging.dayFor(today, offset = 3, offsetDay = d))
        assertEquals(LocalDate.of(2026, 11, 22), DayWidgetPaging.dayFor(today, offset = -2, offsetDay = d))
    }

    @Test
    fun `dayFor ignores a stale offsetDay and returns today`() {
        val yesterday = today.minusDays(1).toEpochDay()
        assertEquals(today, DayWidgetPaging.dayFor(today, offset = 5, offsetDay = yesterday))
        assertEquals(today, DayWidgetPaging.dayFor(today, offset = -3, offsetDay = yesterday))
    }

    @Test
    fun `step moves from zero and accumulates on the same day`() {
        val d = today.toEpochDay()
        assertEquals(1, DayWidgetPaging.step(today, offset = 0, offsetDay = d, delta = 1))
        assertEquals(-1, DayWidgetPaging.step(today, offset = 0, offsetDay = d, delta = -1))
        assertEquals(3, DayWidgetPaging.step(today, offset = 2, offsetDay = d, delta = 1))
        assertEquals(1, DayWidgetPaging.step(today, offset = 2, offsetDay = d, delta = -1))
    }

    @Test
    fun `step restarts from today when offsetDay is stale`() {
        val stale = today.minusDays(2).toEpochDay()
        assertEquals(1, DayWidgetPaging.step(today, offset = 10, offsetDay = stale, delta = 1))
        assertEquals(-1, DayWidgetPaging.step(today, offset = 10, offsetDay = stale, delta = -1))
    }

    @Test
    fun `step clamps at plus and minus MAX_OFFSET`() {
        val d = today.toEpochDay()
        assertEquals(
            DayWidgetPaging.MAX_OFFSET,
            DayWidgetPaging.step(today, offset = DayWidgetPaging.MAX_OFFSET, offsetDay = d, delta = 1),
        )
        assertEquals(
            -DayWidgetPaging.MAX_OFFSET,
            DayWidgetPaging.step(today, offset = -DayWidgetPaging.MAX_OFFSET, offsetDay = d, delta = -1),
        )
    }

    @Test
    fun `each tap moves one day however often its lambda runs`() {
        val guard = TapGuard()
        var day = today
        // The widget's step: the guard first, then count from the shared day.
        fun run(tap: Any, delta: Int) {
            if (!guard.isNew(tap)) return
            val offset = DayWidgetPaging.step(
                today = today,
                offset = ChronoUnit.DAYS.between(today, day).toInt(),
                offsetDay = today.toEpochDay(),
                delta = delta,
            )
            day = today.plusDays(offset.toLong())
        }

        val first = Any()
        run(first, 1)
        run(first, 1)
        assertEquals(today.plusDays(1), day)

        run(Any(), 1)
        assertEquals(today.plusDays(2), day)

        run(Any(), -1)
        run(Any(), -1)
        assertEquals(today, day)

        run(Any(), 1)
        run(Any(), -1)
        assertEquals(today, day)
    }

    @Test
    fun `agendaDayHeader labels today and tomorrow, then plain dates`() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.UK)
            val t = LocalDate.of(2026, 11, 26)
            assertEquals("Today · 26 Nov", DayWidgetPaging.agendaDayHeader(t, t))
            assertEquals("Tomorrow · 27 Nov", DayWidgetPaging.agendaDayHeader(t.plusDays(1), t))
            assertEquals("Sat 28 Nov", DayWidgetPaging.agendaDayHeader(t.plusDays(2), t))
            assertEquals("Wed 25 Nov", DayWidgetPaging.agendaDayHeader(t.minusDays(1), t))
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test
    fun `dayLabelWidthBound covers every date's label`() {
        val measure = { text: String -> text.length.toFloat() }
        val first = LocalDate.of(2024, 1, 1)
        val days = ChronoUnit.DAYS.between(first, LocalDate.of(2028, 1, 1))
        for (locale in listOf(Locale.ENGLISH, Locale.GERMAN, Locale.SIMPLIFIED_CHINESE)) {
            val bound = DayWidgetPaging.dayLabelWidthBound(locale, measure)
            val format = DateTimeFormatter.ofPattern("EEE d MMM", locale)
            for (i in 0 until days) {
                val label = first.plusDays(i).format(format)
                assertTrue("$locale $label > $bound", measure(label) <= bound)
            }
        }
    }

    @Test
    fun `dayLabelWidthBound adds the widest parts and two spaces`() {
        // "Mon" + "31" + "Jan" + two spaces.
        val bound = DayWidgetPaging.dayLabelWidthBound(Locale.ENGLISH) { it.length.toFloat() }
        assertEquals(10f, bound, 0.001f)
    }

    @Test
    fun `fillerHeight pads short days and never goes negative`() {
        assertEquals(88f, DayWidgetPaging.fillerHeight(200f, 28f, 42f, 2), 0.001f)
        assertEquals(172f, DayWidgetPaging.fillerHeight(200f, 28f, 42f, 0), 0.001f)
        assertEquals(0f, DayWidgetPaging.fillerHeight(200f, 28f, 42f, 10), 0.001f)
    }
}
