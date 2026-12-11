package dev.yoom.simplify.wide.panel

import android.annotation.SuppressLint
import android.content.Context
import android.text.Editable
import android.util.TypedValue
import android.widget.TextView
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import dev.yoom.simplify.wide.escapes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.yoom.simplify.core.design.MemoReorder
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.memo.MemoBox
import dev.yoom.simplify.phone.memo.MemoDisplay
import dev.yoom.simplify.phone.memo.MemoSpans
import dev.yoom.simplify.phone.memo.PhoneMemos
import dev.yoom.simplify.ui.followsCaret
import dev.yoom.simplify.ui.ButtonKind
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.InkMenu
import dev.yoom.simplify.ui.InkMenuEntry
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.TokenColors
import dev.yoom.simplify.ui.display
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.wide.WideModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

// A period's several memos in the panel (Swift's `MemoTabs.swift` and the iPad's `DayPanelMemo`): the tabs under
// the "메모" rule (하나씩), or the memos one under another (모아 보기), names changed in place and 메모 지우기 asked
// in the panel. The letters are the phone's memo box ([MemoBox]) over the one `PhoneMemos`.

/** The panel's memo names being changed and 메모 지우기 being asked (the iPad `PhoneMemos`' own `renaming`, `confirmingDelete`). */
@Stable
internal class PanelMemoState(private val memos: PhoneMemos) {
    var renaming by mutableStateOf<UUID?>(null); private set
    var renameText by mutableStateOf("")
    private var renamedFrom = ""
    var confirmingDelete by mutableStateOf<UUID?>(null); private set

    /** Opens another memo of the open period. */
    fun select(id: UUID?) {
        if (id == memos.noteID) return
        leave()
        memos.choose(id)
    }

    /** `+ 새 메모`: a new memo, its name in its tab ready to change. */
    fun newMemo() {
        leave()
        val before = memos.noteID
        memos.create()
        memos.noteID?.takeIf { it != before }?.let(::startRenaming)
    }

    /** Starts changing memo [id]'s name in its tab; the empty memo of a period with none (null) is made first. */
    fun startRenaming(id: UUID?) {
        if (id == null) {
            memos.flush()
            memos.noteID?.let(::startRenaming) ?: newMemo()
            return
        }
        if (id != memos.noteID) memos.choose(id)
        renamedFrom = memos.tabs.firstOrNull { it.id == id }?.name ?: ""
        renameText = renamedFrom
        renaming = id
    }

    fun cancelRename() {
        renaming = null
    }

    fun commitRename() {
        val id = renaming ?: return
        renaming = null
        memos.rename(id, renameText, renamedFrom)
    }

    /** 메모 지우기: straight away for a memo with no words, otherwise asked in the panel first. */
    fun askToDelete(id: UUID) {
        if (memos.asksToDelete(id)) confirmingDelete = id else memos.delete(id)
    }

    fun delete(id: UUID) {
        confirmingDelete = null
        memos.delete(id)
    }

    fun cancelDelete() { confirmingDelete = null }

    /** Another period or layout: a name being typed is kept, a question goes. */
    fun leave() {
        commitRename()
        confirmingDelete = null
    }
}

/**
 * The memo section under its rule: the question, then the tabs and the open memo, or every memo one under another.
 * [modifier] goes on the memo's box, at least [minHeight] tall and as tall as its letters: the panel scrolls, not the box.
 */
@Composable
internal fun MemoSection(
    app: PhoneApp, wide: WideModel, period: Period, memo: PanelMemoState,
    writing: Boolean, setWriting: (Boolean) -> Unit, finding: Boolean, setFinding: (Boolean) -> Unit,
    minHeight: Dp, bar: MutableState<(@Composable () -> Unit)?>, modifier: Modifier,
) {
    val memos = app.memos
    val tabs = memos.tabs
    memo.confirmingDelete?.let { id -> tabs.firstOrNull { it.id == id }?.let { tab -> DeleteQuestion(tab.name, { memo.cancelDelete() }) { memo.delete(id) } } }
    if (wide.memoLayout == WideModel.MemoLayout.ONE) {
        TabsRow(memos, memo, tabs)
        Box(modifier.fillMaxWidth()) {
            MemoBox(app, app.model, writing, setWriting, finding, setFinding, period, showsTabs = false, fitsText = true, minHeight = minHeight, backEnds = !app.wide.isModalOpen, pinnedBar = bar)
        }
    } else {
        // To the panel's foot, as 하나씩's memo is.
        Box(modifier.fillMaxWidth().heightIn(min = minHeight)) {
            AllMemos(app, period, memo, tabs, writing, setWriting, finding, setFinding, bar)
        }
    }
}

/** The period's memos' tabs in their order, then `+ 새 메모`; the open one ink with a line under it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TabsRow(memos: PhoneMemos, memo: PanelMemoState, tabs: List<PhoneMemos.Tab>) {
    val c = Ink.colors
    val gap = with(LocalDensity.current) { Metrics.spaceL.toPx() }
    val reorder = remember(gap) { Reorder<UUID>(MemoReorder.Axis.HORIZONTAL, gap) }
    val ids = tabs.mapNotNull { it.id }
    Box(Modifier.fillMaxWidth().onGloballyPositioned { reorder.container = it }.semantics { contentDescription = "메모 목록" }) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Metrics.spaceL), verticalArrangement = Arrangement.spacedBy(Metrics.spaceXs),
            itemVerticalAlignment = Alignment.Bottom,
        ) {
            tabs.forEachIndexed { index, tab ->
                TabLabel(memos, memo, tab, tab.id == memos.noteID, TextStyleToken.item.style, isHeader = false, index, ids, reorder,
                    Modifier.reorderItem(reorder, tab.id))
            }
            val enabled = !(memos.isUnreadable && memos.noteID == null)
            Text("+ 새 메모", Modifier.plainClick(enabled) { memo.newMemo() }.padding(bottom = Metrics.spaceXs + Metrics.lineSpine),
                style = TextStyleToken.item.style, color = c.inkFaint, maxLines = 1)
        }
        ReorderMarks(reorder, tabs.firstOrNull { it.id == reorder.dragging }?.name, TextStyleToken.item.style, isHeader = false)
    }
}

/**
 * One memo's name: a tab in 하나씩, a header in 모아 보기 ([isHeader], the name its title and the line under it
 * across the memo). A tap opens it, a second tap renames it in place, a hold gives 이름 바꾸기 · 옮기기 · 지우기,
 * and holding then moving takes it to another place.
 */
@Composable
private fun TabLabel(
    memos: PhoneMemos, memo: PanelMemoState, tab: PhoneMemos.Tab, isOn: Boolean, style: TextStyle, isHeader: Boolean,
    index: Int, ids: List<UUID>, reorder: Reorder<UUID>, modifier: Modifier = Modifier,
) {
    val c = Ink.colors
    val id = tab.id
    val renaming = id != null && memo.renaming == id
    var menuOpen by remember { mutableStateOf(false) }
    // A memo that cannot be read stays where it is (Swift's `canMove`); read again only when the tabs change.
    val canMove = remember(id, ids, memos.tabs, memos.isUnreadable) { id != null && ids.size > 1 && memos.canMove(id) }
    val canDrag = canMove && memo.renaming == null
    val face = style.copy(fontWeight = if (isOn && !isHeader) FontWeight.W600 else style.fontWeight)
    val lineHeight = if (isHeader) (if (isOn) Metrics.lineSpine else Metrics.line) else Metrics.lineSpine
    val lineColor = when {
        isHeader -> if (isOn) c.ink else c.shade
        isOn || renaming -> c.ink
        menuOpen -> c.shade
        else -> null
    }
    Box(modifier) {
        Box(
            (if (isHeader) Modifier.fillMaxWidth() else Modifier)
                .alpha(if (id != null && reorder.dragging == id) 0.35f else 1f)
                .drawBehind {
                    lineColor?.let { color -> drawRect(color, Offset(0f, size.height - lineHeight.toPx()), androidx.compose.ui.geometry.Size(size.width, lineHeight.toPx())) }
                }
                .then(
                    if (renaming) Modifier else Modifier.pressGestures(
                        id to canDrag, tapLabel = "열기", holdLabel = "메뉴",
                        onTap = { memo.select(id) },
                        onDoubleTap = { memo.startRenaming(id) },
                        onHold = { menuOpen = true },
                        onDrag = if (canDrag) reorder.callbacks(id!!, { ids }) { memos.moveTo(id, it) } else null,
                        tapsAtOnce = true,
                    ),
                )
                .semantics(mergeDescendants = true) { selected = isOn; role = Role.Tab }
                // Room under the letters for the line, so letters that reach lower never touch it.
                .padding(bottom = Metrics.spaceXs + if (isHeader) 0.dp else Metrics.lineSpine),
        ) {
            if (renaming) NameField(memo, face) else Text(tab.name, style = face, color = if (isOn || isHeader) c.ink else c.inkSoft, maxLines = 1)
        }
        InkMenu(menuOpen, { menuOpen = false }, {
            val entries = mutableListOf<InkMenuEntry>(InkMenuEntry.Item("이름 바꾸기") { memo.startRenaming(id) })
            if (id != null && ids.size > 1) {
                val movable = memo.renaming == null && canMove
                entries += InkMenuEntry.Item("앞으로 옮기기", isEnabled = movable && index > 0) { memos.move(id, -1) }
                entries += InkMenuEntry.Item("뒤로 옮기기", isEnabled = movable && index < ids.size - 1) { memos.move(id, 1) }
            }
            if (id != null) entries += listOf(InkMenuEntry.Divider, InkMenuEntry.Item("메모 지우기", isDanger = true) { memo.askToDelete(id) })
            entries
        })
    }
}

/** The name as a field in its tab: no box, the caret at its end. Return or losing focus keeps it. */
@Composable
private fun NameField(memo: PanelMemoState, style: TextStyle) {
    val c = Ink.colors
    val requester = remember { FocusRequester() }
    var hadFocus by remember { mutableStateOf(false) }
    // The name as the tab shows it holds the place, so the field's letters stand where the tab's do.
    Box {
        Text(memo.renameText.ifEmpty { " " } + " ", Modifier.alpha(0f), style = style, maxLines = 1)
        BasicTextField(
            memo.renameText, { memo.renameText = it },
            // Esc puts the name back (Swift's `InlineNameField`).
            Modifier.matchParentSize().followsCaret(memo.renameText).escapes(memo::cancelRename).focusRequester(requester).onFocusChanged {
                if (it.isFocused) hadFocus = true else if (hadFocus) memo.commitRename()
            }.semantics { contentDescription = "메모 이름" },
            textStyle = style.copy(color = c.ink),
            cursorBrush = SolidColor(c.ink),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { memo.commitRename() }),
        )
    }
    LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
}

/** 메모 지우기 on a memo with words: asked once more, in the panel under the rule. */
@Composable
private fun DeleteQuestion(name: String, cancel: () -> Unit, delete: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = Metrics.spaceXs), horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM), verticalAlignment = Alignment.CenterVertically) {
        Text(PhoneMemos.deleteQuestion(name), Modifier.weight(1f), style = TextStyleToken.item.style)
        DrawnButton("취소", cancel)
        DrawnButton("지우기", delete, kind = ButtonKind.Danger)
    }
}

/** `하나씩 | 모아 보기` on the "메모" rule; switching ends writing, since the editor moves. */
@Composable
internal fun MemoLayoutSwitch(layout: WideModel.MemoLayout, choose: (WideModel.MemoLayout) -> Unit) {
    val c = Ink.colors
    Row(Modifier.border(Metrics.line, c.ink).semantics { contentDescription = "메모 보기" }) {
        listOf(WideModel.MemoLayout.ONE to "하나씩", WideModel.MemoLayout.ALL to "모아 보기").forEachIndexed { index, (value, label) ->
            if (index > 0) Box(Modifier.width(Metrics.line).height(18.dp).background(c.ink))
            val isOn = layout == value
            Box(
                Modifier.height(18.dp).background(if (isOn) c.selection else c.paper)
                    .plainClick(role = Role.Tab) { if (!isOn) choose(value) }.semantics { selected = isOn }
                    .padding(horizontal = Metrics.spaceS),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = TextStyleToken.meta.style, color = if (isOn) c.onInk else c.ink, maxLines = 1)
            }
        }
    }
}

/** 모아 보기's `+`: a new memo, named in its header. */
@Composable
internal fun MemoAddButton(add: () -> Unit) {
    Box(Modifier.size(20.dp, 18.dp).border(Metrics.line, Ink.colors.ink).plainClick(onClick = add).semantics { contentDescription = "새 메모" },
        contentAlignment = Alignment.Center) {
        Text("+", style = TextStyleToken.meta.style)
    }
}

/** 모아 보기: every memo of the period one under another, each as tall as its letters; a tap on one moves the writing to it. */
@Composable
private fun AllMemos(
    app: PhoneApp, period: Period, memo: PanelMemoState, tabs: List<PhoneMemos.Tab>,
    writing: Boolean, setWriting: (Boolean) -> Unit, finding: Boolean, setFinding: (Boolean) -> Unit,
    bar: MutableState<(@Composable () -> Unit)?>,
) {
    val memos = app.memos
    val density = LocalDensity.current
    val reorder = remember(density) { Reorder<UUID>(MemoReorder.Axis.VERTICAL, with(density) { Metrics.spaceXl.toPx() }) }
    val ids = tabs.mapNotNull { it.id }
    val header = display(17f)
    Box(Modifier.fillMaxWidth().onGloballyPositioned { reorder.container = it }) {
        Column(Modifier.fillMaxWidth().padding(bottom = Metrics.spaceXs), verticalArrangement = Arrangement.spacedBy(Metrics.spaceXl)) {
            tabs.forEachIndexed { index, tab ->
                // A header is dragged up or down by its whole memo's place.
                Column(Modifier.fillMaxWidth().reorderItem(reorder, tab.id), verticalArrangement = Arrangement.spacedBy(Metrics.spaceXs)) {
                    TabLabel(memos, memo, tab, tab.id == memos.noteID, header, isHeader = true, index, ids, reorder)
                    if (tab.id == memos.noteID) {
                        MemoBox(app, app.model, writing, setWriting, finding, setFinding, period, showsTabs = false, fitsText = true, backEnds = !app.wide.isModalOpen, pinnedBar = bar)
                    } else {
                        StoredMemo(app, tab.id) {
                            memo.select(tab.id)
                            setWriting(true)
                        }
                    }
                }
            }
        }
        ReorderMarks(reorder, tabs.firstOrNull { it.id == reorder.dragging }?.name, header, isHeader = true)
    }
}

/** Another memo of the period as stored, drawn as the memo box draws it; a tap opens it for writing. */
@Composable
private fun StoredMemo(app: PhoneApp, id: UUID?, open: () -> Unit) {
    val text = produceState<AttributedText?>(null, id, app.model.diaryRevision) {
        value = if (id == null) AttributedText() else withContext(Dispatchers.IO) {
            runCatching { Memos.note(id, app.services.diary)?.let { MemoText.decodeIfReadable(it.body) } }.getOrNull()
        }
    }.value ?: return
    val colors = Ink.colors
    AndroidView(
        factory = { MemoReaderView(it, app.memos) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 20.dp),
        update = { view ->
            view.setOnClickListener { open() }
            view.show(text, colors)
        },
    )
}

/**
 * A memo's letters, read only, with the memo box's look laid over them ([MemoDisplay]): formatting, formulas and
 * file cards. shortcut: a table's grid lines are not drawn here (the editor paints them); open the memo to see them.
 */
@SuppressLint("ViewConstructor")
private class MemoReaderView(context: Context, private val memos: PhoneMemos) : TextView(context) {
    private val display = MemoDisplay(context)
    private var shown: AttributedText? = null

    init {
        includeFontPadding = false
        background = null
        setTextSize(TypedValue.COMPLEX_UNIT_SP, MemoDisplay.MEMO)
    }

    fun show(text: AttributedText, colors: TokenColors) {
        if (text === shown && display.colors == colors) return
        shown = text
        display.colors = colors
        setTextColor(colors.ink.toArgb())
        val letters = MemoSpans.make(text)
        restyle(letters)
        setText(letters, BufferType.EDITABLE)
    }

    private fun restyle(letters: Editable) {
        val width = (if (width > 0) width else resources.displayMetrics.widthPixels) - totalPaddingLeft - totalPaddingRight
        display.restyle(letters, MemoDisplay.State(width.toFloat(), null) { memos.status(it) to memos.state(it) })
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw) (text as? Editable)?.let { restyle(it); invalidate() }
    }
}
