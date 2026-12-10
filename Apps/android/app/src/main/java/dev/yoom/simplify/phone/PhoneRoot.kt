package dev.yoom.simplify.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.phone.calendar.CalendarPage
import dev.yoom.simplify.phone.calendar.UnsentListSheet
import dev.yoom.simplify.phone.calendar.WriteFailureToast
import dev.yoom.simplify.phone.memo.MemoPage
import dev.yoom.simplify.phone.settings.SettingsPage
import dev.yoom.simplify.phone.todo.TodoPage
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.NoticeBar
import dev.yoom.simplify.ui.SimplifyTheme
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.system

/**
 * The phone's one screen (Swift's `RootView`): the page the tab bar picked, and the tab bar under it. Pages
 * change by the tab bar only, with no animation; a sideways swipe steps the page's own day, week or month
 * (docs/MOBILE_SCREENS.md §1–2).
 */
@Composable
fun PhoneRoot(app: PhoneApp) {
    val model = app.model
    // Back from 메모·할 일·설정 goes to 달력 first, as the tab bar's home; from 달력 it leaves the app.
    BackHandler(enabled = model.tab != PhoneModel.Tab.CALENDAR) { model.tab = PhoneModel.Tab.CALENDAR }
    SimplifyTheme(showsPatterns = model.showsPatterns) {
        Column(Modifier.fillMaxSize().background(Ink.colors.paper).safeDrawingPadding()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (model.tab) {
                    PhoneModel.Tab.CALENDAR -> CalendarPage(app)
                    PhoneModel.Tab.MEMO -> MemoPage(app)
                    PhoneModel.Tab.TODO -> TodoPage(app)
                    PhoneModel.Tab.SETTINGS -> SettingsPage(app)
                }
                WriteFailureToast(app, Modifier.align(Alignment.BottomCenter))
            }
            if (!model.isEditingMemo) TabBar(model.tab) { model.tab = it }
        }
        if (app.calendars.showsUnsentList) UnsentListSheet(app) { app.calendars.showsUnsentList = false }
    }
}

/** 달력 · 메모 · 할 일 · 설정, with a 2 dp ink bar over the open one. */
@Composable
fun TabBar(selection: PhoneModel.Tab, onSelect: (PhoneModel.Tab) -> Unit) {
    val c = Ink.colors
    Column(Modifier.fillMaxWidth().background(c.paper)) {
        Box(Modifier.fillMaxWidth().height(Metrics.line).background(c.shade))
        Row(Modifier.padding(horizontal = Metrics.spaceM)) {
            PhoneModel.Tab.entries.forEach { tab ->
                val isOn = tab == selection
                Box(Modifier.weight(1f).plainClick(role = Role.Tab) { onSelect(tab) }.semantics { selected = isOn }) {
                    if (isOn) Box(Modifier.fillMaxWidth().height(2.dp).background(c.ink))
                    Column(
                        Modifier.fillMaxWidth().padding(top = Metrics.spaceS + Metrics.spaceXs, bottom = Metrics.spaceXs),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Metrics.spaceXxs),
                    ) {
                        val tint = if (isOn) c.ink else c.inkSoft
                        TabGlyph(tab, tint)
                        Text(tab.label, style = system(11f, if (isOn) FontWeight.W600 else FontWeight.W400), color = tint)
                    }
                }
            }
        }
    }
}

/** The tab pictures, drawn in ink lines like the mockup's. */
@Composable
private fun TabGlyph(tab: PhoneModel.Tab, tint: Color) {
    Canvas(Modifier.size(22.dp)) {
        val s = size.width / 24
        fun p(x: Float, y: Float) = Offset(x * s, y * s)
        val stroke = Stroke(1.5.dp.toPx())
        fun line(a: Offset, b: Offset) = drawLine(tint, a, b, stroke.width)
        when (tab) {
            PhoneModel.Tab.CALENDAR -> {
                drawRect(tint, p(4f, 5f), Size(16 * s, 15 * s), style = stroke)
                line(p(4f, 9.5f), p(20f, 9.5f)); line(p(9f, 3f), p(9f, 7f)); line(p(15f, 3f), p(15f, 7f))
            }
            PhoneModel.Tab.MEMO -> {
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(5 * s, 19 * s); lineTo(6 * s, 15 * s); lineTo(16 * s, 5 * s); lineTo(19 * s, 8 * s); lineTo(9 * s, 18 * s); close()
                }
                drawPath(path, tint, style = stroke)
            }
            PhoneModel.Tab.TODO -> {
                drawRect(tint, p(4.5f, 4.5f), Size(15 * s, 15 * s), style = stroke)
                line(p(8.5f, 12f), p(11f, 14.5f)); line(p(11f, 14.5f), p(15.5f, 9.5f))
            }
            PhoneModel.Tab.SETTINGS -> {
                drawCircle(tint, 3 * s, p(12f, 12f), style = stroke)
                listOf(12f to 3f to (12f to 5.5f), 12f to 18.5f to (12f to 21f), 3f to 12f to (5.5f to 12f), 18.5f to 12f to (21f to 12f),
                    5.6f to 5.6f to (7.4f to 7.4f), 16.6f to 16.6f to (18.4f to 18.4f), 5.6f to 18.4f to (7.4f to 16.6f), 16.6f to 7.4f to (18.4f to 5.6f),
                ).forEach { (a, b) -> line(p(a.first, a.second), p(b.first, b.second)) }
            }
        }
    }
}

/**
 * A hint about a hidden gesture, shown until its 닫기 is pressed once; remembered on this phone only (not
 * synced). Sample screenshots leave it out, but for the `hints` shot.
 */
@Composable
fun OnceHint(app: PhoneApp, key: String, message: String, modifier: Modifier = Modifier) {
    val defaults = app.services.defaults
    var seen by remember(key) { mutableStateOf(defaults[key] == true || (app.services.isSample && PhoneSample.shot != "hints")) }
    if (!seen) NoticeBar(message, modifier, warning = false, action = "닫기" to { defaults[key] = true; seen = true })
}
