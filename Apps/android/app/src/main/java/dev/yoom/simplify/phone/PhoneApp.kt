package dev.yoom.simplify.phone

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.yoom.simplify.data.AppServices
import dev.yoom.simplify.phone.calendar.CalendarController
import dev.yoom.simplify.phone.memo.PhoneMemos
import dev.yoom.simplify.phone.settings.PhoneSync
import dev.yoom.simplify.phone.todo.TodoBook
import dev.yoom.simplify.wide.WideModel
import androidx.compose.runtime.snapshotFlow
import dev.yoom.simplify.widget.SimplifyWidgets
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * The phone app's parts, made once per process (Swift's `SimplifyiOSApp` wiring): the shared view state
 * and the controllers the pages read. Everything here lives on the main thread; store and network work
 * goes to `Dispatchers.IO` inside the controllers.
 */
class PhoneApp(val services: AppServices, now: Instant = Instant.now()) {
    val scope = MainScope()
    val model = PhoneModel(services.defaults, now)
    /** The wide screen's own view state (Swift's iPad `AppModel`), shown from `WIDE_MIN_WIDTH`. */
    val wide = WideModel(services.defaults, now)
    val calendars = CalendarController(this)
    val todos = TodoBook(this)
    val memos = PhoneMemos(this)
    val sync = PhoneSync(this)

    /** The wide screen was the last one shown ([dev.yoom.simplify.wide.ScreenRoot]); here, so a recreated activity does not hand over again. */
    var showsWide = false

    /** A `simplify://…` link (a widget's) waiting for the screen to know whether it is wide ([dev.yoom.simplify.wide.ScreenRoot]). */
    var link by mutableStateOf<String?>(null)

    init {
        // Memos, ToDos and a sync pass all move the diary revision: the home-screen widgets read again.
        // Typing saves often; a second's quiet is enough, and going to the background refreshes anyway.
        @OptIn(FlowPreview::class)
        scope.launch { snapshotFlow { model.diaryRevision }.drop(1).debounce(1000).collect { SimplifyWidgets.refresh(services.app) } }
    }

    /** The activity is in front (between [resumed] and [paused]). */
    var isResumed = false
        private set

    /** The app came to the front. */
    fun resumed() {
        isResumed = true
        // The sample keeps its own 오늘 and reaches nothing.
        if (services.isSample) return
        clockChanged()
        memos.resumed()
        calendars.resumed()
        sync.resumed()
    }

    /** The minute, the day or the time zone moved on: a new zone rebuilds the calendar, a new day moves today. */
    fun clockChanged() {
        if (services.isSample) return
        val zone = java.time.ZoneId.systemDefault()
        if (model.calendar.zone != zone) model.rebuildCalendar() else model.refreshToday()
        if (wide.calendar.zone != zone) wide.timeZoneDidChange() else wide.refreshToday()
    }

    /** The app went behind: whatever waits is written now. */
    fun paused() {
        isResumed = false
        memos.paused()
        calendars.paused()
        sync.paused()
        SimplifyWidgets.refresh(services.app)
    }
}
