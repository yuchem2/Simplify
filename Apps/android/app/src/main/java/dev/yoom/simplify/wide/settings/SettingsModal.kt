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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.stateDescription
import dev.yoom.simplify.core.calendar.CalendarAccount
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.UnsentWrites
import dev.yoom.simplify.phone.calendar.label
import dev.yoom.simplify.phone.settings.ICloudSheet
import dev.yoom.simplify.phone.settings.StylePicker
import dev.yoom.simplify.ui.AnchoredPop
import dev.yoom.simplify.ui.InkChoiceDialog
import dev.yoom.simplify.ui.InkMenu
import dev.yoom.simplify.ui.InkMenuEntry
import dev.yoom.simplify.ui.InkMenuSwatch
import dev.yoom.simplify.ui.NoticeBar
import dev.yoom.simplify.wide.event.MenuLabel
import kotlinx.coroutines.launch

private enum class Page(val title: String) { ACCOUNTS("계정"), CALENDARS("캘린더"), GENERAL("일반") }

/**
 * The settings box over the dimmed screen while [WideModel.isSettingsOpen] (Swift's `SettingsModal` as the iPad
 * shows it): fills the whole wide screen, top bar included, with its own scrim; a tap on the scrim, × or Back
 * closes it. A menu on the left (계정 · 캘린더 · 일반), the page on the right, as the Mac: a tap on an account opens
 * its calendars (shown or hidden, colour and shape), and 연결 해제 asks first. Memo sync is the phone's [SyncRows];
 * the Mac's own rows (theme, format bar, Apple 메모, login item, reminders) stay on the Mac.
 */
@Composable
fun SettingsModal(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    val calendars = app.calendars
    var page by remember {
        mutableStateOf(when (PhoneSample.shot) { "wide-general" -> Page.GENERAL; "wide-calendars" -> Page.CALENDARS; else -> Page.ACCOUNTS })
    }
    // Accounts whose calendars are folded away on the calendars page.
    var folded by remember { mutableStateOf(emptySet<String>()) }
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
                DrawnButton("✕", { close() }, Modifier.semantics { contentDescription = "설정 닫기" }, kind = ButtonKind.Icon, enabled = !signingIn,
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
                        Page.ACCOUNTS -> AccountsPage(app, authorizer) { shown ->
                            // An account opens the calendars page with only its own calendars unfolded.
                            folded = calendars.accounts.map { it.id }.toSet() - shown
                            page = Page.CALENDARS
                        }
                        Page.CALENDARS -> CalendarsPage(app, folded) { id -> folded = if (id in folded) folded - id else folded + id }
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
private fun AccountsPage(app: PhoneApp, authorizer: GoogleAuthorizer, open: (String) -> Unit) {
    val calendars = app.calendars
    val c = Ink.colors
    // The Apple ID of the iCloud sheet: "" adds one, an address connects that one again.
    var iCloud by remember { mutableStateOf<String?>(null) }
    var confirming by remember { mutableStateOf<CalendarController.Account?>(null) }
    var adding by remember { mutableStateOf(false) }
    val signingIn = calendars.addState == CalendarController.AddState.SigningIn
    SectionRule("연결된 계정", Modifier.padding(horizontal = inset))
    if (calendars.accounts.isEmpty()) {
        Text("아직 연결한 계정이 없어요. Google·iCloud 계정을 추가하면 그 일정이 달력에 보여요.", Modifier.padding(horizontal = inset, vertical = Metrics.spaceM),
            style = TextStyleToken.body.style, color = c.inkSoft)
    }
    calendars.accounts.forEachIndexed { index, account ->
        if (index > 0) Box(Modifier.padding(horizontal = inset).fillMaxWidth().height(Metrics.line).background(c.shade))
        Row(Modifier.padding(horizontal = inset).plainClick(!signingIn) { open(account.id) }.padding(vertical = Metrics.spaceM),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
            Box(Modifier.size(20.dp).border(Metrics.line, c.inkSoft), contentAlignment = Alignment.Center) {
                Text(if (account.provider == CalendarProviderKind.GOOGLE) "G" else "i", style = system(11f, FontWeight.W600), color = c.inkSoft)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Metrics.spaceXxs)) {
                Text(account.email, style = TextStyleToken.item.style, maxLines = 1)
                val problem = calendars.problems[account.id]
                when {
                    account.status == CalendarAccount.Status.NEEDS_REAUTH ->
                        Text("다시 연결 필요 · ${problem ?: "로그인이 만료됐어요"}", style = TextStyleToken.small.style, color = c.danger)
                    problem != null -> Text("동기화 실패 · $problem", style = TextStyleToken.small.style, color = c.danger)
                    else -> Text("${account.provider.label} · 캘린더 ${account.calendarCount}개 · ${UnsentWrites.syncedText(account.lastSyncedAt)}",
                        style = TextStyleToken.meta.style, color = c.inkSoft)
                }
            }
            if (account.status == CalendarAccount.Status.NEEDS_REAUTH) {
                // As the Mac's 다시 연결: Google signs in again to the same account, iCloud asks for a new app-specific password.
                DrawnButton("다시 연결", {
                    when (account.provider) {
                        CalendarProviderKind.GOOGLE -> calendars.work.launch { calendars.addGoogleAccount(authorizer, account.email) }
                        else -> { calendars.resetAddState(); iCloud = account.email }
                    }
                }, kind = ButtonKind.Primary, enabled = !signingIn)
            }
            DrawnButton("연결 해제", { confirming = account }, kind = ButtonKind.DangerText, enabled = !signingIn)
        }
    }
    Row(Modifier.padding(start = inset, end = inset, top = Metrics.spaceXs), verticalAlignment = Alignment.CenterVertically) {
        Text("로그인 정보는 이 기기에만 저장해요.", Modifier.weight(1f), style = TextStyleToken.small.style, color = c.inkSoft)
        Box {
            DrawnButton("+ 계정 추가", { adding = true }, enabled = !signingIn)
            InkMenu(adding, { adding = false }, {
                listOf(
                    InkMenuEntry.Item("Google") { calendars.work.launch { calendars.addGoogleAccount(authorizer) } },
                    InkMenuEntry.Item("iCloud") { calendars.resetAddState(); iCloud = "" },
                )
            })
        }
    }
    // How adding a Google account goes; the iCloud sheet tells its own.
    if (calendars.addingKind == CalendarProviderKind.GOOGLE) {
        val status = when (val state = calendars.addState) {
            CalendarController.AddState.Idle -> null
            CalendarController.AddState.SigningIn -> "Google 창에서 로그인해 주세요."
            is CalendarController.AddState.Importing -> "${state.email} · 캘린더와 일정을 가져오는 중이에요. 창을 닫아도 계속 가져와요."
            is CalendarController.AddState.Done -> "${state.email} · 캘린더 ${state.calendars}개를 가져왔어요. 캘린더 메뉴에서 보일 캘린더를 고를 수 있어요."
            is CalendarController.AddState.Failed -> { NoticeBar(state.message, Modifier.padding(horizontal = inset), title = "연결하지 못했어요"); null }
        }
        status?.let { Text(it, Modifier.padding(horizontal = inset), style = TextStyleToken.body.style, color = c.inkSoft) }
    }
    iCloud?.let { known -> ICloudSheet(app, known.ifEmpty { null }) { iCloud = null } }
    confirming?.let { account ->
        InkChoiceDialog("연결을 해제할까요?", { confirming = null }, listOf("연결 해제" to {
            confirming = null
            calendars.work.launch { calendars.disconnect(account.id) }
        }), message = disconnectMessage(account), danger = setOf("연결 해제"))
    }
}

private fun disconnectMessage(account: CalendarController.Account) = when (account.provider) {
    CalendarProviderKind.GOOGLE -> "${account.email}의 일정이 Simplify에서 사라지고, 이 기기에 저장된 로그인 정보도 지워져요. Google 캘린더의 일정은 그대로 남아 있어요."
    else -> "iCloud 캘린더의 일정이 Simplify에서 사라지고, 이 기기에 저장된 앱 암호도 지워져요. iCloud의 일정은 그대로 남아 있어요."
}

/** Each account's calendars: shown or hidden, and drawn in their colour and shape. The account's name folds them away. */
@Composable
private fun CalendarsPage(app: PhoneApp, folded: Set<String>, fold: (String) -> Unit) {
    val calendars = app.calendars
    val c = Ink.colors
    Column(Modifier.padding(horizontal = inset), verticalArrangement = Arrangement.spacedBy(Metrics.spaceXxl)) {
        if (calendars.accounts.isEmpty()) {
            Text("연결한 계정이 없어요. 계정 메뉴에서 계정을 추가해 주세요.", style = TextStyleToken.body.style, color = c.inkSoft)
        }
        calendars.sourcesByAccount.forEach { (account, sources) ->
            val isFolded = account.id in folded
            Column(verticalArrangement = Arrangement.spacedBy(Metrics.spaceXs)) {
                Row(Modifier.plainClick { fold(account.id) }.semantics(mergeDescendants = true) {
                    contentDescription = if (account.status == CalendarAccount.Status.NEEDS_REAUTH) "${account.email}, 다시 연결 필요" else account.email
                    stateDescription = if (isFolded) "접힘" else "펼쳐짐"
                }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
                    // SF `chevron.down` at 9 pt, turned right while folded.
                    Canvas(Modifier.size(9.dp).rotate(if (isFolded) -90f else 0f)) {
                        val w = 1.5.dp.toPx()
                        drawPath(Path().apply { moveTo(w, size.height * 0.3f); lineTo(size.width / 2, size.height * 0.75f); lineTo(size.width - w, size.height * 0.3f) },
                            c.inkSoft, style = Stroke(w))
                    }
                    Text(account.email, style = TextStyleToken.section.style, maxLines = 1)
                    Spacer(Modifier.weight(1f).height(Metrics.line).background(c.ink))
                    if (account.status == CalendarAccount.Status.NEEDS_REAUTH) Text("다시 연결 필요", style = TextStyleToken.meta.style, color = c.danger)
                    else Text(if (isFolded) "${account.provider.label} · 캘린더 ${sources.size}개" else account.provider.label,
                        style = TextStyleToken.meta.style, color = c.inkSoft)
                }
                if (!isFolded) sources.forEach { source ->
                    Row(Modifier.padding(vertical = Metrics.spaceXs), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
                        Row(Modifier.weight(1f).plainClick(role = Role.Checkbox) { calendars.setVisible(source.id, !source.isVisible) }
                            .semantics(mergeDescendants = true) { contentDescription = "${source.name} 보이기"; toggleableState = ToggleableState(source.isVisible) },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
                            CheckBox(source.isVisible)
                            Mark(source.look.ink, shape = source.look.shape)
                            Text(source.name, style = TextStyleToken.item.style, color = if (source.isVisible) c.ink else c.inkSoft, maxLines = 1)
                        }
                        listOfNotNull("공휴일".takeIf { source.isHoliday }, "읽기 전용".takeIf { source.isReadOnly }).takeIf { it.isNotEmpty() }?.let {
                            Text(it.joinToString(" · "), style = TextStyleToken.meta.style, color = c.inkSoft)
                        }
                        // A holiday calendar stays red words; its look is not the person's to pick.
                        if (!source.isHoliday) StyleButton(app, source, account.provider)
                    }
                }
            }
        }
        if (calendars.accounts.any { it.status == CalendarAccount.Status.NEEDS_REAUTH }) {
            Text("다시 연결하기 전까지는 마지막으로 맞춘 일정을 그대로 보여 줘요.", style = TextStyleToken.small.style, color = c.inkSoft)
        }
    }
}

/** How a calendar is drawn, as a small box (`파랑`, `자동 · 파랑`); a tap opens its colours and shapes under it (Swift's `StyleButton`). */
@Composable
private fun StyleButton(app: PhoneApp, source: CalendarController.Source, provider: CalendarProviderKind) {
    val c = Ink.colors
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.heightIn(min = 32.dp).plainClick { open = true }.background(if (open) c.rowActive else Color.Transparent)
            .border(Metrics.line, if (open) c.ink else c.shade).padding(start = Metrics.spaceS, end = Metrics.spaceXs)
            .semantics(mergeDescendants = true) { contentDescription = "${source.name} 색과 모양"; stateDescription = source.styleLabel },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
            Text(source.styleLabel, style = TextStyleToken.meta.style, color = if (open) c.ink else c.inkSoft, maxLines = 1)
            Canvas(Modifier.size(8.dp, 5.dp)) {
                val w = 1.2.dp.toPx()
                drawPath(Path().apply { moveTo(w, w); lineTo(size.width / 2, size.height - w); lineTo(size.width - w, w) }, if (open) c.ink else c.inkSoft, style = Stroke(w))
            }
        }
        AnchoredPop(open, { open = false }) {
            StylePicker(app, source.id, provider, inBox = true)
        }
    }
}

@Composable
private fun GeneralPage(app: PhoneApp, wide: WideModel, authorizer: GoogleAuthorizer) {
    val c = Ink.colors
    SectionRule("모양", Modifier.padding(horizontal = inset))
    Row(Modifier.padding(horizontal = inset), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
        Check("색과 함께 패턴도 표시", "캘린더마다 모양을 함께 그려요. 모양은 왼쪽 캘린더에서 캘린더마다 골라요.", wide.showsPatterns, Modifier.weight(1f)) {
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
    Setting("기본 캘린더", "새 일정을 만들 때 처음 골라져 있는 캘린더예요.") { DefaultCalendarMenu(app.calendars) }

    // Where memos and ToDos sync, as the phone's 설정 sets it.
    SectionRule("메모·할 일 동기화", Modifier.padding(start = inset, end = inset, top = Metrics.spaceM))
    Column(Modifier.padding(horizontal = inset - Metrics.spaceXl)) { SyncRows(app, authorizer) }
}

/** 마지막으로 쓴 캘린더, or one calendar that can be written to, as an ink menu (Swift's `newEventCalendarMenu`). */
@Composable
private fun DefaultCalendarMenu(calendars: CalendarController) {
    val c = Ink.colors
    val chosen = calendars.chosenNewEventSource
    val shown = chosen ?: calendars.defaultSourceForNewEvent?.let { calendars.sources[it] }
    var open by remember { mutableStateOf(false) }
    Box {
        MenuLabel(chosen?.name ?: "마지막으로 쓴 캘린더", open, calendars.writableSources.isNotEmpty(),
            Modifier.semantics { contentDescription = "기본 캘린더" }, mark = shown?.let { InkMenuSwatch(it.look.ink(c), it.look.shape) }) { open = true }
        InkMenu(open, { open = false }, {
            listOf<InkMenuEntry>(InkMenuEntry.Item("마지막으로 쓴 캘린더", checked = chosen == null) { calendars.choosePreferred(null) }) +
                calendars.writableSources.flatMap { (account, sources) ->
                    listOf(InkMenuEntry.Divider, InkMenuEntry.Section(account.title)) + sources.map { s ->
                        InkMenuEntry.Item(s.name, swatch = InkMenuSwatch(s.look.ink(c), s.look.shape), checked = chosen?.id == s.id) { calendars.choosePreferred(s.id) }
                    }
                }
        })
    }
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

/** A small section title with an ink rule running on after it (Swift's `SectionRule`). */
@Composable
internal fun SectionRule(title: String, modifier: Modifier = Modifier) {
    Row(modifier.semantics { heading() }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
        Text(title, style = TextStyleToken.section.style)
        Spacer(Modifier.weight(1f).height(Metrics.line).background(Ink.colors.ink))
    }
}
