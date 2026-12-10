package dev.yoom.simplify.wide.event

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.calendar.UnsentRow
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.wide.settings.SectionRule

/**
 * 보내기 대기 / 보내지 못한 일정 (Swift's `UnsentWritesList`): the box under the top bar's unsent button, shown in
 * an `AnchoredPop` while `calendars.showsUnsentList`. Each change with 다시 시도 (refused) and 버리기, as the phone's list.
 */
@Composable
fun UnsentWritesList(app: PhoneApp) {
    val calendars = app.calendars
    Column(Modifier.width(320.dp).padding(Metrics.spaceXl), verticalArrangement = Arrangement.spacedBy(Metrics.spaceXs)) {
        SectionRule("보내기 대기", Modifier.padding(bottom = Metrics.spaceXs))
        calendars.unsentWrites.forEach { UnsentRow(it, app) }
        if (calendars.unsentWrites.isEmpty()) Text("모두 보냈어요.", style = TextStyleToken.body.style, color = Ink.colors.inkSoft)
    }
}
