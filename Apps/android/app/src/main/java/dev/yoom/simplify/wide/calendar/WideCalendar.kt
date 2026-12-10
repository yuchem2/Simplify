package dev.yoom.simplify.wide.calendar

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.wide.Placeholder
import dev.yoom.simplify.wide.WideModel

/**
 * The small month's column beside a wide panel (Swift's `WideCalendar` with `MiniMonth`): its own header with
 * ‹ 오늘 ›, the small month, and the chosen period's events. [modifier] carries the column's width
 * ([dev.yoom.simplify.core.design.PanelLayout.miniWidth]). Cells register `EventAnchor.cell`, rows
 * `EventAnchor.row(id, day, Place.PANEL or WEEK)` as the Mac's `calendarPlace`. A4-1 placeholder; A4-a fills it.
 */
@Composable
fun WideCalendar(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().padding(Metrics.spaceXl)) { Placeholder("WideCalendar · MiniMonth (A4-a)") }
}
