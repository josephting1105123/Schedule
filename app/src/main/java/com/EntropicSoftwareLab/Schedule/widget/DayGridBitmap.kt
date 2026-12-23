package com.EntropicSoftwareLab.Schedule.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.EntropicSoftwareLab.Schedule.ui.components.eventTint
import kotlin.math.roundToInt

internal val DAY_HALF_GAP = 12.dp
private val CELL_RADIUS = 6.dp
private val NUMBER_INSET = 3.dp
private val BAR_HEIGHT = 16.dp
private val BAR_RADIUS = 4.dp
private val BAR_EDGE_WIDTH = 3.dp
private val MIN_BAR_WIDTH = 2.dp
private val MIN_TITLED_BAR_WIDTH = 14.dp
private val LANE0_BOTTOM_GAP = 3.dp
private val TICK_WIDTH = 3.dp
private val TICK_HALF_WIDTH = 1.5.dp
private val OUTLINE_WIDTH = 1.5.dp

private val CELL_BG = Color(0xFFF7F8FC)
private val NOW_CELL_BG = Color(0xFFE6EDFF)
private val NOW_NUMBER = Color(0xFF1F5AE6)
private val NOW_OUTLINE = Color(0xFF2F6BFF)

/** The hour numbers, finished ticks, and the widget's header. */
internal val DAY_INK_SECONDARY = Color(0xFF4F5A6B)

/** Fixed dark ink for bar titles and unfinished ticks, matching the light-only Day page. */
private val BAR_TITLE_INK = Color(0xFF18202B)

/**
 * The widget's 24-hour grid as one picture, morning above afternoon, with the current [hour] marked
 * (-1 for none). Transparent background; the card is drawn behind it.
 */
internal fun renderDayGrid(
    context: Context,
    model: DayGlanceModel,
    hour: Int,
    widthPx: Int,
    heightPx: Int,
    scale: Float,
): Bitmap {
    val w = widthPx.coerceAtLeast(1)
    val h = heightPx.coerceAtLeast(1)
    val factor = scale.coerceIn(0.05f, 1f)
    val bitmap = Bitmap.createBitmap(
        (w * factor).roundToInt().coerceAtLeast(1),
        (h * factor).roundToInt().coerceAtLeast(1),
        Bitmap.Config.ARGB_8888,
    )
    bitmap.density = context.resources.displayMetrics.densityDpi
    val canvas = Canvas(bitmap)
    canvas.scale(factor, factor)
    DayGridPainter(context, canvas, w).draw(model, hour, h)
    return bitmap
}

private class DayGridPainter(
    context: Context,
    private val canvas: Canvas,
    private val w: Int,
) {
    private val res = context.resources
    private val metrics = res.displayMetrics
    private val density = metrics.density
    // A bitmap does not mirror in RTL as a RemoteViews row does, so every x is mirrored here.
    private val rtl = res.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = px(OUTLINE_WIDTH)
        color = NOW_OUTLINE.toArgb()
    }
    private val numberPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(9.5f) }
    private val titlePaint = TextPaint().apply {
        isAntiAlias = true
        textSize = sp(10.5f)
        color = BAR_TITLE_INK.toArgb()
        // Glance's FontWeight.Medium span inherits TextAppearance.DeviceDefault, which uses the
        // device's config_bodyFontFamily (e.g. Google Sans Text on Pixel), not Typeface.DEFAULT.
        val bodyFamily = context.obtainStyledAttributes(
            android.R.style.TextAppearance_DeviceDefault, intArrayOf(android.R.attr.fontFamily),
        ).run { try { getString(0) } finally { recycle() } }
        typeface = Typeface.create(Typeface.create(bodyFamily, Typeface.NORMAL), 500, false)
    }
    private val boldNumber: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)

    private fun px(dp: Dp): Float = dp.value * density
    private fun sp(size: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, metrics)

    /** The rectangle given in left-to-right terms, mirrored in RTL. */
    private fun rect(left: Float, top: Float, right: Float, bottom: Float): RectF =
        if (rtl) RectF(w - right, top, w - left, bottom) else RectF(left, top, right, bottom)

    private fun round(rect: RectF, radius: Float, color: Color) {
        fill.color = color.toArgb()
        canvas.drawRoundRect(rect, radius, radius, fill)
    }

    /** [text] starting at the left-to-right position [x], clipped to [bounds]. */
    private fun text(text: String, x: Float, baseline: Float, bounds: RectF, paint: TextPaint) {
        paint.textAlign = if (rtl) Paint.Align.RIGHT else Paint.Align.LEFT
        canvas.save()
        canvas.clipRect(bounds)
        canvas.drawText(text, if (rtl) w - x else x, baseline, paint)
        canvas.restore()
    }

    fun draw(model: DayGlanceModel, hour: Int, heightPx: Int) {
        val (cellPx, gapPx) = cellGeometryPx(w, density)
        var top = 0.dp
        model.halves.forEachIndexed { index, half ->
            val height = halfHeight(half.lanes.size)
            val topPx = px(top).roundToInt().toFloat()
            val bottomPx = minOf(px(top + height).roundToInt(), heightPx).toFloat()
            val first = index * 12
            drawCells(first, hour, topPx, bottomPx, cellPx, gapPx)
            drawBars(half, topPx, cellPx, gapPx)
            drawTicks(half, topPx, cellPx, gapPx)
            if (hour in first until first + 12) {
                val left = ((hour - first) * (cellPx + gapPx)).toFloat()
                val bounds = rect(left, topPx, left + cellPx, bottomPx)
                bounds.inset(stroke.strokeWidth / 2f, stroke.strokeWidth / 2f)
                val radius = px(CELL_RADIUS)
                canvas.drawRoundRect(bounds, radius, radius, stroke)
            }
            top += height + DAY_HALF_GAP
        }
    }

    private fun drawCells(first: Int, hour: Int, top: Float, bottom: Float, cellPx: Int, gapPx: Int) {
        for (i in 0 until 12) {
            val isNow = first + i == hour
            val left = (i * (cellPx + gapPx)).toFloat()
            val bounds = rect(left, top, left + cellPx, bottom)
            round(bounds, px(CELL_RADIUS), if (isNow) NOW_CELL_BG else CELL_BG)
            numberPaint.typeface = if (isNow) boldNumber else Typeface.SANS_SERIF
            numberPaint.color = (if (isNow) NOW_NUMBER else DAY_INK_SECONDARY).toArgb()
            text(
                text = "%02d".format(first + i),
                x = left + px(NUMBER_INSET),
                baseline = top + px(NUMBER_INSET) - numberPaint.fontMetrics.top,
                bounds = bounds,
                paint = numberPaint,
            )
        }
    }

    private fun drawBars(half: DayHalf, top: Float, cellPx: Int, gapPx: Int) {
        val barHeight = px(BAR_HEIGHT)
        val radius = px(BAR_RADIUS)
        val edgePx = px(BAR_EDGE_WIDTH).roundToInt()
        val minBarPx = px(MIN_BAR_WIDTH).roundToInt()
        half.lanes.forEachIndexed { lane, bars ->
            // Lane 0's bar sits near the bottom; a clash lane's is centred in its band.
            val barTop = top + if (lane == 0) {
                px(DAY_LANE0_HEIGHT - LANE0_BOTTOM_GAP - BAR_HEIGHT)
            } else {
                px(DAY_LANE0_HEIGHT + DAY_EXTRA_LANE_HEIGHT * (lane - 1) + (DAY_EXTRA_LANE_HEIGHT - BAR_HEIGHT) / 2)
            }
            barsPx(bars, cellPx, gapPx, minBarPx).forEachIndexed { i, span ->
                val bar = bars[i]
                val color = Color(bar.argb)
                val bounds = rect(span.left.toFloat(), barTop, span.right.toFloat(), barTop + barHeight)
                round(bounds, radius, eventTint(color, 0.28f))

                val widthPx = span.right - span.left
                val edgeRight = (span.left + minOf(widthPx, edgePx)).toFloat()
                val edge = Path().apply {
                    addRect(rect(span.left.toFloat(), barTop, edgeRight, barTop + barHeight), Path.Direction.CW)
                }
                // Intersected rather than clipped, so the rounded corners stay anti-aliased.
                edge.op(
                    Path().apply { addRoundRect(bounds, radius, radius, Path.Direction.CW) },
                    Path.Op.INTERSECT,
                )
                fill.color = color.toArgb()
                canvas.drawPath(edge, fill)

                if (widthPx - edgePx > 0 && widthPx >= px(MIN_TITLED_BAR_WIDTH)) {
                    val textPx = widthPx - edgePx - px(2.dp).roundToInt() - px(1.dp).roundToInt() - 1
                    val fitted = fitTitle(noBreakTitle(bar.title), textPx.toFloat(), titlePaint::measureText)
                    if (fitted.isNotEmpty()) {
                        val font = titlePaint.fontMetrics
                        text(
                            text = fitted,
                            x = (span.left + edgePx + px(2.dp).roundToInt()).toFloat(),
                            baseline = barTop + barHeight / 2f - (font.top + font.bottom) / 2f,
                            bounds = bounds,
                            paint = titlePaint,
                        )
                    }
                }
            }
        }
    }

    private fun drawTicks(half: DayHalf, top: Float, cellPx: Int, gapPx: Int) {
        val tickPx = px(TICK_WIDTH).roundToInt()
        for (tick in ticksPx(half.ticks, cellPx, gapPx, tickPx, px(TICK_HALF_WIDTH))) {
            round(
                rect(tick.left.toFloat(), top, (tick.left + tickPx).toFloat(), top + px(DAY_LANE0_HEIGHT)),
                px(TICK_HALF_WIDTH),
                if (tick.done) DAY_INK_SECONDARY else BAR_TITLE_INK,
            )
        }
    }
}
