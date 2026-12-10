package dev.yoom.simplify.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.yoom.simplify.core.design.PopoverPlacement
import kotlin.math.roundToInt

// The wide screen's floating boxes (Swift's `AnchoredPop.swift`, `InkMenuTouch.swift` and the event popover's
// frame): square paper, a 1 dp ink outline and the hard 4/4 shadow, never Material's rounded cards.

/** Swift's `floatingFrame`: paper, a 1 dp ink outline, and the flat `shadow-float` 4 dp down and right. */
fun Modifier.floatingFrame(): Modifier = composed {
    val c = Ink.colors
    drawBehind {
        val o = Metrics.shadowOffset.toPx()
        drawRect(c.shadowFloat, Offset(o, o), size)
    }.background(c.paper).border(Metrics.line, c.ink)
}

/**
 * A box under the composable it is placed in while [isPresented] (Swift's `anchoredPop`, A안: no arrow), over
 * the window in a popup of its own; above it when there is no room below. A tap outside or Back calls
 * [onDismiss]. The content brings its own padding. Put it inside the anchor's `Box`, as Material's `DropdownMenu`.
 */
@Composable
fun AnchoredPop(isPresented: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    InkPopup(isPresented, onDismiss) { Box(Modifier.floatingFrame()) { content() } }
}

/** A popup hanging from its parent's bounds, with room for the flat shadow; [content] draws its own frame. */
@Composable
internal fun InkPopup(isPresented: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    if (!isPresented) return
    val density = LocalDensity.current
    val below = remember(density) { BelowAnchor(density) }
    Popup(popupPositionProvider = below, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        // The shadow sits outside the frame; the popup window must hold it.
        Box(Modifier.padding(end = Metrics.shadowOffset, bottom = Metrics.shadowOffset)) {
            content()
        }
    }
}

private class BelowAnchor(private val density: Density) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        // Over the anchor's bottom edge, so the two hairlines are one.
        val line = with(density) { Metrics.line.toPx() }.toDouble()
        val (x, y) = PopoverPlacement.below(
            anchorBounds.left.toDouble(), anchorBounds.top.toDouble(), anchorBounds.bottom.toDouble(),
            popupContentSize.width.toDouble(), popupContentSize.height.toDouble(),
            windowSize.width.toDouble(), windowSize.height.toDouble(), overlap = line,
        )
        return IntOffset(x.roundToInt(), y.roundToInt())
    }
}

/** The popover's arrow: [DEPTH] out from the card's side (Swift's `PopoverArrow`). */
object PopoverArrow {
    val DEPTH = 8.dp
    /** From the target to the card's edge: the arrow and a little air. */
    val GAP = DEPTH + Metrics.spaceXxs
    /** The card stays this far inside the layer. */
    val MARGIN = Metrics.spaceL
}

/**
 * A card pointing at [target] with an arrow, as the Mac's event popover: right of it when it fits, otherwise
 * left, level with its middle and kept inside this layer, which it fills. [target] is in this layer's
 * coordinates (px); null points at the middle of the upper third. A tap outside the card calls [onTapOutside]
 * with whether it landed on the target (the Mac's second click on the event that edits it). [likelyHeight]
 * keeps a tall card inside the layer before it is first measured.
 */
@Composable
fun ArrowPopover(
    target: Rect?,
    onTapOutside: (onTarget: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 340.dp,
    likelyHeight: Dp = 220.dp,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    var measured by remember { mutableStateOf<IntSize?>(null) }
    val tap by rememberUpdatedState(onTapOutside)
    val shownTarget by rememberUpdatedState(target)
    BoxWithConstraints(modifier.fillMaxSize()) {
        val bounds = with(density) { Rect(0f, 0f, maxWidth.toPx(), maxHeight.toPx()) }
        val goal = target ?: Rect(Offset(bounds.width / 2, bounds.height / 3), 0f)
        val place = with(density) {
            val height = minOf(maxOf(measured?.height?.toFloat() ?: 0f, likelyHeight.toPx()), (maxHeight - PopoverArrow.MARGIN * 2).toPx())
            PopoverPlacement.beside(
                goal.left.toDp().value.toDouble(), goal.top.toDp().value.toDouble(), goal.right.toDp().value.toDouble(), goal.bottom.toDp().value.toDouble(),
                width.value.toDouble(), height.toDp().value.toDouble(), maxWidth.value.toDouble(), maxHeight.value.toDouble(),
                PopoverArrow.GAP.value.toDouble(), PopoverArrow.MARGIN.value.toDouble(),
            )
        }
        val cardX = place.x.dp
        val cardY = place.y.dp
        // The arrow overlaps the card's ink edge so the edge opens where the arrow joins it.
        val arrowX = if (place.arrowOnLeft) cardX - PopoverArrow.DEPTH else cardX + width - Metrics.line
        val arrowY = cardY + place.arrowY.dp - PopoverArrow.DEPTH
        Box(Modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures { at -> tap(shownTarget?.contains(at) == true) }
        })
        // The arrow's own flat shadow, under the card like the card's.
        Arrow(place.arrowOnLeft, Modifier.offset(arrowX + Metrics.shadowOffset, arrowY + Metrics.shadowOffset), shadow = true)
        Box(
            // Never taller than the layer, which ends at the keyboard (the screen's `safeDrawingPadding`): the card scrolls.
            Modifier.offset { IntOffset(cardX.roundToPx(), cardY.roundToPx()) }.width(width)
                .heightIn(max = (maxHeight - PopoverArrow.MARGIN * 2).coerceAtLeast(0.dp)).floatingFrame()
                .onSizeChanged { measured = it }
                // Swallows taps on the card's empty parts, so they do not close it.
                .pointerInput(Unit) { detectTapGestures { } }
                .semantics { isTraversalGroup = true },
        ) { Box(Modifier.verticalScroll(rememberScrollState())) { content() } }
        Arrow(place.arrowOnLeft, Modifier.offset(arrowX, arrowY), shadow = false)
    }
}

/** Paper with the two slanted ink lines, its base over the card's edge; or its flat shadow. */
@Composable
private fun Arrow(pointsLeft: Boolean, modifier: Modifier, shadow: Boolean) {
    val c = Ink.colors
    Canvas(modifier.size(PopoverArrow.DEPTH + Metrics.line, PopoverArrow.DEPTH * 2)) {
        val d = PopoverArrow.DEPTH.toPx()
        val line = Metrics.line.toPx()
        val half = line / 2
        // Mirrored for an arrow on the right; the base is at `d + line` on the left, at 0 on the right.
        fun x(v: Float) = if (pointsLeft) v else size.width - v
        val outline = Path().apply {
            moveTo(x(size.width), 0f); lineTo(x(0f), size.height / 2); lineTo(x(size.width), size.height); close()
        }
        if (shadow) {
            drawPath(outline, c.shadowFloat)
            return@Canvas
        }
        drawPath(outline, c.paper)
        val edge = Path().apply { moveTo(x(d + half), 0f); lineTo(x(half), d); lineTo(x(d + half), d * 2) }
        drawPath(edge, c.ink, style = Stroke(line))
    }
}
