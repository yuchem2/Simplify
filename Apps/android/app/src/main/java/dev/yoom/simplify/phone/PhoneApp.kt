package dev.yoom.simplify.phone

import dev.yoom.simplify.data.AppServices
import dev.yoom.simplify.phone.calendar.CalendarController
import dev.yoom.simplify.phone.memo.PhoneMemos
import dev.yoom.simplify.phone.settings.PhoneSync
import dev.yoom.simplify.phone.todo.TodoBook
import kotlinx.coroutines.MainScope

/**
 * The phone app's parts, made once per process (Swift's `SimplifyiOSApp` wiring): the shared view state
 * and the controllers the pages read. Everything here lives on the main thread; store and network work
 * goes to `Dispatchers.IO` inside the controllers.
 */
class PhoneApp(val services: AppServices) {
    val scope = MainScope()
    val model = PhoneModel(services.defaults)
    val calendars = CalendarController(this)
    val todos = TodoBook(this)
    val memos = PhoneMemos(this)
    val sync = PhoneSync(this)

    /** The app came to the front. */
    fun resumed() {
        model.refreshToday()
        memos.resumed()
        calendars.resumed()
        sync.resumed()
    }

    /** The app went behind: whatever waits is written now. */
    fun paused() {
        memos.paused()
        sync.paused()
    }
}
