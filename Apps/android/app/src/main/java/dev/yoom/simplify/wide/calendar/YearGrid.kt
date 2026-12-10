package dev.yoom.simplify.wide.calendar

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.wide.Placeholder
import dev.yoom.simplify.wide.WideModel

/** Under the calendar header, the year (Swift's `YearGrid`): twelve small months of [WideModel.yearDays]; cells register `EventAnchor.cell`. A4-1 placeholder; A4-a fills it. */
@Composable
fun YearGrid(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().padding(MonthSheetMetrics.sheetPadding)) { Placeholder("YearGrid (A4-a)") }
}
