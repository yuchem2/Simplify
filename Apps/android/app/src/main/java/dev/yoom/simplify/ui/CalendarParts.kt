package dev.yoom.simplify.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.yoom.simplify.core.calendar.CalendarColor
import dev.yoom.simplify.core.calendar.CalendarLook
import dev.yoom.simplify.core.calendar.CalendarStyle
import dev.yoom.simplify.core.period.SimplifyCalendar
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalTime

// The calendar's drawn parts shared by 달력 and 설정 (Swift's `Glyph`, `DayStrip`, `CalendarLook.ink/tint`).

/** For marks, bars and text. */
fun CalendarLook.ink(c: TokenColors): Color = when (val color = color) {
    is CalendarColor.Of -> c.ink(color.palette)
    is CalendarColor.Custom -> CalendarStyle.rgb(color.hex)?.let { Color(0xFF000000.toInt() or it) } ?: c.ink(nearestPalette)
}

/** For band and block backgrounds: the colour faded into the paper, so it works in both themes. */
fun CalendarLook.tint(c: TokenColors): Color = when (val color = color) {
    is CalendarColor.Of -> c.tint(color.palette)
    is CalendarColor.Custom -> lerp(c.paper, ink(c), 0.2f)
}

val CalendarLook.ink: Color @Composable @ReadOnlyComposable get() = ink(Ink.colors)
val CalendarLook.tint: Color @Composable @ReadOnlyComposable get() = tint(Ink.colors)

/** Points as density-free text size: ledger cells are fitted by line, so their titles ignore the font scale. */
@Composable @ReadOnlyComposable
fun fixedSp(points: Float) = with(LocalDensity.current) { points.dp.toSp() }

/**
 * A tap that a drag never fires: past the touch slop it is no tap, so a sideways swipe over a list turns the
 * month and nothing else. An inner one takes the tap from an outer one.
 */
fun Modifier.tapOnly(label: String? = null, onTap: () -> Unit): Modifier = composed {
    val current by rememberUpdatedState(onTap)
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var moved = false
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                if (!change.pressed) {
                    if (!moved && !change.isConsumed) {
                        change.consume()
                        current()
                    }
                    break
                }
            }
        }
    }.semantics(mergeDescendants = true) {
        role = Role.Button
        onClick(label) { current(); true }
    }
}

/**
 * A drag over the month, judged on letting go and never consumed (Swift's simultaneous `DragGesture`):
 * [ended] gets the move and where it started.
 */
fun Modifier.dragEnded(ended: (dx: Dp, dy: Dp, startY: Dp) -> Unit): Modifier = composed {
    val current by rememberUpdatedState(ended)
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
            current(moved.x.toDp(), moved.y.toDp(), down.position.y.toDp())
        }
    }
}

enum class GlyphKind { PENCIL, CHECK }

/** The app's own small glyphs, drawn on a 12 × 12 grid in crisp ink lines. */
@Composable
fun Glyph(kind: GlyphKind, color: Color, size: Dp = 12.dp, weight: Dp = Metrics.lineMark) {
    Canvas(Modifier.size(size)) {
        val u = this.size.width / 12
        fun p(x: Float, y: Float) = Offset(x * u, y * u)
        val path = Path()
        when (kind) {
            GlyphKind.PENCIL -> {
                listOf(p(2f, 10f), p(2.6f, 7.4f), p(8.4f, 1.6f), p(10.4f, 3.6f), p(4.6f, 9.4f)).forEachIndexed { i, o ->
                    if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
                }
                path.close()
                path.moveTo(2.6f * u, 7.4f * u)
                path.lineTo(4.6f * u, 9.4f * u)
            }
            GlyphKind.CHECK -> {
                path.moveTo(2f * u, 6.4f * u); path.lineTo(4.8f * u, 9.2f * u); path.lineTo(10f * u, 3.2f * u)
            }
        }
        drawPath(path, color, style = Stroke(weight.toPx(), cap = if (kind == GlyphKind.CHECK) StrokeCap.Square else StrokeCap.Butt))
    }
}

/** One block on the day strip: minutes after midnight. */
data class StripItem(val id: String, val start: Int, val end: Int, val look: CalendarLook)

/**
 * The day strip (Swift's `DayStrip`): 9 to 24 o'clock on one line, events as blocks in their calendar's tint with an
 * ink edge and a stripe of their colour, and an ink line at [now]; with [labels], every third hour's name under it.
 */
@Composable
fun DayStrip(items: List<StripItem>, now: Int?, modifier: Modifier = Modifier, height: Dp = 16.dp, labels: Boolean = false) {
    val c = Ink.colors
    val first = 9 * 60f
    val last = 24 * 60f
    val shown = items.filter { it.end > first && it.start < last }
    // Clipped as SwiftUI's Canvas is: in the week's 16 dp strip the 18 dp blocks lose their top and bottom edge, as on iOS.
    Column(modifier.semantics(mergeDescendants = true) { contentDescription = "9시부터 24시까지 일정 ${shown.size}개" }) {
    Canvas(Modifier.fillMaxWidth().height(height).clipToBounds()) {
        fun x(minutes: Int) = (minutes - first) / (last - first) * size.width
        val mid = size.height / 2
        val unit = 1.dp.toPx()
        drawRect(c.shade, Offset(0f, mid - unit), Size(size.width, 2 * unit))
        for (item in shown) {
            val start = maxOf(x(item.start), 0f)
            val width = maxOf(minOf(x(item.end), size.width) - start, 6 * unit)
            val left = minOf(start, size.width - width)
            drawRect(item.look.tint(c), Offset(left, mid - 9 * unit), Size(width, 18 * unit))
            drawRect(c.ink, Offset(left + unit / 2, mid - 9 * unit + unit / 2), Size(width - unit, 18 * unit - unit), style = Stroke(unit))
            drawRect(item.look.ink(c), Offset(left, mid - 9 * unit), Size(3 * unit, 18 * unit))
        }
        if (now != null && now >= first && now <= last) drawRect(c.now, Offset(x(now) - unit, 0f), Size(2 * unit, size.height))
    }
    if (labels) {
        // Each label centred on its hour; the two ends hug the edges.
        Layout({ for (hour in 9..24 step 3) Text("${hour}시", style = TextStyleToken.meta.style, color = c.inkSoft, maxLines = 1) },
            Modifier.fillMaxWidth().padding(top = Metrics.spaceXs).height(TextStyleToken.meta.lineHeight.dp)) { measurables, constraints ->
            val placeables = measurables.map { it.measure(Constraints()) }
            layout(constraints.maxWidth, constraints.maxHeight) {
                placeables.forEachIndexed { i, p ->
                    val center = i / 5f * constraints.maxWidth
                    p.place((center - p.width / 2f).toInt().coerceIn(0, constraints.maxWidth - p.width), (constraints.maxHeight - p.height) / 2)
                }
            }
        }
    }
    }
}

/** What a sheet's content gets: calling it closes the sheet; [cancel] first asks to drop changes when there are some. */
class SheetClose(private val close: () -> Unit, val cancel: () -> Unit) : () -> Unit {
    override fun invoke() = close()
}

/**
 * A square sheet from the bottom on paper, under a spine (iOS `presentationCornerRadius(0)` with the ink line).
 * [content] gets `close`, which slides the sheet away before [onDismiss]. While [hasChanges] says so, Back, a
 * drag down, a tap outside and `close.cancel` ask "변경 사항을 버릴까요?" first; `close` itself (저장) never asks.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InkSheet(onDismiss: () -> Unit, full: Boolean = true, hasChanges: () -> Boolean = { false }, content: @Composable ColumnScope.(close: SheetClose) -> Unit) {
    val c = Ink.colors
    val changed by rememberUpdatedState(hasChanges)
    var asking by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = full, confirmValueChange = {
        if (it == SheetValue.Hidden && !closing && changed()) { asking = true; false } else true
    })
    val scope = rememberCoroutineScope()
    val hide: () -> Unit = { closing = true; scope.launch { state.hide() }.invokeOnCompletion { onDismiss() } }
    val close = SheetClose(hide) { if (changed()) asking = true else hide() }
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = state, shape = RectangleShape, containerColor = c.paper, contentColor = c.ink,
        // Across the whole width, as iOS's sheets, not Material's 640 dp column.
        sheetMaxWidth = Dp.Unspecified,
        dragHandle = {
            // iOS's grabber: 36 × 5 a few points under the spine, not Material's 22 dp margins.
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spine()
                Box(Modifier.padding(vertical = Metrics.spaceXs + 1.dp).size(36.dp, 5.dp).background(c.shade, RoundedCornerShape(50)))
            }
        },
    ) {
        // iOS's large sheet: up to under the status bar, whatever its rows take.
        if (full) Column(Modifier.fillMaxHeight()) { content(close) } else content(close)
        if (asking) {
            InkChoiceDialog("변경 사항을 버릴까요?", { asking = false }, listOf("버리기" to { close() }), danger = setOf("버리기"), cancel = "계속 쓰기")
        }
    }
}

/**
 * A question with a few answers, as iOS's `confirmationDialog`: the title, a note, then the answers one per
 * line and 취소. [danger] marks the answers that delete.
 */
@Composable
fun InkChoiceDialog(title: String, onDismiss: () -> Unit, choices: List<Pair<String, () -> Unit>>, message: String? = null, danger: Set<String> = emptySet(),
                    cancel: String = "취소") {
    val c = Ink.colors
    Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().background(c.paper).border(Metrics.line, c.ink)) {
            Column(Modifier.fillMaxWidth().padding(Metrics.spaceXl), verticalArrangement = Arrangement.spacedBy(Metrics.spaceXs)) {
                Text(title, style = system(15f, FontWeight.W600))
                message?.let { Text(it, style = TextStyleToken.small.style, color = c.inkSoft) }
            }
            (choices + (cancel to {})).forEach { (label, act) ->
                Hairline(color = c.shade)
                Box(
                    Modifier.fillMaxWidth().height(46.dp).plainClick { onDismiss(); act() }.padding(horizontal = Metrics.spaceXl),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(label, style = system(15f, if (label == cancel) FontWeight.W600 else FontWeight.W400),
                        color = if (label in danger) c.danger else c.ink)
                }
            }
        }
    }
}

/** A wheel of [count] values, the middle one chosen, in ink. */
@Composable
private fun InkWheel(count: Int, selected: Int, label: (Int) -> String, name: String, onSelect: (Int) -> Unit) {
    val c = Ink.colors
    val row = 36.dp
    val state = rememberLazyListState(initialFirstVisibleItemIndex = selected)
    val current by rememberUpdatedState(onSelect)
    val rowPx = with(LocalDensity.current) { row.toPx() }
    // The one in the middle once the wheel stops.
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.filter { !it }.collect {
            val index = state.firstVisibleItemIndex + if (state.firstVisibleItemScrollOffset > rowPx / 2) 1 else 0
            current(index.coerceIn(0, count - 1))
        }
    }
    LaunchedEffect(selected) { if (!state.isScrollInProgress && state.firstVisibleItemIndex != selected) state.scrollToItem(selected) }
    Box(Modifier.width(64.dp).height(row * 3).semantics { contentDescription = "$name ${label(selected)}" }, contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().height(row).border(Metrics.line, c.ink))
        LazyColumn(state = state, contentPadding = PaddingValues(vertical = row), flingBehavior = rememberSnapFlingBehavior(state)) {
            items(count) { i ->
                Box(Modifier.fillMaxWidth().height(row), contentAlignment = Alignment.Center) {
                    Text(label(i), style = system(18f, tabular = true), color = if (i == selected) c.ink else c.inkFaint)
                }
            }
        }
    }
}

/** The time of [value] on two wheels, hours and minutes (iOS's `.wheel` time picker, in 24 hours). */
@Composable
fun InkTimePicker(value: Instant, calendar: SimplifyCalendar, onChange: (Instant) -> Unit) {
    val time = calendar.zoned(value).toLocalTime()
    fun set(hour: Int, minute: Int) = onChange(calendar.wallTime(calendar.date(value), LocalTime.of(hour, minute)))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
        InkWheel(24, time.hour, { "%02d".format(it) }, "시") { if (it != time.hour) set(it, time.minute) }
        Text(":", style = system(18f))
        InkWheel(60, time.minute, { "%02d".format(it) }, "분") { if (it != time.minute) set(time.hour, it) }
    }
}

/** 오늘 as one more square segment just before the header's segments, while the picked day is another. */
@Composable
fun TodaySegment(isToday: Boolean, goToToday: () -> Unit) {
    if (!isToday) SegmentedTabs(listOf(true to "오늘"), selection = false, onSelect = { goToToday() }, textSize = 12f)
}
