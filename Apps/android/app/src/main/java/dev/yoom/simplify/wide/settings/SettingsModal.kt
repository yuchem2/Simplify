package dev.yoom.simplify.wide.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.floatingFrame
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.wide.Placeholder
import dev.yoom.simplify.wide.WideModel

/**
 * The settings box over the dimmed screen while [WideModel.isSettingsOpen] (Swift's `SettingsModal`, the iPad's
 * with `PhoneSync`): fills the whole wide screen, top bar included, with its own scrim; a tap on the scrim
 * closes it. A4-1 placeholder; A4-c fills it (일반 · 캘린더 · 동기화, `wide-general` opens 일반).
 */
@Composable
fun SettingsModal(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = Metrics.opacityScrim)).plainClick(role = null) { wide.isSettingsOpen = false })
        Column(Modifier.size(560.dp, 420.dp).floatingFrame().padding(Metrics.spaceXxxl)) {
            Text("설정", style = TextStyleToken.heading.style)
            Placeholder("SettingsModal (A4-c)", Modifier.padding(vertical = Metrics.spaceL))
            DrawnButton("닫기", { wide.isSettingsOpen = false })
        }
    }
}
