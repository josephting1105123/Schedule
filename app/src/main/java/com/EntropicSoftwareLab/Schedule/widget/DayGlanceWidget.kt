package com.EntropicSoftwareLab.Schedule.widget

import android.content.Context
import android.graphics.Typeface
import android.text.TextPaint
import android.util.TypedValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontFamily
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.EntropicSoftwareLab.Schedule.R
import com.EntropicSoftwareLab.Schedule.data.appearance.BrandColorAssignment
import com.EntropicSoftwareLab.Schedule.data.appearance.EventColorRepository
import com.EntropicSoftwareLab.Schedule.data.calendar.WeekPaging
import com.EntropicSoftwareLab.Schedule.data.task.TaskRepository
import com.EntropicSoftwareLab.Schedule.ui.theme.EventColorPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

private val DAY_LABEL_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM")

private val CARD_RADIUS = 22.dp
private val CARD_PADDING_H = 14.dp
private val CARD_PADDING_V = 10.dp
private val LABEL_HEIGHT = 32.dp
private val SECTION_GAP = 6.dp
private val DATE_GAP = 8.dp
private val CHEVRON_WIDTH = 44.dp

private val CARD_BG = ColorProvider(day = Color(0xFFFFFFFF), night = Color(0xFFFFFFFF))
private val INK_SECONDARY = ColorProvider(day = DAY_INK_SECONDARY, night = DAY_INK_SECONDARY)

/** Same order the picker shows — see [EventColorPalette.assignmentOrder]. */
private val BRAND_PALETTE: List<Int> = EventColorPalette.assignmentOrder.map { it.argb }

/**
 * [date]'s model. Null when the calendar failed to read for a reason worth retrying; a revoked
 * permission reads as no events (see [loadMonth]), and an unreadable colour store or task list as
 * empty rather than crashing the host launcher. Cancellation still propagates.
 */
internal suspend fun loadDayGlance(context: Context, date: LocalDate): DayGlanceModel? {
    val zone = ZoneId.systemDefault()
    val byDate = loadMonth(context, YearMonth.from(date), zone, WeekPaging.FIRST_DAY) ?: return null

    val colors: Map<Long, Int> = try {
        val picks = EventColorRepository(context).overrides.first()
        BrandColorAssignment.forDates(byDate, picks, BRAND_PALETTE)
    } catch (e: SecurityException) {
        emptyMap()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyMap()
    }

    val dueOnDate = try {
        TaskRepository(context).tasks.first().filter { it.due == date }
    } catch (e: SecurityException) {
        emptyList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }

    return dayGlanceModel(date, byDate[date].orEmpty(), colors, dueOnDate, zone)
}

/** Today's frame, or null when the load failed. */
internal suspend fun loadTodayFrame(context: Context): DayGlanceFrame? {
    val today = LocalDate.now()
    val model = loadDayGlance(context, today) ?: return null
    return dayFrame(today, today, model)
}

private fun dayFrame(today: LocalDate, day: LocalDate, model: DayGlanceModel?): DayGlanceFrame =
    DayGlanceFrame(today, day, if (day == today) LocalTime.now().hour else -1, model)

class DayGlanceWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Exact

    /** A frame that failed to draw may not match the record, so the next refresh must push. */
    override fun onCompositionError(
        context: Context,
        glanceId: GlanceId,
        appWidgetId: Int,
        throwable: Throwable,
    ) {
        WidgetDrawn.drawFailed(context, appWidgetId)
        super.onCompositionError(context, glanceId, appWidgetId, throwable)
    }

    override suspend fun onDelete(context: Context, glanceId: GlanceId) {
        runCatching { GlanceAppWidgetManager(context).getAppWidgetId(glanceId) }
            .getOrNull()
            ?.let { WidgetDrawn.forget(context, it) }
        super.onDelete(context, glanceId)
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = runCatching { GlanceAppWidgetManager(context).getAppWidgetId(id) }.getOrNull()
        // Read before the peek or load: a clear() in between then shows up as a generation mismatch.
        val seedGeneration = MonthWidgetCache.generation.value
        // With the month cached, or on a launcher where each push costs seconds, the first frame is
        // complete. Otherwise the header and the bare grid draw at once, like MonthWidget.
        val cached = MonthWidgetCache.peek(YearMonth.now(), ZoneId.systemDefault(), WeekPaging.FIRST_DAY) != null
        val seed = if (isSlowWidgetHost(context) || cached) loadTodayFrame(context) else null

        // Only a complete frame from this session makes a record.
        if (appWidgetId != null) WidgetDrawn.forget(context, appWidgetId)
        // Created here so every size's composition shares them (SizeMode.Exact).
        val frameState = mutableStateOf(seed ?: LocalDate.now().let { dayFrame(it, it, null) })
        val tapGuard = TapGuard()
        // Days already loaded, each with the generation it was loaded under. Never read in
        // composition, so loading or dropping a neighbour pushes nothing.
        val preloaded = ConcurrentHashMap<LocalDate, Pair<Int, DayGlanceModel>>().apply {
            seed?.model?.let { put(seed.day, seedGeneration to it) }
        }
        val loadedGeneration = AtomicInteger(if (seed != null) seedGeneration else -1)

        provideContent {
            var frame by frameState
            // The only data composition reads. Every recomposition is a full push; a day not loaded
            // yet draws as an empty one, so loading a day that turns out empty pushes nothing.
            val drawn by remember {
                derivedStateOf { frame.copy(model = frame.model ?: DayGlanceModel.EMPTY) }
            }
            // Glance 1.1.1's update/updateAll don't restart provideGlance while a session is alive,
            // so a refresh bumps the generation and the live session reloads itself (same as
            // MonthWidget). It is collected inside the effect, never read in composition: as an
            // effect key every bump would be a change to Compose, and Glance would push the whole
            // frame again even when the data is equal.
            LaunchedEffect(drawn.day) {
                // The collected value is the generation the data is loaded under, not the one current
                // when the load finishes.
                MonthWidgetCache.generation.collectLatest { loadingGeneration ->
                    val now = LocalDate.now()
                    val asked = frame.day
                    // A session living past midnight moves on to the new day.
                    val day = if (frame.today != now) now else asked

                    suspend fun load(date: LocalDate): DayGlanceModel? {
                        preloaded[date]?.let { if (it.first == loadingGeneration) return it.second }
                        return loadDayGlance(context, date)
                            ?.also { preloaded[date] = loadingGeneration to it }
                    }

                    // A failed load keeps whatever this session already has for the day.
                    val model = load(day) ?: preloaded[day]?.second ?: DayGlanceModel.EMPTY
                    // A tap during the load has moved the frame; its own effect run fills it.
                    if (frame.day != asked) return@collectLatest
                    frame = dayFrame(now, day, model)
                    loadedGeneration.set(loadingGeneration)

                    load(day.plusDays(1))
                    load(day.minusDays(1))
                    preloaded.keys.removeIf { abs(ChronoUnit.DAYS.between(day, it)) > 2 }
                }
            }

            TrackLiveSession(context, appWidgetId, loadedGeneration)

            // What this frame draws, kept so the next refresh can tell whether anything changed.
            LaunchedEffect(Unit) {
                snapshotFlow { frame }.collectLatest { current ->
                    if (appWidgetId == null) return@collectLatest
                    if (current.model == null) {
                        WidgetDrawn.forget(context, appWidgetId)
                    } else {
                        WidgetDrawn.recordOncePushed(
                            context,
                            appWidgetId,
                            current.fingerprint(WidgetDrawn.environment(context)),
                        )
                    }
                }
            }

            // One assignment each, so one push each.
            val show: (LocalDate, LocalDate) -> Unit = { now, target ->
                frame = dayFrame(now, target, preloaded[target]?.second)
            }
            // A step counts from the state, not the frame on screen: Glance can run queued taps back
            // to back with no recomposition between. The sizes share the state, so one tap may run
            // this once per size; each tap has its own snapshot, and the guard lets only one move.
            val step: (Int) -> Unit = step@{ delta ->
                if (!tapGuard.isNew(Snapshot.current)) return@step
                val now = LocalDate.now()
                val offset = DayWidgetPaging.step(
                    today = now,
                    offset = ChronoUnit.DAYS.between(frame.today, frame.day).toInt(),
                    offsetDay = frame.today.toEpochDay(),
                    delta = delta,
                )
                show(now, now.plusDays(offset.toLong()))
            }
            val backToToday: () -> Unit = {
                val now = LocalDate.now()
                show(now, now)
            }

            GlanceTheme {
                DayGlanceBody(
                    context = context,
                    frame = drawn,
                    onStep = step,
                    onBackToToday = backToToday,
                )
            }
        }
    }
}

@Composable
private fun DayGlanceBody(
    context: Context,
    frame: DayGlanceFrame,
    onStep: (Int) -> Unit,
    onBackToToday: () -> Unit,
) {
    val metrics = context.resources.displayMetrics
    val configuration = context.resources.configuration
    val locale = configuration.locales[0]
    val size = LocalSize.current
    val model = frame.model ?: DayGlanceModel.EMPTY
    val shown = frame.day
    val openDay = actionStartActivity(WidgetLaunchIntents.openDay(context, shown))
    val contentH = halfHeight(model.halves[0].lanes.size) +
        DAY_HALF_GAP +
        halfHeight(model.halves[1].lanes.size)
    val availableH = size.height - CARD_PADDING_V * 2 - LABEL_HEIGHT - SECTION_GAP
    // Floored so a degenerate size reported before layout settles can't ask for an empty bitmap.
    val widthPx = ((size.width - CARD_PADDING_H * 2).value * metrics.density).roundToInt().coerceAtLeast(1)
    val heightPx = (contentH.value * metrics.density).roundToInt().coerceAtLeast(1)
    val scale = MonthGridLayout.bitmapScale(widthPx, heightPx, metrics.widthPixels, metrics.heightPixels)
    val bitmap = remember(
        model,
        frame.hour,
        widthPx,
        heightPx,
        scale,
        configuration.fontScale,
        metrics.densityDpi,
        configuration.layoutDirection,
        locale,
    ) {
        renderDayGrid(context, model, frame.hour, widthPx, heightPx, scale)
    }
    val gridDescription = MonthGridLayout.dayDescription(shown, model.titles, locale)
    val grid: @Composable () -> Unit = {
        Image(
            provider = ImageProvider(bitmap),
            contentDescription = gridDescription,
            contentScale = ContentScale.FillBounds,
            modifier = GlanceModifier.fillMaxWidth().height(contentH),
        )
    }
    val dateText = shown.format(DAY_LABEL_FORMAT)
    // The same for every day, measured as the date Text draws it (12sp sans-serif).
    val labelWidth = remember(configuration.fontScale, metrics.densityDpi, DAY_LABEL_FORMAT.locale) {
        val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.SANS_SERIF
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, metrics)
        }
        val px = DayWidgetPaging.dayLabelWidthBound(DAY_LABEL_FORMAT.locale) { paint.measureText(it) }
        ceil(px / metrics.density).dp + 2.dp
    }
    val headerSpace = size.width - CARD_PADDING_H * 2 - DATE_GAP - CHEVRON_WIDTH * 2
    val dateWidth = minOf(labelWidth, headerSpace.coerceAtLeast(0.dp))
    val away = shown != frame.today

    // 3 children (limit 10): label row, section gap, then the grid picture, directly (centred when
    // it fits) or in a scrollable list when clash lanes overflow the card. The shape must not depend
    // on data beyond that choice: a new shape makes the launcher re-inflate everything.
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(CARD_BG)
            .cornerRadius(CARD_RADIUS)
            .padding(horizontal = CARD_PADDING_H, vertical = CARD_PADDING_V)
            .clickable(openDay),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 5 children (limit 10): widget title, date, spacer, previous day, next day.
        Row(
            modifier = GlanceModifier.fillMaxWidth().height(LABEL_HEIGHT),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Day at a glance",
                modifier = GlanceModifier.defaultWeight(),
                maxLines = 1,
                style = TextStyle(
                    color = INK_SECONDARY,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.SansSerif,
                ),
            )
            // A fixed width that fits any date, because HyperOS keeps a wrapped text at the width of
            // the first date it showed; and not weighted, so with large fonts the title gives way
            // and not the date.
            Text(
                text = dateText,
                maxLines = 1,
                style = TextStyle(
                    color = INK_SECONDARY,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.SansSerif,
                    textAlign = TextAlign.End,
                ),
                modifier = GlanceModifier
                    .width(dateWidth)
                    .semantics { contentDescription = if (away) "Back to today" else dateText }
                    .let { if (away) it.clickable(onBackToToday) else it.clickable(openDay) },
            )
            Spacer(GlanceModifier.width(DATE_GAP))
            DayChevron(
                icon = R.drawable.ic_widget_chevron_left,
                description = "Previous day",
                tint = INK_SECONDARY,
                boxWidth = CHEVRON_WIDTH,
                boxHeight = 32.dp,
                iconSize = 20.dp,
            ) { onStep(-1) }
            DayChevron(
                icon = R.drawable.ic_widget_chevron_right,
                description = "Next day",
                tint = INK_SECONDARY,
                boxWidth = CHEVRON_WIDTH,
                boxHeight = 32.dp,
                iconSize = 20.dp,
            ) { onStep(+1) }
        }

        Spacer(GlanceModifier.height(SECTION_GAP))

        if (contentH <= availableH) {
            grid()
        } else {
            LazyColumn(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                item(itemId = 0L) {
                    // The card's click doesn't reach inside a list.
                    Box(modifier = GlanceModifier.fillMaxWidth().clickable(openDay)) {
                        grid()
                    }
                }
            }
        }
    }
}

class DayGlanceWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = DayGlanceWidget()
}
