package dev.yoom.simplify.wide

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.yoom.simplify.core.mobile.AppLink
import dev.yoom.simplify.core.mobile.DayFollow
import dev.yoom.simplify.core.period.MonthGrid
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.period.yearDays
import dev.yoom.simplify.core.sync.SettingValue
import dev.yoom.simplify.core.sync.SyncedSettings
import dev.yoom.simplify.core.widget.Defaults
import dev.yoom.simplify.core.widget.SharedSettings
import dev.yoom.simplify.phone.memo.PhoneMemos
import dev.yoom.simplify.wide.event.EventPopoverState
import java.time.DayOfWeek
import java.time.Instant
import kotlin.math.roundToInt

/**
 * What the wide screen is looking at (Swift's `AppModel`): the month, week or year on screen, the chosen day,
 * the panel's scope and shape. The phone screen keeps [dev.yoom.simplify.phone.PhoneModel]; the keys this one
 * remembers are the Mac's own (`calendarView`, `isPanelWide`…), kept on this device, and the shared settings
 * go through [SyncedSettings] as the phone's do. Compose state; read and change it on the main thread.
 */
class WideModel(private val defaults: Defaults, now: Instant = Instant.now()) {
    enum class CalendarView(val raw: String, val label: String, val unit: String) {
        WEEK("week", "주", "주"), MONTH("month", "월", "달"), YEAR("year", "년", "해");

        companion object {
            fun of(raw: Any?) = entries.firstOrNull { it.raw == raw }
        }
    }

    /** The top bar's three panel segments. */
    enum class PanelMode(val label: String, val help: String) {
        HIDDEN("패널 숨기기", "패널 숨기기"), NORMAL("패널 보통", "패널 보통"), WIDE("패널 넓게", "패널 넓게: 작은 달력과 할 일·메모"),
    }

    /** A period's memos one at a time under their tabs, or all of them one under another. */
    enum class MemoLayout(val raw: String) { ONE("one"), ALL("all") }

    /** How large event titles are inside day cells (설정 › 일반). */
    enum class CellTextSize(val raw: String, val label: String, val points: Float, val markSize: Float) {
        SMALL("small", "작게", 10f, 8f), MEDIUM("medium", "보통", 11f, 9f), LARGE("large", "크게", 13f, 10f);

        /** One event row: the text plus a 2 pt gap. */
        val rowHeight: Float get() = (points * 1.4f).roundToInt() + 2f
    }

    enum class WeekStart(val weekday: Int, val label: String) { SUNDAY(1, "일요일"), MONDAY(2, "월요일") }

    var calendar by mutableStateOf(SimplifyCalendar(SharedSettings.firstWeekday(defaults)))
        private set
    var today by mutableStateOf(calendar.startOfDay(now))
        private set
    var selectedDay by mutableStateOf(today)
        private set
    var month by mutableStateOf(Period(today, PeriodScope.MONTH, calendar))
        private set
    var panelScope by mutableStateOf(PeriodScope.DAY)

    private var _calendarView by mutableStateOf(CalendarView.of(defaults["calendarView"]) ?: CalendarView.MONTH)
    /**
     * The month sheet, the week grid or the year. Remembered. Choosing one while the panel shows wide brings the
     * calendar back beside a normal panel; a folded wide panel stays wide for when it comes back.
     */
    var calendarView: CalendarView
        get() = _calendarView
        set(value) {
            _calendarView = value
            defaults["calendarView"] = value.raw
            if (isPanelWide && !isPanelHidden) isPanelWide = false
        }

    /** The settings box is up; the calendar underneath ignores touches. */
    var isSettingsOpen by mutableStateOf(false)
    /** The event popover (details or the editor) and what it points at. */
    var popover by mutableStateOf<EventPopoverState?>(null)
    /** The event picked with a tap, by occurrence id. */
    var selectedEventID by mutableStateOf<String?>(null)
    /** The panel's picked ToDo takes ⌫ Return Space Esc while one is picked (set by its list; not state). */
    var todoKeys: ((dev.yoom.simplify.core.design.WideKeys.Command) -> Boolean)? = null
    /** Settings or the event popover is up; the calendar's menus and the top bar wait. */
    val isModalOpen: Boolean get() = isSettingsOpen || popover != null

    private var _isPanelHidden by mutableStateOf(defaults["isPanelHidden"] == true)
    /** The day panel is folded away so the calendar gets the whole width. Remembered. */
    var isPanelHidden: Boolean
        get() = _isPanelHidden
        set(value) { _isPanelHidden = value; defaults["isPanelHidden"] = value }

    private var _isPanelWide by mutableStateOf(defaults["isPanelWide"] == true)
    /** The panel takes the width beside a small month; kept while it is folded away. Remembered. */
    var isPanelWide: Boolean
        get() = _isPanelWide
        set(value) { _isPanelWide = value; defaults["isPanelWide"] = value }

    private var _panelWidth by mutableStateOf(defaults["panelWidth"] as? Double)
    /** The normal panel's width (dp) once the spine has been dragged; null follows the window. Remembered. */
    var panelWidth: Double?
        get() = _panelWidth
        set(value) { _panelWidth = value; defaults["panelWidth"] = value }

    private var _miniMonthWidth by mutableStateOf(defaults["miniMonthWidth"] as? Double)
    /** The small month's column beside a wide panel (dp); null is its narrowest. Remembered. */
    var miniMonthWidth: Double?
        get() = _miniMonthWidth
        set(value) { _miniMonthWidth = value; defaults["miniMonthWidth"] = value }

    var panelMode: PanelMode
        get() = if (isPanelHidden) PanelMode.HIDDEN else if (isPanelWide) PanelMode.WIDE else PanelMode.NORMAL
        set(value) = when (value) {
            PanelMode.HIDDEN -> isPanelHidden = true
            PanelMode.NORMAL -> { isPanelHidden = false; isPanelWide = false }
            PanelMode.WIDE -> { isPanelHidden = false; isPanelWide = true }
        }

    /** Normal and wide in turn, showing a folded panel too. */
    fun togglePanelWidth() {
        panelMode = if (panelMode == PanelMode.WIDE) PanelMode.NORMAL else PanelMode.WIDE
    }

    private var _memoLayout by mutableStateOf(MemoLayout.entries.firstOrNull { it.raw == defaults["memoLayout"] } ?: MemoLayout.ONE)
    /** The "메모" rule's 하나씩 | 모아 보기. Remembered. */
    var memoLayout: MemoLayout
        get() = _memoLayout
        set(value) { _memoLayout = value; defaults["memoLayout"] = value.raw }

    private var _isTodoFolded by mutableStateOf(defaults["isTodoFolded"] == true)
    /** The panel's ToDo list folded to its rule: one setting for every period. Remembered. */
    var isTodoFolded: Boolean
        get() = _isTodoFolded
        set(value) { _isTodoFolded = value; defaults["isTodoFolded"] = value }

    private var _cellTextSize by mutableStateOf(CellTextSize.entries.firstOrNull { it.raw == defaults["cellTextSize"] } ?: CellTextSize.MEDIUM)
    var cellTextSize: CellTextSize
        get() = _cellTextSize
        set(value) { _cellTextSize = value; defaults["cellTextSize"] = value.raw }

    private var _showsCellTimes by mutableStateOf(SharedSettings.showsCellTimes(defaults))
    /** Timed events in day cells start with their time (설정 › 일반); shared with other devices. */
    var showsCellTimes: Boolean
        get() = _showsCellTimes
        set(value) {
            _showsCellTimes = value
            SyncedSettings.set(SettingValue.Bool(value), SharedSettings.SHOWS_CELL_TIMES, defaults)
        }

    private var _showsPatterns by mutableStateOf(SharedSettings.showsPatterns(defaults))
    /** Calendar marks take their calendar's shape too (설정 › 일반); shared. */
    var showsPatterns: Boolean
        get() = _showsPatterns
        set(value) {
            _showsPatterns = value
            SyncedSettings.set(SettingValue.Bool(value), SharedSettings.SHOWS_PATTERNS, defaults)
        }

    /** Weeks start on Sunday or Monday (설정 › 일반), in the app and the widgets alike. */
    var weekStart: WeekStart
        get() = if (calendar.firstWeekday == 2) WeekStart.MONDAY else WeekStart.SUNDAY
        set(value) {
            if (value == weekStart) return
            SyncedSettings.set(SettingValue.Int(value.weekday), SharedSettings.FIRST_WEEKDAY, defaults)
            rebuildCalendar()
        }

    /** The day, week or month shown in the panel. */
    val panelPeriod: Period get() = Period(selectedDay, panelScope, calendar)
    /** The week grid always shows the chosen day's week. */
    val shownWeek: Period get() = Period(selectedDay, PeriodScope.WEEK, calendar)
    val grid: MonthGrid get() = MonthGrid(month.start, calendar)
    /** The year of the chosen day. */
    val shownYear: Int get() = calendar.date(selectedDay).year
    val yearDays: List<Instant> get() = calendar.yearDays(shownYear)

    /** What decides [shownDays], cheap to compare, so events are read again only when it changes. */
    val shownRange: String
        get() = when (calendarView) {
            CalendarView.YEAR -> "year-$shownYear-${calendar.firstWeekday}"
            else -> "month-${month.start}-${calendar.firstWeekday}"
        }

    /** The days whose events the calendar on screen needs: the month grid (which holds the week too) or the year. */
    val shownDays: List<Instant> get() = if (calendarView == CalendarView.YEAR) yearDays else grid.weeks.flatten()

    /** Choosing a day outside the shown month turns to that month. */
    fun select(day: Instant) {
        val start = calendar.startOfDay(day)
        if (start != selectedDay) selectedEventID = null
        selectedDay = start
        if (!month.contains(start)) month = Period(start, PeriodScope.MONTH, calendar)
    }

    fun moveSelection(byDays: Int) = select(DayFollow.step(selectedDay, PeriodScope.DAY, byDays, calendar))

    /** Turns the month and keeps the day number, clamped to the new month's length. */
    fun turnMonth(by: Int) = select(DayFollow.step(selectedDay, PeriodScope.MONTH, by, calendar))

    /** The calendar on screen for paging: the small month stands in for any of them beside a wide panel. */
    val pageView: CalendarView get() = if (isPanelWide && !isPanelHidden) CalendarView.MONTH else calendarView

    /** One step of the view on screen: a month, a week keeping the weekday, or a year keeping the date. */
    fun turnPage(by: Int) = when (pageView) {
        CalendarView.MONTH -> turnMonth(by)
        CalendarView.WEEK -> moveSelection(7 * by)
        CalendarView.YEAR -> turnMonth(12 * by)
    }

    fun goToToday() = select(today)

    /**
     * A widget or another app opened `simplify://…` while this screen shows (Swift's `ScreenRoot.onOpenURL`):
     * not over settings or an event popover; a memo link opens its period's memo in the panel.
     */
    fun open(url: String, memos: PhoneMemos) {
        refreshToday()
        if (isModalOpen) return
        val target = AppLink.target(url, calendar) ?: return
        select(target.day)
        if (target.tab == AppLink.Tab.MEMO) {
            panelScope = target.scope
            memos.open(Period(selectedDay, target.scope, calendar), target.note)
        } else {
            panelScope = PeriodScope.DAY
        }
    }

    fun refreshToday(now: Instant = Instant.now()) {
        today = calendar.startOfDay(now)
    }

    /** Another device's settings arrived, or the phone screen changed them: show what is stored now. */
    fun takeSyncedSettings() {
        _showsCellTimes = SharedSettings.showsCellTimes(defaults)
        _showsPatterns = SharedSettings.showsPatterns(defaults)
        if (SharedSettings.firstWeekday(defaults) != calendar.firstWeekday) rebuildCalendar()
    }

    /** A new time zone: the same calendar dates (the 26th stays the 26th) under a calendar in the new zone. */
    fun timeZoneDidChange(now: Instant = Instant.now()) = rebuildCalendar(now)

    /** A new calendar (another zone or first weekday) keeping the same calendar dates; today too, unless [now] is given (the sample keeps its own). */
    private fun rebuildCalendar(now: Instant? = null) {
        val old = calendar
        val new = SimplifyCalendar(SharedSettings.firstWeekday(defaults))
        fun carry(date: Instant) = new.startOfDay(old.date(date))
        calendar = new
        selectedDay = carry(selectedDay)
        month = Period(carry(month.start), PeriodScope.MONTH, new)
        today = now?.let(new::startOfDay) ?: carry(today)
    }

    fun isToday(day: Instant) = day == today
    fun isSelected(day: Instant) = day == selectedDay
    /** Sundays are red, wherever the week starts; holidays join them from the calendars. */
    fun isRedDay(day: Instant) = calendar.date(day).dayOfWeek == DayOfWeek.SUNDAY
}
