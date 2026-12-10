package dev.yoom.simplify.phone.calendar

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.InkText
import dev.yoom.simplify.ui.Spine
import dev.yoom.simplify.ui.TextStyleToken

// shortcut: A3-1 placeholder; the calendar agent fills it in.
@Composable
fun CalendarPage(app: PhoneApp) {
    Column {
        InkText("CalendarPage", TextStyleToken.heading)
        Spine()
    }
}
