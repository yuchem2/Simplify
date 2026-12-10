package dev.yoom.simplify.wide.calendar

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.wide.Placeholder
import dev.yoom.simplify.wide.WideModel

/** Under the calendar header, the week grid (Swift's `WeekGrid`): the chosen day's week, all-day bands over hour rows. Register blocks with `eventAnchor(EventAnchor.row(id, day, Place.WEEK_GRID), …)` per covered day, cells with `EventAnchor.cell`. A4-1 placeholder; A4-a fills it. */
@Composable
fun WeekGrid(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().padding(MonthSheetMetrics.sheetPadding)) { Placeholder("WeekGrid (A4-a)") }
}
