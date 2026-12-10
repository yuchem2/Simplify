package dev.yoom.simplify.wide

import androidx.compose.foundation.focusable
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalView
import dev.yoom.simplify.core.design.WideKeys
import dev.yoom.simplify.core.design.WideKeys.Command
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.wide.event.EventPopoverState
import dev.yoom.simplify.wide.event.ask
import dev.yoom.simplify.wide.event.deleteSelectedEvent
import dev.yoom.simplify.wide.event.edit
import dev.yoom.simplify.wide.event.moveEventSelection
import dev.yoom.simplify.wide.event.newEvent
import dev.yoom.simplify.wide.event.openSelectedEvent
import dev.yoom.simplify.wide.event.requestClosePopover
import dev.yoom.simplify.wide.settings.closeSettings

/**
 * A hardware keyboard on the wide screen (Swift's `MainCommands` and `calendarKeys`; the phone screen has none):
 * the screen itself holds focus and takes the keys a text field or the memo leaves (they bubble up here), and
 * takes focus back whenever nothing has it. Plain keys count only while no field has focus ([WideKeys]).
 */
@Composable
fun Modifier.wideKeys(app: PhoneApp, wide: WideModel): Modifier {
    val requester = remember { FocusRequester() }
    var isFocused by remember { mutableStateOf(false) }
    var hasFocus by remember { mutableStateOf(false) }
    var lost by remember { mutableIntStateOf(0) }
    val view = LocalView.current
    // Not from the memo's own text view (an Android view inside, outside Compose's focus): it keeps the keys.
    fun reclaim() {
        if (!hasFocus && view.findFocus().let { it == null || it === view }) runCatching { requester.requestFocus() }
    }
    LaunchedEffect(lost) { reclaim() }
    // The memo's text view letting go does not reach Compose's focus, so listen to the window's.
    DisposableEffect(view) {
        val listener = ViewTreeObserver.OnGlobalFocusChangeListener { _, _ -> view.post { reclaim() } }
        view.viewTreeObserver.addOnGlobalFocusChangeListener(listener)
        onDispose { view.viewTreeObserver.removeOnGlobalFocusChangeListener(listener) }
    }
    return onKeyEvent { event -> event.type == KeyEventType.KeyDown && wide.handleKey(event, app, typing = !isFocused) }
        .focusRequester(requester)
        .onFocusChanged {
            isFocused = it.isFocused
            hasFocus = it.hasFocus
            if (!it.hasFocus) lost++
        }
        .focusable()
}

private fun WideModel.handleKey(event: KeyEvent, app: PhoneApp, typing: Boolean): Boolean {
    val key = when (event.key) {
        Key.Comma -> WideKeys.Key.COMMA
        Key.N -> WideKeys.Key.N
        Key.One, Key.NumPad1 -> WideKeys.Key.ONE
        Key.Two, Key.NumPad2 -> WideKeys.Key.TWO
        Key.Three, Key.NumPad3 -> WideKeys.Key.THREE
        Key.Backslash -> WideKeys.Key.BACKSLASH
        Key.T -> WideKeys.Key.T
        Key.DirectionLeft -> WideKeys.Key.LEFT
        Key.DirectionRight -> WideKeys.Key.RIGHT
        Key.DirectionUp -> WideKeys.Key.UP
        Key.DirectionDown -> WideKeys.Key.DOWN
        Key.Tab -> WideKeys.Key.TAB
        Key.Enter, Key.NumPadEnter -> WideKeys.Key.ENTER
        Key.Backspace, Key.Delete -> WideKeys.Key.DELETE
        Key.Spacebar -> WideKeys.Key.SPACE
        Key.Escape -> WideKeys.Key.ESCAPE
        else -> return false
    }
    val command = WideKeys.command(key, event.isCtrlPressed || event.isMetaPressed, event.isShiftPressed, event.isAltPressed, typing)
    val done = command != null && run(command, app)
    // Unused arrows and Tab would walk the focus off the screen (and its keys with it); a lone Esc would be Back.
    return done || (!typing && key in setOf(WideKeys.Key.LEFT, WideKeys.Key.RIGHT, WideKeys.Key.UP, WideKeys.Key.DOWN, WideKeys.Key.TAB, WideKeys.Key.ESCAPE))
}

private fun WideModel.run(command: Command, app: PhoneApp): Boolean {
    val calendars = app.calendars
    val state = popover
    // The popover's details: Return edits, ⌫ asks to delete (Swift's `EventDetailView` keys); Esc closes any of it.
    if (command == Command.ESCAPE) {
        when {
            isSettingsOpen -> closeSettings(calendars)
            state != null -> requestClosePopover()
            else -> return todoKeys?.invoke(command) == true
        }
        return true
    }
    if (state != null && !isSettingsOpen && state.question == null) {
        val detail = (state.content as? EventPopoverState.Content.Detail)?.occurrence
        if (detail != null && calendars.isWritable(detail.sourceID)) when (command) {
            Command.OPEN -> return edit(detail, calendars)
            Command.DELETE -> { ask(EventPopoverState.Question.DELETE); return true }
            else -> {}
        }
    }
    if (isModalOpen) return false
    // A picked ToDo takes ⌫ Return Space (and Esc above) first, as the Mac's ToDo row holds the keys once clicked.
    if (command in setOf(Command.DELETE, Command.OPEN, Command.SPACE) && selectedEventID == null && todoKeys?.invoke(command) == true) return true
    val showsEvents = pageView != WideModel.CalendarView.YEAR
    when (command) {
        Command.SETTINGS -> isSettingsOpen = true
        Command.NEW_EVENT -> {
            if (calendars.writableSources.isEmpty()) return false
            newEvent(selectedDay, calendars)
        }
        Command.VIEW_WEEK -> calendarView = WideModel.CalendarView.WEEK
        Command.VIEW_MONTH -> calendarView = WideModel.CalendarView.MONTH
        Command.VIEW_YEAR -> calendarView = WideModel.CalendarView.YEAR
        Command.TOGGLE_PANEL -> isPanelHidden = !isPanelHidden
        Command.TOGGLE_PANEL_WIDTH -> togglePanelWidth()
        Command.TODAY -> goToToday()
        Command.PREVIOUS_PAGE -> turnPage(-1)
        Command.NEXT_PAGE -> turnPage(1)
        Command.DAY_BACK -> moveSelection(-1)
        Command.DAY_FORWARD -> moveSelection(1)
        Command.WEEK_BACK -> moveSelection(-7)
        Command.WEEK_FORWARD -> moveSelection(7)
        Command.NEXT_EVENT -> return showsEvents && moveEventSelection(1, calendars)
        Command.PREVIOUS_EVENT -> return showsEvents && moveEventSelection(-1, calendars)
        Command.OPEN -> {
            if (showsEvents && openSelectedEvent(calendars)) return true
            // With the panel folded, Return opens it on the chosen day.
            if (!isPanelHidden) return false
            isPanelHidden = false
        }
        Command.DELETE -> return showsEvents && deleteSelectedEvent(calendars)
        Command.SPACE, Command.ESCAPE -> return false
    }
    return true
}

/** Esc on a field: [cancel] instead of the screen's Esc (a hardware keyboard). */
fun Modifier.escapes(cancel: () -> Unit): Modifier =
    onKeyEvent { it.key == Key.Escape && it.type == KeyEventType.KeyDown && run { cancel(); true } }
