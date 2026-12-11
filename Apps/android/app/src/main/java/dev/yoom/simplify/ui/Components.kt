package dev.yoom.simplify.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.design.MarkShape
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

// The phone's drawn controls (Swift's `Components.swift` and `RootView.swift`): square, ink-outlined,
// never Material's shapes.

/** A tap with no ripple: the drawn controls show pressing by their own fill. */
fun Modifier.plainClick(enabled: Boolean = true, role: Role? = Role.Button, onClick: () -> Unit) = composed {
    clickable(remember { MutableInteractionSource() }, indication = null, enabled = enabled, role = role, onClick = onClick)
}

/**
 * A text field kept in view as it is typed in, as an [android.widget.EditText] keeps its caret: when it takes the
 * focus, once the keyboard is up, and at every change of its [value], mid-syllable too (Samsung's keyboard composes
 * every letter, even English), so typing brings it back after what holds it was scrolled away. The field is a line
 * or a few, so showing all of it shows the caret.
 */
fun Modifier.followsCaret(value: String): Modifier = composed {
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    val keyboard = WindowInsets.ime
    val density = LocalDensity.current
    // Again at each step of the keyboard rising: the room under the field shrinks until it stops.
    LaunchedEffect(focused, value) {
        if (focused) snapshotFlow { keyboard.getBottom(density) }.collectLatest { requester.bringIntoView() }
    }
    bringIntoViewRequester(requester).onFocusChanged { focused = it.isFocused }
}

/** Square segments joined by ink lines; the chosen one is filled with ink. */
@Composable
fun <T> SegmentedTabs(
    options: List<Pair<T, String>>,
    selection: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    fillsWidth: Boolean = false,
    textSize: Float = TextStyleToken.body.size,
    disabled: Set<T> = emptySet(),
    shape: Shape = RectangleShape,
    /** Segments with a pencil after their label (the panel's scopes that hold a memo). */
    marked: Set<T> = emptySet(),
) {
    val c = Ink.colors
    // Only the wide screen's top bar rounds them (`MainBarControls.titleBarRadius`); the ends' fills follow the corners.
    Row(modifier.height(IntrinsicSize.Min).clip(shape).border(Metrics.line, c.ink, shape)) {
        options.forEachIndexed { index, (value, label) ->
            if (index > 0) Box(Modifier.width(Metrics.line).fillMaxHeight().background(c.ink))
            val isOn = value == selection
            val enabled = value !in disabled
            val source = remember { MutableInteractionSource() }
            val pressed by source.collectIsPressedAsState()
            Box(
                (if (fillsWidth) Modifier.weight(1f) else Modifier)
                    .height(28.dp)
                    .background(if (isOn) c.selection else if (pressed && enabled) c.hover else c.paper)
                    .clickable(source, null, enabled = enabled, role = Role.Tab) { onSelect(value) }
                    .semantics { selected = isOn; if (value in marked) stateDescription = "메모 있음" }
                    .padding(horizontal = Metrics.spaceL),
                contentAlignment = Alignment.Center,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, style = system(textSize, if (isOn) FontWeight.W600 else FontWeight.W400),
                        color = if (isOn) c.onInk else if (enabled) c.ink else c.inkFaint, maxLines = 1)
                    if (value in marked) Glyph(GlyphKind.PENCIL, if (isOn) c.onInk else c.inkSoft, 11.dp)
                }
            }
        }
    }
}

/** The ledger's switch: a square 34×20 outline; on, filled with ink and the knob in paper. */
@Composable
fun InkToggle(isOn: Boolean, onChange: (Boolean) -> Unit, label: String, modifier: Modifier = Modifier) {
    val c = Ink.colors
    val knob by animateDpAsState(if (isOn) 34.dp - 2.5.dp - 13.dp else 2.5.dp, tween(Metrics.motionQuick), label = "toggle")
    Box(
        modifier.size(34.dp, 20.dp)
            .background(if (isOn) c.ink else c.paper)
            .border(Metrics.lineBox, c.ink)
            .plainClick(role = Role.Switch) { onChange(!isOn) }
            .semantics { contentDescription = label; stateDescription = if (isOn) "켬" else "끔" },
    ) {
        Box(Modifier.offset(x = knob, y = 3.5.dp).size(13.dp).background(if (isOn) c.onInk else c.ink))
    }
}

/** A square box, empty when off and filled with ink and a check when on: ToDos, settings, the event editor. */
@Composable
fun CheckBox(isOn: Boolean, modifier: Modifier = Modifier, size: Dp = 16.dp, onInk: Boolean = false) {
    val c = Ink.colors
    val line = if (onInk) c.onInk else c.ink
    Canvas(modifier.size(size)) {
        val edge = (if (size < 14.dp) Metrics.lineMark else Metrics.lineBox).toPx()
        drawRect(if (isOn) line else if (onInk) Color.Transparent else c.paper)
        drawRect(line, topLeft = Offset(edge / 2, edge / 2), size = Size(this.size.width - edge, this.size.height - edge), style = Stroke(edge))
        if (isOn) {
            val s = this.size.width
            val check = Path().apply { moveTo(s * 0.27f, s * 0.52f); lineTo(s * 0.43f, s * 0.68f); lineTo(s * 0.74f, s * 0.34f) }
            drawPath(check, if (onInk) c.ink else c.onInk, style = Stroke((if (size < 14.dp) Metrics.lineBox else 1.8.dp).toPx()))
        }
    }
}

enum class ButtonKind { Plain, Primary, Text, DangerText, Danger, Icon }

/**
 * Buttons drawn as outlined boxes. [ButtonKind.Primary] is filled with ink (one per screen), [ButtonKind.Text]
 * is an underlined word, the danger kinds do what cannot be undone: delete, drop edits, disconnect. [ButtonKind.Icon]
 * is a bare glyph (×) in a 28 dp square. [glyph] draws the label in its own style, as an SF Symbol in place of text.
 */
@Composable
fun DrawnButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: ButtonKind = ButtonKind.Plain, enabled: Boolean = true,
                shape: Shape = RectangleShape, glyph: TextStyle? = null) {
    val c = Ink.colors
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val click = Modifier.clickable(source, null, enabled = enabled, role = Role.Button, onClick = onClick)
    when (kind) {
        ButtonKind.Text, ButtonKind.DangerText -> Text(
            label,
            modifier.then(click).padding(horizontal = Metrics.spaceXxs, vertical = Metrics.spaceXs),
            style = TextStyleToken.small.style.copy(textDecoration = TextDecoration.Underline),
            color = (if (!enabled) c.inkFaint else if (kind == ButtonKind.DangerText) c.danger else c.ink)
                .copy(alpha = if (pressed) 0.6f else 1f),
        )
        ButtonKind.Icon -> Box(
            modifier.size(28.dp).background(if (enabled && pressed) c.rowActive else Color.Transparent, shape).then(click),
            contentAlignment = Alignment.Center,
        ) { Text(label, style = glyph ?: TextStyleToken.body.style, color = if (enabled) c.ink else c.inkFaint) }
        else -> {
            val outline = if (!enabled) c.inkFaint else if (kind == ButtonKind.Danger) c.danger else c.ink
            val fill = when {
                kind == ButtonKind.Primary && enabled -> if (pressed) c.ink.copy(alpha = Metrics.opacityPrimaryHover) else c.ink
                enabled && pressed -> c.rowActive
                else -> c.paper
            }
            val text = when {
                !enabled -> c.inkFaint
                kind == ButtonKind.Primary -> c.onInk
                kind == ButtonKind.Danger -> c.danger
                else -> c.ink
            }
            Box(
                modifier.heightIn(min = 32.dp).widthIn(min = 32.dp).background(fill, shape).border(Metrics.line, outline, shape).then(click)
                    .padding(horizontal = Metrics.spaceL),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = glyph ?: TextStyleToken.body.style.copy(fontWeight = if (kind == ButtonKind.Primary) FontWeight.W600 else FontWeight.W400), color = text)
            }
        }
    }
}

/** A small square in a calendar's or label's colour, outlined in ink; with patterns on, in its calendar's shape. */
@Composable
fun Mark(color: Color?, modifier: Modifier = Modifier, size: Dp = 10.dp, outlined: Boolean = true, shape: MarkShape? = null) {
    val c = Ink.colors
    val patterned = LocalShowsPatterns.current && shape != null && shape != MarkShape.SQUARE
    Canvas(modifier.size(size)) {
        if (patterned) {
            val tint = color ?: c.ink
            val path = markPath(shape!!, this.size)
            if (shape != MarkShape.HOLLOW_SQUARE) drawPath(path, tint)
            val edge = when (shape) {
                MarkShape.HOLLOW_SQUARE -> max(Metrics.lineBox.toPx(), (size.toPx() * 0.25f).roundToInt().toFloat())
                MarkShape.HALF_SQUARE -> Metrics.line.toPx()
                else -> null
            }
            edge?.let { drawRect(tint, Offset(it / 2, it / 2), Size(this.size.width - it, this.size.height - it), style = Stroke(it)) }
        } else {
            color?.let { drawRect(it) }
            if (outlined) {
                val e = (if (size <= 9.dp) Metrics.line else Metrics.lineMark).toPx()
                drawRect(c.ink, Offset(e / 2, e / 2), Size(this.size.width - e, this.size.height - e), style = Stroke(e))
            }
        }
    }
}

/** Swift's `MarkShape.path(in:)`: the filled outline in [size]. */
fun markPath(shape: MarkShape, size: Size): Path {
    fun polygon(vararg p: Pair<Float, Float>) = Path().apply {
        p.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * size.width, y * size.height) else lineTo(x * size.width, y * size.height) }
        close()
    }
    return when (shape) {
        MarkShape.SQUARE, MarkShape.HOLLOW_SQUARE -> polygon(0f to 0f, 1f to 0f, 1f to 1f, 0f to 1f)
        MarkShape.TRIANGLE -> polygon(0.5f to 0f, 1f to 1f, 0f to 1f)
        MarkShape.DIAMOND -> polygon(0.5f to 0f, 1f to 0.5f, 0.5f to 1f, 0f to 0.5f)
        MarkShape.CROSS -> polygon(0.35f to 0f, 0.65f to 0f, 0.65f to 0.35f, 1f to 0.35f, 1f to 0.65f, 0.65f to 0.65f,
            0.65f to 1f, 0.35f to 1f, 0.35f to 0.65f, 0f to 0.65f, 0f to 0.35f, 0.35f to 0.35f)
        MarkShape.VERTICAL_BAR -> polygon(0.3f to 0f, 0.7f to 0f, 0.7f to 1f, 0.3f to 1f)
        MarkShape.HORIZONTAL_BAR -> polygon(0f to 0.3f, 1f to 0.3f, 1f to 0.7f, 0f to 0.7f)
        MarkShape.HALF_SQUARE -> polygon(0f to 0f, 1f to 0f, 0f to 1f)
        MarkShape.X -> polygon(0f to 0.15f, 0.15f to 0f, 0.5f to 0.35f, 0.85f to 0f, 1f to 0.15f, 0.65f to 0.5f,
            1f to 0.85f, 0.85f to 1f, 0.5f to 0.65f, 0.15f to 1f, 0f to 0.85f, 0.35f to 0.5f)
    }
}

/**
 * A notice: `warning` is for something that went wrong, on the error tint with a warning sign, never red.
 * [action] puts a text button at its end.
 */
@Composable
fun NoticeBar(message: String, modifier: Modifier = Modifier, title: String? = null, warning: Boolean = true, action: Pair<String, () -> Unit>? = null) {
    val c = Ink.colors
    Row(
        modifier.fillMaxWidth().background(if (warning) c.errorTint else c.raised).border(Metrics.line, c.ink)
            .padding(horizontal = Metrics.spaceM, vertical = Metrics.spaceS),
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (warning) "⚠" else "ⓘ", style = TextStyleToken.small.style, color = c.error)
        Text((title?.let { "$it " } ?: "") + message, Modifier.weight(1f), style = TextStyleToken.small.style, color = c.error)
        action?.let { (label, perform) -> DrawnButton(label, perform, kind = ButtonKind.Text) }
    }
}

/** The heavy rule under a header. */
@Composable
fun Spine(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(Metrics.lineSpine).background(Ink.colors.ink))

/** A hairline across, `shade-soft` between list rows unless another colour is given. */
@Composable
fun Hairline(modifier: Modifier = Modifier, color: Color = Ink.colors.shadeSoft) =
    Box(modifier.fillMaxWidth().height(Metrics.line).background(color))

/** The header row over a page: what moves on the left, the page's controls on the right. */
@Composable
fun PageHeader(leading: @Composable RowScope.() -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(start = Metrics.spaceXl, end = Metrics.spaceXl, top = Metrics.spaceXs, bottom = Metrics.spaceS),
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The title takes what the controls leave, so they sit at the trailing edge (iOS's Spacer).
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, content = leading)
        trailing()
    }
}

/** ‹ what moves ›: the title in the display face with its small note after it, dropped when there is no room. */
@Composable
fun StepTitle(main: String, small: String, previous: String, next: String, step: (Int) -> Unit) {
    val c = Ink.colors
    Row(Modifier.offset(x = -Metrics.spaceM), verticalAlignment = Alignment.CenterVertically) {
        StepArrow("‹", previous) { step(-1) }
        // Where 오늘 and the segment leave no room, the small span goes first; a title that ran on
        // would widen the page past the screen.
        Layout(
            content = {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXs)) {
                    Text(main, style = display(22f), maxLines = 1)
                    Text(small, Modifier.padding(bottom = 3.dp), style = system(13f, tabular = true), color = c.inkSoft, maxLines = 1)
                }
                Text(main, style = display(22f), maxLines = 1, overflow = TextOverflow.Clip)
            },
            modifier = Modifier.weight(1f, fill = false).semantics(mergeDescendants = true) {},
        ) { measurables, constraints ->
            val full = measurables[0].measure(Constraints())
            val chosen = if (full.width <= constraints.maxWidth) full else measurables[1].measure(constraints.copy(minWidth = 0))
            layout(chosen.width, chosen.height) { chosen.place(0, 0) }
        }
        StepArrow("›", next) { step(1) }
    }
}

@Composable
private fun StepArrow(glyph: String, label: String, onClick: () -> Unit) {
    Box(Modifier.size(28.dp, 40.dp).plainClick(onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Text(glyph, style = chevron(22f), color = Ink.colors.inkSoft)
    }
}

/**
 * A sideways drag steps what the page shows: to the left the next, to the right the previous. It only
 * watches (never consumes), so the scrolling under it keeps going up and down, like SwiftUI's simultaneous gesture.
 */
fun Modifier.stepSwipe(enabled: Boolean = true, step: (Int) -> Unit): Modifier = if (!enabled) this else composed {
    val current by rememberUpdatedState(step)
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var end = down.position
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                end = change.position
                if (!change.pressed) break
            }
            val moved = end - down.position
            SwipeStep.of(moved.x.toDp().value, moved.y.toDp().value)?.let(current)
        }
    }
}

object SwipeStep {
    /** Judged on letting go: past 50 dp and more sideways than up or down, +1 to the left, -1 to the right. */
    fun of(dx: Float, dy: Float): Int? = if (abs(dx) > 50 && abs(dx) > abs(dy)) (if (dx < 0) 1 else -1) else null
}

/** Text in the token style, ink unless told. */
@Composable
fun InkText(text: String, style: TextStyleToken, modifier: Modifier = Modifier, color: Color = LocalContentColor.current, maxLines: Int = Int.MAX_VALUE) =
    Text(text, modifier, style = style.style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)

/** Content in a colour and style, as SwiftUI's `foregroundStyle` and `font` on a group. */
@Composable
fun Styled(color: Color, style: TextStyleToken, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalContentColor provides color, LocalTextStyle provides style.style, content = content)

