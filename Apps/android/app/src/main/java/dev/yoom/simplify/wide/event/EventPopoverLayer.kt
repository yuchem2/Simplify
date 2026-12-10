package dev.yoom.simplify.wide.event

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.calendar.CalendarController
import dev.yoom.simplify.ui.ArrowPopover
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.wide.Placeholder
import dev.yoom.simplify.wide.WideModel
import java.time.Instant

// The event popover (Swift's `EventPopover.swift`): its state, the anchors it points at, and the layer that
// shows it over the paper. A4-1 leaves the card's insides as a placeholder; the details, the editor and the
// questions come in A4-c.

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
        /** Editing an event on screen, or a new one on [day] ([occurrence] null). A4-c swaps in its editor model. */
        data class Editor(val occurrence: EventOccurrence?, val day: Instant) : Content
    }

    enum class Question { DISCARD, DELETE, SAVE_SCOPE }

    /** The event the popover is about, if it is one already on the calendar. */
    val occurrence: EventOccurrence?
        get() = when (content) {
            is Content.Detail -> content.occurrence
            is Content.Editor -> content.occurrence
        }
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
        likelyHeight = Metrics.spaceXxl * if (state.content is EventPopoverState.Content.Editor) 23 else 11,
    ) {
        Column(Modifier.padding(Metrics.spaceXl)) {
            Placeholder("EventPopoverCard (A4-c) · ${state.content::class.simpleName} · ${state.occurrence?.title ?: "새 일정"}")
        }
    }
}

/** A tap on an event: its details beside [anchor]. */
fun WideModel.openEvent(occurrence: EventOccurrence, day: Instant, anchor: String, calendars: CalendarController) {
    if (isModalOpen) return
    select(day)
    selectedEventID = occurrence.id
    popover = EventPopoverState(EventPopoverState.Content.Detail(occurrence), anchor)
}

/** Turns the open popover into the editor for [occurrence], when its calendar can be written. */
fun WideModel.edit(occurrence: EventOccurrence, calendars: CalendarController): Boolean {
    if (!calendars.isWritable(occurrence.sourceID)) return false
    popover = EventPopoverState(EventPopoverState.Content.Editor(occurrence, selectedDay), popover?.anchor ?: EventAnchor.cell(selectedDay))
    return true
}

/** 새 일정: a new event on [day], in the calendar new events start in. */
fun WideModel.newEvent(day: Instant, calendars: CalendarController) {
    if (isModalOpen || calendars.defaultSourceForNewEvent == null) return
    select(day)
    popover = EventPopoverState(EventPopoverState.Content.Editor(null, selectedDay), EventAnchor.cell(selectedDay))
}

/** Back, or a tap outside. A4-c: an editor with changes asks first. */
fun WideModel.requestClosePopover() {
    if (popover?.isBusy == true) return
    popover = null
}
