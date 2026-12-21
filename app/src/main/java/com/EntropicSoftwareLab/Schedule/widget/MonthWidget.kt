package com.EntropicSoftwareLab.Schedule.widget

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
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
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.EntropicSoftwareLab.Schedule.R
import com.EntropicSoftwareLab.Schedule.data.appearance.EventColorRepository
import com.EntropicSoftwareLab.Schedule.data.calendar.EventInstance
import com.EntropicSoftwareLab.Schedule.data.calendar.MonthGrid
import com.EntropicSoftwareLab.Schedule.data.calendar.MonthWidgetState
import com.EntropicSoftwareLab.Schedule.data.calendar.WeekPaging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt

private val MONTH_ONLY: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM")
private val MONTH_AND_YEAR: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM yyyy")

/**
 * A month on the home screen: `‹` `›` to page, `+` to add, a day to open that day.
 *
 * ## It follows the reference design, not the Month page
 *
 * It was the Month page's calendar at widget scale; it is now drawn to match a reference the user
 * supplied: a dark plum card ([MonthWidgetColors]), the month's name alone as the title, chevrons,
 * a lavender pill for `+`, sans-serif type, a grid ruled both ways, and `•••` in a day's last row
 * when that day has more than fits (`MonthChips.layoutWithDots`). Neighbouring months' days
 * recede by their numbers only; their bands keep full colour, as the reference's do.
 *
 * ## The grid is one picture
 *
 * The weekday row, the rules, the day numbers, the bands, the dots and the `•••` are drawn into one
 * bitmap by [renderMonthGrid] and shown by a single `Image`; the header, its buttons and the 42 tap
 * targets stay real views. Why: HyperOS's launcher re-renders every RemoteViews push at about 3 ms a
 * view, and the per-cell tree was ~1,200 views, so the whole phone lagged (measured 2026-12-20). The
 * picture plus its tap boxes is ~160. Since the grid is a bitmap, the text in it can't be read by
 * TalkBack, so each tap box carries the day's date and first event titles as its description
 * ([MonthGridLayout.dayDescription]).
 *
 * The tap boxes are seven equal-weight boxes a week, never a dp width: on HyperOS fixed-width
 * clickable columns all opened the week's Friday ("whatever day i press ... it will always show the
 * weeks friday", 2026-12-20). HyperOS also reports the width ~9 dp too wide, so the picture is
 * squashed about 2.6 % horizontally by `FillBounds`, which keeps the drawn columns on the equal-weight
 * boxes. The tree's shape never depends on data: an unloaded month is the same tree with a bare
 * picture.
 *
 * Widget bitmaps may total 1.5 x the screen's pixels x 4 bytes, so a grid over a quarter of that is
 * drawn at a reduced scale ([MonthGridLayout.bitmapScale]). A bitmap doesn't mirror in RTL as a
 * RemoteViews row does, so the renderer mirrors the columns itself.
 *
 * ## Why the grid is laid out in measured pixels
 *
 * `SizeMode.Exact` gives the real size; [MonthGrid.columnEdges] splits the width into seven columns
 * that sum exactly, so a band spanning five days is one rectangle as wide as its columns, wide enough
 * for its own title ("Orientation (Week of Welcome) - WOW" where equal boxes clipped it to
 * "Orient…"). Ported from the unmerged `claude/calendar-ui-redesign-5faa39` branch (2026-09-27).
 * A band is rounded (4 dp) when both its ends are real; one cut by the week boundary stays square so
 * Sunday-to-Monday reads as one event carrying on. Today's disc, the `+` pill and the card are still
 * shape drawables (`cornerRadius` is API 31+ only and `minSdk` is 29).
 *
 * ## Paging is instant because the month lives in the session and its neighbours are preloaded
 *
 * `‹`/`›` are lambda actions that change the shown month inside the running session — no broadcast,
 * no restart of [provideGlance] — and the session keeps the months either side loaded, re-warming
 * them in the background after every change, so a tap in either direction redraws from memory.
 * [MonthWidgetCache] sits underneath, so a session that has to start over still finds them. Every
 * tap on most launchers draws the new month's bare grid first and its events about
 * [SKELETON_HOLD_MS] later, even when they were preloaded (1.4.22, the user's ask): `shownEvents`
 * is only assigned after the hold, so the header and grid reach the launcher in a frame of their
 * own. On Xiaomi's launcher ([isSlowWidgetHost]), where each push costs seconds, a cached month is
 * drawn in one push instead. A reload of the month already on screen doesn't blink.
 */
class MonthWidget : GlanceAppWidget() {

    override val stateDefinition = PreferencesGlanceStateDefinition

    /**
     * `Exact`, not `Responsive`: under `Responsive`, `LocalSize` reports whichever breakpoint was
     * matched rather than the space the widget got, and the column widths are computed from it — see
     * the class doc. [Geometry.forHeight] still picks one of its four designs from the real height.
     */
    override val sizeMode = SizeMode.Exact

    /** A frame that failed to draw may not match the record, so the next refresh must push. */
    override fun onCompositionError(
        context: Context,
        glanceId: GlanceId,
        appWidgetId: Int,
        throwable: Throwable,
    ) {
        MonthWidgetDrawn.forget(context, appWidgetId)
        super.onCompositionError(context, glanceId, appWidgetId, throwable)
    }

    override suspend fun onDelete(context: Context, glanceId: GlanceId) {
        runCatching { GlanceAppWidgetManager(context).getAppWidgetId(glanceId) }
            .getOrNull()
            ?.let { MonthWidgetDrawn.forget(context, it) }
        super.onDelete(context, glanceId)
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now()
        // Sunday first, matching the app's Week and Month pages — see WeekPaging.FIRST_DAY.
        val firstDayOfWeek = WeekPaging.FIRST_DAY
        val thisMonth = YearMonth.from(today)

        val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
        val offset = prefs[MonthWidgetKeys.OFFSET] ?: 0
        val offsetDay = prefs[MonthWidgetKeys.OFFSET_DAY] ?: 0L
        val initialMonth = MonthWidgetState.monthFor(today, offset, offsetDay)

        val overrides = try {
            EventColorRepository(context).overrides.first()
        } catch (e: Exception) {
            emptyMap()
        }

        val appWidgetId = runCatching { GlanceAppWidgetManager(context).getAppWidgetId(id) }.getOrNull()
        val slowHost = isSlowWidgetHost(context)
        // A session started right after a refresh finds the month that refresh just loaded, and draws
        // complete in its first frame.
        // Read before the peek: a clear() between the two then shows up as a generation mismatch.
        val seedGeneration = MonthWidgetCache.generation.value
        val initialEvents = MonthWidgetCache.peek(initialMonth, zone, firstDayOfWeek)

        provideContent {
            // The month on show lives *here*, in the running session, not only in the widget's
            // stored state. `‹`/`›` used to be broadcast actions that wrote the offset and asked
            // Glance to update — a round trip through a receiver and a restart of this whole
            // function before anything moved. Now they are lambda actions that change this state
            // directly: the session recomposes with a month whose events are already in [cache],
            // and the offset is persisted in the background for the next time the session starts.
            var shown by remember { mutableStateOf(initialMonth) }
            // Every month loaded this session. A plain concurrent map, NOT snapshot state, and never read
            // in composition: neighbour loads and trims write it without recomposing. Each recomposition is
            // a full RemoteViews push, and HyperOS's launcher took ~1.2 s per push (2026-12-20), so a tap
            // used to make ~6 pushes and showed the new month 7-8 s late. Now, on Xiaomi's launcher, a
            // cached month is drawn in one push; elsewhere a tap makes two (bare grid, then events).
            val cache = remember {
                ConcurrentHashMap<YearMonth, Map<LocalDate, List<EventInstance>>>().also { map ->
                    initialEvents?.let { map[initialMonth] = it }
                }
            }
            // The one events state composition reads: the month whose events may be drawn, with them. A tap
            // changes only `shown`, so the next frame is the new month's bare grid (the pair is for another
            // month), except on Xiaomi's launcher with the month cached, where `step` sets this first and
            // the tap is one frame; the effect below assigns this once the month is loaded and the bare frame has had
            // SKELETON_HOLD_MS to reach the launcher. Without it a preloaded neighbour arrived complete,
            // header and events in one frame, and the tap looked like a freeze (reported 2026-11-25).
            // Structural equality: assigning an equal map doesn't recompose.
            var shownEvents by remember {
                mutableStateOf<Pair<YearMonth, Map<LocalDate, List<EventInstance>>>?>(
                    initialEvents?.let { initialMonth to it },
                )
            }
            val scope = rememberCoroutineScope()
            // The generation of the data last put on screen, or -1 for none. A refresh skips a live
            // session and relies on the generation bump, so a session that closes before it has caught
            // up asks for a catch-up (see the DisposableEffect).
            val loadedGeneration = remember {
                AtomicInteger(if (initialEvents != null) seedGeneration else -1)
            }
            // A calendar write or periodic refresh clears the cache and bumps this; a live session
            // would otherwise keep drawing the months it loaded before the change.
            val generation by MonthWidgetCache.generation.collectAsState()

            // Whenever the month changes: make sure it is loaded, then warm the month either side
            // in the background, so the *next* tap in either direction also lands on data that is
            // already here. Months more than two away are dropped to keep the session small.
            LaunchedEffect(shown, generation) {
                val month = shown
                // The generation the data is loaded under, not the one current when the load finishes.
                val loadingGeneration = MonthWidgetCache.generation.value
                val started = SystemClock.uptimeMillis()
                // `shown` is loaded first so the month on screen fills before the warm-up of its neighbours.
                // A failed load keeps whatever this session last had for the month.
                val data = loadMonth(context, month, zone, firstDayOfWeek)?.also { cache[month] = it }
                    ?: cache[month]
                    ?: emptyMap()
                if (!slowHost && shownEvents?.first != month) {
                    // A new month: hold the bare grid on screen for its own frame, even when the events were
                    // already in memory. A reload of the month already showing (generation bump) skips this,
                    // so a calendar write never blinks the events off. Not on a slow launcher, where each
                    // frame costs seconds and the bare grid is only extra work.
                    val left = SKELETON_HOLD_MS - (SystemClock.uptimeMillis() - started)
                    if (left > 0) delay(left)
                }
                shownEvents = month to data
                loadedGeneration.set(loadingGeneration)
                for (neighbour in listOf(month.plusMonths(1), month.minusMonths(1))) {
                    loadMonth(context, neighbour, zone, firstDayOfWeek)?.let { cache[neighbour] = it }
                }
                cache.keys
                    .filter { abs(ChronoUnit.MONTHS.between(month, it)) > 2 }
                    .forEach { cache.remove(it) }
            }

            DisposableEffect(appWidgetId) {
                appWidgetId?.let { MonthWidgetDrawn.enterSession(it) }
                onDispose {
                    if (appWidgetId != null) {
                        MonthWidgetDrawn.leaveSession(appWidgetId)
                        if (!MonthWidgetDrawn.isLive(appWidgetId) &&
                            loadedGeneration.get() != MonthWidgetCache.generation.value
                        ) {
                            // The refresh skipped this session, and it closed before reloading. The delay
                            // lets it finish closing: an update sent to a closing session is dropped.
                            runCatching {
                                WorkManager.getInstance(context).enqueueUniqueWork(
                                    "month-widget-catch-up",
                                    ExistingWorkPolicy.KEEP,
                                    OneTimeWorkRequestBuilder<MonthWidgetCatchUpWorker>()
                                        .setInitialDelay(2, TimeUnit.SECONDS)
                                        .build(),
                                )
                            }
                        }
                    }
                }
            }

            // What this frame draws, kept so the next refresh can tell whether anything changed. A bare
            // grid (events for another month) is not recorded.
            LaunchedEffect(shown, shownEvents) {
                val pair = shownEvents
                if (appWidgetId != null && pair != null && pair.first == shown) {
                    MonthWidgetDrawn.recordDrawn(
                        context,
                        appWidgetId,
                        MonthWidgetDrawn.fingerprint(shown, today, pair.second, overrides, zone),
                    )
                }
            }

            val step: (Int) -> Unit = { delta ->
                val current = ChronoUnit.MONTHS.between(thisMonth, shown).toInt()
                val next = MonthWidgetState.step(today, current, today.toEpochDay(), delta)
                val target = thisMonth.plusMonths(next.toLong())
                // On a slow launcher a cached month goes out complete: events first, then the month, so
                // the tap recomposes once.
                if (slowHost) cache[target]?.let { shownEvents = target to it }
                shown = target
                scope.launch {
                    runCatching {
                        updateAppWidgetState(context, id) { stored ->
                            stored[MonthWidgetKeys.OFFSET] = next
                            stored[MonthWidgetKeys.OFFSET_DAY] = today.toEpochDay()
                        }
                    }
                }
            }

            // The title takes the widget back to this month. Same persistence as a step, so a session
            // that restarts doesn't put the user back where they had browsed to.
            val backToThisMonth: () -> Unit = {
                if (slowHost) cache[thisMonth]?.let { shownEvents = thisMonth to it }
                shown = thisMonth
                scope.launch {
                    runCatching {
                        updateAppWidgetState(context, id) { stored ->
                            stored[MonthWidgetKeys.OFFSET] = 0
                            stored[MonthWidgetKeys.OFFSET_DAY] = today.toEpochDay()
                        }
                    }
                }
            }

            GlanceTheme {
                MonthBody(
                    month = shown,
                    today = today,
                    days = MonthGrid.days(shown, firstDayOfWeek),
                    firstDayOfWeek = firstDayOfWeek,
                    eventsByDate = shownEvents?.takeIf { it.first == shown }?.second.orEmpty(),
                    overrides = overrides,
                    zone = zone,
                    onStep = step,
                    onBackToThisMonth = backToThisMonth,
                    context = context,
                )
            }
        }
    }
}

/**
 * [month]'s events from [MonthWidgetCache], or null when the read failed for a reason worth
 * retrying — the caller then keeps whatever it already showed. A revoked permission is an empty
 * month rather than a failure: an empty grid beats crashing the launcher.
 */
internal suspend fun loadMonth(
    context: Context,
    month: YearMonth,
    zone: ZoneId,
    firstDayOfWeek: DayOfWeek,
): Map<LocalDate, List<EventInstance>>? = try {
    MonthWidgetCache.load(context, month, zone, firstDayOfWeek)
} catch (e: SecurityException) {
    emptyMap()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

/**
 * The sizes the grid is drawn at, chosen from the height the widget was given.
 *
 * The arithmetic that has to keep working, against the breakpoint height less 16dp of vertical card
 * padding — text rows counted at their fixed heights, since nothing here can measure one:
 *
 * | | 180 | 280 | 380 | 440 |
 * |---|---|---|---|---|
 * | header + weekday row | 36+20 | 40+20 | 44+20 | 48+20 |
 * | per week (rule + day row + chip rows) | 1+16 | 1+17+15 | 1+18+2×15 | 1+21+2×18 |
 * | six weeks | 102 | 198 | 294 | 348 |
 * | **total / available** | 158 / 164 | 258 / 264 | 358 / 364 | 416 / 424 |
 *
 * The column headings are the *lowest* height each design is chosen at, and [forHeight]'s thresholds
 * are those numbers. Under `SizeMode.Exact` the widget can be any height, not one of four
 * breakpoints, so a threshold below a design's total would hand that design a widget too short for
 * it — the thresholds used to be 260/360/440, which under `Exact` put 358dp of design into a 360dp
 * widget less padding.
 * The slack in the last row is the point. A RemoteViews `LinearLayout` does not scroll and does not
 * shrink its children: content past the bottom is simply not drawn, so overrunning this table costs
 * a whole week row with nothing on screen to say one is missing. The weeks are laid out with
 * `defaultWeight()` rather than fixed heights for the same reason — at a large system font scale
 * every text row grows, and dividing the leftover space six ways clips the bottom of one chip
 * instead of dropping the last week entirely.
 */
internal data class Geometry(
    val headerHeight: Dp,
    val titleSize: TextUnit,
    val pillHeight: Dp,
    val daySize: TextUnit,
    /** Holds the day number and, when today, the disc behind it — so it is also the disc's diameter. */
    val dayRow: Dp,
    val chipRows: Int,
    val chipHeight: Dp,
    val chipGap: Dp,
    val chipTextSize: TextUnit,
) {
    companion object {
        fun forHeight(height: Dp): Geometry = when {
            // Numbers only: 16dp of day number is the whole week, so a chip has nowhere to go.
            height < 280.dp -> Geometry(36.dp, 18.sp, 28.dp, 12.sp, 16.dp, 0, 0.dp, 0.dp, 0.sp)
            height < 380.dp -> Geometry(40.dp, 20.sp, 30.dp, 13.sp, 17.dp, 1, 14.dp, 1.dp, 10.sp)
            height < 440.dp -> Geometry(44.dp, 22.sp, 32.dp, 13.sp, 18.dp, 2, 14.dp, 1.dp, 10.sp)
            else -> Geometry(48.dp, 24.sp, 36.dp, 15.sp, 21.dp, 2, 16.dp, 2.dp, 11.sp)
        }
    }
}

@Composable
private fun MonthBody(
    month: YearMonth,
    today: LocalDate,
    days: List<LocalDate>,
    firstDayOfWeek: DayOfWeek,
    eventsByDate: Map<LocalDate, List<EventInstance>>,
    overrides: Map<Long, Int>,
    zone: ZoneId,
    onStep: (Int) -> Unit,
    onBackToThisMonth: () -> Unit,
    context: Context,
) {
    val size = LocalSize.current
    val geo = Geometry.forHeight(size.height)
    // Floored so a degenerate size reported before layout settles can't hand the picture nothing.
    val gridWidth = (size.width - CARD_PADDING_H * 2).coerceAtLeast(MIN_GRID_WIDTH)
    val gridHeight = (size.height - CARD_PADDING_V * 2 - geo.headerHeight).coerceAtLeast(MIN_GRID_HEIGHT)
    val metrics = context.resources.displayMetrics
    val widthPx = (gridWidth.value * metrics.density).roundToInt().coerceAtLeast(1)
    val heightPx = (gridHeight.value * metrics.density).roundToInt().coerceAtLeast(1)
    val scale = MonthGridLayout.bitmapScale(widthPx, heightPx, metrics.widthPixels, metrics.heightPixels)
    val locale = context.resources.configuration.locales[0]

    val bitmap = remember(month, today, eventsByDate, overrides, zone, firstDayOfWeek, widthPx, heightPx, scale, geo) {
        renderMonthGrid(
            context,
            MonthGridSpec(
                month = month,
                today = today,
                days = days,
                firstDayOfWeek = firstDayOfWeek,
                eventsByDate = eventsByDate,
                overrides = overrides,
                zone = zone,
                widthPx = widthPx,
                heightPx = heightPx,
                scale = scale,
            ),
            geo,
        )
    }

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(ImageProvider(R.drawable.widget_month_background))
            // Clips the grid's bottom corners to the card's on 31+; below that the drawable's own
            // corners are the card's shape and nothing inside reaches them.
            .cornerRadius(CARD_RADIUS)
            .padding(horizontal = CARD_PADDING_H, vertical = CARD_PADDING_V),
    ) {
        Header(
            month = month,
            today = today,
            geo = geo,
            onStep = onStep,
            onBackToThisMonth = onBackToThisMonth,
            context = context,
        )
        // The grid: one picture, with seven-by-six plain tap targets over it. Two children here,
        // whatever the month holds; the shape must not depend on data (see the class doc).
        Box(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            Image(
                provider = ImageProvider(bitmap),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = GlanceModifier.fillMaxSize(),
            )
            Column(modifier = GlanceModifier.fillMaxSize()) {
                Spacer(modifier = GlanceModifier.fillMaxWidth().height(WEEKDAY_ROW))
                days.chunked(MonthGrid.DAYS_PER_WEEK).forEach { week ->
                    Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                        week.forEach { date ->
                            // Equal weight, never a dp width: fixed-width clickable columns all opened
                            // Friday on HyperOS (2026-12-20). The description is the day's text in the
                            // picture, which a screen reader cannot see.
                            Box(
                                modifier = GlanceModifier
                                    .defaultWeight()
                                    .fillMaxHeight()
                                    .semantics {
                                        contentDescription = MonthGridLayout.dayDescription(
                                            date,
                                            eventsByDate[date].orEmpty().map { it.title },
                                            locale,
                                        )
                                    }
                                    // A launcher keeps long-press for itself (move, resize, remove), so a
                                    // widget cannot have one: the tap opens the day's agenda pop-up, and
                                    // the pop-up's "Open day" goes on to Today. See DayAgendaActivity.
                                    .clickable(actionStartActivity(WidgetLaunchIntents.dayAgenda(context, date))),
                            ) {}
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(
    month: YearMonth,
    today: LocalDate,
    geo: Geometry,
    onStep: (Int) -> Unit,
    onBackToThisMonth: () -> Unit,
    context: Context,
) {
    val awayFromThisMonth = month != YearMonth.from(today)
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .height(geo.headerHeight)
            .padding(start = 12.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            // The month alone, as the reference has it; the year only once it isn't this one, since
            // "January" browsed to from December is otherwise ambiguous.
            text = month.atDay(1).format(
                if (month.year == today.year) MONTH_ONLY else MONTH_AND_YEAR,
            ),
            maxLines = 1,
            style = TextStyle(
                color = MonthWidgetColors.text,
                fontSize = geo.titleSize,
                fontWeight = FontWeight.Medium,
                fontFamily = MonthWidgetColors.sans,
            ),
            // Always clickable, doing nothing on this month: a clickable that toggles with the month
            // changes the widget tree's shape, and a different shape makes the HyperOS launcher
            // re-inflate everything (~10 s) instead of reapplying. No new child, so the 10-child
            // budget of this row is untouched.
            modifier = GlanceModifier
                .defaultWeight()
                .semantics {
                    contentDescription = if (awayFromThisMonth) {
                        "Back to this month"
                    } else {
                        month.atDay(1).format(if (month.year == today.year) MONTH_ONLY else MONTH_AND_YEAR)
                    }
                }
                .clickable { if (awayFromThisMonth) onBackToThisMonth() },
        )
        ChevronButton(R.drawable.ic_widget_chevron_left, "Previous month", geo) { onStep(-1) }
        ChevronButton(R.drawable.ic_widget_chevron_right, "Next month", geo) { onStep(+1) }
        // The gap is padding on an outer box: a background is painted across a view's own padding,
        // so padding on the filled box itself would widen the pill and push the "+" off centre.
        Box(modifier = GlanceModifier.padding(start = 8.dp)) {
            Box(
                modifier = GlanceModifier
                    .width(geo.pillHeight * PILL_ASPECT)
                    .height(geo.pillHeight)
                    .background(ImageProvider(R.drawable.widget_month_add_pill))
                    .clickable(
                        actionStartActivity(WidgetLaunchIntents.addEvent(context, month.pickAddDate(today))),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_add),
                    contentDescription = "Add event",
                    modifier = GlanceModifier.size(geo.pillHeight * 0.7f),
                )
            }
        }
    }
}

/**
 * `‹`/`›` change the month in place — no activity launch, which is the whole point of putting them
 * on the widget rather than making the user open the app to look at next month. A lambda action, so
 * the tap runs inside the live session instead of going out through a broadcast receiver.
 */
@Composable
private fun ChevronButton(
    icon: Int,
    description: String,
    geo: Geometry,
    onClick: () -> Unit,
) {
    Box(
        modifier = GlanceModifier
            .size(geo.pillHeight + 8.dp)
            .semantics { contentDescription = description }
            .clickable(onClick),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(icon),
            // Already said once by the box's semantics; twice would be read out twice.
            contentDescription = null,
            modifier = GlanceModifier.size(geo.pillHeight * 0.8f),
        )
    }
}

/**
 * Colour a provider or the user gave us, guarding against the 0 that unset calendar colours come
 * back as. An event with no colour of its own falls back to the brand green, as `asCalendarColor`
 * does on every in-app surface — a band with no background would be a title floating on the card.
 */
internal fun Int?.orBrand(): Color =
    if (this == null || this == 0) WidgetTokens.DarkGreen else Color(this or ALPHA_OPAQUE)

/**
 * Black or white on a fill, whichever contrasts better.
 *
 * The crossover is a relative luminance of 0.179 — the point where `(L+0.05)/0.05` and
 * `1.05/(L+0.05)` meet, and the same number `onChipColor` uses on the Month page. Event colours come
 * from the user's account and a free colour picker, so they span the whole wheel and one fixed text
 * colour is unreadable on some of them however carefully it is picked.
 */
internal fun onChipColor(fill: Color): Color =
    if (fill.luminance() > 0.179f) WidgetTokens.OnLightFill else WidgetTokens.OnDarkFill

/** Tapping `+` on a month that isn't this one should land on that month, not on today. */
private fun YearMonth.pickAddDate(today: LocalDate): LocalDate =
    if (YearMonth.from(today) == this) today else atDay(1)

private val CARD_RADIUS = 24.dp
private val CARD_PADDING_H = 4.dp
private val CARD_PADDING_V = 8.dp
/** 7 columns × 20dp — a floor so a degenerate `LocalSize` can never produce zero-width columns. */
private val MIN_GRID_WIDTH = 140.dp
private val MIN_GRID_HEIGHT = 120.dp
/** The pill is a little under twice as wide as it is tall, as in the reference. */
private const val PILL_ASPECT = 1.75f
internal val WEEKDAY_ROW = 20.dp
internal val WEEKDAY_TEXT = 12.sp
/** Breathing room either side of a chip, so two single-day chips don't fuse into one band. */
internal val CHIP_INSET = 2.dp
internal val CHIP_TEXT_PADDING = 3.dp
/** Beyond this a day shows [MAX_DOTS] - 1 dots and a "+N", as the Month page does. */
internal const val MAX_DOTS = 4
internal val DOT_SIZE = 5.dp
internal val DOT_GAP = 3.dp
/** The rules of the grid picture. */
internal val GRID_RULE_COLOR = Color(0xFF564D60)
private const val ALPHA_OPAQUE = 0xFF000000.toInt()
/**
 * How long a newly paged-to month shows its bare grid before its events are drawn, on every
 * launcher except Xiaomi's ([isSlowWidgetHost]). Long enough
 * for Glance to send the bare frame as its own RemoteViews update rather than coalescing it with
 * the next one; short enough that the events still feel like they follow the tap.
 */
private const val SKELETON_HOLD_MS = 300L

class MonthWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MonthWidget()
}
