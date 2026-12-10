package dev.yoom.simplify.wide.event

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.calendar.EventDragItem
import dev.yoom.simplify.core.calendar.EventEditor
import dev.yoom.simplify.core.calendar.EventMove
import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.phone.calendar.ComposeCells
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.calendar.CalendarController
import dev.yoom.simplify.ui.ArrowPopover
import dev.yoom.simplify.wide.WideModel
import java.time.Instant

// The event popover (Swift's `EventPopover.swift`): its state, the anchors it points at, the layer that shows
// it over the paper, opening, moving and closing, and saving (`EventActions`).

/** The open event popover: details, the editor, or a question over either, pointing at [anchor] ([EventAnchor]). */
data class EventPopoverState(
    val content: Content,
    val anchor: String,
    val question: Question? = null,
    /** A delete is on its way; the popover stays until it is done. */
    val isBusy: Boolean = false,
    /** The editor holds an event dragged to another day; cancelling its question leaves the event where it was. */
    val isMove: Boolean = false,
) {
    sealed interface Content {
        data class Detail(val occurrence: EventOccurrence) : Content
        /**
         * Editing an event on screen, or a new one ([EventEditor.occurrence] null), with how saving goes (Swift's
         * `EventEditorModel.phase`). One instance per editor, kept through the questions asked over it.
         */
        class Editor(val editor: EventEditor) : Content {
            var phase by mutableStateOf<Phase>(Phase.Editing)
        }
    }

    sealed interface Phase {
        data object Editing : Phase
        data object Saving : Phase
        data class Failed(val message: String) : Phase
    }

    enum class Question { DISCARD, DELETE, SAVE_SCOPE }

    /** The event the popover is about, if it is one already on the calendar. */
    val occurrence: EventOccurrence?
        get() = when (content) {
            is Content.Detail -> content.occurrence
            is Content.Editor -> content.editor.occurrence
        }

    /** Cancelling the question closes the popover: a dragged event's scope, asked before any save. */
    val cancelClosesPopover: Boolean
        get() = isMove && (content as? Content.Editor)?.phase == Phase.Editing
}

/** The keys rows and day cells register under, so the popover can point at the one it is about. */
object EventAnchor {
    /** `WEEK` is the panel's week list; `WEEK_GRID` the week view. */
    enum class Place(val raw: String) { MONTH("month"), PANEL("panel"), WEEK("week"), WEEK_GRID("weekGrid") }

    fun cell(day: Instant): String = "cell:${day.epochSecond}"

    /** A band shows on several days, and an event in both the month and the panel, so the key names the place and the day too. */
    fun row(occurrenceID: String, day: Instant, place: Place): String = "${place.raw}:${day.epochSecond}:$occurrenceID"
}

/**
 * Where each registered row and day cell sits, in root coordinates (Swift's `EventAnchorKey` preference). One per
 * wide screen, given by [LocalEventAnchors]; register with [eventAnchor]. Snapshot state, so an open popover
 * follows its target when the layout moves (turning the Fold, dragging the spine).
 */
class EventAnchors {
    private class Entry(val owner: Any, val rect: Rect)

    private val rects = mutableStateMapOf<String, Entry>()

    operator fun get(key: String): Rect? = rects[key]?.rect

    internal fun put(key: String, owner: Any, rect: Rect) {
        if (rects[key]?.let { it.owner === owner && it.rect == rect } != true) rects[key] = Entry(owner, rect)
    }

    /** Only the view that put it: another one may have taken the key since (a band over several days). */
    internal fun remove(key: String, owner: Any) {
        if (rects[key]?.owner === owner) rects.remove(key)
    }
}

val LocalEventAnchors = staticCompositionLocalOf { EventAnchors() }

/**
 * Lets the event popover point at this view, under each of [keys] ([EventAnchor.cell], [EventAnchor.row]); a week
 * grid block gives one key per day it covers. Nested anchors (a day cell's rows) each keep their own.
 */
fun Modifier.eventAnchor(vararg keys: String): Modifier = composed {
    val anchors = LocalEventAnchors.current
    val owner = remember { Any() }
    val list = keys.toList()
    DisposableEffect(list) { onDispose { list.forEach { anchors.remove(it, owner) } } }
    onGloballyPositioned { at -> val rect = at.boundsInRoot(); list.forEach { anchors.put(it, owner, rect) } }
}

/**
 * Over the paper: the open popover beside its anchor ([WideModel.popover]); nothing when none is open. Fills
 * its parent. A4-c fills the card (`EventPopoverCard`: details, the editor, the questions).
 */
@Composable
fun EventPopoverLayer(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    val state = wide.popover ?: return
    val anchors = LocalEventAnchors.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    // An event behind "+n개 더" has no row; point at its day instead.
    val target = (anchors[state.anchor] ?: anchors[EventAnchor.cell(wide.selectedDay)])?.translate(-origin)
    ArrowPopover(
        target,
        onTapOutside = { onTarget ->
            // A second tap on the event it shows is the double-click that edits it.
            val content = state.content
            if (onTarget && content is EventPopoverState.Content.Detail && state.question == null) wide.edit(content.occurrence, app.calendars)
            else wide.requestClosePopover()
        },
        modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() },
        likelyHeight = when {
            state.question != null && state.question != EventPopoverState.Question.DISCARD -> 400.dp
            state.content is EventPopoverState.Content.Editor && state.question == null -> 470.dp
            else -> 220.dp
        },
    ) {
        // The card's insides: the question it is asking, or the details or the editor.
        val question = state.question
        val content = state.content
        when {
            question != null -> EventQuestionView(app, wide, state, question)
            content is EventPopoverState.Content.Detail -> EventDetailView(app, wide, content.occurrence)
            content is EventPopoverState.Content.Editor -> EventEditorView(app, wide, content)
        }
    }
}

/** A tap on an event: its details beside [anchor]; when they are already showing, the editor instead. */
fun WideModel.openEvent(occurrence: EventOccurrence, day: Instant, anchor: String, calendars: CalendarController) {
    val shown = popover?.content
    if (shown is EventPopoverState.Content.Detail && shown.occurrence.id == occurrence.id) {
        edit(occurrence, calendars)
        return
    }
    if (isModalOpen) return
    select(day)
    selectedEventID = occurrence.id
    popover = EventPopoverState(EventPopoverState.Content.Detail(occurrence), anchor)
}

/** Turns the open popover into the editor for [occurrence], when its calendar can be written. */
fun WideModel.edit(occurrence: EventOccurrence, calendars: CalendarController): Boolean {
    if (!calendars.isWritable(occurrence.sourceID)) return false
    val event = calendars.event(occurrence.eventID) ?: return false
    val editor = EventEditor.editing(occurrence, event, calendar, ComposeCells)
    popover = EventPopoverState(EventPopoverState.Content.Editor(editor), popover?.anchor ?: EventAnchor.cell(selectedDay))
    return true
}

/** 새 일정: a new event on [day], from the next full hour for an hour, in the calendar new events start in. */
fun WideModel.newEvent(day: Instant, calendars: CalendarController) {
    val sourceID = calendars.defaultSourceForNewEvent
    if (isModalOpen || sourceID == null) return
    select(day)
    val editor = EventEditor.new(selectedDay, sourceID, calendar, cells = ComposeCells)
    popover = EventPopoverState(EventPopoverState.Content.Editor(editor), EventAnchor.cell(selectedDay))
}

/**
 * An event row dropped on [day]: the event moves by the days between the day its row was picked up on and [day],
 * keeping its times. A repeating one first asks how far the change reaches, beside the day it was dropped on; a
 * failed save opens the editor there. False when nothing moves: the same day, an event gone, or a calendar it
 * cannot be written to.
 */
fun WideModel.moveEvent(item: EventDragItem, day: Instant, calendars: CalendarController): Boolean {
    if (isModalOpen) return false
    val days = EventMove.days(item.day, day, calendar)
    if (days == 0) return false
    val occurrence = calendars.slots[item.day]?.firstOrNull { it.occurrence.id == item.occurrenceID }?.occurrence ?: return false
    if (!calendars.isWritable(occurrence.sourceID)) return false
    val event = calendars.event(occurrence.eventID) ?: return false
    val editor = EventEditor.editing(occurrence, event, calendar, ComposeCells)
    val (start, end) = EventMove.shift(occurrence.start, occurrence.end, days, calendar)
    editor.fields = editor.fields.copy(start = start, end = end)
    val anchor = EventAnchor.cell(calendar.startOfDay(day))
    val content = EventPopoverState.Content.Editor(editor)
    when {
        // Past the day the series ends: the editor says why, as it would for the same change made there.
        editor.endProblem != null -> popover = EventPopoverState(content, anchor)
        editor.isRepeating -> popover = EventPopoverState(content, anchor, EventPopoverState.Question.SAVE_SCOPE, isMove = true)
        else -> saveEvent(content, CalendarController.WriteScope.ALL_OCCURRENCES, calendars, failureAnchor = anchor)
    }
    return true
}

/** Return on the month, week or the small month's list: the picked event's details. */
fun WideModel.openSelectedEvent(calendars: CalendarController): Boolean {
    val occurrence = selectedOccurrence(calendars) ?: return false
    popover = EventPopoverState(EventPopoverState.Content.Detail(occurrence), EventAnchor.row(occurrence.id, selectedDay, calendarPlace))
    return true
}

/** ⌫ on the month or week: asks before deleting the picked event. Read-only events stay as they are. */
fun WideModel.deleteSelectedEvent(calendars: CalendarController): Boolean {
    val occurrence = selectedOccurrence(calendars)?.takeIf { calendars.isWritable(it.sourceID) } ?: return false
    popover = EventPopoverState(EventPopoverState.Content.Detail(occurrence), EventAnchor.row(occurrence.id, selectedDay, calendarPlace),
        EventPopoverState.Question.DELETE)
    return true
}

/** Tab / Shift+Tab on the month or week: the chosen day's next or previous event. */
fun WideModel.moveEventSelection(by: Int, calendars: CalendarController): Boolean {
    val slots = calendars.slots[selectedDay].orEmpty()
    if (slots.isEmpty()) return false
    val index = slots.indexOfFirst { it.occurrence.id == selectedEventID }.takeIf { it >= 0 }
    val next = index?.let { (it + by + slots.size) % slots.size } ?: if (by > 0) 0 else slots.size - 1
    selectedEventID = slots[next].occurrence.id
    return true
}

/** Where the keys' popover points: the month sheet or week grid on screen, or the small month's list beside a wide panel. */
private val WideModel.calendarPlace: EventAnchor.Place
    get() = when {
        isPanelWide && !isPanelHidden -> if (panelScope == dev.yoom.simplify.core.period.PeriodScope.DAY) EventAnchor.Place.PANEL else EventAnchor.Place.WEEK
        calendarView == WideModel.CalendarView.WEEK -> EventAnchor.Place.WEEK_GRID
        else -> EventAnchor.Place.MONTH
    }

private fun WideModel.selectedOccurrence(calendars: CalendarController) =
    calendars.slots[selectedDay]?.firstOrNull { it.occurrence.id == selectedEventID }?.occurrence

/** Back, or a tap outside: a question goes back to what it was over, an editor with changes asks first. */
fun WideModel.requestClosePopover() {
    val state = popover ?: return
    if (state.isBusy) return
    val editor = state.content as? EventPopoverState.Content.Editor
    popover = when {
        state.question != null && state.cancelClosesPopover -> null
        state.question != null -> state.copy(question = null)
        editor?.phase == EventPopoverState.Phase.Saving -> return
        editor != null && editor.editor.isDirty -> state.copy(question = EventPopoverState.Question.DISCARD)
        else -> null
    }
}

/** Asks [question] over what the popover shows. */
internal fun WideModel.ask(question: EventPopoverState.Question?) {
    popover = popover?.copy(question = question)
}

/**
 * Saves the editor (Swift's `EventActions.save`): the change shows at once and goes to the calendar behind the
 * screen; one the calendar refuses comes back as a toast and waits in 보내지 못한 일정. [failureAnchor]: a save
 * with no popover of its own (a dragged event) opens the editor there when it cannot be saved at all.
 */
internal fun WideModel.saveEvent(content: EventPopoverState.Content.Editor, scope: CalendarController.WriteScope, calendars: CalendarController,
                                 failureAnchor: String? = null) {
    if (content.phase == EventPopoverState.Phase.Saving) return
    if (popover?.content === content) ask(null)
    content.phase = EventPopoverState.Phase.Saving
    calendars.work.launch {
        try {
            calendars.save(content.editor, scope)
            calendars.rememberSource(content.editor.fields.sourceID)
            // Only this editor's popover: another may have opened meanwhile.
            if (popover?.content === content) popover = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            content.phase = EventPopoverState.Phase.Failed(e.eventWriteMessage)
            if (failureAnchor != null && !isModalOpen) popover = EventPopoverState(content, failureAnchor)
        }
    }
}

/** The reason shown when a save or a delete fails. */
internal val Throwable.eventWriteMessage: String get() = (this as? CalendarSyncError)?.message ?: "잠시 뒤 다시 시도해 주세요."
