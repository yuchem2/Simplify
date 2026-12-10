package dev.yoom.simplify.phone.memo

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.InkText
import dev.yoom.simplify.ui.Spine
import dev.yoom.simplify.ui.TextStyleToken

// shortcut: A3-1 placeholder; the memo agent fills it in.
@Composable
fun MemoPage(app: PhoneApp) {
    Column {
        InkText("MemoPage", TextStyleToken.heading)
        Spine()
    }
}
