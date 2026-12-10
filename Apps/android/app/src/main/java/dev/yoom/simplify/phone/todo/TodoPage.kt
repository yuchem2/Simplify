package dev.yoom.simplify.phone.todo

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.InkText
import dev.yoom.simplify.ui.Spine
import dev.yoom.simplify.ui.TextStyleToken

// shortcut: A3-1 placeholder; the todo agent fills it in.
@Composable
fun TodoPage(app: PhoneApp) {
    Column {
        InkText("TodoPage", TextStyleToken.heading)
        Spine()
    }
}
