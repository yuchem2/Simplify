package dev.yoom.simplify.phone.todo

import dev.yoom.simplify.phone.OnceHint
import dev.yoom.simplify.phone.PhoneSample
import kotlinx.coroutines.delay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.mobile.TodoNames
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.TodoEntry
import dev.yoom.simplify.core.store.TodoItem
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.PhoneModel
import dev.yoom.simplify.ui.ButtonKind
import dev.yoom.simplify.ui.CheckBox
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.Hairline
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.InkDatePicker
import dev.yoom.simplify.ui.Mark
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.PeriodHeader
import dev.yoom.simplify.ui.SheetClose
import dev.yoom.simplify.ui.Spine
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.TodayButton
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.stepSwipe
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.ui.chevron
import dev.yoom.simplify.ui.GLYPH_SCALE
import dev.yoom.simplify.ui.system

private val BOX_WIDTH = 28.dp
private val GAP = Metrics.spaceM + 2.dp

/** Where a row's title starts, past its box. */
private val TITLE_INSET = Metrics.spaceXl + BOX_WIDTH + GAP

/**
 * 할 일: the picked day, its week and its month on one page, each under a head line like the Mac panel's
 * that folds it and holds its 가져오기 (Swift's `TodoPage`, docs/MOBILE_SCREENS.md §1.4).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TodoPage(app: PhoneApp) {
    val model = app.model
    val book = app.todos
    val focus = LocalFocusManager.current
    val scopes = PeriodScope.entries
    fun period(scope: PeriodScope) = Period(model.selectedDay, scope, model.calendar)

    var groups by remember { mutableStateOf(emptyMap<PeriodScope, List<TodoEntry>>()) }
    LaunchedEffect(model.selectedDay, model.calendar, model.diaryRevision) { groups = book.entries(scopes.map(::period)) }

    // The group whose "할 일 추가" is open; one at a time.
    var addingTo by remember { mutableStateOf<PeriodScope?>(null) }
    var newTitle by remember { mutableStateOf("") }
    // 이름 고치기: the row whose title is a field in its place.
    var renaming by remember { mutableStateOf<TodoEntry?>(null) }
    var editTitle by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf<Period?>(null) }
    // 넘기기 › 다른 날짜…: the ToDo and the period it is passed from.
    var passing by remember { mutableStateOf<Pair<TodoEntry, Period>?>(null) }
    // Where the open field's line is, so a tap on it (its 추가 too) does not put the keyboard away.
    var fieldBounds by remember { mutableStateOf<Rect?>(null) }
    var page by remember { mutableStateOf<LayoutCoordinates?>(null) }

    // A blank name leaves the ToDo as it was (`Todos.rename`), as on the Mac.
    fun finishRenaming() {
        val entry = renaming ?: return
        book.rename(entry.todoID, editTitle)
        renaming = null
    }

    fun add(scope: PeriodScope) {
        val title = newTitle.trim()
        if (title.isEmpty()) { addingTo = null; focus.clearFocus(); return }
        book.add(title, period(scope))
        newTitle = ""
    }

    // A swipe or ‹ › to another day keeps a name being typed and puts the keyboard away.
    LaunchedEffect(model.selectedDay) { finishRenaming(); focus.clearFocus() }
    // A link that takes the page away keeps a name being typed.
    val leave by androidx.compose.runtime.rememberUpdatedState({ finishRenaming(); model.isEditingMemo = false })
    DisposableEffect(Unit) { onDispose { leave() } }

    // Scrolling the list by hand puts the keyboard away.
    val scrollAway = remember(focus) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) focus.clearFocus()
                return Offset.Zero
            }
        }
    }

    Column(
        Modifier.fillMaxSize()
            .onGloballyPositioned { page = it }
            // A tap anywhere but the open field (buttons still work) puts the keyboard away; typed words stay.
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val up = waitForUpOrCancellation(PointerEventPass.Initial) ?: return@awaitEachGesture
                    if ((up.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
                    val at = page?.localToRoot(up.position) ?: return@awaitEachGesture
                    if (fieldBounds?.contains(at) != true) { focus.clearFocus(); finishRenaming() }
                }
            }
            .stepSwipe { model.step(it, PeriodScope.DAY) },
    ) {
        PeriodHeader(model, PeriodScope.DAY) { TodayButton(model) }
        Spine()
        if (groups.values.any { it.isNotEmpty() }) {
            OnceHint(app, "hintTodoRowMenu", "할 일을 길게 누르면 이름·색·넘기기를 고칠 수 있어요.",
                Modifier.padding(horizontal = Metrics.spaceXl).padding(top = Metrics.spaceM))
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().nestedScroll(scrollAway)) {
            for (scope in scopes) {
                val entries = groups[scope].orEmpty()
                val isFolded = scope in model.foldedTodos
                stickyHeader(key = "head-$scope") {
                    GroupHead(
                        title = TodoNames.groupTitle(model.selectedDay, scope, model.today, model.calendar),
                        entries = entries, isFolded = isFolded,
                        fold = { model.foldedTodos = if (isFolded) model.foldedTodos - scope else model.foldedTodos + scope },
                        import = { importing = period(scope) },
                    )
                }
                if (isFolded) continue
                if (entries.isEmpty()) item(key = "empty-$scope") {
                    Box(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = TITLE_INSET), contentAlignment = Alignment.CenterStart) {
                        Text("할 일이 없어요", style = system(14f), color = Ink.colors.inkSoft)
                    }
                }
                rows(entries, scope, model, renaming, editTitle, { editTitle = it },
                    onRenameBounds = { fieldBounds = it },
                    finishRenaming = ::finishRenaming,
                    toggle = { book.setDone(it.todoID, !it.isDone) },
                    menu = { entry -> TodoMenuActions(
                        rename = {
                            focus.clearFocus()
                            // The add line would claim the field's place while it stays open.
                            addingTo = null
                            fieldBounds = null
                            editTitle = entry.title
                            renaming = entry
                        },
                        label = { book.setLabel(entry.todoID, it) },
                        pass = { book.pass(entry, it) },
                        passElsewhere = { passing = entry to period(scope) },
                        remove = { book.remove(entry) },
                    ) },
                )
                item(key = "add-$scope") {
                    AddLine(
                        isOpen = addingTo == scope, title = newTitle, onTitle = { newTitle = it },
                        open = {
                            if (addingTo != scope) newTitle = ""
                            fieldBounds = null
                            addingTo = scope
                        },
                        add = { add(scope) },
                        onBounds = { if (addingTo == scope) fieldBounds = it },
                        onFocus = { focused ->
                            model.isEditingMemo = focused || renaming != null
                            // The keyboard went down on an empty field: fold it back to "할 일 추가".
                            if (!focused && addingTo == scope && newTitle.isBlank()) addingTo = null
                        },
                    )
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (PhoneSample.shot == "import") importing = period(PeriodScope.DAY)
        if (PhoneSample.shot == "adding") { delay(1000); addingTo = PeriodScope.WEEK }
    }
    importing?.let { target -> TodoImportSheet(target, app, onDismiss = { importing = null }) }
    passing?.let { (entry, from) -> TodoPassSheet(from, model, onPass = { book.pass(entry, it) }, onDismiss = { passing = null }) }
}

/** What a row's long-press menu does. */
private class TodoMenuActions(
    val rename: () -> Unit,
    val label: (Palette?) -> Unit,
    val pass: (Period) -> Unit,
    val passElsewhere: () -> Unit,
    val remove: () -> Unit,
)

/**
 * The Mac panel's "할 일" rule: the title, its count while folded (`7 · 완료 2`), the ink line, 가져오기 and
 * the chevron. A tap on the line (가져오기 aside) folds or opens the group.
 */
@Composable
private fun GroupHead(title: String, entries: List<TodoEntry>, isFolded: Boolean, fold: () -> Unit, import: () -> Unit) {
    val c = Ink.colors
    val done = entries.count { it.isDone }
    Row(
        Modifier.fillMaxWidth().background(c.paper).plainClick(role = null, onClick = fold)
            // iOS's plain List adds about 20 pt over each section head on top of its insets.
            .padding(start = Metrics.spaceXl, end = Metrics.spaceXl, top = Metrics.spaceL + Metrics.spaceXxl, bottom = Metrics.spaceXs),
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.semantics { heading() }, style = system(12f, FontWeight.W600), maxLines = 1)
        if (isFolded && entries.isNotEmpty()) {
            Text("${entries.size} · 완료 $done", Modifier.semantics { contentDescription = "할 일 ${entries.size}개, 완료 ${done}개" },
                style = system(12f, tabular = true), color = c.inkSoft, maxLines = 1)
        }
        Box(Modifier.weight(1f).height(Metrics.line).background(c.ink))
        DrawnButton("가져오기", import, kind = ButtonKind.Text)
        Box(
            Modifier.size(24.dp, 32.dp).plainClick(onClick = fold)
                .semantics { contentDescription = if (isFolded) "펼치기" else "접기"; stateDescription = if (isFolded) "접힘" else "펼침" },
            contentAlignment = Alignment.Center,
        ) {
            Text("›", Modifier.rotate(if (isFolded) 0f else 90f), style = chevron(17f))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun LazyListScope.rows(
    entries: List<TodoEntry>,
    scope: PeriodScope,
    model: PhoneModel,
    renaming: TodoEntry?,
    editTitle: String,
    onEditTitle: (String) -> Unit,
    onRenameBounds: (Rect) -> Unit,
    finishRenaming: () -> Unit,
    toggle: (TodoEntry) -> Unit,
    menu: (TodoEntry) -> TodoMenuActions,
) {
    items(entries, key = { "$scope-${it.id}" }) { entry ->
        Column {
            Box(Modifier.padding(horizontal = Metrics.spaceXl)) {
                if (renaming?.id == entry.id) {
                    RenameLine(entry, editTitle, onEditTitle, onRenameBounds, finishRenaming, model)
                } else {
                    val places = entry.elsewhere.mapNotNull { it.period(model.calendar) }
                    TodoRow(entry, places.takeIf { it.isNotEmpty() }?.joinToString(" · ") { TodoNames.short(it, model.today) },
                        home = Period(model.selectedDay, scope, model.calendar), toggle = { toggle(entry) }, actions = { menu(entry) })
                }
            }
            // iOS's list separator: from the title to the trailing inset.
            Hairline(Modifier.padding(start = TITLE_INSET, end = Metrics.spaceXl))
        }
    }
}

/**
 * A ToDo with its box; the label's colour mark before its title. Shown in other periods too, it says where
 * under its title, as on the Mac: `🔗 11월 5주차 · 12/7 오늘에 연결됨`. A long press opens the Mac's right-click
 * menu, so sideways stays the day's step.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TodoRow(entry: TodoEntry, linked: String?, home: Period, toggle: () -> Unit, actions: () -> TodoMenuActions) {
    val c = Ink.colors
    var menuOpen by remember { mutableStateOf(false) }
    val lift = with(LocalDensity.current) { MARK_LIFT.roundToPx() }
    Box {
        Column(
            Modifier.fillMaxWidth()
                .combinedClickable(remember { MutableInteractionSource() }, indication = null, onLongClick = { menuOpen = true }, onClick = {})
                .semantics(mergeDescendants = true) {
                    stateDescription = if (entry.isDone) "완료" else "안 함"
                    // The box is hidden from TalkBack; the row carries its action (iOS `accessibilityAction(named: "완료")`).
                    customActions = listOf(
                        CustomAccessibilityAction(if (entry.isDone) "완료 취소" else "완료") { toggle(); true },
                        CustomAccessibilityAction("메뉴") { menuOpen = true; true },
                    )
                },
        ) {
            Row(Modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(BOX_WIDTH, 40.dp).clearAndSetSemantics {}.plainClick(role = Role.Checkbox, onClick = toggle), contentAlignment = Alignment.Center) {
                    CheckBox(entry.isDone, size = 16.dp)
                }
                Spacer(Modifier.width(GAP))
                // The colour mark just before the title, its middle on the middle of the title's first line.
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
                    entry.label?.let { label ->
                        Mark(c.ink(label), Modifier.alignBy { it.measuredHeight / 2 + lift }, size = 8.dp)
                    }
                    Text(entry.title, Modifier.alignBy(FirstBaseline).padding(vertical = Metrics.spaceS),
                        style = TextStyleToken.item.style.copy(textDecoration = if (entry.isDone) TextDecoration.LineThrough else null),
                        color = if (entry.isDone) c.inkSoft else c.ink)
                }
            }
            linked?.let {
                Row(
                    // Tucked under the title as Swift's negative stack spacing does.
                    Modifier.padding(start = BOX_WIDTH + GAP).offset(y = -Metrics.spaceS),
                    horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXxs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LinkGlyph()
                    Text(it + "에 연결됨", style = system(12f), color = c.inkSoft, maxLines = 1)
                }
            }
        }
        if (menuOpen) TodoMenu(entry, home, actions(), close = { menuOpen = false })
    }
}

/** Half the 14 sp title's capital height: how far above the baseline its letters' middle is. */
private val MARK_LIFT = 5.dp

/** SF Symbols' "link" at 9 pt: two links of a chain, drawn in ink. */
@Composable
private fun LinkGlyph() {
    val tint = Ink.colors.inkSoft
    Canvas(Modifier.size(10.dp)) {
        val stroke = Stroke(1.dp.toPx())
        val link = Size(size.width * 0.62f, size.height * 0.34f)
        rotate(-45f) {
            drawRect(tint, Offset(0f, (size.height - link.height) / 2), link, style = stroke)
            drawRect(tint, Offset(size.width - link.width, (size.height - link.height) / 2), link, style = stroke)
        }
    }
}

/** The Mac's right-click menu: 이름 고치기 · 색 › · 넘기기 › · 지우기 (for a linked row, 이 칸에서 빼기). */
@Composable
private fun TodoMenu(entry: TodoEntry, home: Period, actions: TodoMenuActions, close: () -> Unit) {
    val c = Ink.colors
    // The submenus open in the same menu, as SwiftUI's do on the phone.
    var level by remember { mutableStateOf("main") }
    fun item(label: String, color: androidx.compose.ui.graphics.Color = c.ink, detail: String? = null,
             leading: (@Composable () -> Unit)? = null, perform: () -> Unit): @Composable () -> Unit = {
        DropdownMenuItem(
            text = { Text(label, style = TextStyleToken.item.style, color = color) },
            onClick = { close(); perform() },
            leadingIcon = leading,
            trailingIcon = detail?.let { { Text(it, style = system(12f, tabular = true), color = c.inkSoft) } },
        )
    }
    DropdownMenu(expanded = true, onDismissRequest = close, containerColor = c.paper) {
        when (level) {
            "main" -> {
                item("이름 고치기", perform = actions.rename)()
                DropdownMenuItem(text = { Text("색", style = TextStyleToken.item.style) }, onClick = { level = "color" },
                    trailingIcon = { Text("›", style = chevron(15f), color = c.inkSoft) })
                DropdownMenuItem(text = { Text("넘기기", style = TextStyleToken.item.style) }, onClick = { level = "pass" },
                    trailingIcon = { Text("›", style = chevron(15f), color = c.inkSoft) })
                HorizontalDivider(color = c.shadeSoft)
                item(if (entry.isLink) "이 칸에서 빼기" else "지우기", color = c.danger, perform = actions.remove)()
            }
            "color" -> {
                // 없음 and the nine colours, the label's ticked, as in the Mac's right-click menu.
                (listOf<Palette?>(null) + Palette.entries).forEach { palette ->
                    item(palette?.label ?: "없음", detail = if (entry.label == palette) "✓" else null,
                        leading = { Box(Modifier.size(12.dp)) { palette?.let { Mark(c.ink(it), size = 12.dp) } } }) { actions.label(palette) }()
                }
            }
            else -> {
                TodoNames.passTargets(home).forEach { group ->
                    group.forEach { target -> item(target.name, detail = TodoNames.menuDetail(target.period)) { actions.pass(target.period) }() }
                    HorizontalDivider(color = c.shadeSoft)
                }
                item("다른 날짜…", perform = actions.passElsewhere)()
            }
        }
    }
}

/** 이름 고치기: the row's title as a field in its place, as on the Mac. Return or losing focus keeps the name. */
@Composable
private fun RenameLine(entry: TodoEntry, title: String, onTitle: (String) -> Unit, onBounds: (Rect) -> Unit, finish: () -> Unit, model: PhoneModel) {
    val c = Ink.colors
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    var hadFocus by remember { mutableStateOf(false) }
    Row(Modifier.heightIn(min = 40.dp).onGloballyPositioned { onBounds(it.boundsInRoot()) }, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(BOX_WIDTH), contentAlignment = Alignment.Center) { CheckBox(entry.isDone, size = 16.dp) }
        Spacer(Modifier.width(GAP))
        BasicTextField(
            title, onTitle,
            Modifier.weight(1f).focusRequester(requester).onFocusChanged {
                model.isEditingMemo = it.isFocused
                if (it.isFocused) hadFocus = true else if (hadFocus) finish()
            },
            textStyle = TextStyleToken.item.style.copy(color = c.ink),
            cursorBrush = SolidColor(c.ink),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        )
    }
    // After the menu has gone and the field is on screen.
    LaunchedEffect(Unit) { requester.requestFocus() }
}

/** The group's last line, as on the Mac: + in the box's column and "할 일 추가", the field once pressed. */
@Composable
private fun AddLine(
    isOpen: Boolean, title: String, onTitle: (String) -> Unit, open: () -> Unit, add: () -> Unit,
    onBounds: (Rect) -> Unit, onFocus: (Boolean) -> Unit,
) {
    val c = Ink.colors
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    var hadFocus by remember(isOpen) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp)
            .then(if (isOpen) Modifier else Modifier.plainClick(onClick = open))
            .onGloballyPositioned { onBounds(it.boundsInRoot()) }
            .padding(horizontal = Metrics.spaceXl),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(BOX_WIDTH), contentAlignment = Alignment.Center) {
            Text("+", style = system(14f * GLYPH_SCALE, FontWeight.W500), color = c.inkSoft)
        }
        Spacer(Modifier.width(GAP))
        if (isOpen) {
            Box(Modifier.weight(1f)) {
                if (title.isEmpty()) Text("할 일 추가", style = TextStyleToken.item.style, color = c.inkSoft)
                BasicTextField(
                    title, onTitle,
                    Modifier.fillMaxWidth().focusRequester(requester).onFocusChanged {
                        if (it.isFocused) hadFocus = true
                        // The first report says "not focused" before the field has had the keyboard.
                        if (hadFocus) onFocus(it.isFocused)
                    },
                    textStyle = TextStyleToken.item.style.copy(color = c.ink),
                    cursorBrush = SolidColor(c.ink),
                    singleLine = true,
                    // Return adds and puts the keyboard away; the field, now empty, folds.
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add(); focus.clearFocus() }),
                )
            }
            // 추가 keeps the keyboard for the next one.
            if (title.isNotEmpty()) DrawnButton("추가", add, Modifier.padding(start = Metrics.spaceM), kind = ButtonKind.Primary)
            LaunchedEffect(Unit) { requester.requestFocus(); keyboard?.show() }
        } else {
            Text("할 일 추가", Modifier.weight(1f), style = TextStyleToken.item.style, color = c.inkSoft)
        }
    }
}

/** A sheet's head: 취소 · the title · the one primary action. */
@Composable
private fun SheetHead(title: String, cancel: () -> Unit, action: String, enabled: Boolean = true, perform: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        DrawnButton("취소", cancel)
        Text(title, Modifier.weight(1f), style = system(15f, FontWeight.W600), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        DrawnButton(action, perform, kind = ButtonKind.Primary, enabled = enabled)
    }
}

/** A sheet on paper with square corners and the spine across its top, as the phone's sheets. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InkSheet(onDismiss: () -> Unit, skipHalf: Boolean, hasChanges: () -> Boolean, content: @Composable (dismiss: SheetClose) -> Unit) {
    dev.yoom.simplify.ui.InkSheet(onDismiss, full = skipHalf, hasChanges) { content(it) }
}

/**
 * 가져오기, as on the Mac (`ImportPop`): unfinished ToDos from other periods and ToDo lines in memos, picked
 * several at a time. 잇기 shows each ToDo here too; a memo line becomes a new ToDo here and a chip in its memo.
 */
@Composable
private fun TodoImportSheet(period: Period, app: PhoneApp, onDismiss: () -> Unit) {
    val model = app.model
    var todos by remember { mutableStateOf(emptyList<TodoItem>()) }
    var lines by remember { mutableStateOf(emptyList<Memos.FoundLine>()) }
    val picked = remember { mutableStateListOf<String>() }
    // Read once, when the sheet opens; picking does not move rows around.
    LaunchedEffect(Unit) { app.todos.candidates(period).let { (t, l) -> todos = t; lines = l } }
    fun lineKey(found: Memos.FoundLine) = "${found.note}:${found.line.line}"
    InkSheet(onDismiss, skipHalf = false, hasChanges = { picked.isNotEmpty() }) { dismiss ->
        Column {
            Box(Modifier.padding(start = Metrics.spaceXl, end = Metrics.spaceXl, top = Metrics.spaceL, bottom = Metrics.spaceM)) {
                SheetHead("할 일 가져오기", dismiss.cancel, if (picked.isEmpty()) "잇기" else "${picked.size}개 잇기", enabled = picked.isNotEmpty()) {
                    app.todos.bring(todos.filter { it.id.toString() in picked }.map { it.id }, lines.filter { lineKey(it) in picked }, period)
                    dismiss()
                }
            }
            LazyColumn(Modifier.fillMaxWidth().padding(bottom = Metrics.spaceXxxl)) {
                item { ImportGroup("아직 못 한 할 일") }
                if (todos.isEmpty()) item { ImportEmpty("다른 날·주·달에 남은 할 일이 없어요.") }
                items(todos, key = { it.id.toString() }) { item ->
                    val home = Period.of(item.periodKey, item.scope, model.calendar)
                    ImportRow(item.id.toString() in picked, item.title, home?.let { TodoNames.long(it, model.today) } ?: "") {
                        item.id.toString().let { if (it in picked) picked.remove(it) else picked.add(it) }
                    }
                }
                item { ImportGroup("메모 속 할 일 줄") }
                if (lines.isEmpty()) item { ImportEmpty("[ ] 나 TODO: 로 시작하는 줄이 없어요.") }
                items(lines, key = ::lineKey) { found ->
                    val place = TodoNames.long(found.period, model.today).split(" · ")[0]
                    ImportRow(lineKey(found) in picked, found.line.title, found.name?.let { "$place · $it" } ?: "$place 메모") {
                        lineKey(found).let { if (it in picked) picked.remove(it) else picked.add(it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportGroup(title: String) =
    Text(title, Modifier.padding(start = Metrics.spaceXl, end = Metrics.spaceXl, top = Metrics.spaceL, bottom = Metrics.spaceXs),
        style = system(12f, FontWeight.W600))

@Composable
private fun ImportEmpty(text: String) =
    Text(text, Modifier.padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceS), style = system(14f), color = Ink.colors.inkSoft)

@Composable
private fun ImportRow(isOn: Boolean, title: String, detail: String, toggle: () -> Unit) {
    val c = Ink.colors
    Column(Modifier.fillMaxWidth().plainClick(role = Role.Checkbox, onClick = toggle).semantics { stateDescription = if (isOn) "고름" else "안 고름" }) {
        Row(Modifier.heightIn(min = 44.dp).padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceS), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(BOX_WIDTH), contentAlignment = Alignment.Center) { CheckBox(isOn, size = 16.dp) }
            Spacer(Modifier.width(GAP))
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(title, style = system(14f))
                Text(detail, style = system(12f), color = c.inkSoft)
            }
        }
        Hairline(Modifier.padding(start = Metrics.spaceXl))
    }
}

/** 넘기기 › 다른 날짜…, as on the Mac (`DayPop`): a day, then that day, its week or its month. */
@Composable
private fun TodoPassSheet(from: Period, model: PhoneModel, onPass: (Period) -> Unit, onDismiss: () -> Unit) {
    val first = remember { from.calendar.startOfDay(from.firstDay.plusDays(1)) }
    var day by remember { mutableStateOf(first) }
    InkSheet(onDismiss, skipHalf = true, hasChanges = { day != first }) { dismiss ->
        fun finish(scope: PeriodScope) { onPass(Period(day, scope, model.calendar)); dismiss() }
        Column(Modifier.padding(start = Metrics.spaceXl, end = Metrics.spaceXl, top = Metrics.spaceL, bottom = Metrics.spaceXxxl),
            verticalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
            SheetHead("넘기기", dismiss.cancel, "${model.calendar.date(day).dayOfMonth}일로") { finish(PeriodScope.DAY) }
            InkDatePicker(day, { day = it }, model.calendar, today = model.today)
            Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
                DrawnButton("그 주로", { finish(PeriodScope.WEEK) })
                DrawnButton("그 달로", { finish(PeriodScope.MONTH) })
            }
        }
    }
}
