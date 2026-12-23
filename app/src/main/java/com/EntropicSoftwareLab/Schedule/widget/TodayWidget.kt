package com.EntropicSoftwareLab.Schedule.widget

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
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
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.EntropicSoftwareLab.Schedule.R
import com.EntropicSoftwareLab.Schedule.data.appearance.BrandColorAssignment
import com.EntropicSoftwareLab.Schedule.data.appearance.EventColorRepository
import com.EntropicSoftwareLab.Schedule.data.calendar.EventInstance
import com.EntropicSoftwareLab.Schedule.data.calendar.WeekPaging
import com.EntropicSoftwareLab.Schedule.ui.components.clockFormatter
import com.EntropicSoftwareLab.Schedule.ui.theme.EventColorPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

private val CARD_RADIUS = 22.dp
private val CARD_PADDING = 14.dp
private val HEADER_HEIGHT = 32.dp
private val DAY_HEADER_HEIGHT = 40.dp
private val ROW_HEIGHT = 42.dp

private const val DAY_ID_STRIDE = 100_000L
private const val FILLER_SLOT = 99_999L

/** Same order the picker shows — see [EventColorPalette.assignmentOrder]. */
private val BRAND_PALETTE: List<Int> = EventColorPalette.assignmentOrder.map { it.argb }

private sealed interface AgendaItem {
    val id: Long

    data class Header(
        override val id: Long,
        val date: LocalDate,
        val title: String,
        val isToday: Boolean,
    ) : AgendaItem

    data class Event(
        override val id: Long,
        val date: LocalDate,
        val row: AgendaRowModel,
    ) : AgendaItem

    data class Empty(
        override val id: Long,
        val date: LocalDate,
        val message: String,
    ) : AgendaItem

    data class Filler(
        override val id: Long,
        val date: LocalDate,
        val heightDp: Float,
    ) : AgendaItem
}

private fun agendaDates(from: LocalDate): List<LocalDate> =
    (0 until DayWidgetPaging.AGENDA_DAYS).map { from.plusDays(it.toLong()) }

/**
 * Reads [DayWidgetPaging.AGENDA_DAYS] days starting at [from], loading each distinct month once so
 * every day's events and brand colours match the Month widget for that month. Null when a month
 * failed to read for a reason worth retrying; a revoked permission reads as empty days (see
 * [loadMonth]), and an unreadable colour store as no picks. Cancellation still propagates.
 */
internal suspend fun loadAgenda(context: Context, from: LocalDate): AgendaModel? {
    val zone = ZoneId.systemDefault()
    val dates = agendaDates(from)
    val months = dates.map { YearMonth.from(it) }.distinct()

    // Through the month widget's cache, so a birthday the user hides is already gone — all-day rows
    // are shown here, and a birthday is one.
    val byMonth: Map<YearMonth, Map<LocalDate, List<EventInstance>>> = months.associateWith { month ->
        loadMonth(context, month, zone, WeekPaging.FIRST_DAY) ?: return null
    }

    // The user's picks, then a brand colour for anything nobody coloured — computed per month rather
    // than over a merged map so a day's colours match the Month widget's for that day.
    val colorsByMonth: Map<YearMonth, Map<Long, Int>> = try {
        val picks = EventColorRepository(context).overrides.first()
        byMonth.mapValues { (_, monthEvents) ->
            BrandColorAssignment.forDates(monthEvents, picks, BRAND_PALETTE)
        }
    } catch (e: SecurityException) {
        emptyMap()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyMap()
    }

    // Read per load so a changed 12/24-hour setting shows on the next refresh.
    val is24Hour = DateFormat.is24HourFormat(context)
    val timeFormat = clockFormatter(is24Hour)
    val nowMillis = System.currentTimeMillis()

    return AgendaModel(
        today = from,
        is24Hour = is24Hour,
        days = dates.map { date ->
            val month = YearMonth.from(date)
            agendaDay(
                date = date,
                today = from,
                events = byMonth[month]?.get(date).orEmpty(),
                colors = colorsByMonth[month].orEmpty(),
                zone = zone,
                nowMillis = nowMillis,
                timeFormat = timeFormat,
            )
        },
    )
}

/** Shown when the first load fails, so the widget isn't left blank. */
private fun emptyAgenda(context: Context, today: LocalDate): AgendaModel = AgendaModel(
    today = today,
    is24Hour = DateFormat.is24HourFormat(context),
    days = agendaDates(today).map { AgendaDayModel(it, emptyList(), "Nothing scheduled") },
)

private fun buildAgendaItems(
    days: List<AgendaDayModel>,
    today: LocalDate,
    viewportDp: Float,
): List<AgendaItem> = buildList {
    for ((dayIndex, day) in days.withIndex()) {
        val baseId = dayIndex.toLong() * DAY_ID_STRIDE
        val isToday = day.date == today
        add(
            AgendaItem.Header(
                id = baseId,
                date = day.date,
                title = DayWidgetPaging.agendaDayHeader(day.date, today),
                isToday = isToday,
            ),
        )

        val rows: Int
        val message = day.emptyMessage
        if (message != null) {
            add(
                AgendaItem.Empty(
                    id = baseId + 1L,
                    date = day.date,
                    message = message,
                ),
            )
            rows = 1
        } else {
            for ((rowIndex, row) in day.rows.withIndex()) {
                add(
                    AgendaItem.Event(
                        id = baseId + rowIndex + 1L,
                        date = day.date,
                        row = row,
                    ),
                )
            }
            rows = day.rows.size
        }

        val fillerDp = DayWidgetPaging.fillerHeight(
            viewportDp = viewportDp,
            headerDp = DAY_HEADER_HEIGHT.value,
            rowDp = ROW_HEIGHT.value,
            rows = rows,
        )
        if (fillerDp > 0f) {
            add(
                AgendaItem.Filler(
                    id = baseId + FILLER_SLOT,
                    date = day.date,
                    heightDp = fillerDp,
                ),
            )
        }
    }
}

class TodayWidget : GlanceAppWidget() {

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
        // With the months cached, or on a launcher where each push costs seconds, the first frame is
        // complete. Otherwise the header and an empty body draw at once, like MonthWidget.
        val zone = ZoneId.systemDefault()
        val cached = agendaDates(LocalDate.now()).map { YearMonth.from(it) }.distinct()
            .all { MonthWidgetCache.peek(it, zone, WeekPaging.FIRST_DAY) != null }
        val seed = if (isSlowWidgetHost(context) || cached) loadAgenda(context, LocalDate.now()) else null

        // Only a complete frame from this session makes a record.
        if (appWidgetId != null) WidgetDrawn.forget(context, appWidgetId)
        // Created here so every size's composition shares them (SizeMode.Exact).
        val modelState = mutableStateOf(seed)
        val loadedGeneration = AtomicInteger(if (seed != null) seedGeneration else -1)

        provideContent {
            // The only data composition reads. Every recomposition is a full push; structural
            // equality means an unchanged reload doesn't recompose.
            var model by modelState
            // Glance 1.1.1's update/updateAll don't restart provideGlance while a session is alive,
            // so a refresh bumps the generation and the live session reloads itself (same as
            // MonthWidget). It is collected inside the effect, never read in composition: as an
            // effect key every bump would be a change to Compose, and Glance would push the whole
            // frame again even when the data is equal.
            LaunchedEffect(Unit) {
                // The collected value is the generation the data is loaded under, not the one current
                // when the load finishes.
                MonthWidgetCache.generation.collectLatest { loadingGeneration ->
                    if (loadedGeneration.get() == loadingGeneration && model != null) {
                        return@collectLatest
                    }
                    // Read here, so a session living past midnight moves on to the new day.
                    val today = LocalDate.now()
                    // A failed load keeps whatever this session already shows.
                    model = loadAgenda(context, today) ?: model ?: emptyAgenda(context, today)
                    loadedGeneration.set(loadingGeneration)
                }
            }

            TrackLiveSession(context, appWidgetId, loadedGeneration)

            // What this frame draws, kept so the next refresh can tell whether anything changed.
            LaunchedEffect(model) {
                val drawn = model
                if (appWidgetId != null) {
                    if (drawn == null) {
                        WidgetDrawn.forget(context, appWidgetId)
                    } else {
                        WidgetDrawn.recordOncePushed(
                            context,
                            appWidgetId,
                            drawn.fingerprint(WidgetDrawn.environment(context)),
                        )
                    }
                }
            }

            GlanceTheme {
                WidgetBody(
                    context = context,
                    today = model?.today ?: LocalDate.now(),
                    data = model,
                )
            }
        }
    }
}

@Composable
private fun WidgetBody(
    context: Context,
    today: LocalDate,
    data: AgendaModel?,
) {
    val viewportDp = LocalSize.current.height.value - 2 * CARD_PADDING.value - HEADER_HEIGHT.value - 6f

    // 3 children (limit 10): header, 6dp spacer, body.
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(GlanceTheme.colors.widgetBackground)
            // Ignored on API 29/30; the card is square there.
            .cornerRadius(CARD_RADIUS)
            .padding(CARD_PADDING),
    ) {
        Header(
            context = context,
            today = today,
        )
        Spacer(GlanceModifier.height(6.dp))

        if (data == null) {
            Box(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {}
        } else {
            val items = buildAgendaItems(
                days = data.days,
                today = today,
                viewportDp = viewportDp,
            )
            LazyColumn(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                // Multi-day events share an instanceId across days, so each item carries a composite
                // (dayIndex, slot) id unique across the whole 14-day list.
                items(items, itemId = { it.id }) { item ->
                    when (item) {
                        is AgendaItem.Header -> Box(
                            modifier = GlanceModifier
                                .fillMaxWidth()
                                .height(DAY_HEADER_HEIGHT)
                                .padding(bottom = 4.dp)
                                .clickable(actionStartActivity(WidgetLaunchIntents.openDay(context, item.date))),
                            contentAlignment = Alignment.BottomStart,
                        ) {
                            Text(
                                text = item.title,
                                maxLines = 1,
                                style = TextStyle(
                                    color = if (item.isToday) {
                                        GlanceTheme.colors.primary
                                    } else {
                                        GlanceTheme.colors.onSurfaceVariant
                                    },
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                            )
                        }
                        is AgendaItem.Event -> AgendaRow(
                            context = context,
                            shown = item.date,
                            row = item.row,
                            is24Hour = data.is24Hour,
                        )
                        is AgendaItem.Empty -> Box(
                            modifier = GlanceModifier
                                .fillMaxWidth()
                                .height(ROW_HEIGHT)
                                .clickable(actionStartActivity(WidgetLaunchIntents.openDay(context, item.date))),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                text = item.message,
                                style = TextStyle(
                                    color = GlanceTheme.colors.onSurfaceVariant,
                                    fontSize = 14.sp,
                                    fontFamily = FontFamily.SansSerif,
                                ),
                            )
                        }
                        is AgendaItem.Filler -> Box(
                            modifier = GlanceModifier
                                .fillMaxWidth()
                                .height(item.heightDp.dp)
                                .clickable(actionStartActivity(WidgetLaunchIntents.openDay(context, item.date))),
                        ) {}
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(
    context: Context,
    today: LocalDate,
) {
    // 2 children (limit 10): title and "+" button.
    Row(
        modifier = GlanceModifier.fillMaxWidth().height(HEADER_HEIGHT),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Agenda",
            maxLines = 1,
            style = TextStyle(
                color = GlanceTheme.colors.onSurfaceVariant,
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
            ),
            modifier = GlanceModifier
                .defaultWeight()
                .clickable(actionStartActivity(WidgetLaunchIntents.openDay(context, today))),
        )
        Box(
            modifier = GlanceModifier
                .width(28.dp)
                .height(24.dp)
                .clickable(actionStartActivity(WidgetLaunchIntents.addEvent(context, today))),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_add),
                contentDescription = "Add event",
                modifier = GlanceModifier.size(20.dp),
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
            )
        }
    }
}

@Composable
private fun AgendaRow(
    context: Context,
    shown: LocalDate,
    row: AgendaRowModel,
    is24Hour: Boolean,
) {
    // 5 children (limit 10): colour bar, spacer, time column, spacer, title.
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .height(ROW_HEIGHT)
            .clickable(actionStartActivity(WidgetLaunchIntents.dayAgenda(context, shown))),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = GlanceModifier
                .width(3.dp)
                .height(32.dp)
                .background(Color(row.argb))
                .cornerRadius(2.dp),
        ) {}
        Spacer(GlanceModifier.width(8.dp))
        // 1 child (all-day) or 2 children (timed); limit 10.
        Column(modifier = GlanceModifier.width(if (is24Hour) 40.dp else 64.dp)) {
            if (row.startText == null || row.endText == null) {
                Text(
                    text = "All day",
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.SansSerif,
                    ),
                )
            } else {
                Text(
                    text = row.startText,
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.SansSerif,
                    ),
                )
                Text(
                    text = row.endText,
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.SansSerif,
                    ),
                )
            }
        }
        Spacer(GlanceModifier.width(8.dp))
        Text(
            text = row.title,
            modifier = GlanceModifier.defaultWeight(),
            maxLines = 1,
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontSize = 13.sp,
                fontFamily = FontFamily.SansSerif,
            ),
        )
    }
}

class TodayWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TodayWidget()
}
