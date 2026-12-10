package dev.yoom.simplify.wide.calendar

import android.content.ClipData
import android.content.ClipDescription
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.calendar.EventDragItem
import dev.yoom.simplify.core.calendar.EventMove
import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.calendar.CalendarController
import dev.yoom.simplify.ui.Glyph
import dev.yoom.simplify.ui.GlyphKind
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.TokenColors
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.wide.WideModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

// What the month, the week grid, the year and the small month share: the day's memo and ToDo marks, a day's
// tap and double tap, an event's colours and outlines, and dragging an event row to another day.

/** Which days have a memo and how many ToDos are left, read off the main thread again whenever the diary changes. */
class DiaryMarks(private val memoKeys: Set<String> = emptySet(), private val remaining: Map<String, Int> = emptyMap()) {
    fun hasMemo(day: Instant, calendar: SimplifyCalendar) = Period(day, PeriodScope.DAY, calendar).key in memoKeys
    fun todoCount(day: Instant, calendar: SimplifyCalendar) = remaining[Period(day, PeriodScope.DAY, calendar).key] ?: 0
}

@Composable
fun rememberDiaryMarks(app: PhoneApp): DiaryMarks = produceState(DiaryMarks(), app.model.diaryRevision) {
    value = withContext(Dispatchers.IO) { DiaryMarks(Memos.keys(app.services.diary), Todos.remaining(app.services.diary)) }
}.value

/** The clock, once a minute, for the week grid's now line. */
@Composable
fun rememberNow(): Instant = produceState(Instant.now()) {
    while (true) {
        delay(60_000 - System.currentTimeMillis() % 60_000)
        value = Instant.now()
    }
}.value

/**
 * A day's tap and double tap (Swift's `onTapGesture(count: 2)` beside a simultaneous tap): the tap acts at once
 * rather than after the double-tap wait. An event row inside takes its own tap first.
 */
fun Modifier.dayTaps(onTap: () -> Unit, onDoubleTap: () -> Unit): Modifier = composed {
    val tap by rememberUpdatedState(onTap)
    val double by rememberUpdatedState(onDoubleTap)
    pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown()
            waitForUpOrCancellation() ?: return@awaitEachGesture
            tap()
            withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown() } ?: return@awaitEachGesture
            waitForUpOrCancellation()?.let { double() }
        }
    }
}

/** Red for public holidays, soft once done (Swift's `EventTime.titleColor`). */
fun titleColor(occurrence: EventOccurrence, source: CalendarController.Source?, c: TokenColors): Color = when {
    occurrence.isCompleted -> c.inkSoft
    source?.isHoliday == true -> c.holiday
    else -> c.ink
}

/** Struck through once done, in the title's own colour (Swift's `ledgerStrikethrough`). */
fun TextStyle.ledger(done: Boolean): TextStyle = if (done) copy(textDecoration = TextDecoration.LineThrough) else this

/** A dashed outline on an event whose change waits to be sent (Swift's `unsentOutline`). */
fun Modifier.unsentOutline(isUnsent: Boolean): Modifier = if (!isUnsent) this else composed {
    val ink = Ink.colors.ink
    drawWithContent {
        drawContent()
        val out = 1.5.dp.toPx()
        val w = Metrics.lineMark.toPx()
        drawRect(ink, Offset(-out + w / 2, -out + w / 2), Size(size.width + out * 2 - w, size.height + out * 2 - w),
            style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx()))))
    }
}

/** A rectangle outline missing its left and/or right side (Swift's `BandOutline`), in ink. */
fun DrawScope.bandOutline(color: Color, openStart: Boolean, openEnd: Boolean) {
    val w = Metrics.line.toPx()
    val l = w / 2
    val r = size.width - w / 2
    val t = w / 2
    val b = size.height - w / 2
    drawLine(color, Offset(l, t), Offset(r, t), w)
    drawLine(color, Offset(l, b), Offset(r, b), w)
    if (!openEnd) drawLine(color, Offset(r, t), Offset(r, b), w)
    if (!openStart) drawLine(color, Offset(l, t), Offset(l, b), w)
}

/** Draws past the parent's edges (Swift's negative padding): [start] and [end] wider on each side. */
fun Modifier.bleed(start: Dp, end: Dp): Modifier = layout { measurable, constraints ->
    val s = start.roundToPx()
    val e = end.roundToPx()
    val wide = if (constraints.hasBoundedWidth) constraints.maxWidth + s + e else constraints.maxWidth
    val placeable = measurable.measure(constraints.copy(minWidth = wide.coerceAtLeast(0), maxWidth = wide))
    layout(placeable.width - s - e, placeable.height) { placeable.place(-s, 0) }
}

/** The pencil after a date: the day has a memo (Swift's `MemoMark`). */
@Composable
fun MemoMark(color: Color = Ink.colors.inkSoft) = Glyph(GlyphKind.PENCIL, color, 11.dp)

/** ✓N: unfinished ToDos on the day (Swift's `TodoCount`). */
@Composable
fun TodoCount(count: Int) {
    val c = Ink.colors
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Glyph(GlyphKind.CHECK, c.inkSoft, 9.dp, Metrics.lineBox)
        Text("$count", style = TextStyleToken.meta.style, color = c.inkSoft, maxLines = 1, softWrap = false)
    }
}

// Dragging an event to another day (Swift's `movesEvent` / `takesEvent`)

/** The app's own type for a dragged event row, so text fields and other apps do not take it. */
private const val EVENT_DRAG_MIME = "application/vnd.dev.yoom.simplify.event-drag"

/**
 * Lets the event row be dragged to another day when its calendar can be written: a long press lifts it (the
 * iPad's drag), the row itself shows under the finger. [day] is the day this row is drawn on.
 */
fun Modifier.movesEvent(occurrence: EventOccurrence, day: Instant, calendars: CalendarController): Modifier =
    if (!calendars.isWritable(occurrence.sourceID)) this
    else dragAndDropSource { _ ->
        DragAndDropTransferData(
            ClipData(ClipDescription(occurrence.title, arrayOf(EVENT_DRAG_MIME)), ClipData.Item(occurrence.id)),
            localState = EventDragItem(occurrence.id, day),
        )
    }
        // The row draws in its own layer: the source keeps a recording of what is under it for the lifted row, and
        // without a layer that recording goes stale when the row is picked (filled with ink).
        .graphicsLayer()

/** Takes an event row dropped here and moves the event to [day]; [isTargeted] is on while one is held over it. */
fun Modifier.takesEvent(day: Instant, isTargeted: MutableState<Boolean>, app: PhoneApp, wide: WideModel): Modifier = composed {
    val current by rememberUpdatedState(day)
    val target = remember {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                isTargeted.value = false
                val item = event.toAndroidDragEvent().localState as? EventDragItem ?: return false
                return wide.dropEvent(item, current, app.calendars)
            }

            // Only an event row lights the day.
            override fun onEntered(event: DragAndDropEvent) { isTargeted.value = !wide.isModalOpen }
            override fun onExited(event: DragAndDropEvent) { isTargeted.value = false }
            override fun onEnded(event: DragAndDropEvent) { isTargeted.value = false }
        }
    }
    dragAndDropTarget({ EVENT_DRAG_MIME in it.mimeTypes() }, target)
}

/**
 * An event row dropped on [day]: it moves by the days between the day its row was picked up on and [day],
 * keeping its times (Swift's `AppModel.moveEvent`). False when nothing moves.
 *
 * shortcut: a stand-in until A4-c's `WideModel.moveEvent` (wide/event) is merged; it moves non-repeating events only
 * (no scope question) and drops a save that fails at once. Upgrade: call `moveEvent(item, day, calendars)` and delete this.
 */
private fun WideModel.dropEvent(item: EventDragItem, day: Instant, calendars: CalendarController): Boolean {
    if (isModalOpen) return false
    val days = EventMove.days(item.day, day, calendar)
    if (days == 0) return false
    val occurrence = calendars.slots[item.day]?.firstOrNull { it.occurrence.id == item.occurrenceID }?.occurrence ?: return false
    if (!calendars.isWritable(occurrence.sourceID)) return false
    val event = calendars.event(occurrence.eventID) ?: return false
    val editor = dev.yoom.simplify.core.calendar.EventEditor.editing(occurrence, event, calendar)
    if (editor.isRepeating) return false
    val (start, end) = EventMove.shift(occurrence.start, occurrence.end, days, calendar)
    editor.fields = editor.fields.copy(start = start, end = end)
    calendars.work.launch {
        try {
            calendars.save(editor, CalendarController.WriteScope.ALL_OCCURRENCES)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }
    return true
}
