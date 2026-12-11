package dev.yoom.simplify.wide.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.calendar.BandLanes
import dev.yoom.simplify.core.calendar.EventText
import dev.yoom.simplify.core.calendar.TimedLayout
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.LocalShowsPatterns
import dev.yoom.simplify.ui.Mark
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.longDay
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.ui.tint
import dev.yoom.simplify.wide.WideModel
import dev.yoom.simplify.wide.event.EventAnchor
import dev.yoom.simplify.wide.event.eventAnchor
import dev.yoom.simplify.wide.event.newEvent
import dev.yoom.simplify.wide.event.openEvent
import java.time.Duration
import java.time.Instant

/** Swift's `WeekGrid` sizes. */
private object WeekMetrics {
    val hourHeight = 44.dp
    /** Room for the hour labels left of the days; the bands strip says 종일 there. */
    val gutter = 56.dp
    val laneHeight = 20.dp
    /** Band rows shown before the last one turns into "+N개". */
    const val MAX_LANES = 4
    /** The shortest a block is drawn, so a 10-minute event still fits its title. */
    val minBlockHeight = 20.dp
    /** The ink bar over today's head, as on today's cell in the month. */
    val todayBar = 3.dp
}

private fun isWeekend(day: Instant, calendar: SimplifyCalendar) = SimplifyCalendar.weekday(calendar.date(day)).let { it == 1 || it == 7 }

/** How far down [day]'s grid [date] sits, by the clock, so the hours stay on their rows on days the clocks change. */
private fun y(date: Instant, day: Instant, calendar: SimplifyCalendar): Dp {
    if (date >= calendar.addDays(day, 1)) return WeekMetrics.hourHeight * 24
    if (date <= day) return 0.dp
    val t = calendar.zoned(date).toLocalTime().toSecondOfDay()
    return WeekMetrics.hourHeight * (t / 3600f)
}

/**
 * The chosen day's week on the paper (Swift's `WeekGrid`): day heads, a strip of all-day and multi-day bands under
 * an ink spine, then the hours of each day from midnight to midnight, scrolled to about now when it opens.
 */
@Composable
fun WeekGrid(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    val c = Ink.colors
    val days = wide.shownWeek.days
    val marks = rememberDiaryMarks(app)
    fun onSelect(day: Instant) {
        if (wide.isModalOpen) return
        if (wide.isSelected(day) && wide.isPanelHidden) wide.isPanelHidden = false
        wide.select(day)
    }
    Column(modifier.fillMaxSize().padding(start = Metrics.spaceXxl, end = Metrics.spaceXxl, bottom = Metrics.spaceXxl)) {
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(WeekMetrics.gutter))
            days.forEach { day -> DayHead(app, wide, day, marks, { onSelect(it) }, Modifier.weight(1f)) }
        }
        Box(Modifier.fillMaxWidth().height(Metrics.line).background(c.shade))
        BandStrip(app, wide, days)
        // The one heavy rule of the grid, as under the month's weekday row.
        Box(Modifier.fillMaxWidth().height(Metrics.lineSpine).background(c.ink))
        HourGrid(app, wide, days, { onSelect(it) }, Modifier.weight(1f))
    }
}

/** A day's number and weekday over its column: today bold under an ink bar, the chosen day boxed in ink below it. */
@Composable
private fun DayHead(app: PhoneApp, wide: WideModel, day: Instant, marks: DiaryMarks, onSelect: (Instant) -> Unit, modifier: Modifier) {
    val c = Ink.colors
    val calendar = wide.calendar
    val isToday = wide.isToday(day)
    val isSelected = wide.isSelected(day)
    val red = wide.isRedDay(day) || day in app.calendars.holidayDays
    val hasMemo = marks.hasMemo(day, calendar)
    val todoCount = marks.todoCount(day, calendar)
    val count = app.calendars.slots[day]?.size ?: 0
    val number = "${calendar.date(day).dayOfMonth}"
    val weekdayName = SimplifyCalendar.weekdayName(SimplifyCalendar.weekday(calendar.date(day)))
    BoxWithConstraints(
        modifier.background(if (isWeekend(day, calendar)) c.raised else Color.Transparent)
            .drawWithContent {
                drawContent()
                val line = Metrics.line.toPx()
                val bar = WeekMetrics.todayBar.toPx()
                // Sides and bottom only, under today's bar, like the month's chosen cell.
                if (isSelected) {
                    drawRect(c.ink, Offset(0f, bar), Size(line, size.height - bar))
                    drawRect(c.ink, Offset(size.width - line, bar), Size(line, size.height - bar))
                    drawRect(c.ink, Offset(0f, size.height - line), Size(size.width, line))
                }
                if (isToday) drawRect(c.ink, Offset.Zero, Size(size.width, bar))
            }
            .plainClick { onSelect(day) }
            // A new event's popover (double tap in the column) points at the day's head.
            .eventAnchor(EventAnchor.cell(day))
            .semantics(mergeDescendants = true) {
                contentDescription = listOfNotNull(longDay(day, calendar), if (isToday) "오늘" else null, if (count > 0) "일정 ${count}개" else null,
                    if (hasMemo) "메모 있음" else null, if (todoCount > 0) "남은 할 일 ${todoCount}개" else null).joinToString(", ")
                selected = isSelected
            },
    ) {
        // In a narrow column the weekday gives way first, then the pencil, so ✓N never spills into the next day.
        val measurer = rememberTextMeasurer()
        val dateStyle = TextStyleToken.date.style.copy(fontWeight = if (isToday) FontWeight.W700 else FontWeight.W600)
        val (showsWeekday, showsMemo) = with(LocalDensity.current) {
            fun width(text: String, style: androidx.compose.ui.text.TextStyle) = measurer.measure(text, style).size.width.toDp()
            val base = Metrics.spaceM + width(number, dateStyle) +
                (if (todoCount > 0) Metrics.spaceM + Metrics.spaceS * 2 + 9.dp + 2.dp + width("$todoCount", TextStyleToken.meta.style) else 0.dp)
            val memo = if (hasMemo) Metrics.spaceS + 11.dp else 0.dp
            val weekday = Metrics.spaceS + width(weekdayName, TextStyleToken.meta.style)
            (maxWidth >= base + memo + weekday) to (maxWidth >= base + memo)
        }
        Row(
            Modifier.fillMaxWidth().padding(start = Metrics.spaceM, end = if (todoCount > 0) Metrics.spaceM else 0.dp, top = Metrics.spaceS, bottom = Metrics.spaceM),
            horizontalArrangement = Arrangement.spacedBy(Metrics.spaceS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(number, style = dateStyle, color = if (red) c.holiday else c.ink, maxLines = 1, softWrap = false)
            if (showsWeekday) Text(weekdayName, style = TextStyleToken.meta.style, color = c.inkSoft, maxLines = 1, softWrap = false)
            if (hasMemo && showsMemo) MemoMark()
            if (todoCount > 0) {
                Spacer(Modifier.weight(1f))
                TodoCount(todoCount)
            }
        }
    }
}

/** All-day and multi-day events as bands across the days they cover, each on its row for the week; past four rows the fourth says how many more each day has. */
@Composable
private fun BandStrip(app: PhoneApp, wide: WideModel, days: List<Instant>) {
    val c = Ink.colors
    val calendars = app.calendars
    val calendar = wide.calendar
    val weekSlots = days.map { calendars.slots[it].orEmpty() }
    val lanes = remember(weekSlots, calendar) { BandLanes(weekSlots.flatten().map { it.occurrence }.distinctBy { it.id }, days, calendar) }
    val placements = lanes.placements
    val rowCount = maxOf(1, lanes.count)
    val overflows = rowCount > WeekMetrics.MAX_LANES
    val shownRows = minOf(rowCount, WeekMetrics.MAX_LANES)
    val bandRows = if (overflows) WeekMetrics.MAX_LANES - 1 else shownRows
    val lane = WeekMetrics.laneHeight
    Row(Modifier.fillMaxWidth().height(lane * shownRows + 8.dp)) {
        Text("종일", Modifier.width(WeekMetrics.gutter - Metrics.spaceM).height(lane).padding(top = 3.dp), style = TextStyleToken.meta.style.copy(textAlign = TextAlign.End),
            color = c.inkSoft)
        Spacer(Modifier.width(Metrics.spaceM))
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
            val width = maxWidth / days.size
            Row(Modifier.fillMaxSize()) {
                days.forEach { day ->
                    Box(Modifier.weight(1f).fillMaxHeight().background(if (isWeekend(day, calendar)) c.raised else Color.Transparent)
                        .drawBehind { drawRect(c.shade, size = Size(Metrics.line.toPx(), size.height)) })
                }
            }
            placements.filter { it.lane < bandRows }.forEach { placement ->
                val occurrence = placement.occurrence
                val continuesStart = occurrence.start < days[placement.firstDay]
                val continuesEnd = occurrence.end > calendar.addDays(days[placement.lastDay], 1)
                val leading = width * placement.firstDay + if (continuesStart) 0.dp else 3.dp
                val trailing = width * (placement.lastDay + 1) - if (continuesEnd) 0.dp else 3.dp
                val covered = days.subList(placement.firstDay, placement.lastDay + 1)
                val source = calendars.sources[occurrence.sourceID]
                Box(
                    Modifier.offset(leading, 4.dp + lane * placement.lane).size(trailing - leading, lane - 3.dp)
                        .unsentOutline(calendars.isUnsent(occurrence))
                        // Keys name the day too, so the band answers to each day it covers.
                        .eventAnchor(*covered.map { EventAnchor.row(occurrence.id, it, EventAnchor.Place.WEEK_GRID) }.toTypedArray()),
                ) {
                    WeekBand(occurrence, source, continuesStart, continuesEnd, wide.selectedEventID == occurrence.id)
                    // One tap target per day, so a tap picks the day under it, as in the month.
                    Row(Modifier.fillMaxSize()) {
                        covered.forEach { day ->
                            val anchor = EventAnchor.row(occurrence.id, day, EventAnchor.Place.WEEK_GRID)
                            Box(Modifier.weight(1f).fillMaxHeight().plainClick { wide.openEvent(occurrence, day, anchor, calendars) }
                                .semantics { if (day != covered.first()) invisibleToUser() else contentDescription = occurrence.title })
                        }
                    }
                }
            }
            if (overflows) {
                days.indices.forEach { index ->
                    val more = placements.count { it.lane >= bandRows && it.firstDay <= index && it.lastDay >= index }
                    if (more > 0) {
                        Box(Modifier.offset(width * index + Metrics.spaceM, 4.dp + lane * bandRows).height(lane - 3.dp), contentAlignment = Alignment.CenterStart) {
                            Text("+${more}개", style = TextStyleToken.meta.style, color = c.inkSoft)
                        }
                    }
                }
            }
        }
    }
}

/** One band in the strip, drawn like the month's: tinted, with a coloured cap where it starts; holidays are red words. */
@Composable
private fun WeekBand(
    occurrence: dev.yoom.simplify.core.calendar.EventOccurrence, source: dev.yoom.simplify.phone.calendar.CalendarController.Source?,
    continuesStart: Boolean, continuesEnd: Boolean, isSelected: Boolean,
) {
    val c = Ink.colors
    val look = look(source)
    val color = if (isSelected) c.onInk else titleColor(occurrence, source, c)
    val style = TextStyleToken.small.style.ledger(occurrence.isCompleted)
    @Composable fun title() = Text(occurrence.title, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (source?.isHoliday == true) {
        Box(Modifier.fillMaxSize().background(if (isSelected) c.selection else Color.Transparent).padding(horizontal = Metrics.spaceS),
            contentAlignment = Alignment.CenterStart) { title() }
        return
    }
    val patterns = LocalShowsPatterns.current
    // With patterns on, the band starts with its calendar's shape in place of the colour cap.
    val capped = !continuesStart && !patterns
    Row(
        Modifier.fillMaxSize().background(if (isSelected) c.selection else look.tint)
            .drawWithContent {
                drawContent()
                if (capped) {
                    drawRect(look.ink(c), size = Size(6.dp.toPx(), size.height))
                    drawRect(c.ink, Offset(6.dp.toPx() - Metrics.line.toPx(), 0f), Size(Metrics.line.toPx(), size.height))
                }
                bandOutline(c.ink, continuesStart, continuesEnd)
            }
            .padding(start = if (capped) Metrics.spaceL else Metrics.spaceS, end = Metrics.spaceXs),
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (patterns && !continuesStart) Mark(if (isSelected) c.onInk else look.ink, size = 9.dp, shape = look.shape)
        title()
    }
}

/**
 * Hour labels and the seven day columns. When the grid first opens it is scrolled so now sits a quarter of the way
 * down if the week holds today, and to 8 AM otherwise; turning weeks keeps the scroll.
 */
@Composable
private fun HourGrid(app: PhoneApp, wide: WideModel, days: List<Instant>, onSelect: (Instant) -> Unit, modifier: Modifier) {
    val calendar = wide.calendar
    val calendars = app.calendars
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val now = rememberNow()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val viewHeight = maxHeight
        val full = WeekMetrics.hourHeight * 24
        fun px(dp: Dp) = with(density) { dp.roundToPx() }
        fun clamp(y: Dp) = px(y.coerceIn(0.dp, (full - viewHeight).coerceAtLeast(0.dp)))
        var didScroll by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            if (didScroll) return@LaunchedEffect
            didScroll = true
            val today = calendar.startOfDay(Instant.now())
            scroll.scrollTo(clamp(if (today in days) y(Instant.now(), today, calendar) - viewHeight / 4 else WeekMetrics.hourHeight * 8))
        }
        // The event popover points at the picked event, so it has to be on screen.
        LaunchedEffect(wide.selectedEventID) {
            val id = wide.selectedEventID ?: return@LaunchedEffect
            val day = wide.selectedDay
            val block = TimedLayout.blocks(calendars.slots[day].orEmpty().map { it.occurrence }, day, calendar).firstOrNull { it.occurrence.id == id }
                ?: return@LaunchedEffect
            val top = px(y(block.start, day, calendar))
            val bottom = maxOf(top + px(WeekMetrics.minBlockHeight), px(y(block.end, day, calendar)))
            if (top < scroll.value || bottom > scroll.value + px(viewHeight)) scroll.animateScrollTo(clamp(y(block.start, day, calendar) - viewHeight / 4))
        }
        Row(Modifier.fillMaxWidth().verticalScroll(scroll).height(full)) {
            HourLabels()
            days.forEach { day ->
                DayColumn(app, wide, day, now, Modifier.weight(1f).fillMaxHeight()
                    // A double tap on the empty part of a day starts a new event there, as in the month.
                    .dayTaps({ onSelect(day) }) { wide.newEvent(day, calendars) })
            }
        }
    }
}

@Composable
private fun HourLabels() {
    val c = Ink.colors
    val meta = TextStyleToken.meta
    Box(Modifier.width(WeekMetrics.gutter).fillMaxHeight().semantics { invisibleToUser() }) {
        (1 until 24).forEach { hour ->
            Text(
                if (hour < 12) "오전 ${hour}시" else if (hour == 12) "오후 12시" else "오후 ${hour - 12}시",
                Modifier.offset(y = WeekMetrics.hourHeight * hour - (meta.lineHeight / 2).dp).fillMaxWidth().height(meta.lineHeight.dp).padding(end = Metrics.spaceM),
                style = meta.style.copy(textAlign = TextAlign.End), color = c.inkSoft, maxLines = 1, softWrap = false,
            )
        }
    }
}

/** A day's hours: a hairline every hour, the day's timed events as blocks, and the current time. Weekends sit on the raised tone. */
@Composable
private fun DayColumn(app: PhoneApp, wide: WideModel, day: Instant, now: Instant, modifier: Modifier) {
    val c = Ink.colors
    val calendars = app.calendars
    val calendar = wide.calendar
    val isToday = wide.isToday(day)
    val ground = if (isWeekend(day, calendar)) c.raised else c.paper
    val hour = WeekMetrics.hourHeight
    val blocks = TimedLayout.blocks(calendars.slots[day].orEmpty().map { it.occurrence }, day, calendar,
        Duration.ofSeconds((WeekMetrics.minBlockHeight / hour * 3600).toLong()))
    val nowY = y(now, if (isToday) day else calendar.startOfDay(now), calendar)
    BoxWithConstraints(
        modifier.background(ground).clipToBounds()
            .drawBehind {
                val line = Metrics.line.toPx()
                for (h in 1 until 24) {
                    val y = (hour * h).toPx()
                    drawLine(c.shade, Offset(0f, y), Offset(size.width, y), line)
                }
                // Only today's line runs over the blocks; the other days' faint line stays under them.
                if (!isToday) drawLine(c.inkFaint, Offset(0f, nowY.toPx()), Offset(size.width, nowY.toPx()), line,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())))
                drawRect(c.shade, size = Size(line, size.height))
            }
            .drawWithContent {
                drawContent()
                if (isToday) nowLine(c.now, nowY.toPx())
            },
    ) {
        val width = maxWidth - 4.dp
        blocks.forEach { block ->
            val top = y(block.start, day, calendar)
            val height = maxOf(WeekMetrics.minBlockHeight, y(block.end, day, calendar) - top - 2.dp)
            val columnWidth = width / block.columns
            val gap = if (block.column < block.columns - 1) 2.dp else 0.dp
            val anchor = EventAnchor.row(block.occurrence.id, day, EventAnchor.Place.WEEK_GRID)
            TimeBlock(
                block, wide, height, columnWidth - gap,
                Modifier.offset(2.dp + columnWidth * block.column, minOf(top, hour * 24 - height)).size(columnWidth - gap, height)
                    .unsentOutline(calendars.isUnsent(block.occurrence))
                    .eventAnchor(anchor)
                    .plainClick { wide.openEvent(block.occurrence, day, anchor, calendars) },
                app,
            )
        }
    }
}

/** Today's time: a solid line with a dot at its start. */
private fun DrawScope.nowLine(color: Color, y: Float) {
    drawLine(color, Offset(0f, y), Offset(size.width, y), Metrics.lineBox.toPx())
    drawCircle(color, 3.5.dp.toPx(), Offset(0f, y))
}

/** A timed event on the grid: tinted with a coloured edge and an ink outline, its title and, when there is room, its start time. */
@Composable
private fun TimeBlock(block: TimedLayout.Block, wide: WideModel, height: Dp, width: Dp, modifier: Modifier, app: PhoneApp) {
    val c = Ink.colors
    val occurrence = block.occurrence
    val source = app.calendars.sources[occurrence.sourceID]
    val look = look(source)
    val isSelected = wide.selectedEventID == occurrence.id
    val color = if (isSelected) c.onInk else titleColor(occurrence, source, c)
    val time = EventText.clock(occurrence.start, wide.calendar)
    // Side by side in a narrow column, a block tall enough gets a second title line in place of the time.
    val narrow = width < 70.dp
    Column(
        modifier.background(if (isSelected) c.selection else look.tint)
            .drawWithContent {
                drawContent()
                val line = Metrics.line.toPx()
                drawRect(look.ink(c), size = Size(4.dp.toPx(), size.height))
                drawRect(c.ink, Offset(4.dp.toPx() - line, 0f), Size(line, size.height))
                drawRect(c.ink, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), style = androidx.compose.ui.graphics.drawscope.Stroke(line))
            }
            .clipToBounds()
            .padding(start = Metrics.spaceM, end = Metrics.spaceXs, top = Metrics.spaceXxs, bottom = Metrics.spaceXxs)
            .semantics(mergeDescendants = true) { contentDescription = "$time, ${occurrence.title}" + (source?.let { ", ${it.name}" } ?: "") },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXs), verticalAlignment = Alignment.CenterVertically) {
            if (LocalShowsPatterns.current) Mark(if (isSelected) c.onInk else look.ink, size = 8.dp, shape = look.shape)
            Text(occurrence.title, style = (if (narrow) TextStyleToken.cell else TextStyleToken.small).style.copy(fontWeight = FontWeight.W600).ledger(occurrence.isCompleted),
                color = color, maxLines = if (narrow && height >= 32.dp) 2 else 1, overflow = TextOverflow.Ellipsis)
        }
        if (height >= 32.dp && !narrow) {
            Text(time, style = TextStyleToken.meta.style, color = if (isSelected) c.onInk else c.inkSoft, maxLines = 1, softWrap = false)
        }
    }
}
