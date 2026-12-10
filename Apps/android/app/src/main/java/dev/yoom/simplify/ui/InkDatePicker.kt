package dev.yoom.simplify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.period.MonthGrid
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Instant

/**
 * A small ledger month to pick a day from (Swift's `InkDatePicker`, touch only): an ink rule under the
 * weekday letters, a hairline under each week, today under a short ink bar, Sundays and holidays red, the
 * picked day filled with ink. [selection] and the days are starts of day in [calendar].
 */
@Composable
fun InkDatePicker(
    selection: Instant,
    onSelect: (Instant) -> Unit,
    calendar: SimplifyCalendar,
    modifier: Modifier = Modifier,
    today: Instant = calendar.startOfDay(Instant.now()),
    isHoliday: (Instant) -> Boolean = { false },
    cellWidth: androidx.compose.ui.unit.Dp = 40.dp,
) {
    val c = Ink.colors
    var shown by remember { mutableStateOf(selection) }
    // The month follows the picked day across its edge.
    LaunchedEffect(selection) { if (!Period(shown, PeriodScope.MONTH, calendar).contains(selection)) shown = selection }
    val grid = MonthGrid(shown, calendar)
    fun shift(months: Long) { shown = calendar.zoned(grid.month.start).plusMonths(months).toInstant() }

    Column(modifier.width(cellWidth * 7).semantics { contentDescription = "날짜 고르기, ${longDay(selection, calendar)}" }, verticalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(grid.month.title, style = display(15f))
            Spacer(Modifier.weight(1f))
            NavWord("‹", "이전 달") { shift(-1) }
            NavWord("오늘", null) { onSelect(today); shown = today }
            NavWord("›", "다음 달") { shift(1) }
        }
        Column {
            Row(Modifier.clearAndSetSemantics {}) {
                calendar.weekdaysInOrder.forEach { weekday ->
                    Text(SimplifyCalendar.weekdayName(weekday), Modifier.width(cellWidth).padding(bottom = Metrics.spaceXxs),
                        style = TextStyleToken.meta.style.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                        color = if (weekday == 1) c.holiday else c.inkSoft)
                }
            }
            Spine()
            grid.weeks.forEach { week ->
                Row {
                    week.forEach { day ->
                        val isToday = day == today
                        val isPicked = day == selection
                        val red = calendar.date(day).dayOfWeek == java.time.DayOfWeek.SUNDAY || isHoliday(day)
                        val color = when {
                            isPicked -> c.onInk
                            !grid.isInMonth(day) -> c.inkFaint
                            red -> c.holiday
                            else -> c.ink
                        }
                        Box(
                            Modifier.size(cellWidth, 36.dp).background(if (isPicked) c.selection else c.paper)
                                .plainClick { onSelect(day) }
                                .semantics { contentDescription = longDay(day, calendar) + if (isToday) ", 오늘" else ""; selected = isPicked },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isToday) Box(Modifier.align(Alignment.TopCenter).padding(horizontal = 5.dp).fillMaxWidth().height(3.dp)
                                .background(if (isPicked) c.onInk else c.ink))
                            Text("${calendar.date(day).dayOfMonth}",
                                style = TextStyleToken.small.style.copy(fontWeight = if (isToday || isPicked) FontWeight.W700 else FontWeight.W500, fontFeatureSettings = "tnum"),
                                color = color)
                            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(Metrics.line).background(c.shade))
                        }
                    }
                }
            }
        }
        Text("고른 날 · ${longDay(selection, calendar)}", Modifier.clearAndSetSemantics {}, style = TextStyleToken.small.style, color = c.inkSoft)
    }
}

@Composable
private fun NavWord(text: String, label: String?, onClick: () -> Unit) {
    Box(
        Modifier.height(32.dp).widthIn(min = 32.dp).plainClick(onClick = onClick).then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)
            .padding(horizontal = Metrics.spaceXs),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = if (text.length == 1) chevron(16f) else TextStyleToken.small.style) }
}

/** `11월 12일 목요일`. */
fun longDay(day: Instant, calendar: SimplifyCalendar): String {
    val d = calendar.date(day)
    return "${d.monthValue}월 ${d.dayOfMonth}일 ${SimplifyCalendar.weekdayName(SimplifyCalendar.weekday(d))}요일"
}
