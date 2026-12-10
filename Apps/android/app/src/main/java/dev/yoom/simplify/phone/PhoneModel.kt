package dev.yoom.simplify.phone

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.yoom.simplify.core.mobile.AppLink
import dev.yoom.simplify.core.mobile.DayFollow
import dev.yoom.simplify.core.period.MonthGrid
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.sync.SettingValue
import dev.yoom.simplify.core.sync.SyncedSettings
import dev.yoom.simplify.core.widget.Defaults
import dev.yoom.simplify.core.widget.SharedSettings
import java.time.DayOfWeek
import java.time.Instant
import java.util.UUID

/**
 * What the phone is looking at (Swift's `PhoneModel`): the tab, the picked day 달력, 메모 and 할 일 share,
 * 메모's period scope (docs/MOBILE_SCREENS.md §2). Compose state; read and change it on the main thread.
 */
class PhoneModel(private val defaults: Defaults, now: Instant = Instant.now()) {
    enum class Tab(val label: String) { CALENDAR("달력"), MEMO("메모"), TODO("할 일"), SETTINGS("설정") }

    enum class CalendarMode { MONTH, WEEK }

    var calendar by mutableStateOf(SimplifyCalendar(SharedSettings.firstWeekday(defaults)))
        private set
    var today by mutableStateOf(calendar.startOfDay(now))
        private set
    var selectedDay by mutableStateOf(today)
        private set

    /** The month the grid shows; follows the picked day. */
    var month by mutableStateOf(Period(today, PeriodScope.MONTH, calendar))
        private set

    private var _tab by mutableStateOf(Tab.CALENDAR)
    var tab: Tab
        get() = _tab
        set(value) {
            // Leaving 메모 or 할 일 (a link, the tab bar) ends writing there, even when its page is not on screen to say so.
            if (value != _tab && (_tab == Tab.MEMO || _tab == Tab.TODO)) isEditingMemo = false
            _tab = value
        }

    /** 오늘 / 이번 주 / 이번 달 in 메모; 할 일 shows all three at once and steps by the day. */
    var scope by mutableStateOf(PeriodScope.DAY)

    /** 할 일's groups folded to their head line. Kept while the app runs; all open at first. */
    var foldedTodos by mutableStateOf(emptySet<PeriodScope>())

    private var _calendarMode by mutableStateOf(if (defaults[MODE_KEY] == "week") CalendarMode.WEEK else CalendarMode.MONTH)
    var calendarMode: CalendarMode
        get() = _calendarMode
        set(value) {
            _calendarMode = value
            defaults[MODE_KEY] = value.name.lowercase()
        }

    /** A memo is being written (the keyboard is up): the tab bar steps aside. */
    var isEditingMemo by mutableStateOf(false)

    /** The month folded by a swipe up. Kept while the app runs; it opens on the large grid. */
    var isMonthFolded by mutableStateOf(false)

    /** 달력's event sheet: held here, so its edits outlive the page when the Fold unfolds to the wide screen and back. */
    var eventEditor by mutableStateOf<dev.yoom.simplify.core.calendar.EventEditor?>(null)

    /** A memo a link asked for, opened by the memo page once it shows that period. */
    var requestedNote by mutableStateOf<UUID?>(null)

    /** Counts every change to the diary (memos, ToDos, a sync pass): pages read again when it moves. */
    var diaryRevision by mutableIntStateOf(0)
        private set

    fun diaryChanged() { diaryRevision++ }

    /** A shared setting changed here: the sync sends it (Swift's `SyncedSettings.didChange`). */
    var onSettingChanged: () -> Unit = {}

    val period: Period get() = Period(selectedDay, scope, calendar)
    val grid: MonthGrid get() = MonthGrid(month.start, calendar)
    val shownWeek: Period get() = Period(selectedDay, PeriodScope.WEEK, calendar)

    fun select(day: Instant) {
        selectedDay = calendar.startOfDay(day)
        if (!month.contains(selectedDay)) month = Period(selectedDay, PeriodScope.MONTH, calendar)
    }

    /** ‹ › in 메모 (by its scope) and 할 일 (by the day); the calendar follows. */
    fun step(by: Int, scope: PeriodScope? = null) = select(DayFollow.step(selectedDay, scope ?: this.scope, by, calendar))

    /** A month on the grid (‹ ›); the picked day keeps its number where it can. */
    fun turnMonth(by: Int) = select(DayFollow.step(selectedDay, PeriodScope.MONTH, by, calendar))

    /** ‹ › over the week list. */
    fun turnWeek(by: Int) = select(DayFollow.step(selectedDay, PeriodScope.WEEK, by, calendar))

    fun goToToday() = select(today)

    fun refreshToday(now: Instant = Instant.now()) {
        val old = today
        today = calendar.startOfDay(now)
        // Left on today overnight, the page moves on with it.
        if (selectedDay == old && today != old) select(today)
    }

    fun isRedDay(day: Instant): Boolean = calendar.date(day).dayOfWeek == DayOfWeek.SUNDAY

    /** A widget or another app opened `simplify://…` ([AppLink]). */
    fun open(url: String) {
        refreshToday()
        val target = AppLink.target(url, calendar) ?: return
        select(target.day)
        when (target.tab) {
            AppLink.Tab.CALENDAR -> tab = Tab.CALENDAR
            AppLink.Tab.MEMO -> {
                scope = target.scope
                requestedNote = target.note
                tab = Tab.MEMO
            }
            // 할 일 shows the day, its week and month together; the link's scope would only change 메모's.
            AppLink.Tab.TODO -> tab = Tab.TODO
        }
    }

    // Shared settings (설정 › 보기)

    var weekStart: Int
        get() = calendar.firstWeekday
        set(value) {
            if (value == calendar.firstWeekday) return
            SyncedSettings.set(SettingValue.Int(value), SharedSettings.FIRST_WEEKDAY, defaults)
            rebuildCalendar()
            onSettingChanged()
        }

    private var _showsPatterns by mutableStateOf(SharedSettings.showsPatterns(defaults))
    var showsPatterns: Boolean
        get() = _showsPatterns
        set(value) {
            if (value == _showsPatterns) return
            _showsPatterns = value
            SyncedSettings.set(SettingValue.Bool(value), SharedSettings.SHOWS_PATTERNS, defaults)
            onSettingChanged()
        }

    /** Another device's settings arrived (a sync pass). */
    fun takeSyncedSettings() {
        _showsPatterns = SharedSettings.showsPatterns(defaults)
        if (SharedSettings.firstWeekday(defaults) != calendar.firstWeekday) rebuildCalendar()
    }

    /** A new calendar (another zone or first weekday) keeping the same calendar dates. */
    fun rebuildCalendar(now: Instant = Instant.now()) {
        val old = calendar
        val new = SimplifyCalendar(SharedSettings.firstWeekday(defaults))
        fun carry(date: Instant) = new.startOfDay(old.date(date))
        calendar = new
        selectedDay = carry(selectedDay)
        month = Period(carry(month.start), PeriodScope.MONTH, new)
        today = new.startOfDay(now)
    }

    private companion object {
        const val MODE_KEY = "phoneCalendarMode"
    }
}
