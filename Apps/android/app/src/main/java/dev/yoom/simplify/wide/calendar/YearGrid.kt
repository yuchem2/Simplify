package dev.yoom.simplify.wide.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.period.MonthGrid
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.longDay
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.wide.WideModel
import dev.yoom.simplify.wide.event.EventAnchor
import dev.yoom.simplify.wide.event.eventAnchor
import java.time.Instant

/**
 * The year as twelve small months on the paper (Swift's `YearGrid`). A dot under a date: something is on that day.
 * Tapping a date chooses it (the panel follows); a double tap or the month's name opens that month.
 */
@Composable
fun YearGrid(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxSize().padding(start = MonthSheetMetrics.sheetPadding, end = MonthSheetMetrics.sheetPadding, top = Metrics.spaceS, bottom = Metrics.spaceXxl)) {
        // Four months across when there is room, three in a narrow window. Unlike the Mac, also four when four rows
        // of months would leave a date row lower than its figures and dot (a month under 150 dp) and four still fit
        // across (104 dp each): the Fold's landscape screen is short.
        val fourFit = maxWidth >= 104.dp * 4 + Metrics.spaceXxl * 3
        val columns = if (maxWidth >= 600.dp || (fourFit && maxHeight < 150.dp * 4 + Metrics.spaceL * 3)) 4 else 3
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
            (0 until 12 / columns).forEach { row ->
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXxl)) {
                    (0 until columns).forEach { column -> YearMonth(app, wide, row * columns + column + 1, Modifier.weight(1f).fillMaxSize()) }
                }
            }
        }
    }
}

/** One month of the year: its name over an ink rule, weekday letters, and the dates; always six rows so dates line up. */
@Composable
private fun YearMonth(app: PhoneApp, wide: WideModel, month: Int, modifier: Modifier) {
    val c = Ink.colors
    val calendar = wide.calendar
    val first = calendar.instant(wide.shownYear, month, 1)
    val grid = MonthGrid(first, calendar)
    fun open(day: Instant) {
        wide.select(day)
        wide.calendarView = WideModel.CalendarView.MONTH
    }
    Column(modifier.semantics { contentDescription = "${month}월" }, verticalArrangement = Arrangement.spacedBy(Metrics.spaceXs)) {
        Text("${month}월", Modifier.fillMaxWidth().plainClick { open(first) }.semantics { heading() }, style = TextStyleToken.date.style)
        Box(Modifier.fillMaxWidth().height(Metrics.line).background(c.ink))
        Column(Modifier.weight(1f).fillMaxWidth()) {
            Row(Modifier.fillMaxWidth()) {
                calendar.weekdaysInOrder.forEach { weekday ->
                    Text(SimplifyCalendar.weekdayName(weekday), Modifier.weight(1f), style = TextStyleToken.meta.style.copy(textAlign = TextAlign.Center),
                        color = if (weekday == 1) c.holiday else c.inkSoft)
                }
            }
            (0 until 6).forEach { index ->
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    grid.weeks.getOrNull(index)?.forEach { day ->
                        if (grid.isInMonth(day)) YearDay(app, wide, day, { open(day) }, Modifier.weight(1f).fillMaxSize())
                        else Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** A date in a small month: today bold and ink-ruled under, the chosen day filled with ink, a dot under a day with something on it. */
@Composable
private fun YearDay(app: PhoneApp, wide: WideModel, day: Instant, onOpen: () -> Unit, modifier: Modifier) {
    val c = Ink.colors
    val calendars = app.calendars
    val isToday = wide.isToday(day)
    val chosen = wide.isSelected(day)
    val busy = calendars.slots[day]?.any { calendars.sources[it.occurrence.sourceID]?.isHoliday != true } == true
    val red = wide.isRedDay(day) || day in calendars.holidayDays
    fun pick() { if (!wide.isModalOpen) wide.select(day) }
    Column(
        modifier.dayTaps({ pick() }, onOpen)
            // New events on the chosen day point their popover here.
            .eventAnchor(EventAnchor.cell(day))
            .semantics(mergeDescendants = true) {
                contentDescription = longDay(day, wide.calendar) + (if (isToday) ", 오늘" else "") + (if (busy) ", 일정 있음" else "")
                role = Role.Button
                selected = chosen
                onClick { pick(); true }
            },
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "${wide.calendar.date(day).dayOfMonth}",
            // Lines as tall as the figures, so the dot fits under them in a short row.
            Modifier.widthIn(min = 20.dp)
                .background(if (chosen) c.selection else Color.Transparent).padding(vertical = 1.dp)
                .drawBehind { if (isToday && !chosen) drawRect(c.ink, Offset(0f, size.height), Size(size.width, 2.dp.toPx())) },
            style = TextStyleToken.meta.style.copy(fontWeight = if (isToday) FontWeight.W700 else FontWeight.W500, textAlign = TextAlign.Center,
                lineHeight = TextStyleToken.meta.sizeSp),
            color = if (chosen) c.onInk else if (red) c.holiday else c.ink, maxLines = 1, softWrap = false,
        )
        Box(Modifier.size(3.dp).background(if (busy) c.inkSoft else Color.Transparent, CircleShape))
    }
}
