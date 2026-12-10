package dev.yoom.simplify.phone.settings

import dev.yoom.simplify.phone.PhoneSample
import android.content.pm.ApplicationInfo
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.yoom.simplify.CheckScreen
import dev.yoom.simplify.core.calendar.CalendarAccount
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.CalendarStyle
import dev.yoom.simplify.core.calendar.EventText
import dev.yoom.simplify.core.design.MarkShape
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.data.GoogleAuthorizer
import dev.yoom.simplify.data.rememberGoogleAuthorizer
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.calendar.CalendarController
import dev.yoom.simplify.phone.calendar.label
import dev.yoom.simplify.ui.ButtonKind
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.Hairline
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.InkChoiceDialog
import dev.yoom.simplify.ui.InkSheet
import dev.yoom.simplify.ui.InkToggle
import dev.yoom.simplify.ui.LocalShowsPatterns
import dev.yoom.simplify.ui.Mark
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.NoticeBar
import dev.yoom.simplify.ui.PageHeader
import dev.yoom.simplify.ui.SegmentedTabs
import dev.yoom.simplify.ui.Spine
import dev.yoom.simplify.ui.display
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.system
import kotlinx.coroutines.launch

/** 설정: calendar accounts, where memos and ToDos sync, the two shared view settings, the new event's calendar (§1.6). */
@Composable
fun SettingsPage(app: PhoneApp) {
    val model = app.model
    val calendars = app.calendars
    val c = Ink.colors
    val scope = rememberCoroutineScope()
    val authorizer = rememberGoogleAuthorizer()
    // The Apple ID of the iCloud sheet: "" adds one, an address connects that one again.
    var iCloud by remember { mutableStateOf<String?>(null) }
    var shownAccount by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val debuggable = (LocalContext.current.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    Column(Modifier.fillMaxSize()) {
        PageHeader(leading = { Text("설정", Modifier.padding(vertical = Metrics.spaceXs + 1.dp), style = display(22f)) })
        Spine()
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = Metrics.spaceXxxl)) {
            Group("캘린더 계정")
            calendars.accounts.forEach { account ->
                SettingsRow {
                    AccountRow(app, account, Modifier.weight(1f)) { shownAccount = account.id }
                    if (account.status == CalendarAccount.Status.NEEDS_REAUTH) {
                        // As the Mac's 다시 연결: Google signs in again to the same account, iCloud asks for a new app-specific password.
                        DrawnButton("다시 연결", {
                            when (account.provider) {
                                CalendarProviderKind.GOOGLE -> scope.launch { calendars.addGoogleAccount(authorizer, account.email) }
                                else -> { calendars.resetAddState(); iCloud = account.email }
                            }
                        }, kind = ButtonKind.Primary, enabled = calendars.addState != CalendarController.AddState.SigningIn)
                    }
                }
            }
            AddRows(app, authorizer) { calendars.resetAddState(); iCloud = "" }
            Group("메모·할 일 동기화")
            SyncRows(app, authorizer)
            Group("보기")
            SettingsRow {
                Text("주 시작 요일", Modifier.weight(1f), style = system(15f))
                SegmentedTabs(listOf(1 to "일", 2 to "월"), model.weekStart, { model.weekStart = it }, textSize = 13f)
            }
            SettingsRow {
                Text("색 대신 무늬도 보기", Modifier.weight(1f), style = system(15f))
                InkToggle(model.showsPatterns, { model.showsPatterns = it }, "색 대신 무늬도 보기")
            }
            Group("새 일정")
            SettingsRow {
                Text("기본 캘린더", Modifier.weight(1f), style = system(15f))
                NewEventCalendarMenu(calendars)
            }
            // shortcut: remove at A3 end — the A2 check screen, to look into or empty the Drive app folder.
            if (debuggable) {
                Group("개발")
                SettingsRow(Modifier.plainClick { checking = true }) {
                    Text("개발: A2 확인 화면", Modifier.weight(1f), style = system(15f))
                    Text("›", style = system(13f), color = c.inkSoft)
                }
            }
        }
    }
    LaunchedEffect(Unit) { if (PhoneSample.shot == "icloud") iCloud = "" }
    iCloud?.let { known -> ICloudSheet(app, known.ifEmpty { null }) { iCloud = null } }
    shownAccount?.let { id -> calendars.accounts.firstOrNull { it.id == id }?.let { AccountSheet(app, it) { shownAccount = null } } }
    if (checking) {
        Dialog({ checking = false }, DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(c.paper)) { CheckScreen(app.services) }
        }
    }
}

@Composable
private fun AccountRow(app: PhoneApp, account: CalendarController.Account, modifier: Modifier, open: () -> Unit) {
    val c = Ink.colors
    Row(modifier.plainClick(onClick = open), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM + 2.dp)) {
        Box(Modifier.size(26.dp).border(Metrics.line, c.ink), contentAlignment = Alignment.Center) {
            Text(if (account.provider == CalendarProviderKind.GOOGLE) "G" else "i", style = system(12f, FontWeight.W600))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(if (account.provider == CalendarProviderKind.ICLOUD) "iCloud" else account.email, style = system(15f))
            Text(accountDetail(app, account), style = system(12f), color = c.inkSoft)
        }
        if (account.status != CalendarAccount.Status.NEEDS_REAUTH) Text("›", style = system(13f), color = c.inkSoft)
    }
}

private fun accountDetail(app: PhoneApp, account: CalendarController.Account): String {
    val calendars = app.calendars
    if (account.status == CalendarAccount.Status.NEEDS_REAUTH) return "다시 연결해야 해요"
    calendars.problems[account.id]?.let { return it }
    val kind = if (account.provider == CalendarProviderKind.GOOGLE) "Google · " else ""
    (calendars.status as? CalendarController.Status.Offline)?.let { offline ->
        return kind + "오프라인" + (offline.lastSynced?.let { " · ${EventText.shortClock(it, app.model.calendar)}에 맞췄어요" } ?: "")
    }
    return kind + "캘린더 ${account.calendarCount}개"
}

/** One "+ 계정 추가" that asks which, as the Mac's 계정 추가 menu, and how adding goes. */
@Composable
private fun AddRows(app: PhoneApp, authorizer: GoogleAuthorizer, addICloud: () -> Unit) {
    val calendars = app.calendars
    val c = Ink.colors
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    Column {
        Box {
            Text("+ 계정 추가", Modifier.fillMaxWidth().plainClick(calendars.addState != CalendarController.AddState.SigningIn) { menu = true }
                .padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceM + 2.dp), style = system(15f))
            DropdownMenu(menu, { menu = false }, containerColor = c.paper) {
                DropdownMenuItem(text = { Text("Google", style = system(15f)) }, onClick = {
                    menu = false
                    scope.launch { calendars.addGoogleAccount(authorizer) }
                })
                DropdownMenuItem(text = { Text("iCloud", style = system(15f)) }, onClick = { menu = false; addICloud() })
            }
        }
        Hairline()
        // The iCloud sheet tells its own progress.
        if (calendars.addingKind == CalendarProviderKind.GOOGLE) {
            when (val state = calendars.addState) {
                CalendarController.AddState.Idle -> {}
                CalendarController.AddState.SigningIn -> Status("로그인하는 중…")
                is CalendarController.AddState.Importing -> Status("${state.email}의 캘린더를 가져오는 중…")
                is CalendarController.AddState.Done -> Status("${state.email} · 캘린더 ${state.calendars}개를 가져왔어요")
                is CalendarController.AddState.Failed -> NoticeBar(state.message, Modifier.padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceS))
            }
        }
    }
}

@Composable
private fun Status(text: String) =
    Text(text, Modifier.padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceS), style = system(12f), color = Ink.colors.inkSoft)

/** 마지막으로 쓴 캘린더, or one of the calendars a new event can go to (the Mac's 설정 › 일반 › 새 일정). */
@Composable
private fun NewEventCalendarMenu(calendars: CalendarController) {
    val c = Ink.colors
    val chosen = calendars.chosenNewEventSource
    val shown = chosen ?: calendars.defaultSourceForNewEvent?.let { calendars.sources[it] }
    val enabled = calendars.writableSources.isNotEmpty()
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.plainClick(enabled) { menu = true }.semantics { contentDescription = "기본 캘린더, ${chosen?.name ?: "마지막으로 쓴 캘린더"}" },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
            shown?.let { Mark(it.look.ink, size = 10.dp, outlined = false, shape = it.look.shape) }
            Text(chosen?.name ?: "마지막으로 쓴 캘린더", style = system(15f), maxLines = 1, color = if (enabled) c.ink else c.inkFaint)
            Text("›", style = system(13f), color = c.inkSoft)
        }
        DropdownMenu(menu, { menu = false }, containerColor = c.paper) {
            fun pick(id: String?) {
                menu = false
                calendars.choosePreferred(id)
            }
            DropdownMenuItem(text = { Text((if (chosen == null) "✓ " else "") + "마지막으로 쓴 캘린더", style = system(15f)) }, onClick = { pick(null) })
            calendars.writableSources.forEach { (account, sources) ->
                Text(account.title, Modifier.padding(horizontal = Metrics.spaceL, vertical = Metrics.spaceXs), style = system(12f, FontWeight.W600), color = c.inkSoft)
                sources.forEach { source ->
                    DropdownMenuItem(text = { Text((if (chosen?.id == source.id) "✓ " else "") + source.name, style = system(15f)) }, onClick = { pick(source.id) })
                }
            }
        }
    }
}

// Sync

/** 메모·할 일 동기화: off, or Google Drive (Android has no iCloud Drive). */
@Composable
private fun SyncRows(app: PhoneApp, authorizer: GoogleAuthorizer) {
    val sync = app.sync
    val c = Ink.colors
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf(false) }
    val googleAccounts = app.calendars.accounts.filter { it.provider == CalendarProviderKind.GOOGLE }
    fun useDrive(account: Pair<String, String>?, loginHint: String? = null) {
        scope.launch { sync.useDrive(account, authorizer, loginHint) }
    }

    // Not while signing in: the sign-in finishing would connect Google Drive over what was picked.
    SettingsRow(Modifier.plainClick(!sync.isSigningIn) { sync.disconnect() }) { Radio("끄기", "이 휴대폰에만 둬요", !sync.isOn) }
    SettingsRow {
        Box(Modifier.weight(1f).plainClick(!sync.isSigningIn) { if (googleAccounts.isEmpty()) useDrive(null) else choosing = true }) {
            Radio("Google Drive", driveDetail(app), sync.isOn)
        }
        if (sync.problem?.needsSignIn == true) {
            DrawnButton("다시 연결", { useDrive(null, sync.driveEmail) }, kind = ButtonKind.Primary, enabled = !sync.isSigningIn)
        }
    }
    sync.signInProblem?.let { NoticeBar(it, Modifier.padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceS)) }
    // A sign-in that failed for the reason the last pass did says it once.
    sync.problem?.takeIf { it.message != sync.signInProblem && sync.isOn }?.let {
        NoticeBar(it.message, Modifier.padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceS))
    }
    Text("모든 기기가 같은 저장소를 골라야 서로 보여요. Android는 Google Drive만 쓸 수 있어요.",
        Modifier.padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceM), style = system(12f), color = c.inkSoft)
    if (choosing) {
        InkChoiceDialog("Google Drive에 쓸 계정", { choosing = false },
            googleAccounts.map { account -> account.email to { useDrive(account.id to account.email) } } +
                ("다른 계정으로 로그인" to { useDrive(null) }))
    }
}

private fun driveDetail(app: PhoneApp): String {
    val sync = app.sync
    if (sync.isSigningIn) return "로그인하는 중…"
    val email = sync.driveEmail ?: return "Google 계정의 앱 전용 공간"
    if (sync.isSyncing) return "$email · 맞추는 중…"
    val last = sync.lastSyncedAt ?: return email
    return "$email · ${EventText.shortClock(last, app.model.calendar)}에 맞췄어요"
}

@Composable
private fun Radio(title: String, detail: String, isOn: Boolean) {
    val c = Ink.colors
    Row(Modifier.semantics(mergeDescendants = true) { selected = isOn; role = Role.RadioButton }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM + 2.dp)) {
        Canvas(Modifier.size(18.dp)) {
            val edge = Metrics.lineBox.toPx()
            drawCircle(c.ink, size.width / 2 - edge / 2, style = Stroke(edge))
            if (isOn) drawCircle(c.ink, 4.dp.toPx())
        }
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = system(15f))
            Text(detail, style = system(12f, tabular = true), color = c.inkSoft)
        }
    }
}

// Parts

@Composable
private fun Group(title: String) = Text(title, Modifier.padding(start = Metrics.spaceXl, end = Metrics.spaceXl, top = Metrics.spaceL, bottom = Metrics.spaceXs)
    .semantics { heading() }, style = system(12f, FontWeight.W600), color = Ink.colors.inkSoft)

@Composable
private fun SettingsRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceM + 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM), content = content)
        Hairline()
    }
}

// Sheets

/** An account's calendars, each shown or hidden and drawn in its own colour and shape, and 연결 끊기. */
@Composable
private fun AccountSheet(app: PhoneApp, account: CalendarController.Account, onDismiss: () -> Unit) {
    val calendars = app.calendars
    val c = Ink.colors
    val scope = rememberCoroutineScope()
    var confirming by remember { mutableStateOf(false) }
    // The calendar whose colours and shapes are open under it.
    var styling by remember { mutableStateOf<String?>(null) }
    val sources = calendars.sourcesByAccount.firstOrNull { it.first.id == account.id }?.second.orEmpty()
    InkSheet(onDismiss) { close ->
        Row(Modifier.fillMaxWidth().padding(Metrics.spaceXl), verticalAlignment = Alignment.CenterVertically) {
            Text(if (account.provider == CalendarProviderKind.ICLOUD) "iCloud" else account.email, Modifier.weight(1f), style = display(20f))
            DrawnButton("닫기", close)
        }
        Spine()
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = Metrics.spaceXxxl), horizontalAlignment = Alignment.CenterHorizontally) {
            sources.forEach { source ->
                SettingsRow {
                    // A holiday calendar stays red words; its look is not the person's to pick.
                    Row(Modifier.weight(1f).plainClick(!source.isHoliday) { styling = if (styling == source.id) null else source.id }
                        .semantics(mergeDescendants = true) { contentDescription = "${source.name} 색과 모양"; stateDescription = source.styleLabel },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM + 2.dp)) {
                        Mark(source.look.ink, size = 10.dp, outlined = false, shape = source.look.shape)
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(source.name, style = system(15f))
                            if (!source.isHoliday) Text(source.styleLabel, style = system(12f), color = c.inkSoft)
                        }
                    }
                    InkToggle(source.isVisible, { calendars.setVisible(source.id, it) }, "${source.name} 보이기")
                }
                if (styling == source.id) {
                    StylePicker(app, source.id, account.provider)
                    Hairline()
                }
            }
            DrawnButton("연결 끊기", { confirming = true }, Modifier.padding(top = Metrics.spaceXxl), kind = ButtonKind.DangerText)
        }
        if (confirming) {
            InkChoiceDialog("이 계정의 캘린더를 이 휴대폰에서 지울까요?", { confirming = false }, listOf("연결 끊기" to {
                scope.launch { calendars.disconnect(account.id) }
                close()
            }), message = "캘린더 서비스의 일정은 그대로 남아요.", danger = setOf("연결 끊기"))
        }
    }
}

/**
 * A calendar's colour (자동, the nine palette colours, or any as `#rrggbb`) and the shape its marks take with
 * patterns on, as the Mac's `StylePop`. Kept as a synced setting ([dev.yoom.simplify.core.calendar.CalendarStyles]).
 */
@Composable
private fun StylePicker(app: PhoneApp, sourceID: String, provider: CalendarProviderKind) {
    val calendars = app.calendars
    val c = Ink.colors
    val source = calendars.sources[sourceID] ?: return
    var customColor by remember { mutableStateOf(false) }
    fun set(change: (CalendarStyle) -> CalendarStyle) = calendars.setStyle(source.id, change(source.style))
    Column(Modifier.fillMaxWidth().background(c.raised).padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceM),
        verticalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
        Text("개인 색", style = system(12f, FontWeight.W600))
        SwatchGrid(listOf<Palette?>(null) + Palette.entries) { palette ->
            Swatch(palette?.label ?: "자동 색", source.style.hex == null && source.style.palette == palette, { set { it.copy(palette = palette, hex = null) } }) {
                if (palette == null) AutoFace() else Box(Modifier.fillMaxSize().background(c.ink(palette)))
            }
        }
        Text(if (source.style.hex == null) "다른 색" else "직접 고른 색 · 바꾸기", Modifier.plainClick { customColor = true }, style = system(13f))
        Text("자동은 ${provider.label} 색(${source.autoPalette.label})에 가장 가까운 색이에요.", style = system(12f), color = c.inkSoft)
        Text("모양", Modifier.padding(top = Metrics.spaceXs), style = system(12f, FontWeight.W600))
        SwatchGrid(listOf<MarkShape?>(null) + MarkShape.entries) { shape ->
            Swatch(shape?.label ?: "자동 모양", source.style.shape == shape, { set { it.copy(shape = shape) } }) {
                if (shape == null) AutoFace() else Box(Modifier.fillMaxSize().border(Metrics.line, c.shade), contentAlignment = Alignment.Center) {
                    // In the calendar's own colour, as its marks will show.
                    CompositionLocalProvider(LocalShowsPatterns provides true) { Mark(source.look.ink, size = 14.dp, outlined = false, shape = shape) }
                }
            }
        }
        Text(if (LocalShowsPatterns.current) "자동은 색에 맞는 모양이에요." else "보기 › 색 대신 무늬도 보기를 켜면 달력에 보여요.", style = system(12f), color = c.inkSoft)
    }
    if (customColor) HexColorDialog(source.style.hex ?: "", { customColor = false }) { hex -> set { it.copy(hex = hex) } }
}

@Composable
private fun <T> SwatchGrid(items: List<T>, cell: @Composable (T) -> Unit) {
    // Room for the chosen one's ring, which stands outside its swatch.
    Column(Modifier.padding(Metrics.spaceXs), verticalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
        items.chunked(5).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceL)) { row.forEach { cell(it) } }
        }
    }
}

@Composable
private fun Swatch(name: String, chosen: Boolean, pick: () -> Unit, face: @Composable () -> Unit) {
    val c = Ink.colors
    // The one in use stands in an ink square, as on the Mac.
    Box(Modifier.size(28.dp).drawBehind {
        if (chosen) {
            val out = 4.dp.toPx()
            val w = 2.dp.toPx()
            drawRect(c.ink, Offset(-out + w / 2, -out + w / 2), Size(size.width + 2 * out - w, size.height + 2 * out - w), style = Stroke(w))
        }
    }.plainClick(onClick = pick).semantics(mergeDescendants = true) { contentDescription = name; selected = chosen }) { face() }
}

@Composable
private fun AutoFace() {
    val c = Ink.colors
    Box(Modifier.fillMaxSize().drawBehind {
        val w = Metrics.line.toPx()
        drawRect(c.inkSoft, Offset(w / 2, w / 2), Size(size.width - w, size.height - w),
            style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx()))))
    }, contentAlignment = Alignment.Center) {
        Text("자동", style = system(10f, FontWeight.W600), color = c.inkSoft)
    }
}

/** The colour wheel's place on Android: a `#rrggbb` with its swatch, as the Mac stores it. */
@Composable
private fun HexColorDialog(initial: String, onDismiss: () -> Unit, apply: (String) -> Unit) {
    val c = Ink.colors
    var text by remember { mutableStateOf(initial.ifEmpty { "#" }) }
    val rgb = CalendarStyle.rgb(text)
    Dialog(onDismiss) {
        Column(Modifier.fillMaxWidth().background(c.paper).border(Metrics.line, c.ink).padding(Metrics.spaceXl),
            verticalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
            Text("다른 색", style = system(15f, FontWeight.W600))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
                Box(Modifier.size(28.dp).border(Metrics.line, c.ink).background(rgb?.let { androidx.compose.ui.graphics.Color(0xFF000000.toInt() or it) } ?: c.paper))
                Box(Modifier.weight(1f).border(Metrics.line, c.ink).padding(Metrics.spaceM)) {
                    BasicTextField(text, { text = it.trim().take(7) }, textStyle = system(15f, tabular = true).copy(color = c.ink), singleLine = true,
                        cursorBrush = SolidColor(c.ink), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "색 코드" })
                }
            }
            Text("#rrggbb로 적어요. 다른 기기에도 같은 색으로 보여요.", style = system(12f), color = c.inkSoft)
            Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
                Spacer(Modifier.weight(1f))
                DrawnButton("취소", onDismiss)
                DrawnButton("적용", {
                    rgb?.let { apply("#%06x".format(it)) }
                    onDismiss()
                }, kind = ButtonKind.Primary, enabled = rgb != null)
            }
        }
    }
}

/**
 * iCloud over CalDAV: the Apple ID and an app-specific password, checked against iCloud (Android has no EventKit).
 * Connecting a known account again ([knownAppleID]) keeps its Apple ID and asks only for a new password.
 */
@Composable
private fun ICloudSheet(app: PhoneApp, knownAppleID: String?, onDismiss: () -> Unit) {
    val calendars = app.calendars
    val c = Ink.colors
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    var appleID by remember { mutableStateOf(knownAppleID ?: "") }
    var password by remember { mutableStateOf("") }
    val adding = calendars.addingKind == CalendarProviderKind.ICLOUD
    InkSheet(onDismiss) { close ->
        LaunchedEffect(calendars.addState) {
            if (adding && calendars.addState is CalendarController.AddState.Done) close()
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = Metrics.spaceXl).padding(top = Metrics.spaceS, bottom = Metrics.spaceM),
            verticalAlignment = Alignment.CenterVertically) {
            DrawnButton("취소", close)
            Spacer(Modifier.weight(1f))
            Text(if (knownAppleID == null) "iCloud 계정 추가" else "iCloud 다시 연결", style = system(15f, FontWeight.W600))
            Spacer(Modifier.weight(1f))
            DrawnButton("연결", { scope.launch { calendars.addICloudAccount(appleID, password) } }, kind = ButtonKind.Primary,
                enabled = appleID.isNotBlank() && password.isNotBlank() && calendars.addState != CalendarController.AddState.SigningIn)
        }
        // The Mac's guide (SettingsModal `iCloudForm`).
        Column(Modifier.verticalScroll(rememberScrollState()).imePadding().padding(horizontal = Metrics.spaceXl).padding(bottom = Metrics.spaceXxxl),
            verticalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
            Text("iCloud 캘린더 일정을 이 휴대폰으로 가져와요. Apple ID 암호 대신, 이 앱에만 쓰는 앱 전용 암호로 연결해요.", style = system(15f))
            Column(verticalArrangement = Arrangement.spacedBy(Metrics.spaceXs)) {
                Text("앱 전용 암호 만들기", style = system(15f, FontWeight.W600))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
                    Text("1. account.apple.com에 로그인해요.", style = system(15f))
                    DrawnButton("열기", { uri.openUri("https://account.apple.com/account/manage") }, kind = ButtonKind.Text)
                }
                Text("2. 로그인 및 보안 › 앱 전용 암호에서 새 암호를 만들어요. 이름은 \"Simplify\"면 돼요.", style = system(15f))
                Text("3. 나온 암호를 아래에 붙여 넣어요.", style = system(15f))
                Text("이중 인증을 켠 계정에서만 앱 전용 암호를 만들 수 있어요.", Modifier.padding(top = Metrics.spaceXxs), style = system(12f), color = c.inkSoft)
            }
            BoxField(appleID, { appleID = it }, "name@icloud.com", "Apple ID", enabled = knownAppleID == null, keyboard = KeyboardType.Email)
            BoxField(password, { password = it }, "abcd-efgh-ijkl-mnop", "앱 전용 암호", secret = true, keyboard = KeyboardType.Password)
            // `KeystoreCredentialStore` seals it with a key that never leaves this device.
            Text("암호는 이 휴대폰에만 저장해요.", style = system(12f), color = c.inkSoft)
            if (adding) {
                when (val state = calendars.addState) {
                    CalendarController.AddState.SigningIn -> Status("연결하는 중…")
                    is CalendarController.AddState.Importing -> Status("${state.email}의 캘린더를 가져오는 중…")
                    is CalendarController.AddState.Failed -> NoticeBar(state.message)
                    else -> {}
                }
            }
        }
    }
}

@Composable
private fun BoxField(value: String, onChange: (String) -> Unit, prompt: String, label: String, enabled: Boolean = true, secret: Boolean = false,
                     keyboard: KeyboardType = KeyboardType.Text) {
    val c = Ink.colors
    BasicTextField(
        value, onChange, Modifier.fillMaxWidth().border(Metrics.line, c.ink).padding(Metrics.spaceM).semantics { contentDescription = label },
        enabled = enabled, singleLine = true, textStyle = system(15f).copy(color = if (enabled) c.ink else c.inkSoft), cursorBrush = SolidColor(c.ink),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Text(prompt, style = system(15f), color = c.inkFaint)
                inner()
            }
        },
    )
}
