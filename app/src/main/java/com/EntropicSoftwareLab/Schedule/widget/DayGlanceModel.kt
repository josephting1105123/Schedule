package com.EntropicSoftwareLab.Schedule.widget

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.EntropicSoftwareLab.Schedule.data.appearance.EventColorResolver
import com.EntropicSoftwareLab.Schedule.data.calendar.EventInstance
import com.EntropicSoftwareLab.Schedule.data.calendar.HourGrid
import com.EntropicSoftwareLab.Schedule.data.task.Task
import com.EntropicSoftwareLab.Schedule.data.task.TaskGrid
import java.text.BreakIterator
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.floor
import kotlin.math.min

/** One event bar. [start] and [end] are hours from its half's first hour, 0f..12f. */
internal data class DayBar(val start: Float, val end: Float, val argb: Int, val title: String)

/** One task deadline on lane 0, [at] hours from its half's first hour. */
internal data class DayTick(val at: Float, val done: Boolean)

/** One 12-hour half: at least one lane, and the deadlines in it. */
internal data class DayHalf(val lanes: List<List<DayBar>>, val ticks: List<DayTick>)

/**
 * Exactly what the Day at a glance widget draws for one day, so an equal model means an identical
 * picture. [halves] is always morning then afternoon; [titles] is what a screen reader is told.
 */
internal data class DayGlanceModel(val halves: List<DayHalf>, val titles: List<String>) {
    companion object {
        val EMPTY = DayGlanceModel(
            halves = List(2) { DayHalf(lanes = listOf(emptyList()), ticks = emptyList()) },
            titles = emptyList(),
        )
    }
}

/**
 * One frame of the widget, and the only thing composition reads. [hour] is the current hour when
 * [day] is [today], else -1. A null [model] is a day not loaded yet (the bare grid).
 */
internal data class DayGlanceFrame(
    val today: LocalDate,
    val day: LocalDate,
    val hour: Int,
    val model: DayGlanceModel?,
) {
    /** A hash of every field, plus [environment] for what changes the drawing but not the data. */
    fun fingerprint(environment: String): String {
        val text = StringBuilder()
        // Strings carry their length, so no title can fake a boundary.
        fun put(value: String) {
            text.append(value.length).append(':').append(value).append('|')
        }
        put(environment)
        put(today.toString())
        put(day.toString())
        put(hour.toString())
        if (model == null) return WidgetDrawn.hash(text.append('-').toString())
        put(model.halves.size.toString())
        for (half in model.halves) {
            put(half.lanes.size.toString())
            for (lane in half.lanes) {
                put(lane.size.toString())
                for (bar in lane) {
                    put(bar.start.toString())
                    put(bar.end.toString())
                    put(bar.argb.toString())
                    put(bar.title)
                }
            }
            put(half.ticks.size.toString())
            for (tick in half.ticks) {
                put(tick.at.toString())
                put(tick.done.toString())
            }
        }
        put(model.titles.size.toString())
        model.titles.forEach { put(it) }
        return WidgetDrawn.hash(text.toString())
    }
}

private val HALVES = listOf(0 until 12, 12 until 24)

/** [date]'s model from its [events], their [colors] and the [dueTasks] due that day. */
internal fun dayGlanceModel(
    date: LocalDate,
    events: List<EventInstance>,
    colors: Map<Long, Int>,
    dueTasks: List<Task>,
    zone: ZoneId,
): DayGlanceModel {
    val lanes = HourGrid.lanes(events, date, zone)
    val marks = TaskGrid.byHour(dueTasks)
    val halves = HALVES.map { hours ->
        DayHalf(
            lanes = visibleLanes(lanes, hours).map { lane ->
                HourGrid.runs(lane, hours).map { run ->
                    DayBar(
                        start = run.start,
                        end = run.end,
                        argb = EventColorResolver.argbFor(run.event, colors).orBrand().toArgb(),
                        title = run.event.title,
                    )
                }
            },
            ticks = hours
                .flatMap { marks.getOrElse(it) { emptyList() } }
                .map { DayTick(at = (it.hour - hours.first) + it.fraction, done = it.done) }
                .sortedWith(compareBy({ it.at }, { it.done })),
        )
    }
    val titles = lanes
        .flatMap { lane -> lane.flatMap { hour -> hour.map { it.event } } }
        .distinctBy { it.instanceId }
        .sortedBy { it.startMillis }
        .map { it.title }
    return DayGlanceModel(halves, titles)
}

/** Lane 0's height, and what each clash lane adds under it. */
internal val DAY_LANE0_HEIGHT = 40.dp
internal val DAY_EXTRA_LANE_HEIGHT = 22.dp

/** Bounds the picture's height. */
private const val MAX_LANES = 10

private val EMPTY_LANE: List<List<HourGrid.HourSlice>> = List(HourGrid.HOURS_PER_DAY) { emptyList() }

/** Height of one 12-hour half with [visibleLanes] stacked lanes (lane 0 plus any clash bands). */
internal fun halfHeight(visibleLanes: Int): Dp =
    DAY_LANE0_HEIGHT + DAY_EXTRA_LANE_HEIGHT * (visibleLanes - 1).coerceAtLeast(0)

/**
 * Lanes drawn for [hours]: lane 0 always (an empty lane when [lanes] is empty), plus any clash
 * lanes active in [hours], capped at [MAX_LANES], which bounds the picture's height.
 */
internal fun visibleLanes(
    lanes: List<List<List<HourGrid.HourSlice>>>,
    hours: IntRange,
): List<List<List<HourGrid.HourSlice>>> = lanes
    .filterIndexed { i, lane ->
        i == 0 || hours.any { lane.getOrElse(it) { emptyList() }.isNotEmpty() }
    }
    .ifEmpty { listOf(EMPTY_LANE) }
    .take(MAX_LANES)

/**
 * Horizontal offset in pixels of a time [t] hours (0f..12f) from the half-day row's first hour.
 *
 * An end on a whole hour ([isEnd]) is the right edge of the cell before it, not the left edge of
 * the next, so a bar ending at 10:00 doesn't reach across the gap and touch the 10:00 cell. Same
 * rule as `DayHourGrid`'s `xAt`.
 */
internal fun hourOffsetPx(t: Float, cellPx: Int, gapPx: Int, isEnd: Boolean = false): Float {
    val whole = floor(t).toInt()
    val cell = if (isEnd && whole > 0 && t == whole.toFloat()) whole - 1 else whole
    val i = min(cell, 11).coerceAtLeast(0)
    val f = t - i
    return ((cellPx + gapPx) * i).toFloat() + cellPx * f
}

/**
 * Cell width and gap in whole pixels for a row [innerPx] wide, so 12 cells, 11 gaps and every bar
 * edge land on the same pixel grid. Cell width is floored so the row never exceeds [innerPx],
 * except at the 10dp minimum.
 */
internal fun cellGeometryPx(innerPx: Int, density: Float): Pair<Int, Int> {
    val gapPx = Math.round(2f * density).coerceAtLeast(1)
    val cellPx = floor((innerPx - gapPx * 11) / 12f).toInt()
        .coerceAtLeast(Math.round(10f * density))
    return cellPx to gapPx
}

internal data class BarPx(val left: Int, val right: Int)

/** Where each of one lane's [bars] goes: at least [minBarPx] wide, never over the one before. */
internal fun barsPx(bars: List<DayBar>, cellPx: Int, gapPx: Int, minBarPx: Int): List<BarPx> {
    var cursor = 0
    return bars.map { bar ->
        val start = Math.round(hourOffsetPx(bar.start, cellPx, gapPx))
        val end = Math.round(hourOffsetPx(bar.end, cellPx, gapPx, isEnd = true))
        val left = maxOf(start, cursor)
        cursor = left + maxOf(end - start, minBarPx)
        BarPx(left, cursor)
    }
}

internal data class TickPx(val left: Int, val done: Boolean)

/** Where the [ticks] go. One closer than [tickPx] to the last drawn one is dropped. */
internal fun ticksPx(
    ticks: List<DayTick>,
    cellPx: Int,
    gapPx: Int,
    tickPx: Int,
    halfTickPx: Float,
): List<TickPx> {
    var cursor = 0
    var lastX: Int? = null
    return ticks.mapNotNull { tick ->
        val x = Math.round(hourOffsetPx(tick.at, cellPx, gapPx))
        val previous = lastX
        if (previous != null && x - previous < tickPx) return@mapNotNull null
        val left = maxOf(Math.round(x - halfTickPx), cursor)
        cursor = left + tickPx
        lastX = x
        TickPx(left, tick.done)
    }
}

/**
 * Replaces spaces and control whitespace with U+00A0 so a title is cut mid-word at a character
 * boundary (matching the Today page) instead of losing its trailing word.
 */
internal fun noBreakTitle(title: String): String = buildString(title.length) {
    for (ch in title) {
        append(
            when (ch) {
                ' ', '\n', '\r', '\t' -> '\u00A0'
                else -> ch
            },
        )
    }
}

/**
 * Longest prefix of [title] ending on a character boundary whose [measure] is at most [maxWidthPx],
 * so a title is cut without trading letters for "…".
 */
internal fun fitTitle(title: String, maxWidthPx: Float, measure: (String) -> Float): String {
    if (maxWidthPx <= 0f || maxWidthPx.isNaN() || title.isEmpty()) return ""
    if (measure(title) <= maxWidthPx) return title

    val boundaries = mutableListOf<Int>()
    val iter = BreakIterator.getCharacterInstance()
    iter.setText(title)
    var end = iter.next()
    while (end != BreakIterator.DONE) {
        if (end < title.length) boundaries += end
        end = iter.next()
    }

    var lo = 0
    var hi = boundaries.size - 1
    var best = 0
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val candidate = boundaries[mid]
        if (measure(title.substring(0, candidate)) <= maxWidthPx) {
            best = candidate
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return if (best == 0) "" else title.substring(0, best)
}
