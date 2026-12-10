package dev.yoom.simplify.wide.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.design.markShape
import dev.yoom.simplify.data.GoogleAuthorizer
import dev.yoom.simplify.data.rememberGoogleAuthorizer
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.PhoneSample
import dev.yoom.simplify.phone.calendar.CalendarController
import dev.yoom.simplify.phone.settings.AccountRows
import dev.yoom.simplify.phone.settings.NewEventCalendarMenu
import dev.yoom.simplify.phone.settings.SyncRows
import dev.yoom.simplify.ui.CheckBox
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.system
import dev.yoom.simplify.ui.ButtonKind
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.LocalShowsPatterns
import dev.yoom.simplify.ui.Mark
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.SegmentedTabs
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.floatingFrame
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.wide.WideModel

private enum class Page(val title: String) { ACCOUNTS("계정"), GENERAL("일반") }

/**
 * The settings box over the dimmed screen while [WideModel.isSettingsOpen] (Swift's `SettingsModal` as the iPad
 * shows it): fills the whole wide screen, top bar included, with its own scrim; a tap on the scrim, × or Back
 * closes it. A menu on the left (계정 · 일반), the page on the right. The accounts and memo sync are the phone's own
 * rows and sheets ([AccountRows], [SyncRows]): an account's calendars, colours and 연결 끊기 open from its row.
 * The Mac's own rows (theme, format bar, Apple 메모, login item, reminders) stay on the Mac.
 */
@Composable
fun SettingsModal(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    val calendars = app.calendars
    var page by remember { mutableStateOf(if (PhoneSample.shot == "wide-general") Page.GENERAL else Page.ACCOUNTS) }
    // One sign-in launcher for both pages: closing or turning the page mid sign-in would drop its answer.
    val authorizer = rememberGoogleAuthorizer()
    val signingIn = calendars.addState == CalendarController.AddState.SigningIn || app.sync.isSigningIn
    fun close() = wide.closeSettings(app)
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // The whole screen dims, the top bar too.
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = Metrics.opacityScrim)).plainClick(role = null) { close() })
        val margin = 32.dp
        Column(
            Modifier.size(minOf(maxWidth - margin * 2, 760.dp), minOf(maxHeight - margin * 2, 540.dp)).floatingFrame()
                // Taps on the box's empty parts stay in it.
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            Row(Modifier.padding(start = Metrics.spaceXxl, end = Metrics.spaceL, top = Metrics.spaceL, bottom = Metrics.spaceL),
                verticalAlignment = Alignment.CenterVertically) {
                Text("설정", Modifier.weight(1f).semantics { heading() }, style = TextStyleToken.subheading.style)
                DrawnButton("✕", ::close, Modifier.semantics { contentDescription = "설정 닫기" }, kind = ButtonKind.Icon, enabled = !signingIn,
                    glyph = system(12f, FontWeight.W600))
            }
            Box(Modifier.fillMaxWidth().height(Metrics.line).background(Ink.colors.shade))
            Row(Modifier.weight(1f)) {
                Column(Modifier.width(184.dp).padding(Metrics.spaceL), verticalArrangement = Arrangement.spacedBy(Metrics.spaceXxs)) {
                    Page.entries.forEach { SideItem(it.title, page == it, enabled = !signingIn) { page = it } }
                }
                // The same spine as between the calendar and the panel.
                Box(Modifier.width(Metrics.lineSpine).fillMaxHeight().background(Ink.colors.ink))
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = Metrics.spaceXxl),
                    verticalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
                    when (page) {
                        Page.ACCOUNTS -> AccountsPage(app, authorizer)
                        Page.GENERAL -> GeneralPage(app, wide, authorizer)
                    }
                }
            }
        }
    }
}

/** ×, the scrim, Back or Esc: closes settings, but not while signing in (it has to finish or fail first). */
fun WideModel.closeSettings(app: PhoneApp) {
    val calendars = app.calendars
    if (calendars.addState == CalendarController.AddState.SigningIn || app.sync.isSigningIn) return
    calendars.resetAddState()
    isSettingsOpen = false
}

@Composable
private fun SideItem(title: String, isOn: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val c = Ink.colors
    Text(
        title,
        Modifier.fillMaxWidth().background(if (isOn) c.selection else Color.Transparent).plainClick(enabled, role = Role.Tab, onClick = onClick)
            .semantics { selected = isOn }.padding(horizontal = Metrics.spaceM, vertical = Metrics.spaceS),
        style = TextStyleToken.body.style.copy(fontWeight = if (isOn) FontWeight.W600 else FontWeight.W400),
        color = if (isOn) c.onInk else c.ink,
    )
}

/** The page's own rows sit this far in; the phone's rows bring their own. */
private val inset = Metrics.spaceXxxl

@Composable
private fun AccountsPage(app: PhoneApp, authorizer: GoogleAuthorizer) {
    SectionRule("연결된 계정", Modifier.padding(horizontal = inset))
    if (app.calendars.accounts.isEmpty()) {
        Text("아직 연결한 계정이 없어요. Google·iCloud 계정을 추가하면 그 일정이 달력에 보여요.", Modifier.padding(horizontal = inset),
            style = TextStyleToken.body.style, color = Ink.colors.inkSoft)
    }
    Column(Modifier.padding(horizontal = inset - Metrics.spaceXl)) { AccountRows(app, authorizer) }
    Note("계정을 누르면 캘린더마다 보이기와 색·모양을 고르고, 연결을 끊을 수 있어요. 로그인 정보는 이 기기에만 저장해요.")
}

@Composable
private fun GeneralPage(app: PhoneApp, wide: WideModel, authorizer: GoogleAuthorizer) {
    val c = Ink.colors
    SectionRule("모양", Modifier.padding(horizontal = inset))
    Row(Modifier.padding(horizontal = inset), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
        Check("색과 함께 패턴도 표시", "캘린더마다 모양을 함께 그려요. 모양은 계정에서 캘린더마다 골라요.", wide.showsPatterns, Modifier.weight(1f)) {
            wide.showsPatterns = it
        }
        // What the marks become, whether or not it is on.
        CompositionLocalProvider(LocalShowsPatterns provides true) {
            Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
                listOf(Palette.BLUE, Palette.ORANGE, Palette.GREEN, Palette.PINK).forEach { Mark(c.ink(it), shape = it.markShape) }
            }
        }
    }

    SectionRule("달력", Modifier.padding(start = inset, end = inset, top = Metrics.spaceM))
    Setting("주 시작 요일", "달력과 주간 메모가 이 요일부터 시작해요.") {
        SegmentedTabs(WideModel.WeekStart.entries.map { it to it.label }, wide.weekStart, { wide.weekStart = it })
    }
    Setting("칸 안 일정 글자 크기", "작게 고를수록 한 칸에 일정이 더 많이, 제목이 더 길게 보여요.") {
        SegmentedTabs(WideModel.CellTextSize.entries.map { it to it.label }, wide.cellTextSize, { wide.cellTextSize = it })
    }
    // A strip of the weekend face in the cells' own size, so it reads as a sample of the grid.
    Row(Modifier.padding(horizontal = inset).fillMaxWidth().background(c.raised).padding(horizontal = Metrics.spaceL, vertical = Metrics.spaceM)
        .semantics(mergeDescendants = true) { contentDescription = "미리 보기" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
        Mark(c.ink(Palette.BLUE), size = wide.cellTextSize.markSize.dp, shape = Palette.BLUE.markShape)
        Text(if (wide.showsCellTimes) "09:30 주간 스탠드업 · 14:00 디자인 리뷰" else "주간 스탠드업 · 디자인 리뷰 · 필라테스",
            style = TextStyleToken.cell.style.copy(fontSize = androidx.compose.ui.unit.TextUnit(wide.cellTextSize.points, androidx.compose.ui.unit.TextUnitType.Sp)),
            maxLines = 1)
    }
    Check("달력 칸에 시작 시각 보기", null, wide.showsCellTimes, Modifier.padding(horizontal = inset)) { wide.showsCellTimes = it }

    SectionRule("새 일정", Modifier.padding(start = inset, end = inset, top = Metrics.spaceM))
    Setting("기본 캘린더", "새 일정을 만들 때 처음 골라져 있는 캘린더예요.") { NewEventCalendarMenu(app.calendars) }

    // Where memos and ToDos sync, as the phone's 설정 sets it.
    SectionRule("메모·할 일 동기화", Modifier.padding(start = inset, end = inset, top = Metrics.spaceM))
    Column(Modifier.padding(horizontal = inset - Metrics.spaceXl)) { SyncRows(app, authorizer) }
}

/** A setting's name and what it does, with its control on the right. */
@Composable
private fun Setting(title: String, note: String, control: @Composable () -> Unit) {
    Row(Modifier.padding(horizontal = inset), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
        Labelled(title, note, Modifier.weight(1f))
        control()
    }
}

@Composable
private fun Labelled(title: String, note: String?, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Metrics.spaceXxs)) {
        Text(title, style = TextStyleToken.item.style)
        note?.let { Text(it, style = TextStyleToken.small.style, color = Ink.colors.inkSoft) }
    }
}

/** A drawn checkbox before its name, as the Mac's `DrawnCheckboxStyle`. */
@Composable
private fun Check(title: String, note: String?, isOn: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    Row(modifier.plainClick(role = Role.Checkbox) { onChange(!isOn) }.semantics(mergeDescendants = true) { toggleableState = ToggleableState(isOn) },
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
        CheckBox(isOn, Modifier.padding(top = Metrics.spaceXxs))
        Labelled(title, note)
    }
}

@Composable
private fun Note(text: String) =
    Text(text, Modifier.padding(horizontal = inset), style = TextStyleToken.small.style, color = Ink.colors.inkSoft)

/** A small section title with an ink rule running on after it (Swift's `SectionRule`). */
@Composable
internal fun SectionRule(title: String, modifier: Modifier = Modifier) {
    Row(modifier.semantics { heading() }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
        Text(title, style = TextStyleToken.section.style)
        Spacer(Modifier.weight(1f).height(Metrics.line).background(Ink.colors.ink))
    }
}
