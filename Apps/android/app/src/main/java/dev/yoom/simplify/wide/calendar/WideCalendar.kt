package dev.yoom.simplify.wide.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.ButtonKind
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.longDay
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.ui.system
import dev.yoom.simplify.wide.Placeholder
import dev.yoom.simplify.wide.WideModel
import dev.yoom.simplify.wide.event.EventAnchor
import dev.yoom.simplify.wide.event.eventAnchor
import dev.yoom.simplify.wide.event.newEvent
import java.time.Instant

/**
 * Beside a wide panel, in place of the calendar (Swift's `WideCalendar`): a small month to move between days, and
 * under it the events of the panel's day, week or month. [modifier] carries the column's width
 * ([dev.yoom.simplify.core.design.PanelLayout.miniWidth]).
 */
@Composable
fun WideCalendar(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    val calendars = app.calendars
    val day = wide.calendar.date(wide.selectedDay)
    val range = if (wide.panelScope == PeriodScope.DAY) null else wide.panelPeriod
    val title = when {
        range == null -> "${day.monthValue}월 ${day.dayOfMonth}일 일정"
        range.scope == PeriodScope.WEEK -> "${range.title} 일정"
        else -> "${wide.calendar.date(range.start).monthValue}월 일정"
    }
    Column(modifier.fillMaxSize().padding(start = Metrics.spaceXl, end = Metrics.spaceXl, top = Metrics.spaceXl), verticalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
        MiniMonth(app, wide)
        Row(Modifier.fillMaxWidth().padding(top = Metrics.spaceS), horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.semantics { heading() }, style = TextStyleToken.section.style, maxLines = 1)
            Box(Modifier.weight(1f).height(Metrics.line).background(Ink.colors.ink))
            // On the chosen day, whether the column shows its day, week or month.
            DrawnButton("추가", { wide.newEvent(wide.selectedDay, calendars) }, kind = ButtonKind.Text, enabled = calendars.writableSources.isNotEmpty())
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = Metrics.spaceXxl)) {
            // shortcut: the list is the panel's (Swift's `DayEvents` / `WeekEvents` in DayPanel.swift, rows anchored
            // `EventAnchor.Place.PANEL` / `WEEK`); A4-b's wide/panel draws it. Upgrade: call those here once merged.
            Placeholder(if (range == null) "DayEvents (A4-b)" else "WeekEvents (A4-b)")
        }
    }
}

private val MINI_CELL_HEIGHT = 28.dp

/**
 * The small month (Swift's `MiniMonth`): figures, Sundays and holidays red, today filled with ink, the chosen day in
 * an ink box, a dot under days with a memo, and the panel's week or month on a raised ground. A tap goes to that
 * day, a double tap starts a new event there; ‹ › turn the month. Event rows dropped on a day move there.
 */
@Composable
fun MiniMonth(app: PhoneApp, wide: WideModel) {
    val c = Ink.colors
    val grid = wide.grid
    val marks = rememberDiaryMarks(app)
    val range = if (wide.panelScope == PeriodScope.DAY) null else wide.panelPeriod
    Column(verticalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
            Text(wide.month.title, Modifier.weight(1f).semantics { heading() }, style = TextStyleToken.subheading.style, maxLines = 1)
            Row {
                DrawnButton("‹", { wide.turnMonth(-1) }, Modifier.semantics { contentDescription = "이전 달" })
                DrawnButton("›", { wide.turnMonth(1) }, Modifier.offset(x = -Metrics.line).semantics { contentDescription = "다음 달" })
            }
        }
        Column(Modifier.semantics { contentDescription = "작은 달력" }) {
            Row(
                Modifier.fillMaxWidth().semantics { invisibleToUser() }
                    .drawWithContent { drawContent(); drawRect(c.ink, Offset(0f, size.height - Metrics.lineSpine.toPx()), Size(size.width, Metrics.lineSpine.toPx())) }
                    .padding(bottom = Metrics.spaceXxs + Metrics.lineSpine),
            ) {
                wide.calendar.weekdaysInOrder.forEach { weekday ->
                    Text(SimplifyCalendar.weekdayName(weekday), Modifier.weight(1f), style = TextStyleToken.meta.style.copy(textAlign = TextAlign.Center),
                        color = if (weekday == 1) c.holiday else c.inkSoft)
                }
            }
            grid.weeks.forEach { week ->
                Row(Modifier.fillMaxWidth()) {
                    week.forEach { day ->
                        MiniDay(app, wide, day, grid.isInMonth(day), marks.hasMemo(day, wide.calendar), range?.contains(day) == true, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniDay(app: PhoneApp, wide: WideModel, day: Instant, inMonth: Boolean, hasMemo: Boolean, inRange: Boolean, modifier: Modifier) {
    val c = Ink.colors
    val calendars = app.calendars
    val isToday = wide.isToday(day)
    val isChosen = wide.isSelected(day)
    val red = wide.isRedDay(day) || day in calendars.holidayDays
    val dropping = remember { mutableStateOf(false) }
    val mark = if (isToday) c.onInk else c.ink
    fun pick() { if (!wide.isModalOpen) wide.select(day) }
    Box(
        modifier.height(MINI_CELL_HEIGHT)
            .background(if (isToday) c.selection else if (dropping.value) c.hover else if (inRange) c.raised else Color.Transparent)
            .drawWithContent {
                drawContent()
                // An event held over the day: outlined in ink. The chosen day: an ink box inside.
                if (dropping.value) {
                    val w = Metrics.line.toPx()
                    drawRect(mark, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w))
                }
                if (isChosen) {
                    val w = Metrics.lineBox.toPx()
                    val inset = Metrics.spaceXxs.toPx() + w / 2
                    drawRect(mark, Offset(inset, inset), Size(size.width - inset * 2, size.height - inset * 2), style = Stroke(w))
                }
            }
            // New events point here, as they point at a day cell of the month.
            .eventAnchor(EventAnchor.cell(day))
            .dayTaps(::pick) { wide.newEvent(day, calendars) }
            .takesEvent(day, dropping, app, wide)
            .semantics {
                contentDescription = longDay(day, wide.calendar) + (if (isToday) ", 오늘" else "") + (if (hasMemo) ", 메모 있음" else "")
                role = Role.Button
                selected = isChosen
                onClick { pick(); true }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text("${wide.calendar.date(day).dayOfMonth}", style = system(TextStyleToken.small.size, if (isToday) FontWeight.W600 else FontWeight.W400, tabular = true),
            color = if (isToday) c.onInk else if (!inMonth) c.inkFaint else if (red) c.holiday else c.ink, maxLines = 1, softWrap = false)
        if (hasMemo) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.weight(1f))
                Box(Modifier.padding(bottom = Metrics.spaceXs).size(3.dp).background(if (isToday) c.onInk else c.inkSoft))
            }
        }
    }
}
