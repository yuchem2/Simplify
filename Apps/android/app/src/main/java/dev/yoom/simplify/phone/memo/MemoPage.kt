package dev.yoom.simplify.phone.memo

import androidx.activity.compose.BackHandler
import dev.yoom.simplify.phone.OnceHint
import dev.yoom.simplify.phone.PhoneSample
import kotlinx.coroutines.delay
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.yoom.simplify.core.mobile.MemoSession
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.MemoMath
import dev.yoom.simplify.core.store.TextRange
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.PhoneModel
import dev.yoom.simplify.ui.ButtonKind
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.NoticeBar
import dev.yoom.simplify.ui.PeriodHeader
import dev.yoom.simplify.ui.ScopeSegment
import dev.yoom.simplify.ui.SegmentedTabs
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.stepSwipe
import dev.yoom.simplify.ui.system
import java.io.File
import java.time.Instant

/**
 * 메모 (Swift's `MemoPage` and `MemoBox`): the picked period's memos under their tabs. Reading shows
 * tables, formulas and attachments as the Mac draws them; a tap starts writing, with the format bar
 * over the keyboard (docs/MOBILE_SCREENS.md §1.3).
 */
@Composable
fun MemoPage(app: PhoneApp) {
    val model = app.model
    var writing by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (PhoneSample.shot == "write") { delay(2500); writing = true }
    }
    Column(Modifier.fillMaxSize()) {
        // Writing, sideways belongs to the letters: picking them, moving the caret.
        Box(Modifier.stepSwipe(!model.isEditingMemo) { model.step(it) }) {
            PeriodHeader(model) {
                if (writing || finding) DrawnButton("완료", { finding = false; writing = false }) else ScopeSegment(model)
            }
        }
        MemoBox(app, model, writing, { writing = it }, finding, { finding = it })
    }
}

/**
 * The memo box: tabs, the letters read or written, the format bar and its sheets. The wide screen's panel
 * (Swift's iPad `DayPanelMemo`) shows it for its own [period] without the tabs ([showsTabs]), as tall as its
 * letters ([fitsText]; in 하나씩 at least [minHeight]), its bar pinned at the panel's foot ([pinnedBar]), with no swipe to
 * another day and no inset of its own.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun MemoBox(
    app: PhoneApp, model: PhoneModel, writing: Boolean, setWriting: (Boolean) -> Unit, finding: Boolean, setFinding: (Boolean) -> Unit,
    period: Period = model.period, showsTabs: Boolean = true, fitsText: Boolean = false, minHeight: Dp = 0.dp,
    /** Off while something over the box (the wide screen's settings or event popover) takes Back first. */
    backEnds: Boolean = true,
    /** The wide panel's foot, where the format or 찾기 bar is drawn instead of under the letters. */
    pinnedBar: MutableState<(@Composable () -> Unit)?>? = null,
) {
    val memos = app.memos
    val context = LocalContext.current
    val c = Ink.colors
    // The phone's page takes a note asked for from elsewhere (a widget, a ToDo); the panel opens its own.
    val requestedNote = if (showsTabs) model.requestedNote else null
    var replacing by remember { mutableStateOf(false) }
    var linking by remember { mutableStateOf<PhoneMemos.LinkTarget?>(null) }
    var linkText by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<PhoneMemos.Tab?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<PhoneMemos.Tab?>(null) }
    var picking by remember { mutableStateOf(false) }
    var pickingTodo by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf<File?>(null) }

    // The editor stays on screen while a field of its own (찾기, 링크) has the keyboard, and under what it opened.
    val showsEditor = writing || finding || linking != null || memos.formulaDraft != null || memos.pickedCard != null || picking || pickingTodo || saving != null

    fun endEditing() {
        setFinding(false)
        linking = null
        memos.formulaDraft = null
        memos.pickedCard = null
        pickingTodo = false
        picking = false
        setWriting(false)
    }

    // Back with the editor open (the keyboard already away) ends writing before it would leave the tab.
    BackHandler(enabled = showsEditor && backEnds) { endEditing() }
    var wasShowing by remember { mutableStateOf(false) }
    LaunchedEffect(showsEditor) {
        model.isEditingMemo = showsEditor
        if (wasShowing && !showsEditor) {
            memos.tidyChips()
            memos.flush()
        }
        wasShowing = showsEditor
    }
    LaunchedEffect(finding) { memos.isFinding = finding }
    // The keyboard put away (the back key): writing ends, as when iOS's text view gives it up.
    val imeVisible = WindowInsets.isImeVisible
    var imeWasVisible by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible) {
        if (imeWasVisible && !imeVisible && writing && !finding && linking == null && memos.formulaDraft == null && !pickingTodo) setWriting(false)
        imeWasVisible = imeVisible
    }
    var openedPeriod by remember { mutableStateOf<Period?>(null) }
    LaunchedEffect(period.scope, period.key) {
        if (openedPeriod != null && openedPeriod != period) endEditing()
        openedPeriod = period
        memos.open(period, requestedNote)
        if (showsTabs) model.requestedNote = null
    }
    LaunchedEffect(requestedNote) {
        val note = requestedNote ?: return@LaunchedEffect
        memos.open(period, note)
        model.requestedNote = null
    }
    // A ToDo changed (here, in 할 일, or by a sync): the open memo's chips show it.
    LaunchedEffect(model.diaryRevision) { memos.refreshChips() }
    DisposableEffect(Unit) {
        onDispose {
            pinnedBar?.value = null
            // The tab bar or a link took the page away: writing ends with it, and what waits is written.
            memos.isFinding = false
            memos.formulaDraft = null
            memos.pickedCard = null
            memos.tidyChips()
            memos.flush()
            model.isEditingMemo = false
        }
    }

    fun openFile(ref: MemoAttachments.Ref) {
        val file = memos.file(ref) ?: return
        if (!open(context, file)) memos.notice = "이 파일을 열 수 있는 앱이 없어요."
    }

    val pictures = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        picking = false
        memos.attach(context, uris, pictures = true)
        setWriting(true)
    }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        picking = false
        memos.attach(context, uris, pictures = false)
        setWriting(true)
    }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val file = saving
        saving = null
        if (uri != null && file != null) {
            runCatching { context.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } }
        }
        setWriting(true)
    }

    Column(if (fitsText) Modifier.fillMaxWidth().heightIn(min = minHeight) else Modifier.fillMaxSize()) {
        if (showsTabs) TabRow(memos, period, onRename = { renameText = it.name; renaming = it }, onDelete = { tab ->
            val id = tab.id ?: return@TabRow
            if (memos.asksToDelete(id)) deleting = tab else memos.delete(id)
        })
        if (showsTabs && !showsEditor && memos.tabs.any { it.id != null && it.name != PhoneMemos.periodName(period.scope) }) {
            OnceHint(app, "hintMemoTabMenu", "메모 탭을 길게 누르면 이름 바꾸기·옮기기·지우기를 할 수 있어요.",
                Modifier.padding(horizontal = Metrics.spaceL).padding(top = Metrics.spaceS))
        }
        Box(if (fitsText) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth()) {
            if (memos.isUnreadable) {
                Text("이 메모는 이 버전에서 열 수 없어요. 앱을 업데이트해 주세요.", Modifier.padding(Metrics.spaceXl), style = system(15f), color = c.inkSoft)
            } else {
                MemoEditor(
                    memos, writing = showsEditor, placeholder = placeholder(period.scope),
                    onFocus = { if (!it && writing) setWriting(false) },
                    onStartWriting = { setWriting(true) },
                    onOpenCard = { openFile(it) },
                    onOpenLink = { address ->
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address))) }
                    },
                    modifier = if (fitsText) Modifier.fillMaxWidth() else Modifier.fillMaxSize().stepSwipe(!showsEditor && showsTabs) { model.step(it) },
                    inset = showsTabs,
                )
            }
        }
        // Under short letters, down to [minHeight]: a tap there writes on after the last letter, as one on the letters' empty end does.
        // Hidden from TalkBack, whose double tap on the letters already starts writing.
        if (fitsText && !memos.isUnreadable) Spacer(Modifier.weight(1f).fillMaxWidth().clearAndSetSemantics {}.plainClick(role = null) {
            memos.pick(TextRange(memos.text.length, memos.text.length))
            setWriting(true)
        })
        val bar: (@Composable () -> Unit)? = if (finding) {{
            Column(Modifier.fillMaxWidth().background(c.raised).drawBehind { drawLine(c.ink, Offset.Zero, Offset(size.width, 0f), Metrics.line.toPx()) }
                .padding(horizontal = Metrics.spaceM, vertical = Metrics.spaceXs)) {
                FindBar(memos, replacing, { replacing = it }) {
                    // 닫기: the place shown is picked, and writing goes on there.
                    memos.foundPlace?.second?.let(memos::pick)
                    setFinding(false)
                    setWriting(true)
                }
            }
        }} else if (writing) {{
            Box(Modifier.fillMaxWidth().background(c.raised).drawBehind { drawLine(c.ink, Offset.Zero, Offset(size.width, 0f), Metrics.line.toPx()) }
                .padding(vertical = Metrics.spaceXs)) {
                FormatBar(
                    memos,
                    find = {
                        // The picked words within one line are looked for, as the Mac's ⌘F.
                        val picked = memos.selection
                        if (!picked.isEmpty && picked.end <= memos.text.length) {
                            val words = memos.text.substring(picked)
                            if ('\n' !in words) memos.findQuery = words
                        }
                        setFinding(true)
                    },
                    link = {
                        val target = memos.linkTarget()
                        if (target == null) {
                            memos.notice = "링크는 한 줄, 한 칸 안의 글자에 넣을 수 있어요."
                        } else {
                            linkText = target.address ?: ""
                            linking = target
                        }
                    },
                    photos = {
                        if (memos.canEdit) {
                            picking = true
                            pictures.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                    },
                    files = {
                        if (memos.canEdit) {
                            picking = true
                            documents.launch(arrayOf("*/*"))
                        }
                    },
                    todo = { if (memos.canEdit) pickingTodo = true },
                )
            }
        }} else null
        val notice = memos.notice
        val waiting = memos.waitingPeriod
        val open = memos.period
        val notices: (@Composable () -> Unit)? = if (!memos.isDiverged && notice == null && (waiting == null || open == null)) null else {{
            if (memos.isDiverged) {
                // First: it stays resolvable whatever the page moved on to.
                Column(Modifier.padding(horizontal = Metrics.spaceL).padding(bottom = Metrics.spaceS), verticalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
                    NoticeBar(PhoneMemos.DIVERGED)
                    if (notice != null && notice != PhoneMemos.DIVERGED) NoticeBar(notice, warning = false, action = "닫기" to { memos.notice = null })
                    Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
                        DrawnButton("내 글을 새 메모로", { memos.resolveDiverged(MemoSession.Resolution.SAVE_AS_NEW_MEMO) }, kind = ButtonKind.Primary)
                        DrawnButton("다른 기기 것 따르기", { memos.resolveDiverged(MemoSession.Resolution.TAKE_THEIRS) }, kind = ButtonKind.DangerText)
                    }
                }
            }
            if (waiting != null && open != null) {
                // The page moved on, but the open memo's letters are not saved yet: said plainly.
                NoticeBar("${PhoneMemos.name(open)} 메모를 아직 저장하지 못해 이 메모를 보여 주고 있어요. 저장되면 ${PhoneMemos.name(waiting)}로 넘어가요.",
                    Modifier.padding(horizontal = Metrics.spaceL).padding(bottom = Metrics.spaceS))
            } else if (!memos.isDiverged && notice != null) {
                NoticeBar(notice, Modifier.padding(horizontal = Metrics.spaceL).padding(bottom = Metrics.spaceS), warning = false, action = "닫기" to { memos.notice = null })
            }
        }}
        // The wide panel pins the notices and the bar at its foot, outside its scroll ([pinnedBar]); elsewhere they stand under the letters.
        if (pinnedBar == null) {
            bar?.invoke()
            notices?.invoke()
        } else SideEffect {
            pinnedBar.value = if (bar == null && notices == null) null else {{
                Column {
                    notices?.invoke()
                    bar?.invoke()
                }
            }}
        }
    }

    linking?.let { target ->
        fun end() {
            linking = null
            setWriting(true)
        }
        val focus = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { end() },
            title = { Text(if (target.address == null) "링크 넣기" else "링크 고치기", style = system(17f, FontWeight.W600)) },
            text = { Field(linkText, { linkText = it }, "https://", Modifier.fillMaxWidth().focusRequester(focus), ImeAction.Done) },
            confirmButton = {
                DrawnButton(if (target.address == null) "넣기" else "고치기", {
                    if (!memos.putLink(linkText, target.range)) memos.notice = "http, https, mailto 주소만 넣을 수 있어요."
                    end()
                }, kind = ButtonKind.Primary)
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM), verticalAlignment = Alignment.CenterVertically) {
                    if (target.address != null) DrawnButton("링크 지우기", { memos.removeLink(target.range); end() }, kind = ButtonKind.DangerText)
                    DrawnButton("취소", { end() })
                }
            },
            containerColor = c.paper,
        )
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    }

    renaming?.let { tab ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("이름 바꾸기", style = system(17f, FontWeight.W600)) },
            text = { Field(renameText, { renameText = it }, "이름", Modifier.fillMaxWidth()) },
            confirmButton = { DrawnButton("바꾸기", { renaming = null; tab.id?.let { memos.rename(it, renameText, tab.name) } }, kind = ButtonKind.Primary) },
            dismissButton = { DrawnButton("취소", { renaming = null }) },
            containerColor = c.paper,
        )
    }

    deleting?.let { tab ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            text = { Text(PhoneMemos.deleteQuestion(tab.name), style = system(15f)) },
            confirmButton = { DrawnButton("지우기", { deleting = null; tab.id?.let(memos::delete) }, kind = ButtonKind.Danger) },
            dismissButton = { DrawnButton("취소", { deleting = null }) },
            containerColor = c.paper,
        )
    }

    memos.formulaDraft?.let { draft ->
        FormulaSheet(draft, put = memos::putFormula) {
            memos.formulaDraft = null
            setWriting(true)
        }
    }

    memos.pickedCard?.let { card ->
        fun close() {
            memos.pickedCard = null
            setWriting(true)
        }
        ModalBottomSheet(sheetMaxWidth = androidx.compose.ui.unit.Dp.Unspecified, onDismissRequest = { close() }, containerColor = c.paper, shape = androidx.compose.ui.graphics.RectangleShape) {
            Column(Modifier.padding(bottom = Metrics.spaceXl)) {
                Text(card.ref.name, Modifier.padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceS), style = system(13f), color = c.inkSoft)
                SheetRow("열기") { memos.pickedCard = null; openFile(card.ref); setWriting(true) }
                // As the Mac's card menu: the file itself, for another app or a folder.
                if (memos.state(card.ref) is PhoneMemos.AttachmentState.Ready) {
                    val file = memos.attachmentStore.file(card.ref)
                    SheetRow("복사") {
                        runCatching {
                            val clip = ClipData.newUri(context.contentResolver, card.ref.name, uri(context, file))
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
                        }
                        close()
                    }
                    SheetRow("다른 이름으로 저장…") {
                        memos.pickedCard = null
                        saving = file
                        saveAs.launch(card.ref.name)
                    }
                }
                SheetRow("첨부 지우기", danger = true) { memos.pickedCard = null; memos.removeAttachment(card); setWriting(true) }
                SheetRow("취소", action = { close() })
            }
        }
    }

    if (pickingTodo) {
        TodoPickSheet(memos, period) { id ->
            pickingTodo = false
            id?.let(memos::insertChip)
            setWriting(true)
        }
    }
}

private fun placeholder(scope: PeriodScope) = when (scope) {
    PeriodScope.DAY -> "이날의 메모를 적어요"
    PeriodScope.WEEK -> "이번 주의 메모를 적어요"
    PeriodScope.MONTH -> "이번 달의 메모를 적어요"
}

/** The file through the app's FileProvider (`res/xml/memo_files.xml`), for another app to read. */
private fun uri(context: Context, file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

/** An attached file in the app that shows its kind; false when none can, or the provider is missing. */
private fun open(context: Context, file: File): Boolean = try {
    val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri(context, file), type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    true
} catch (e: ActivityNotFoundException) {
    false
} catch (e: IllegalArgumentException) {
    false
}

/** 하루 · 회의록 · + 새 메모, the open one underlined with a 3 dp ink bar; holding a tab gives its menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabRow(memos: PhoneMemos, period: Period, onRename: (PhoneMemos.Tab) -> Unit, onDelete: (PhoneMemos.Tab) -> Unit) {
    val c = Ink.colors
    Box(Modifier.fillMaxWidth().drawBehind { drawLine(c.ink, Offset(0f, size.height - Metrics.line.toPx() / 2), Offset(size.width, size.height - Metrics.line.toPx() / 2), Metrics.line.toPx()) }) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Metrics.spaceXs)) {
            val tabs = memos.tabs
            val ids = tabs.mapNotNull { it.id }
            for (tab in tabs) {
                val isOn = tab.id == memos.noteID
                var menu by remember { mutableStateOf(false) }
                Box {
                    Column(
                        Modifier.width(IntrinsicSize.Max).combinedClickable(remember { MutableInteractionSource() }, null, role = Role.Tab,
                            onLongClick = { if (tab.id != null) menu = true }) { memos.choose(tab.id) }
                            .semantics { selected = isOn },
                    ) {
                        Text(tab.name, Modifier.padding(start = Metrics.spaceL, end = Metrics.spaceL, top = Metrics.spaceS, bottom = 7.dp),
                            style = system(13f, if (isOn) FontWeight.W600 else FontWeight.W400), color = if (isOn) c.ink else c.inkSoft)
                        Box(Modifier.fillMaxWidth().height(3.dp).background(if (isOn) c.ink else androidx.compose.ui.graphics.Color.Transparent))
                    }
                    val id = tab.id
                    if (id != null) {
                        val index = ids.indexOf(id)
                        DropdownMenu(menu, { menu = false }, containerColor = c.paper) {
                            Choice("이름 바꾸기", null) { menu = false; onRename(tab) }
                            if (ids.size > 1) {
                                Choice("앞으로 옮기기", null, enabled = index > 0 && memos.canMove(id)) { menu = false; memos.move(id, -1) }
                                Choice("뒤로 옮기기", null, enabled = index < ids.size - 1 && memos.canMove(id)) { menu = false; memos.move(id, 1) }
                            }
                            HorizontalDivider(color = c.shade)
                            Choice("메모 지우기", null, danger = true) { menu = false; onDelete(tab) }
                        }
                    }
                }
            }
            Text("+ 새 메모", Modifier.plainClick { memos.create() }.padding(start = Metrics.spaceL, end = Metrics.spaceL, top = Metrics.spaceS, bottom = 10.dp),
                style = system(13f), color = c.inkSoft)
        }
    }
}

@Composable
private fun SheetRow(title: String, danger: Boolean = false, detail: String? = null, action: () -> Unit) {
    val c = Ink.colors
    Row(Modifier.fillMaxWidth().plainClick(onClick = action).padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceM + 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = system(15f), color = if (danger) c.danger else c.ink, maxLines = 2)
        detail?.let { Text(it, style = system(13f), color = c.inkSoft) }
    }
}

/** 수식 넣기·고치기: LaTeX typed, drawn under it as it will show, or why it cannot be (Swift's `FormulaSheet`). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FormulaSheet(start: PhoneMemos.FormulaDraft, put: (PhoneMemos.FormulaDraft) -> Unit, close: () -> Unit) {
    val c = Ink.colors
    var draft by remember { mutableStateOf(start) }
    val latex = MemoMath.oneLine(draft.latex)
    val focus = remember { FocusRequester() }
    fun done() {
        put(draft)
        close()
    }
    ModalBottomSheet(sheetMaxWidth = androidx.compose.ui.unit.Dp.Unspecified, onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = c.paper,
        shape = androidx.compose.ui.graphics.RectangleShape) {
        Column(Modifier.padding(horizontal = Metrics.spaceXl).padding(bottom = Metrics.spaceXxl), verticalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DrawnButton("취소", close)
                Spacer(Modifier.weight(1f))
                Text(if (draft.editing == null) "수식 넣기" else "수식 고치기", style = system(15f, FontWeight.W600))
                Spacer(Modifier.weight(1f))
                DrawnButton(if (draft.editing == null) "넣기" else "고치기", { done() }, kind = ButtonKind.Primary, enabled = latex.isNotEmpty())
            }
            if (draft.editing == null) {
                SegmentedTabs(listOf(false to "글 속에", true to "한 줄로"), draft.isDisplay, { draft = draft.copy(isDisplay = it) }, textSize = 12f)
            }
            Field(draft.latex, { draft = draft.copy(latex = it) }, "\\frac{a}{b}", Modifier.fillMaxWidth().focusRequester(focus), ImeAction.Done, monospace = true) {
                if (latex.isNotEmpty()) done()
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                val density = LocalDensity.current
                val size = with(density) { (if (draft.isDisplay) 19f else 16f).dp.toPx() }
                val made = FormulaPicture.shape(latex, size, draft.isDisplay)
                val picture = made.getOrNull()
                when {
                    latex.isEmpty() -> Text("LaTeX로 수식을 써요", style = system(12f), color = c.inkSoft)
                    picture == null -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Metrics.spaceXxs)) {
                        Text("수식을 읽을 수 없어요", style = system(12f))
                        Text(made.exceptionOrNull()?.message ?: "", style = system(12f), color = c.inkSoft)
                    }
                    else -> {
                        val ink = c.ink.toArgb()
                        Canvas(Modifier.width(with(density) { picture.width.toDp() }).height(with(density) { picture.height.toDp() })) {
                            drawIntoCanvas { picture.draw(it.nativeCanvas, 0f, picture.ascent, ink) }
                        }
                    }
                }
            }
            if (draft.editing != null) {
                DrawnButton("수식 지우기", {
                    draft = draft.copy(latex = "")
                    done()
                }, kind = ButtonKind.DangerText)
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** 할 일 가져오기…, as the Mac's `[[` box: ToDos found by their words, or a new one with them, to go in as a chip. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TodoPickSheet(memos: PhoneMemos, period: Period, done: (java.util.UUID?) -> Unit) {
    val c = Ink.colors
    var query by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val current by rememberUpdatedState(done)
    ModalBottomSheet(sheetMaxWidth = androidx.compose.ui.unit.Dp.Unspecified, onDismissRequest = { current(null) }, containerColor = c.paper, shape = androidx.compose.ui.graphics.RectangleShape) {
        Column(Modifier.fillMaxWidth()) {
            Field(query, { query = it }, "할 일 찾기", Modifier.fillMaxWidth().padding(Metrics.spaceL).focusRequester(focus))
            HorizontalDivider(color = c.ink)
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = Metrics.spaceXl)) {
                for (item in memos.searchTodos(query)) SheetRow(item.title, detail = if (item.isDone) "완료" else null) { current(item.id) }
                val typed = query.trim()
                if (typed.isNotEmpty()) SheetRow("‘$typed’ 새 할 일로 넣기", detail = shortName(period)) { current(memos.addTodo(typed)) }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** `11/2`, `11월 1주차`, `11월`; today's day reads `11/6 오늘` (Swift's `TodoNames.short`). */
private fun shortName(period: Period, now: Instant = Instant.now()): String = when (period.scope) {
    PeriodScope.DAY -> "${period.firstDay.monthValue}/${period.firstDay.dayOfMonth}" + if (period.contains(now)) " 오늘" else ""
    PeriodScope.WEEK -> period.title
    PeriodScope.MONTH -> "${period.firstDay.monthValue}월"
}
