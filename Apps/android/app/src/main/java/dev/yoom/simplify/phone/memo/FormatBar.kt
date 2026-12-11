package dev.yoom.simplify.phone.memo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.MemoAlign
import dev.yoom.simplify.core.store.MemoLists
import dev.yoom.simplify.core.store.MemoParagraph
import dev.yoom.simplify.core.store.MemoTableEditing
import dev.yoom.simplify.core.store.MemoTables
import dev.yoom.simplify.core.mobile.MemoSession
import dev.yoom.simplify.ui.followsCaret
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.system
import dev.yoom.simplify.ui.tint

/**
 * The bar over the keyboard (Swift's `FormatBar`), in the Mac's 서식 menu's order and words, scrolling
 * sideways: letters (굵게 … 수식 … 형광펜), lines (문단 모양 · 목록 · 정렬 · 서식 지우기), what goes in
 * (할 일 칩, 표, 첨부), then 찾기; 되돌리기 · 다시 하기 before them all. A key is [Key] (one change) or [MenuKey] (a choice).
 */
@Composable
fun FormatBar(memos: PhoneMemos, find: () -> Unit, link: () -> Unit, photos: () -> Unit, files: () -> Unit, todo: () -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Metrics.spaceS), verticalAlignment = Alignment.CenterVertically) {
        // 되돌리기 · 다시 하기 first, as iOS's undo keys on the keyboard's bar.
        Key(glyph = Glyph.UNDO, label = "되돌리기", enabled = memos.canUndo) { memos.undo() }
        Key(glyph = Glyph.REDO, label = "다시 하기", enabled = memos.canRedo) { memos.redo() }
        Rule()
        // Letters.
        Key("B", "굵게", memos.isOn { it.bold }, weight = FontWeight.W700) { memos.toggle({ it.bold }) { a, on -> a.copy(bold = on) } }
        Key("I", "기울임", memos.isOn { it.italic }, style = FontStyle.Italic) { memos.toggle({ it.italic }) { a, on -> a.copy(italic = on) } }
        Key("U", "밑줄", memos.isOn { it.underline }, decoration = TextDecoration.Underline) { memos.toggle({ it.underline }) { a, on -> a.copy(underline = on) } }
        Key("S", "취소선", memos.isOn { it.strike }, decoration = TextDecoration.LineThrough) { memos.toggle({ it.strike }) { a, on -> a.copy(strike = on) } }
        Key("{ }", "코드", memos.isCode, family = FontFamily.Monospace) { memos.toggleCode() }
        Key("fx", "수식", style = FontStyle.Italic, family = FontFamily.Serif) { memos.askForFormula() }
        Key(glyph = Glyph.LINK, label = "링크", action = link)
        val ink = memos.shared { it.ink }
        MenuKey("가", "글자색", color = ink?.let { Ink.colors.ink(it) }) { close ->
            Choice("기본", ink == null) { close(); memos.set { it.copy(ink = null) } }
            Palette.entries.forEach { p -> Choice(p.label, ink == p) { close(); memos.set { it.copy(ink = p) } } }
        }
        val highlight = memos.shared { it.highlight }
        MenuKey(glyph = Glyph.HIGHLIGHTER, label = "형광펜", ground = highlight?.let { Ink.colors.tint(it) }) { close ->
            Choice("형광펜 없음", highlight == null) { close(); memos.set { it.copy(highlight = null) } }
            Palette.entries.forEach { p -> Choice(p.label, highlight == p) { close(); memos.set { it.copy(highlight = p) } } }
        }
        Rule()
        // Lines.
        val paragraph = memos.paragraph
        MenuKey("H", "문단 모양", on = paragraph != null) { close ->
            Choice("제목", paragraph == MemoParagraph.TITLE) { close(); memos.setParagraph(MemoParagraph.TITLE) }
            Choice("머리말", paragraph == MemoParagraph.HEADING) { close(); memos.setParagraph(MemoParagraph.HEADING) }
            Choice("부머리말", paragraph == MemoParagraph.SUB) { close(); memos.setParagraph(MemoParagraph.SUB) }
            Choice("본문", paragraph == null) { close(); memos.setParagraph(null) }
        }
        val kind = memos.listKind
        MenuKey(glyph = Glyph.LIST, label = "목록", on = kind != null) { close ->
            Choice("글머리 기호 목록", kind == MemoLists.Kind.BULLET) { close(); memos.setList(MemoLists.Kind.BULLET) }
            Choice("대시 목록", kind == MemoLists.Kind.DASH) { close(); memos.setList(MemoLists.Kind.DASH) }
            Choice("번호 목록", kind == MemoLists.Kind.NUMBER) { close(); memos.setList(MemoLists.Kind.NUMBER) }
            Choice("인용문", false) { close(); memos.setList(MemoLists.Kind.QUOTE) }
            HorizontalDivider(color = Ink.colors.shade)
            Choice("들여쓰기", null) { close(); memos.indentLines(1) }
            Choice("내어쓰기", null) { close(); memos.indentLines(-1) }
        }
        val align = memos.align
        MenuKey(glyph = when (align) { MemoAlign.CENTER -> Glyph.ALIGN_CENTER; MemoAlign.RIGHT -> Glyph.ALIGN_RIGHT; null -> Glyph.ALIGN_LEFT }, label = "정렬", on = align != null) { close ->
            Choice("왼쪽 정렬", align == null) { close(); memos.setAlign(null) }
            Choice("가운데 정렬", align == MemoAlign.CENTER) { close(); memos.setAlign(MemoAlign.CENTER) }
            Choice("오른쪽 정렬", align == MemoAlign.RIGHT) { close(); memos.setAlign(MemoAlign.RIGHT) }
        }
        Key(glyph = Glyph.ERASER, label = "서식 지우기") { memos.clearFormatting() }
        Rule()
        // What goes in. A tap makes the line a ToDo of the memo's period; holding offers its week or month, as the Mac's ⌘⇧T.
        var targets by remember { mutableStateOf(false) }
        Box {
            Face(glyph = Glyph.SQUARE, on = false, modifier = Modifier
                .combinedClickable(remember { MutableInteractionSource() }, null, role = Role.Button, onLongClick = { targets = true }) { memos.makeTodo() }
                .semantics { contentDescription = "할 일로 만들기" })
            DropdownMenu(targets, { targets = false }, properties = keepKeyboard, containerColor = Ink.colors.paper) {
                memos.period?.let { memo ->
                    todoTargets(memo).forEach { (name, detail, period) -> Choice("$name · $detail", null) { targets = false; memos.makeTodo(period) } }
                }
            }
        }
        Key(glyph = Glyph.CHECKLIST, label = "할 일 가져오기", action = todo)
        Key(glyph = Glyph.CLOCK, label = "시각 넣기") { memos.insertTime() }
        if (memos.caretInTable) {
            // The phone's keyboard has no Tab: this is it, the next cell (a new row after the last).
            Key(glyph = Glyph.NEXT_CELL, label = "다음 칸") { memos.press(MemoSession.Key.TAB) }
            MenuKey(glyph = Glyph.TABLE, label = "표") { close ->
                Choice("위에 행 넣기", null) { close(); memos.table(MemoTableEditing.Action.ROW_ABOVE) }
                Choice("아래에 행 넣기", null) { close(); memos.table(MemoTableEditing.Action.ROW_BELOW) }
                Choice("왼쪽에 열 넣기", null) { close(); memos.table(MemoTableEditing.Action.COLUMN_LEFT) }
                Choice("오른쪽에 열 넣기", null) { close(); memos.table(MemoTableEditing.Action.COLUMN_RIGHT) }
                HorizontalDivider(color = Ink.colors.shade)
                Choice("행 지우기", null) { close(); memos.table(MemoTableEditing.Action.DELETE_ROW) }
                // Two columns are the least a table keeps.
                Choice("열 지우기", null, enabled = memos.tableColumns > MemoTables.LEAST_COLUMNS) { close(); memos.table(MemoTableEditing.Action.DELETE_COLUMN) }
                HorizontalDivider(color = Ink.colors.shade)
                Choice("표를 글로 바꾸기", null) { close(); memos.tableToText() }
                Choice("표 지우기", null, danger = true) { close(); memos.table(MemoTableEditing.Action.DELETE_TABLE) }
            }
        } else {
            Key(glyph = Glyph.TABLE, label = "표 넣기") { memos.table(MemoTableEditing.Action.INSERT) }
        }
        MenuKey(glyph = Glyph.CLIP, label = "첨부") { close ->
            Choice("사진", null) { close(); photos() }
            Choice("파일", null) { close(); files() }
        }
        Rule()
        Key(glyph = Glyph.FIND, label = "찾기", action = find)
    }
}

/** Where ⌘⇧T offers to file new ToDos, from the memo's own period: the day, its week and its month (Swift's `TodoTargets`). */
private fun todoTargets(memo: Period): List<Triple<String, String, Period>> {
    val calendar = memo.calendar
    val result = mutableListOf<Triple<String, String, Period>>()
    if (memo.scope == PeriodScope.DAY) result += Triple("이날", "${memo.firstDay.monthValue}월 ${memo.firstDay.dayOfMonth}일", memo)
    if (memo.scope != PeriodScope.MONTH) Period(memo.start, PeriodScope.WEEK, calendar).let { result += Triple("이번 주", it.title, it) }
    Period(memo.start, PeriodScope.MONTH, calendar).let { result += Triple("이번 달", "${it.firstDay.monthValue}월", it) }
    return result
}

/** Menus over the keyboard leave it up: the editor keeps the keyboard while one is open. */
private val keepKeyboard = PopupProperties(focusable = false)

@Composable
private fun Rule() = Box(Modifier.padding(horizontal = Metrics.spaceXs).width(Metrics.line).height(18.dp).background(Ink.colors.shade))

@Composable
private fun Face(
    text: String = "", glyph: Glyph? = null, on: Boolean, modifier: Modifier = Modifier, color: Color? = null, ground: Color? = null,
    weight: FontWeight = FontWeight.W600, style: FontStyle = FontStyle.Normal, decoration: TextDecoration? = null, family: FontFamily? = null,
    enabled: Boolean = true,
) {
    val c = Ink.colors
    val tint = if (!enabled) c.inkFaint else if (on) c.onInk else color ?: c.ink
    Box(modifier.size(40.dp, 34.dp).background(if (on) c.ink else ground ?: Color.Transparent), contentAlignment = Alignment.Center) {
        if (glyph != null) GlyphView(glyph, tint)
        else Text(text, style = system(15f, weight).copy(fontStyle = style, textDecoration = decoration, fontFamily = family), color = tint)
    }
}

@Composable
private fun Key(
    text: String = "", label: String, on: Boolean = false, glyph: Glyph? = null, weight: FontWeight = FontWeight.W600,
    style: FontStyle = FontStyle.Normal, decoration: TextDecoration? = null, family: FontFamily? = null, enabled: Boolean = true, action: () -> Unit,
) {
    Face(text, glyph, on, Modifier
        .combinedClickable(remember { MutableInteractionSource() }, null, enabled = enabled, role = Role.Button, onClick = action)
        .semantics { contentDescription = label; selected = on }, weight = weight, style = style, decoration = decoration, family = family, enabled = enabled)
}

@Composable
private fun MenuKey(
    text: String = "", label: String, on: Boolean = false, glyph: Glyph? = null, color: Color? = null, ground: Color? = null,
    items: @Composable (close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Face(text, glyph, on, Modifier
            .combinedClickable(remember { MutableInteractionSource() }, null, role = Role.DropdownList) { open = true }
            .semantics { contentDescription = label }, color = color, ground = ground)
        DropdownMenu(open, { open = false }, properties = keepKeyboard, containerColor = Ink.colors.paper) { items { open = false } }
    }
}

/** A menu line; [on] null for an action, true with a check for the chosen one. */
@Composable
fun Choice(name: String, on: Boolean?, enabled: Boolean = true, danger: Boolean = false, action: () -> Unit) {
    val c = Ink.colors
    DropdownMenuItem(
        text = { Text(name, style = system(15f), color = if (!enabled) c.inkFaint else if (danger) c.danger else c.ink) },
        onClick = action,
        enabled = enabled,
        trailingIcon = if (on == true) ({ Text("✓", style = system(15f), color = c.ink) }) else null,
    )
}

/** 찾기 over the keyboard: the words looked for, `3/7`, 이전 · 다음, the replace row and 닫기 (Swift's `FindBar`). */
@Composable
fun FindBar(memos: PhoneMemos, replacing: Boolean, onReplacing: (Boolean) -> Unit, close: () -> Unit) {
    val c = Ink.colors
    val find = remember { FocusRequester() }
    val replace = remember { FocusRequester() }
    Column(verticalArrangement = Arrangement.spacedBy(Metrics.spaceXs)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXs), verticalAlignment = Alignment.CenterVertically) {
            Field(memos.findQuery, { memos.findQuery = it }, "찾을 글", Modifier.weight(1f).focusRequester(find), ImeAction.Next) { memos.stepFound(1) }
            Text(memos.findCount, Modifier.widthIn(min = 36.dp), style = system(12f, tabular = true), color = c.inkSoft)
            Icon(Glyph.UP, "이전") { memos.stepFound(-1) }
            Icon(Glyph.DOWN, "다음") { memos.stepFound(1) }
            if (memos.canEdit) Icon(Glyph.SWAP, if (replacing) "바꾸기 닫기" else "바꾸기", on = replacing) { onReplacing(!replacing) }
            Icon(Glyph.CLOSE, "닫기", action = close)
        }
        if (replacing && memos.canEdit) {
            Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceS), verticalAlignment = Alignment.CenterVertically) {
                Field(memos.findReplacement, { memos.findReplacement = it }, "바꿀 글", Modifier.weight(1f).focusRequester(replace))
                DrawnButton("바꾸기", { memos.replaceFound() }, enabled = memos.foundPlace != null)
                DrawnButton("모두 ${memos.found.size}", { memos.replaceAllFound() }, enabled = memos.found.isNotEmpty(),
                    modifier = Modifier.semantics { contentDescription = "모두 바꾸기, ${memos.found.size}곳" })
            }
        }
    }
    LaunchedEffect(replacing) { runCatching { (if (replacing && memos.canEdit) replace else find).requestFocus() } }
}

@Composable
private fun Icon(glyph: Glyph, label: String, on: Boolean = false, action: () -> Unit) {
    val c = Ink.colors
    Box(
        Modifier.size(34.dp).background(if (on) c.ink else Color.Transparent)
            .combinedClickable(remember { MutableInteractionSource() }, null, role = Role.Button, onClick = action)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { GlyphView(glyph, if (on) c.onInk else c.ink) }
}

/** A one-line field in a hairline box, ink when it has the keyboard (Swift's `drawnField(.box)`). */
@Composable
fun Field(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, ime: ImeAction = ImeAction.Done,
          monospace: Boolean = false, onSubmit: () -> Unit = {}) {
    val c = Ink.colors
    var focused by remember { mutableStateOf(false) }
    BasicTextField(
        value, onChange,
        modifier.followsCaret(value).onFocusChanged { focused = it.isFocused }.border(if (focused) Metrics.lineBox else Metrics.line, if (focused) c.ink else c.shade)
            .padding(horizontal = Metrics.spaceM, vertical = Metrics.spaceS),
        textStyle = system(15f).copy(color = c.ink, fontFamily = if (monospace) FontFamily.Monospace else null),
        singleLine = true,
        cursorBrush = SolidColor(c.ink),
        keyboardOptions = KeyboardOptions(imeAction = ime),
        keyboardActions = KeyboardActions(onAny = { onSubmit() }),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Text(placeholder, style = system(15f), color = c.inkFaint)
                inner()
            }
        },
    )
}

/** The bar's pictures, drawn in ink lines as the tab bar's are. */
enum class Glyph { UNDO, REDO, LINK, HIGHLIGHTER, LIST, ALIGN_LEFT, ALIGN_CENTER, ALIGN_RIGHT, ERASER, SQUARE, CHECKLIST, CLOCK, NEXT_CELL, TABLE, CLIP, FIND, UP, DOWN, SWAP, CLOSE }

@Composable
fun GlyphView(glyph: Glyph, tint: Color, size: androidx.compose.ui.unit.Dp = 18.dp) {
    Canvas(Modifier.size(size)) { drawGlyph(glyph, tint) }
}

private fun DrawScope.drawGlyph(glyph: Glyph, tint: Color) {
    val s = size.width / 24
    fun p(x: Float, y: Float) = Offset(x * s, y * s)
    val stroke = Stroke(1.5.dp.toPx())
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(tint, p(x1, y1), p(x2, y2), stroke.width)
    fun path(vararg points: Pair<Float, Float>, close: Boolean = false) = drawPath(Path().apply {
        points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * s, y * s) else lineTo(x * s, y * s) }
        if (close) close()
    }, tint, style = stroke)
    when (glyph) {
        // A hooked arrow: back to the left (되돌리기), or on to the right (다시 하기).
        Glyph.UNDO -> {
            path(8f to 5f, 4f to 9f, 8f to 13f); line(4f, 9f, 14.5f, 9f)
            drawArc(tint, -90f, 180f, false, p(10f, 9f), Size(9 * s, 9 * s), style = stroke); line(14.5f, 18f, 9f, 18f)
        }
        Glyph.REDO -> {
            path(16f to 5f, 20f to 9f, 16f to 13f); line(20f, 9f, 9.5f, 9f)
            drawArc(tint, 90f, 180f, false, p(5f, 9f), Size(9 * s, 9 * s), style = stroke); line(9.5f, 18f, 15f, 18f)
        }
        Glyph.LINK -> {
            drawRoundRect(tint, p(3f, 8.5f), Size(10 * s, 7 * s), androidx.compose.ui.geometry.CornerRadius(3.5f * s), style = stroke)
            drawRoundRect(tint, p(11f, 8.5f), Size(10 * s, 7 * s), androidx.compose.ui.geometry.CornerRadius(3.5f * s), style = stroke)
        }
        Glyph.HIGHLIGHTER -> { path(5f to 19f, 8f to 13f, 16f to 5f, 19f to 8f, 11f to 16f, close = true); line(4f, 21f, 20f, 21f) }
        Glyph.LIST -> { listOf(6f, 12f, 18f).forEach { y -> drawCircle(tint, 1.2f * s, p(5f, y)); line(9f, y, 21f, y) } }
        Glyph.ALIGN_LEFT -> { line(3f, 6f, 21f, 6f); line(3f, 10f, 15f, 10f); line(3f, 14f, 21f, 14f); line(3f, 18f, 15f, 18f) }
        Glyph.ALIGN_CENTER -> { line(3f, 6f, 21f, 6f); line(6f, 10f, 18f, 10f); line(3f, 14f, 21f, 14f); line(6f, 18f, 18f, 18f) }
        Glyph.ALIGN_RIGHT -> { line(3f, 6f, 21f, 6f); line(9f, 10f, 21f, 10f); line(3f, 14f, 21f, 14f); line(9f, 18f, 21f, 18f) }
        Glyph.ERASER -> { path(4f to 15f, 13f to 6f, 19f to 12f, 11f to 20f, 8f to 20f, close = true); line(8.5f, 10.5f, 14.5f, 16.5f); line(11f, 20f, 21f, 20f) }
        Glyph.SQUARE -> drawRect(tint, p(5f, 5f), Size(14 * s, 14 * s), style = stroke)
        Glyph.CHECKLIST -> {
            path(3f to 6f, 5f to 8f, 8f to 4.5f); line(11f, 6.5f, 21f, 6.5f)
            path(3f to 14f, 5f to 16f, 8f to 12.5f); line(11f, 14.5f, 21f, 14.5f)
        }
        Glyph.CLOCK -> { drawCircle(tint, 8.5f * s, p(12f, 12f), style = stroke); path(12f to 7f, 12f to 12f, 15.5f to 14f) }
        Glyph.NEXT_CELL -> { line(3f, 12f, 17f, 12f); path(12f to 7f, 17f to 12f, 12f to 17f); line(20f, 5f, 20f, 19f) }
        Glyph.TABLE -> { drawRect(tint, p(3f, 5f), Size(18 * s, 14 * s), style = stroke); line(3f, 9.5f, 21f, 9.5f); line(3f, 14f, 21f, 14f); line(12f, 5f, 12f, 19f) }
        Glyph.CLIP -> path(16f to 7f, 16f to 16f, 12f to 20f, 8f to 16f, 8f to 6f, 11f to 3f, 14f to 6f, 14f to 15f, 12f to 17f, 10f to 15f, 10f to 8f)
        Glyph.FIND -> { drawCircle(tint, 6f * s, p(10.5f, 10.5f), style = stroke); line(15f, 15f, 20.5f, 20.5f) }
        Glyph.UP -> path(6f to 15f, 12f to 9f, 18f to 15f)
        Glyph.DOWN -> path(6f to 9f, 12f to 15f, 18f to 9f)
        Glyph.SWAP -> { line(4f, 9f, 20f, 9f); path(16f to 5f, 20f to 9f, 16f to 13f); line(4f, 15f, 20f, 15f); path(8f to 11f, 4f to 15f, 8f to 19f) }
        Glyph.CLOSE -> { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
    }
}
