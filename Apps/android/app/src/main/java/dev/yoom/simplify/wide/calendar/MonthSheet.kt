package dev.yoom.simplify.wide.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.calendar.BandLanes
import dev.yoom.simplify.core.calendar.CalendarLook
import dev.yoom.simplify.core.calendar.EventText
import dev.yoom.simplify.core.calendar.OccurrenceBuilder
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.calendar.CalendarController
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.LocalShowsPatterns
import dev.yoom.simplify.ui.Mark
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.fixedSp
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.longDay
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.ui.system
import dev.yoom.simplify.ui.tint
import dev.yoom.simplify.wide.WideModel
import dev.yoom.simplify.wide.event.EventAnchor
import dev.yoom.simplify.wide.event.eventAnchor
import dev.yoom.simplify.wide.event.newEvent
import dev.yoom.simplify.wide.event.openEvent
import java.time.Instant
import kotlin.math.floor

/** Swift's `MonthSheet` sizes: the wide screen's narrowest width is made of them. */
object MonthSheetMetrics {
    /** Smallest day cell; with six rows this sets the sheet's minimum size. */
    val minCellWidth = 64.dp
    val minCellHeight = 72.dp
    /** Left and right of the grid, inside the paper. */
    val sheetPadding = Metrics.spaceXxl
    /** Below this a cell leaves out start times, so titles still show. */
    val timedCellWidth = 96.dp
    /** Below this a cell shows its timed events as a row of colour marks and its bands without titles. */
    val dotCellWidth = 68.dp
    /** Where a date number starts inside its cell; the weekday labels share the same edge. */
    val dateInset = PaddingValues(start = Metrics.spaceM, top = Metrics.spaceXs, end = Metrics.spaceM, bottom = Metrics.spaceXs)
    val weekdayRow = 24.dp
}

/**
 * The month as a ledger on the paper (Swift's `MonthSheet`), from the calendar's first weekday: an ink rule under
 * each week and no column lines; weekends sit a step off the paper.
 */
@Composable
fun MonthSheet(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    val c = Ink.colors
    val calendars = app.calendars
    val grid = wide.grid
    val marks = rememberDiaryMarks(app)
    Column(modifier.fillMaxSize().padding(start = MonthSheetMetrics.sheetPadding, end = MonthSheetMetrics.sheetPadding, bottom = Metrics.spaceXxl)) {
        Row(Modifier.fillMaxWidth().height(MonthSheetMetrics.weekdayRow), verticalAlignment = Alignment.CenterVertically) {
            wide.calendar.weekdaysInOrder.forEach { weekday ->
                Text(SimplifyCalendar.weekdayName(weekday), Modifier.weight(1f).padding(start = Metrics.spaceM),
                    style = TextStyleToken.meta.style.copy(fontWeight = FontWeight.W600), color = if (weekday == 1) c.holiday else c.inkSoft)
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val width = maxWidth / 7
            val height = maxHeight / grid.weeks.size
            Column(
                Modifier.fillMaxSize().drawWithContent {
                    drawContent()
                    // The rule under each week, and the heavy one over the first.
                    val line = Metrics.line.toPx()
                    val rows = grid.weeks.size
                    for (r in 1..rows) {
                        val y = size.height * r / rows - line / 2
                        drawLine(c.ink, Offset(0f, y), Offset(size.width, y), line)
                    }
                    drawRect(c.ink, Offset.Zero, Size(size.width, Metrics.lineSpine.toPx()))
                },
            ) {
                grid.weeks.forEach { week ->
                    val weekSlots = week.map { calendars.slots[it].orEmpty() }
                    val lanes = remember(weekSlots, wide.calendar) {
                        BandLanes(weekSlots.flatten().map { it.occurrence }.distinctBy { it.id }, week, wide.calendar)
                    }
                    Row(Modifier.fillMaxWidth().height(height)) {
                        week.forEachIndexed { index, day ->
                            DayCell(
                                app, wide, day, grid.isInMonth(day), weekSlots[index], lanes, marks.hasMemo(day, wide.calendar),
                                marks.todoCount(day, wide.calendar), width, height,
                                showsTimes = wide.showsCellTimes && width >= MonthSheetMetrics.timedCellWidth,
                                marksOnly = width < MonthSheetMetrics.dotCellWidth,
                                modifier = Modifier.weight(1f).fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayCell(
    app: PhoneApp, wide: WideModel, day: Instant, inMonth: Boolean, slots: List<OccurrenceBuilder.Slot>, lanes: BandLanes,
    hasMemo: Boolean, todoCount: Int, width: Dp, height: Dp, showsTimes: Boolean, marksOnly: Boolean, modifier: Modifier,
) {
    val c = Ink.colors
    val calendars = app.calendars
    val calendar = wide.calendar
    val textSize = wide.cellTextSize
    val isToday = wide.isToday(day)
    val isSelected = wide.isSelected(day)
    val isHoliday = day in calendars.holidayDays
    val weekday = SimplifyCalendar.weekday(calendar.date(day))
    val dropping = remember { mutableStateOf(false) }
    fun isLined(slot: OccurrenceBuilder.Slot) = slot.occurrence.isBand || calendars.sources[slot.occurrence.sourceID]?.isHoliday == true

    // As many rows as the cell fits, empty band rows included; when some are left over, the last row says how many
    // events (not empty rows) did not fit. A narrow cell's marks take one row.
    var rows: List<OccurrenceBuilder.Slot?> = lanes.rows(slots)
    val firstMarked = if (marksOnly) slots.firstOrNull { !isLined(it) } else null
    if (firstMarked != null) rows = rows.filter { slot -> slot == null || isLined(slot) || slot.occurrence.id == firstMarked.occurrence.id }
    val space = height.value - 4f - 4f - 24f - 2f
    val fits = maxOf(1, floor(space / textSize.rowHeight).toInt())
    val (shown, hidden) = if (rows.size <= fits) rows to 0 else {
        // A cut-off row of marks stands for every event in it.
        val marked = if (marksOnly) slots.count { !isLined(it) } else 1
        rows.take(fits - 1) to rows.drop(fits - 1).sumOf { slot -> if (slot == null) 0 else if (marksOnly && !isLined(slot)) marked else 1 }
    }

    val label = listOfNotNull(
        longDay(day, calendar), if (isToday) "오늘" else null, if (slots.isNotEmpty()) "일정 ${slots.size}개" else null,
        if (hasMemo) "메모 있음" else null, if (todoCount > 0) "남은 할 일 ${todoCount}개" else null,
    ).joinToString(", ")
    fun onSelect() {
        if (wide.isModalOpen) return
        // Tapping the chosen day again opens a folded panel.
        if (wide.isSelected(day) && wide.isPanelHidden) wide.isPanelHidden = false
        wide.select(day)
    }

    Box(
        modifier.background(if (weekday == 1 || weekday == 7) c.raised else c.paper).clipToBounds()
            .drawBehind {
                val line = Metrics.line.toPx()
                when {
                    dropping.value -> {
                        val inset = Metrics.spaceXs.toPx() + line / 2
                        drawRect(c.ink, Offset(inset, inset), Size(size.width - inset * 2, size.height - inset * 2), style = Stroke(line))
                    }
                    // Ink sides that meet the week rules above and below.
                    isSelected -> {
                        val h = line / 2
                        drawLine(c.ink, Offset(h, 0f), Offset(h, size.height - h), line)
                        drawLine(c.ink, Offset(h, size.height - h), Offset(size.width - h, size.height - h), line)
                        drawLine(c.ink, Offset(size.width - h, size.height - h), Offset(size.width - h, 0f), line)
                    }
                }
            }
            .dayTaps({ onSelect() }) { wide.newEvent(day, calendars) }
            .takesEvent(day, dropping, app, wide)
            .eventAnchor(EventAnchor.cell(day))
            .semantics {
                contentDescription = label
                role = Role.Button
                selected = isSelected
                onClick { onSelect(); true }
            },
    ) {
        Column(Modifier.fillMaxSize().padding(MonthSheetMetrics.dateInset), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            DateLine(calendar.date(day).dayOfMonth, isToday, hasMemo, todoCount, width,
                if (!inMonth) c.inkFaint else if (wide.isRedDay(day) || isHoliday) c.holiday else c.ink)
            shown.forEach { slot -> key(slot?.occurrence?.id, day) {
                if (marksOnly && slot != null && !isLined(slot)) {
                    MarkRow(app, wide, day, slots.filter { !isLined(it) }, inMonth)
                } else if (slot != null) {
                    val anchor = EventAnchor.row(slot.occurrence.id, day, EventAnchor.Place.MONTH)
                    val source = calendars.sources[slot.occurrence.sourceID]
                    EventRow(
                        slot, source, textSize,
                        time = if (showsTimes && !slot.occurrence.isBand) EventText.shortClock(slot.occurrence.start, calendar) else null,
                        // A band repeats its title at the start of each row of the grid; a cell too narrow for words
                        // keeps the band's colour only.
                        showsTitle = (!slot.continuesFromPrevious || weekday == calendar.firstWeekday) && (!marksOnly || source?.isHoliday == true),
                        isSelected = wide.selectedEventID == slot.occurrence.id,
                        modifier = Modifier.unsentOutline(calendars.isUnsent(slot.occurrence))
                            // Days of the next or last month step back with their date.
                            .alpha(if (inMonth) 1f else Metrics.opacityOutOfMonth)
                            .eventAnchor(anchor)
                            .plainClick { wide.openEvent(slot.occurrence, day, anchor, calendars) }
                            // Inside the tap, so the long press that lifts the row reaches it first.
                            .movesEvent(slot.occurrence, day, calendars),
                    )
                } else {
                    // A row kept for a band that runs on other days of the week.
                    Spacer(Modifier.height((textSize.rowHeight - 2).dp))
                }
            } }
            if (hidden > 0) {
                Text("+${hidden}개 더", Modifier.padding(start = (textSize.markSize + 4).dp),
                    style = system(0f, FontWeight.W500).copy(fontSize = fixedSp(textSize.points)), color = c.inkSoft, maxLines = 1, softWrap = false)
            }
        }
        // Today: a 3 dp ink bar just under the rule above the cell, so it still shows below the heavy rule over the first week.
        if (isToday) Box(Modifier.padding(top = Metrics.lineSpine).fillMaxWidth().height(3.dp).background(c.ink))
    }
}

/**
 * The number, a pencil when the day has a memo, and ✓N at the trailing edge. The number is never broken; in a
 * cell too narrow for all three the pencil gives way first, then ✓N (Swift's `ViewThatFits`).
 */
@Composable
private fun DateLine(number: Int, isToday: Boolean, hasMemo: Boolean, todoCount: Int, cellWidth: Dp, color: androidx.compose.ui.graphics.Color) {
    val measurer = rememberTextMeasurer()
    val dateStyle = TextStyleToken.date.style.copy(fontWeight = if (isToday) FontWeight.W700 else FontWeight.W600)
    val room = cellWidth - Metrics.spaceM * 2
    with(androidx.compose.ui.platform.LocalDensity.current) {
        val numberWidth = measurer.measure("$number", dateStyle).size.width.toDp()
        val todoWidth = if (todoCount > 0) Metrics.spaceXs + 9.dp + 2.dp + measurer.measure("$todoCount", TextStyleToken.meta.style).size.width.toDp() else 0.dp
        val memoWidth = Metrics.spaceXs + 11.dp
        val showsTodo = todoCount > 0 && numberWidth + todoWidth <= room
        val showsMemo = hasMemo && numberWidth + memoWidth + (if (showsTodo) todoWidth else 0.dp) <= room
        Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXs), verticalAlignment = Alignment.CenterVertically) {
            Text("$number", style = dateStyle, color = color, maxLines = 1, softWrap = false)
            if (showsMemo) MemoMark()
            if (showsTodo) {
                Spacer(Modifier.weight(1f))
                TodoCount(todoCount)
            }
        }
    }
}

/** A narrow cell's timed events as marks side by side; each still opens its event. The rest are cut off rather than widening the day. */
@Composable
private fun MarkRow(app: PhoneApp, wide: WideModel, day: Instant, slots: List<OccurrenceBuilder.Slot>, inMonth: Boolean) {
    val c = Ink.colors
    val calendars = app.calendars
    val size = wide.cellTextSize
    Row(Modifier.fillMaxWidth().height((size.rowHeight - 2).dp).clipToBounds(), horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXxs),
        verticalAlignment = Alignment.CenterVertically) {
        slots.forEach { slot -> key(slot.occurrence.id, day) {
            val anchor = EventAnchor.row(slot.occurrence.id, day, EventAnchor.Place.MONTH)
            val look = look(calendars.sources[slot.occurrence.sourceID])
            Box(
                Modifier.background(if (wide.selectedEventID == slot.occurrence.id) c.selection else androidx.compose.ui.graphics.Color.Transparent)
                    .padding(1.dp).alpha(if (inMonth) 1f else Metrics.opacityOutOfMonth)
                    .eventAnchor(anchor)
                    .plainClick { wide.openEvent(slot.occurrence, day, anchor, calendars) }
                    .movesEvent(slot.occurrence, day, calendars)
                    .semantics { contentDescription = slot.occurrence.title },
            ) { Mark(look.ink, size = size.markSize.dp, shape = look.shape) }
        } }
    }
}

internal fun look(source: CalendarController.Source?): CalendarLook = source?.look ?: CalendarLook(Palette.GREY)

/**
 * One event inside a day cell (Swift's `EventRow`): a band for all-day and multi-day events, a coloured mark,
 * start time and title for timed ones, red text for public holidays.
 */
@Composable
private fun EventRow(
    slot: OccurrenceBuilder.Slot, source: CalendarController.Source?, textSize: WideModel.CellTextSize, time: String?,
    showsTitle: Boolean, isSelected: Boolean, modifier: Modifier,
) {
    val c = Ink.colors
    val look = look(source)
    val color = if (isSelected) c.onInk else titleColor(slot.occurrence, source, c)
    val style = system(0f).copy(fontSize = fixedSp(textSize.points)).ledger(slot.occurrence.isCompleted)
    val rowHeight = (textSize.rowHeight - 2).dp
    @Composable fun title(m: Modifier = Modifier) = Text(slot.occurrence.title, m, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    // The picked event is filled with ink a little past its words.
    val picked = if (!isSelected) Modifier else Modifier.drawBehind { val o = 2.dp.toPx(); drawRect(c.selection, Offset(-o, 0f), Size(size.width + o * 2, size.height)) }
    when {
        source?.isHoliday == true -> Box(modifier.height(rowHeight).then(picked), contentAlignment = Alignment.CenterStart) { title() }
        slot.occurrence.isBand -> {
            val patterns = LocalShowsPatterns.current
            val starts = !slot.continuesFromPrevious
            // With patterns on, the band starts with its calendar's shape in place of the colour cap.
            val capped = starts && !patterns
            Box(
                modifier
                    // Run to the cell edges where the band continues.
                    .bleed(if (starts) Metrics.spaceXs else Metrics.spaceM, if (slot.continuesToNext) Metrics.spaceM else 0.dp)
                    .fillMaxWidth().heightIn(min = rowHeight).background(if (isSelected) c.ink else look.tint)
                    .drawWithContent {
                        drawContent()
                        if (capped) {
                            drawRect(look.ink(c), size = Size(6.dp.toPx(), size.height))
                            drawRect(c.ink, Offset(6.dp.toPx() - Metrics.line.toPx(), 0f), Size(Metrics.line.toPx(), size.height))
                        }
                        // Outline only the band's own ends, so it reads as one band across cells.
                        bandOutline(c.ink, slot.continuesFromPrevious, slot.continuesToNext)
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    Modifier.padding(start = if (capped) 9.dp else if (!starts) 6.dp else Metrics.spaceXs, end = 4.dp).alpha(if (showsTitle) 1f else 0f),
                    horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (patterns && starts) Mark(if (isSelected) c.onInk else look.ink, size = textSize.markSize.dp, shape = look.shape)
                    title()
                }
            }
        }
        else -> Row(modifier.height(rowHeight).then(picked), horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXs), verticalAlignment = Alignment.CenterVertically) {
            Mark(look.ink, size = textSize.markSize.dp, shape = look.shape)
            time?.let {
                Text(it, style = system(0f, tabular = true).copy(fontSize = fixedSp(textSize.points)), color = if (isSelected) c.onInk else c.inkSoft,
                    maxLines = 1, softWrap = false)
            }
            title(Modifier.weight(1f, fill = false))
        }
    }
}
