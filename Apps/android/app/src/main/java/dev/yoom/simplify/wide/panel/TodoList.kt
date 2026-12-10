package dev.yoom.simplify.wide.panel

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import dev.yoom.simplify.core.design.WideKeys
import dev.yoom.simplify.wide.escapes
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.design.MemoReorder
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.design.markShape
import dev.yoom.simplify.core.mobile.TodoNames
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.store.TodoEntry
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.CheckBox
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.InkMenu
import dev.yoom.simplify.ui.InkMenuEntry
import dev.yoom.simplify.ui.InkMenuSwatch
import dev.yoom.simplify.ui.Mark
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.TokenColors
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.ui.system
import dev.yoom.simplify.wide.WideModel
import java.util.UUID

/** A plain row: its 16 dp box `spaceXxs` down, and `spaceXs` above and under. */
private val ROW_HEIGHT = 16.dp + Metrics.spaceXxs + Metrics.spaceXs * 2

/**
 * A period's ToDos in the panel (Swift's `TodoList`): tick with the box, a tap picks a row, a double tap renames
 * it, a hold opens the Mac's right-click menu (색 라벨, 넘기기), and holding then moving drags it to another place.
 * The rows stand at most three rows tall and scroll inside that, so a long list does not push the memo down;
 * the add row stays under them.
 */
@Composable
internal fun TodoList(
    app: PhoneApp, wide: WideModel, period: Period, facts: PanelFacts, pop: PanelPop?, setPop: (PanelPop?) -> Unit,
    show: (Period, UUID) -> Unit,
) {
    val c = Ink.colors
    val book = app.todos
    val rows = facts.todos
    val focus = LocalFocusManager.current
    val density = LocalDensity.current
    var picked by remember(period) { mutableStateOf<UUID?>(null) }
    var editing by remember(period) { mutableStateOf<UUID?>(null) }
    var editTitle by remember { mutableStateOf("") }
    var menuRow by remember { mutableStateOf<UUID?>(null) }
    var newTitle by remember { mutableStateOf("") }
    var thirdRowBottom by remember { mutableStateOf(0.dp) }
    var revealsEnd by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val reorder = remember { Reorder<UUID>(MemoReorder.Axis.VERTICAL, 0f) }

    fun startEditing(entry: TodoEntry) {
        editTitle = entry.title
        editing = entry.id
    }

    // A blank name leaves the ToDo as it was (`Todos.rename`).
    fun finishEditing(entry: TodoEntry) {
        if (editing != entry.id) return
        book.rename(entry.todoID, editTitle)
        editing = null
        picked = entry.id
    }

    // A hardware keyboard: the picked row's ⌫ Return Space Esc (Swift's `handleKey`).
    val shown by rememberUpdatedState(rows)
    DisposableEffect(wide, period) {
        val keys: (WideKeys.Command) -> Boolean = keys@{ command ->
            val entry = shown.firstOrNull { it.id == picked }?.takeIf { editing == null } ?: return@keys false
            when (command) {
                WideKeys.Command.DELETE -> book.remove(entry)
                WideKeys.Command.OPEN -> startEditing(entry)
                WideKeys.Command.SPACE -> book.setDone(entry.todoID, !entry.isDone)
                WideKeys.Command.ESCAPE -> picked = null
                else -> return@keys false
            }
            true
        }
        wide.todoKeys = keys
        onDispose { if (wide.todoKeys === keys) wide.todoKeys = null }
    }
    // A pick elsewhere (an event, another day) lets the row go, as a click outside the Mac's list does.
    LaunchedEffect(wide.selectedEventID) { if (wide.selectedEventID != null) picked = null }
    LaunchedEffect(wide.selectedDay) { picked = null }
    LaunchedEffect(period) { scroll.scrollTo(0) }
    // The row just added comes in last, scrolled into view.
    LaunchedEffect(rows.size) { if (revealsEnd) { scroll.animateScrollTo(scroll.maxValue); revealsEnd = false } }

    Column {
        val cap = maxOf(ROW_HEIGHT * 3, thirdRowBottom)
        Box(Modifier.onGloballyPositioned { reorder.container = it }) {
            Column(
                Modifier.heightIn(max = cap).verticalScroll(scroll)
                    .semantics { contentDescription = "할 일 목록" },
            ) {
                rows.forEachIndexed { index, entry ->
                    val ids = { rows.map { it.id } }
                    Box(
                        Modifier.reorderItem(reorder, entry.id).onGloballyPositioned { at ->
                            if (index == 2) thirdRowBottom = with(density) { (at.parentCoordinates?.localBoundingBoxOf(at)?.bottom ?: 0f).toDp() }
                        },
                    ) {
                        TodoRow(
                            entry, wide, facts, isChosen = picked == entry.id && editing != entry.id,
                            isActive = editing == entry.id || menuRow == entry.id, isLifted = reorder.dragging == entry.id,
                            editing = editing == entry.id, editTitle = editTitle, onEditTitle = { editTitle = it },
                            finishEditing = { finishEditing(entry) }, cancelEditing = { editing = null },
                            toggle = { book.setDone(entry.todoID, !entry.isDone) }, show = show,
                            modifier = Modifier.pressGestures(
                                entry.id, tapLabel = "고르기", holdLabel = "메뉴",
                                onTap = { focus.clearFocus(); wide.selectedEventID = null; picked = entry.id },
                                onDoubleTap = { startEditing(entry) },
                                onHold = { menuRow = entry.id },
                                onDrag = reorder.callbacks(entry.id, ids) { book.move(entry, it, period) },
                            ),
                        )
                        InkMenu(menuRow == entry.id, { if (menuRow == entry.id) menuRow = null }, { menu(c, entry, period, app, { startEditing(entry) }, setPop) })
                        DayPop((pop as? PanelPop.PickDay)?.takeIf { it.entry.id == entry.id }, app, wide) { setPop(null) }
                    }
                }
            }
            // At an end with rows hidden past it: a shade line, no fade.
            if (scroll.value > 0) EndLine(Modifier.align(Alignment.TopStart))
            if (scroll.value < scroll.maxValue) EndLine(Modifier.align(Alignment.BottomStart))
            ReorderMarks(reorder, rows.firstOrNull { it.id == reorder.dragging }?.title, TextStyleToken.item.style, isHeader = false)
        }
        AddRow(newTitle, { newTitle = it }) {
            val title = newTitle.trim()
            if (title.isNotEmpty()) {
                book.add(title, period)
                revealsEnd = true
            }
            newTitle = ""
        }
    }
}

@Composable
private fun EndLine(modifier: Modifier) = Box(modifier.fillMaxWidth().height(Metrics.line).background(Ink.colors.shade))

@Composable
private fun TodoRow(
    entry: TodoEntry, wide: WideModel, facts: PanelFacts, isChosen: Boolean, isActive: Boolean, isLifted: Boolean,
    editing: Boolean, editTitle: String, onEditTitle: (String) -> Unit, finishEditing: () -> Unit, cancelEditing: () -> Unit,
    toggle: () -> Unit, show: (Period, UUID) -> Unit, modifier: Modifier,
) {
    val c = Ink.colors
    val lift = with(LocalDensity.current) { MARK_LIFT.roundToPx() }
    Row(
        modifier.fillMaxWidth().selectableRow(isChosen, isActive).alpha(if (isLifted) 0.35f else 1f)
            .semantics(mergeDescendants = true) { stateDescription = if (entry.isDone) "완료" else "미완료" }
            .padding(vertical = Metrics.spaceXs),
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM),
    ) {
        CheckBox(entry.isDone, Modifier.padding(top = Metrics.spaceXxs).plainClick(role = Role.Checkbox, onClick = toggle), onInk = isChosen)
        Column(Modifier.weight(1f)) {
            if (editing) {
                RenameField(editTitle, onEditTitle, finishEditing, cancelEditing)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
                    entry.label?.let { Mark(c.ink(it), Modifier.alignBy { m -> m.measuredHeight / 2 + lift }, size = 8.dp, shape = it.markShape) }
                    val color = if (isChosen) c.onInk else if (entry.isDone) c.inkSoft else c.ink
                    Text(entry.title, Modifier.alignBy(FirstBaseline), color = color,
                        style = TextStyleToken.item.style.copy(textDecoration = if (entry.isDone) TextDecoration.LineThrough else null))
                }
            }
            Meta(entry, wide, facts, isChosen, show)
        }
    }
}

/** Where else the ToDo shows, and the memo it came from (a tap opens it). */
@Composable
private fun Meta(entry: TodoEntry, wide: WideModel, facts: PanelFacts, onInk: Boolean, show: (Period, UUID) -> Unit) {
    val c = Ink.colors
    val places = entry.elsewhere.mapNotNull { it.period(wide.calendar) }
    val source = entry.sourceNoteID?.let { id -> facts.sources[id]?.let { Triple(id, it.first, it.second) } }
    if (places.isEmpty() && source == null) return
    Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM), verticalAlignment = Alignment.CenterVertically) {
        source?.let { (id, home, name) ->
            val place = TodoNames.short(home, wide.today)
            Text("↗ " + (name?.let { "$place · $it" } ?: "$place 메모"), Modifier.plainClick { show(home, id) }.semantics { contentDescription = "메모 열기" },
                style = TextStyleToken.meta.style.copy(textDecoration = TextDecoration.Underline), color = if (onInk) c.onInk else c.ink, maxLines = 1)
        }
        if (places.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXxs), verticalAlignment = Alignment.CenterVertically) {
                LinkGlyph(if (onInk) c.onInk else c.inkSoft)
                Text(places.joinToString(" · ") { TodoNames.short(it, wide.today) } + "에 연결됨", style = TextStyleToken.meta.style,
                    color = if (onInk) c.onInk else c.inkSoft, maxLines = 1)
            }
        }
    }
}

/** Two links of a chain, drawn in ink (SF Symbols' "link"). */
@Composable
private fun LinkGlyph(tint: androidx.compose.ui.graphics.Color) {
    Canvas(Modifier.size(10.dp)) {
        val stroke = Stroke(1.dp.toPx())
        val link = Size(size.width * 0.62f, size.height * 0.34f)
        rotate(-45f) {
            drawRect(tint, Offset(0f, (size.height - link.height) / 2), link, style = stroke)
            drawRect(tint, Offset(size.width - link.width, (size.height - link.height) / 2), link, style = stroke)
        }
    }
}

/** 고치기 · 색 라벨 › · 넘기기 › · 지우기 (for a linked row, 이 칸에서 빼기). */
private fun menu(c: TokenColors, entry: TodoEntry, period: Period, app: PhoneApp, rename: () -> Unit, setPop: (PanelPop?) -> Unit): List<InkMenuEntry> {
    val book = app.todos
    val labels = listOf<InkMenuEntry>(InkMenuEntry.Item("없음", checked = entry.label == null) { book.setLabel(entry.todoID, null) }) +
        Palette.entries.map { palette ->
            InkMenuEntry.Item(palette.label, swatch = InkMenuSwatch(c.ink(palette), palette.markShape), checked = entry.label == palette) { book.setLabel(entry.todoID, palette) }
        }
    val targets = TodoNames.passTargets(period).flatMap { group ->
        group.map { target -> InkMenuEntry.Item(target.name, detail = TodoNames.menuDetail(target.period)) { book.pass(entry, target.period) } } + InkMenuEntry.Divider
    } + InkMenuEntry.Item("다른 날짜…") { setPop(PanelPop.PickDay(entry, period)) }
    return listOf(
        InkMenuEntry.Item("고치기", action = rename),
        InkMenuEntry.submenu("색 라벨", labels),
        InkMenuEntry.submenu("넘기기", targets),
        InkMenuEntry.Divider,
        InkMenuEntry.Item(if (entry.isLink) "이 칸에서 빼기" else "지우기", isDanger = true) { book.remove(entry) },
    )
}

/** The row's title as a field in its place: Return or losing focus keeps the name, Esc puts it back. */
@Composable
private fun RenameField(title: String, onTitle: (String) -> Unit, finish: () -> Unit, cancel: () -> Unit) {
    val c = Ink.colors
    val requester = remember { FocusRequester() }
    var hadFocus by remember { mutableStateOf(false) }
    BasicTextField(
        title, onTitle,
        Modifier.fillMaxWidth().background(c.paper).escapes(cancel).focusRequester(requester).onFocusChanged {
            if (it.isFocused) hadFocus = true else if (hadFocus) finish()
        },
        textStyle = TextStyleToken.item.style.copy(color = c.ink),
        cursorBrush = SolidColor(c.ink),
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { finish() }),
    )
    LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
}

/** + and "할 일 추가": Return adds and stays in the field for the next one. */
@Composable
private fun AddRow(title: String, onTitle: (String) -> Unit, add: () -> Unit) {
    val c = Ink.colors
    Row(
        Modifier.fillMaxWidth().padding(vertical = Metrics.spaceXs),
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(16.dp), contentAlignment = Alignment.Center) { Text("+", style = system(14f), color = c.inkFaint) }
        Box(Modifier.weight(1f)) {
            if (title.isEmpty()) Text("할 일 추가", style = TextStyleToken.item.style, color = c.inkFaint)
            BasicTextField(
                title, onTitle, Modifier.fillMaxWidth().semantics { contentDescription = "할 일 추가" },
                textStyle = TextStyleToken.item.style.copy(color = c.ink),
                cursorBrush = SolidColor(c.ink),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { add() }),
            )
        }
    }
}
