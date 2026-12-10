package dev.yoom.simplify.wide.event

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.wide.Placeholder

/**
 * 보내기 대기 / 보내지 못한 일정 (Swift's `UnsentWritesList`): the box under the top bar's unsent button, shown in
 * an `AnchoredPop` while `calendars.showsUnsentList`. A4-1 placeholder; A4-c fills it.
 */
@Composable
fun UnsentWritesList(app: PhoneApp) {
    Column(Modifier.padding(Metrics.spaceXl)) { Placeholder("UnsentWritesList (A4-c) · ${app.calendars.unsentWrites.size}건") }
}
