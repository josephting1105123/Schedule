package com.EntropicSoftwareLab.Schedule.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.EntropicSoftwareLab.Schedule.R
import com.EntropicSoftwareLab.Schedule.data.appearance.EventColorResolver
import com.EntropicSoftwareLab.Schedule.data.calendar.EventInstance
import com.EntropicSoftwareLab.Schedule.data.calendar.MonthChips
import com.EntropicSoftwareLab.Schedule.data.calendar.MonthGrid
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as JavaTextStyle
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Everything the grid picture depends on. [widthPx] x [heightPx] is the layout size; the bitmap is
 * that size times [scale], which is below 1 only when the widget bitmap budget would be exceeded.
 */
internal data class MonthGridSpec(
    val month: YearMonth,
    val today: LocalDate,
    val days: List<LocalDate>,
    val firstDayOfWeek: DayOfWeek,
    val eventsByDate: Map<LocalDate, List<EventInstance>>,
    val overrides: Map<Long, Int>,
    val zone: ZoneId,
    val widthPx: Int,
    val heightPx: Int,
    val scale: Float = 1f,
)

/** One band of a chip row as the layout gives it. */
internal data class ChipBand(
    val startColumn: Int,
    val span: Int,
    val continuesBefore: Boolean,
    val continuesAfter: Boolean,
)

/** A band to draw: [index] into the input list, its columns (last clamped to 6), and its real ends. */
internal data class PlannedBand(
    val index: Int,
    val first: Int,
    val last: Int,
    val realStart: Boolean,
    val realEnd: Boolean,
)

internal data class ChipRowPlan(
    val bands: List<PlannedBand>,
    val covered: Set<Int>,
    val more: List<Int>,
    val dots: List<Int>,
)

/** The picture's arithmetic that needs no Android classes, so it can be tested on the JVM. */
internal object MonthGridLayout {

    /** The 8 column edges in whole pixels: first 0, last [widthPx]. */
    fun columnEdgesPx(widthPx: Int): List<Int> {
        val width = widthPx.coerceAtLeast(0)
        val edges = MonthGrid.columnEdges(width.toFloat()).map { it.roundToInt() }.toMutableList()
        edges[0] = 0
        edges[edges.lastIndex] = width
        return edges
    }

    /**
     * The top of week [index] (0..6) in a grid [heightPx] tall whose weekday row takes
     * [weekdayRowPx]: the height under that row split six ways. Index 6 is [heightPx].
     */
    fun weekTopPx(index: Int, heightPx: Int, weekdayRowPx: Int): Int {
        val rest = (heightPx - weekdayRowPx).coerceAtLeast(0)
        return if (index >= MonthGrid.CELLS / MonthGrid.DAYS_PER_WEEK) {
            weekdayRowPx + rest
        } else {
            weekdayRowPx + (rest.toLong() * index / (MonthGrid.CELLS / MonthGrid.DAYS_PER_WEEK)).toInt()
        }
    }

    /**
     * 1 when a [widthPx] x [heightPx] bitmap fits a quarter of the widget bitmap budget (1.5 x the
     * screen's pixels x 4 bytes, shared by every size Glance composes), else the uniform scale that does.
     */
    fun bitmapScale(widthPx: Int, heightPx: Int, screenWidthPx: Int, screenHeightPx: Int): Float {
        val bytes = widthPx.toDouble() * heightPx * 4.0
        val limit = 1.5 * screenWidthPx * screenHeightPx
        return if (bytes <= limit || bytes <= 0.0) 1f else Math.sqrt(limit / bytes).toFloat()
    }

    /**
     * Decides one chip row. [bands] with a span under 1 or a start outside 0..6 are ignored.
     * Precedence per column: a band, then `•••` ([hiddenColumns], already filtered by the caller's
     * last-row rule), then dots.
     */
    fun planChipRow(
        bands: List<ChipBand>,
        hiddenColumns: Set<Int>,
        dotColumns: Set<Int>,
    ): ChipRowPlan {
        val last = MonthGrid.DAYS_PER_WEEK - 1
        val planned = ArrayList<PlannedBand>()
        val covered = HashSet<Int>()
        bands.forEachIndexed { index, band ->
            if (band.span < 1 || band.startColumn !in 0..last) return@forEachIndexed
            val end = minOf(band.startColumn + band.span - 1, last)
            for (c in band.startColumn..end) covered += c
            planned += PlannedBand(index, band.startColumn, end, !band.continuesBefore, !band.continuesAfter)
        }
        val more = hiddenColumns.filter { it in 0..last && it !in covered }.sorted()
        val dots = dotColumns.filter { it in 0..last && it !in covered && it !in more }.sorted()
        return ChipRowPlan(planned, covered, more, dots)
    }

    /**
     * Left and right pixel of a band over columns [first]..[last], or null when nothing is left.
     * In RTL the columns are mirrored, so the run's start is its right end and gets its inset there.
     */
    fun bandPixels(
        edges: List<Int>,
        first: Int,
        last: Int,
        realStart: Boolean,
        realEnd: Boolean,
        rtl: Boolean,
        insetPx: Float,
    ): Pair<Float, Float>? {
        val columns = MonthGrid.DAYS_PER_WEEK
        fun phys(c: Int) = if (rtl) columns - 1 - c else c
        var left = edges[phys(if (rtl) last else first)].toFloat()
        var right = edges[phys(if (rtl) first else last) + 1].toFloat()
        if (if (rtl) realEnd else realStart) left += insetPx
        if (if (rtl) realStart else realEnd) right -= insetPx
        return if (right <= left) null else left to right
    }

    private val DATE_FORMAT_PATTERN = "EEEE d MMMM"

    /** What TalkBack reads for a day's tap box: the date, up to 3 titles, then "and N more". */
    fun dayDescription(date: LocalDate, titles: List<String>, locale: Locale): String {
        val head = date.format(DateTimeFormatter.ofPattern(DATE_FORMAT_PATTERN, locale))
        if (titles.isEmpty()) return head
        val named = titles.take(MAX_SPOKEN_TITLES).joinToString(", ") { it.ifBlank { "Untitled event" } }
        val more = titles.size - MAX_SPOKEN_TITLES
        return if (more > 0) "$head. $named and $more more" else "$head. $named"
    }

    private const val MAX_SPOKEN_TITLES = 3
}

/**
 * The widget's grid as one picture: weekday row, rules, day numbers, bands, dots. Transparent
 * background; the card is drawn behind it. Values match what the old per-cell views used.
 */
internal fun renderMonthGrid(context: Context, spec: MonthGridSpec, geo: Geometry): Bitmap {
    val metrics = context.resources.displayMetrics
    val w = spec.widthPx.coerceAtLeast(1)
    val h = spec.heightPx.coerceAtLeast(1)
    val scale = spec.scale.coerceIn(0.05f, 1f)
    val bitmap = Bitmap.createBitmap(
        (w * scale).roundToInt().coerceAtLeast(1),
        (h * scale).roundToInt().coerceAtLeast(1),
        Bitmap.Config.ARGB_8888,
    )
    bitmap.density = metrics.densityDpi
    val canvas = Canvas(bitmap)
    canvas.scale(scale, scale)
    MonthGridPainter(context, spec, geo, canvas, w, h).draw()
    return bitmap
}

private class MonthGridPainter(
    context: Context,
    private val spec: MonthGridSpec,
    private val geo: Geometry,
    private val canvas: Canvas,
    private val w: Int,
    private val h: Int,
) {
    private val res = context.resources
    private val metrics = res.displayMetrics
    private val density = metrics.density
    // A bitmap does not mirror in RTL as a RemoteViews row does, so column positions are mirrored here.
    private val rtl = res.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
    private val locale: Locale = res.configuration.locales[0]
    private val pillColor = context.getColor(R.color.widget_month_pill)
    private val regular: Typeface = Typeface.SANS_SERIF
    private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val bold: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = regular }
    private val edges = MonthGridLayout.columnEdgesPx(w)
    private val oneDp = max(1f, density)
    private val columns = MonthGrid.DAYS_PER_WEEK

    private fun px(dp: Dp): Float = dp.value * density
    private fun sp(size: TextUnit): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size.value, metrics)

    private fun phys(column: Int): Int = if (rtl) columns - 1 - column else column

    private fun fillRect(l: Float, t: Float, r: Float, b: Float, color: Int) {
        if (r <= l || b <= t) return
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawRect(l, t, r, b, paint)
    }

    /** [text] centred on ([cx], [cy]). */
    private fun drawCentered(text: String, cx: Float, cy: Float, size: Float, color: Int, face: Typeface) {
        paint.style = Paint.Style.FILL
        paint.typeface = face
        paint.textSize = size
        paint.color = color
        paint.textAlign = Paint.Align.CENTER
        val m = paint.fontMetrics
        canvas.drawText(text, cx, cy - (m.ascent + m.descent) / 2f, paint)
    }

    /** [text] starting at [x], vertically centred on [cy]. */
    private fun drawLeft(text: CharSequence, x: Float, cy: Float, size: Float, color: Int, face: Typeface) {
        paint.style = Paint.Style.FILL
        paint.typeface = face
        paint.textSize = size
        paint.color = color
        paint.textAlign = Paint.Align.LEFT
        val m = paint.fontMetrics
        canvas.drawText(text, 0, text.length, x, cy - (m.ascent + m.descent) / 2f, paint)
    }

    /** [text] ending at [x], vertically centred on [cy]. */
    private fun drawRight(text: CharSequence, x: Float, cy: Float, size: Float, color: Int, face: Typeface) {
        paint.style = Paint.Style.FILL
        paint.typeface = face
        paint.textSize = size
        paint.color = color
        paint.textAlign = Paint.Align.RIGHT
        val m = paint.fontMetrics
        canvas.drawText(text, 0, text.length, x, cy - (m.ascent + m.descent) / 2f, paint)
    }

    fun draw() {
        val weekdayRow = px(WEEKDAY_ROW).roundToInt().coerceAtMost(h)
        drawWeekdayRow(weekdayRow)
        val weeks = spec.days.chunked(columns)
        for (index in 0 until 6) {
            val top = MonthGridLayout.weekTopPx(index, h, weekdayRow).toFloat()
            val bottom = MonthGridLayout.weekTopPx(index + 1, h, weekdayRow).toFloat()
            val week = weeks.getOrNull(index) ?: continue
            canvas.save()
            canvas.clipRect(0f, top, w.toFloat(), bottom)
            drawWeek(week, top, bottom)
            canvas.restore()
        }
    }

    private fun drawWeekdayRow(rowHeight: Int) {
        val ruleTop = px(WEEKDAY_TICK_TOP)
        val size = sp(WEEKDAY_TEXT)
        MonthGrid.weekdayOrder(spec.firstDayOfWeek).forEachIndexed { column, day ->
            val p = phys(column)
            drawCentered(
                text = day.getDisplayName(JavaTextStyle.NARROW, locale),
                cx = (edges[p] + edges[p + 1]) / 2f,
                cy = rowHeight / 2f,
                size = size,
                color = MonthWidgetColors.Muted.toArgb(),
                face = regular,
            )
        }
        for (p in 1 until columns) {
            fillRect(edges[p].toFloat(), ruleTop, edges[p] + oneDp, rowHeight.toFloat(), GRID_RULE_COLOR.toArgb())
        }
    }

    private fun drawWeek(week: List<LocalDate>, top: Float, bottom: Float) {
        val rule = GRID_RULE_COLOR.toArgb()
        fillRect(0f, top, w.toFloat(), top + oneDp, rule)
        for (p in 1 until columns) fillRect(edges[p].toFloat(), top, edges[p] + oneDp, bottom, rule)

        val dayRow = px(geo.dayRow)
        val dayTop = top + oneDp
        val daySize = sp(geo.daySize)
        week.forEachIndexed { column, date ->
            val p = phys(column)
            val cx = (edges[p] + edges[p + 1]) / 2f
            val cy = dayTop + dayRow / 2f
            val isToday = date == spec.today
            val color = when {
                isToday -> MonthWidgetColors.OnPill
                YearMonth.from(date) != spec.month -> MonthWidgetColors.OutOfMonth
                else -> MonthWidgetColors.Text
            }
            if (isToday) {
                paint.style = Paint.Style.FILL
                paint.color = pillColor
                canvas.drawCircle(cx, cy, dayRow / 2f, paint)
            }
            val marked = geo.chipRows == 0 && !spec.eventsByDate[date].isNullOrEmpty()
            drawCentered(
                text = if (marked) "${date.dayOfMonth}·" else date.dayOfMonth.toString(),
                cx = cx,
                cy = cy,
                size = daySize,
                color = color.toArgb(),
                face = if (isToday) medium else regular,
            )
        }

        if (geo.chipRows > 0) drawChips(week, dayTop + dayRow)
    }

    private fun drawChips(week: List<LocalDate>, rowsTop: Float) {
        val layout = MonthChips.layoutWithDots(week, spec.eventsByDate, spec.zone, geo.chipRows, MAX_DOTS)
        val chipHeight = px(geo.chipHeight)
        val chipGap = px(geo.chipGap)
        val textSize = sp(geo.chipTextSize)
        val lastRow = geo.chipRows - 1
        for (r in 0 until geo.chipRows) {
            val top = rowsTop + r * (chipGap + chipHeight) + chipGap
            val cy = top + chipHeight / 2f
            val bands = layout.bands.chips.filter { it.row == r }
            // With one row there is no row to give up, so nothing is marked.
            val hidden = if (r == lastRow && geo.chipRows > 1) layout.bands.hidden.keys else emptySet()
            val dotsInRow = layout.dots.filterValues { it.row == r }
            val plan = MonthGridLayout.planChipRow(
                bands.map { ChipBand(it.startColumn, it.span, it.continuesBefore, it.continuesAfter) },
                hidden,
                dotsInRow.keys,
            )

            for (planned in plan.bands) {
                val chip = bands[planned.index]
                val (left, right) = MonthGridLayout.bandPixels(
                    edges, planned.first, planned.last, planned.realStart, planned.realEnd, rtl, px(CHIP_INSET),
                ) ?: continue

                val fill = EventColorResolver.argbFor(chip.event, spec.overrides).orBrand()
                paint.style = Paint.Style.FILL
                paint.color = fill.toArgb()
                if (planned.realStart && planned.realEnd) {
                    val radius = px(BAND_CORNER)
                    canvas.drawRoundRect(RectF(left, top, right, top + chipHeight), radius, radius, paint)
                } else {
                    canvas.drawRect(left, top, right, top + chipHeight, paint)
                }

                val title = chip.event.title.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
                val padding = px(CHIP_TEXT_PADDING)
                val available = right - left - padding * 2
                if (title.isNotBlank() && available > 0f) {
                    paint.typeface = regular
                    paint.textSize = textSize
                    val fitted = TextUtils.ellipsize(title, paint, available, TextUtils.TruncateAt.END)
                    if (fitted.isNotEmpty()) {
                        val ink = onChipColor(fill).toArgb()
                        if (rtl) {
                            drawRight(fitted, right - padding, cy, textSize, ink, regular)
                        } else {
                            drawLeft(fitted, left + padding, cy, textSize, ink, regular)
                        }
                    }
                }
            }

            for (column in plan.more) {
                val p = phys(column)
                val inset = px(CHIP_TEXT_PADDING + CHIP_INSET)
                if (rtl) {
                    drawRight("•••", edges[p + 1] - inset, cy, textSize, MonthWidgetColors.Muted.toArgb(), bold)
                } else {
                    drawLeft("•••", edges[p] + inset, cy, textSize, MonthWidgetColors.Muted.toArgb(), bold)
                }
            }

            for (column in plan.dots) {
                val dots = dotsInRow.getValue(column)
                drawDots(column, dots.shown, dots.extra, cy, textSize)
            }
        }
    }

    /** The day's dots then "+N", centred together in the column. */
    private fun drawDots(column: Int, shown: List<EventInstance>, extra: Int, cy: Float, textSize: Float) {
        val dot = px(DOT_SIZE)
        val gap = px(DOT_GAP)
        val p = phys(column)
        val left = edges[p].toFloat()
        val width = (edges[p + 1] - edges[p]).toFloat()

        paint.typeface = regular
        paint.textSize = textSize
        val extraText = if (extra > 0) "+$extra" else ""
        val textWidth = if (extra > 0) gap / 2f + paint.measureText(extraText) else 0f
        val total = shown.size * (dot + gap) + textWidth
        val start = left + (width - total) / 2f
        // In RTL the "+N" comes first, on the left, then the dots; the group stays centred.
        var x = if (rtl && extra > 0) start + paint.measureText(extraText) + gap / 2f else start
        for (event in shown) {
            paint.style = Paint.Style.FILL
            paint.color = EventColorResolver.argbFor(event, spec.overrides).orBrand().toArgb()
            canvas.drawCircle(x + gap / 2f + dot / 2f, cy, dot / 2f, paint)
            x += dot + gap
        }
        if (extra > 0 && rtl) {
            drawLeft(extraText, start, cy, textSize, MonthWidgetColors.Muted.toArgb(), regular)
        } else if (extra > 0) {
            drawLeft(extraText, x + gap / 2f, cy, textSize, MonthWidgetColors.Muted.toArgb(), regular)
        }
    }
}

private val WEEKDAY_TICK_TOP = 10.dp
private val BAND_CORNER = 4.dp
