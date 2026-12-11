package dev.yoom.simplify.wide.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.design.MemoReorder
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.floatingFrame
import dev.yoom.simplify.ui.style
import kotlinx.coroutines.delay
import java.time.Instant
import kotlin.math.roundToInt

// The day panel's small drawn parts (Swift's `SectionRule`, `selectableRow`, `Tag`, `unsentOutline`) and the
// press that stands in for the Mac's click, double-click, right-click and drag on touch.

/** A section name, a folded list's [detail], an ink rule to the trailing edge ([lineWidth] up to the spine's while its memo is written), then [trailing]. */
@Composable
internal fun SectionRule(title: String, detail: Pair<String, String>? = null, lineWidth: Dp = Metrics.line, trailing: @Composable RowScope.() -> Unit = {}) {
    val c = Ink.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.semantics { heading() }, style = TextStyleToken.section.style, maxLines = 1)
        detail?.let { (shown, spoken) ->
            Text(shown, Modifier.semantics { contentDescription = spoken }, style = TextStyleToken.meta.style, color = c.inkSoft, maxLines = 1)
        }
        // The same room for either weight, so the line never moves.
        Box(Modifier.weight(1f).height(Metrics.lineSpine), contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxWidth().height(lineWidth).background(c.ink))
        }
        trailing()
    }
}

/** A short word in an ink box: 오늘. */
@Composable
internal fun Tag(text: String) {
    Text(text, Modifier.border(Metrics.line, Ink.colors.ink).padding(horizontal = Metrics.spaceS, vertical = 1.dp),
        style = TextStyleToken.meta.style.copy(fontWeight = FontWeight.W600), maxLines = 1)
}

/**
 * Swift's `selectableRow`: ink when [chosen] from many, grey while [active] (being renamed, its menu open). The
 * fill reaches [inset] past the row's sides; text on a chosen row is `onInk`.
 */
internal fun Modifier.selectableRow(chosen: Boolean, active: Boolean = false, inset: Dp = Metrics.spaceXs): Modifier = composed {
    val c = Ink.colors
    val fill = if (chosen) c.selection else if (active) c.rowActive else null
    if (fill == null) this else drawBehind {
        val x = inset.toPx()
        drawRect(fill, Offset(-x, 0f), Size(size.width + 2 * x, size.height))
    }
}

/** A dashed outline on an event whose change waits to be sent. */
internal fun Modifier.unsentOutline(isUnsent: Boolean): Modifier = if (!isUnsent) this else composed {
    val c = Ink.colors
    drawBehind {
        val out = 1.5.dp.toPx()
        drawRect(c.ink, Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out),
            style = Stroke(Metrics.lineMark.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx()))))
    }
}

/** The time now, a fresh value each minute; for today's now line and the day strip. */
@Composable
internal fun minuteClock(): Instant = produceState(Instant.now()) {
    while (true) {
        delay(60_000 - System.currentTimeMillis() % 60_000)
        value = Instant.now()
    }
}.value

/**
 * One finger, four gestures (the iPad's tap, double tap, long press and drag): a tap, a second tap within the
 * double-tap time ([onDoubleTap]; without it, or with [tapsAtOnce], a tap is told at once), a hold ([onHold], the Mac's right-click),
 * and, after the hold, moving the finger drags instead ([onDrag]: start, each move and the end, local positions;
 * null on cancel). A hold let go without moving opens [onHold] then, so the menu never covers the drag.
 */
internal fun Modifier.pressGestures(
    key: Any?,
    tapLabel: String?,
    holdLabel: String?,
    onTap: () -> Unit,
    onDoubleTap: (() -> Unit)? = null,
    onHold: (() -> Unit)? = null,
    onDrag: DragCallbacks? = null,
    /** The first tap acts at once and a second one also gives [onDoubleTap] (a memo tab: opens, then renames). */
    tapsAtOnce: Boolean = false,
): Modifier = composed {
    val haptics = LocalHapticFeedback.current
    val tap by rememberUpdatedState(onTap)
    val double by rememberUpdatedState(onDoubleTap)
    val hold by rememberUpdatedState(onHold)
    val drag by rememberUpdatedState(onDrag)
    pointerInput(key) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var released = false
            val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation().also { released = true } }
            if (released) {
                if (up == null) return@awaitEachGesture
                up.consume()
                if (tapsAtOnce || double == null) tap()
                if (double == null) return@awaitEachGesture
                val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown() }
                if (second == null) { if (!tapsAtOnce) tap(); return@awaitEachGesture }
                val secondUp = waitForUpOrCancellation()
                if (secondUp != null) { secondUp.consume(); double?.invoke() }
                return@awaitEachGesture
            }
            // Held.
            if (hold == null && drag == null) return@awaitEachGesture
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            val dragging = drag
            if (dragging == null) { hold?.invoke(); return@awaitEachGesture }
            var moved = false
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (!moved && (change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                    moved = true
                    dragging.start(down.position)
                }
                if (moved) dragging.move(change.position)
                change.consume()
                if (!change.pressed) {
                    if (moved) dragging.end() else hold?.invoke()
                    return@awaitEachGesture
                }
            }
            if (moved) dragging.cancel()
        }
    }.semantics {
        onClick(tapLabel) { tap(); true }
        if (hold != null) onLongClick(holdLabel) { hold?.invoke(); true }
    }
}

internal class DragCallbacks(val start: (Offset) -> Unit, val move: (Offset) -> Unit, val end: () -> Unit, val cancel: () -> Unit)

/**
 * A tab, header or ToDo row being dragged to another place among its list (Swift's `MemoReorder`): each item's
 * place in the [container], the finger, and the gap it would go into. Pixels.
 */
internal class Reorder<T>(private val axis: MemoReorder.Axis, private val gapPx: Float) {
    var container: LayoutCoordinates? = null
    val items = mutableMapOf<T, LayoutCoordinates>()
    var dragging by mutableStateOf<T?>(null); private set
    var pointer by mutableStateOf(Offset.Zero); private set
    /** From the finger to the dragged item's top-left corner, as it was picked up. */
    var grab = Offset.Zero; private set
    var slot by mutableStateOf<MemoReorder.Slot?>(null); private set

    private fun local(id: T, at: Offset): Offset? {
        val box = container ?: return null
        val item = items[id]?.takeIf { it.isAttached } ?: return null
        return box.localPositionOf(item, at)
    }

    fun drag(id: T, at: Offset, ids: List<T>) {
        val point = local(id, at) ?: return
        if (dragging != id) {
            dragging = id
            grab = (local(id, Offset.Zero) ?: point) - point
        }
        pointer = point
        val box = container ?: return
        val frames = ids.mapNotNull { other ->
            items[other]?.takeIf { it.isAttached }?.let { other to box.localBoundingBoxOf(it).let { r -> MemoReorder.Frame(r.left, r.top, r.right, r.bottom) } }
        }.toMap()
        slot = MemoReorder.slot(point.x, point.y, id, ids, frames, axis, gapPx)
    }

    /** Lets go: the index to move to, if any. */
    fun drop(): Int? = slot?.index.also { cancel() }

    fun cancel() {
        dragging = null
        slot = null
    }

    /** The finger's callbacks for item [id] among [ids]; [moveTo] gets the index on letting go. */
    fun callbacks(id: T, ids: () -> List<T>, moveTo: (Int) -> Unit) = DragCallbacks(
        start = { drag(id, it, ids()) },
        move = { drag(id, it, ids()) },
        end = { drop()?.let(moveTo) },
        cancel = { cancel() },
    )
}

/** Registers an item's place for [reorder]. */
internal fun <T> Modifier.reorderItem(reorder: Reorder<T>, id: T?): Modifier =
    if (id == null) this else onGloballyPositioned { reorder.items[id] = it }

/**
 * The marks of a drag over its container (Swift's `MemoReorderMarks`): an ink line where the item would go (round
 * ended across memos) and [name] lifted under the finger like a scrap of paper. Inside the container's `Box`.
 */
@Composable
internal fun <T> BoxScope.ReorderMarks(reorder: Reorder<T>, name: String?, style: TextStyle, isHeader: Boolean) {
    val c = Ink.colors
    val density = LocalDensity.current
    reorder.slot?.line?.let { line ->
        with(density) {
            Box(Modifier.offset { IntOffset(line.left.roundToInt(), line.top.roundToInt()) }
                .size((line.right - line.left).toDp(), (line.bottom - line.top).toDp()).background(c.ink)) {
                if (isHeader) Box(Modifier.offset(x = -4.dp, y = -3.dp).size(8.dp).background(c.paper, CircleShape).border(Metrics.lineSpine, c.ink, CircleShape))
            }
        }
    }
    if (reorder.dragging != null && name != null) {
        val at = reorder.pointer + reorder.grab
        Text(name, Modifier.offset { IntOffset(at.x.roundToInt() - 6.dp.roundToPx(), at.y.roundToInt() - 1.dp.roundToPx()) }
            .rotate(if (isHeader) -1.5f else -2f).floatingFrame().padding(start = Metrics.spaceS, end = Metrics.spaceS, top = 1.dp, bottom = 3.dp),
            style = style.copy(fontWeight = if (isHeader) style.fontWeight else FontWeight.W600), color = c.ink, maxLines = 1, softWrap = false)
    }
}
