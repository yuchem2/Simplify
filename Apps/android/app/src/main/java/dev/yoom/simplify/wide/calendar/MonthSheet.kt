package dev.yoom.simplify.wide.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.wide.Placeholder
import dev.yoom.simplify.wide.WideModel
import dev.yoom.simplify.wide.event.EventAnchor
import dev.yoom.simplify.wide.event.eventAnchor

/** Swift's `MonthSheet.minCellSize` and `sheetPadding`: the wide screen's narrowest width is made of them. */
object MonthSheetMetrics {
    val minCellWidth = 64.dp
    val minCellHeight = 72.dp
    val sheetPadding = Metrics.spaceXxl
}

/**
 * The month sheet (Swift's `MonthSheet`) under the calendar header: weeks of day cells with their events.
 * A4-1 placeholder (A4-a fills it): bare day numbers that pick the day and register their cell anchors.
 */
@Composable
fun MonthSheet(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    val c = Ink.colors
    Column(modifier.fillMaxSize().padding(horizontal = MonthSheetMetrics.sheetPadding, vertical = Metrics.spaceS)) {
        Placeholder("MonthSheet (A4-a)")
        wide.grid.weeks.forEach { week ->
            Row(Modifier.fillMaxWidth().weight(1f)) {
                week.forEach { day ->
                    val picked = wide.isSelected(day)
                    Box(
                        Modifier.weight(1f).fillMaxSize().border(Metrics.line / 2, c.shadeSoft)
                            .background(if (picked) c.selection else c.paper)
                            .eventAnchor(EventAnchor.cell(day))
                            .plainClick { wide.select(day) },
                    ) {
                        Text("${wide.calendar.date(day).dayOfMonth}", Modifier.padding(Metrics.spaceXs), style = TextStyleToken.date.style,
                            color = if (picked) c.onInk else if (wide.isRedDay(day)) c.danger else c.ink)
                    }
                }
            }
        }
    }
}
