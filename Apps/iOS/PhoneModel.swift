import Foundation
import Observation
import SimplifyKit

/// What the phone is looking at: the tab, the picked day 달력, 메모 and 할 일 share, 메모's period
/// scope (docs/MOBILE_SCREENS.md §2).
@MainActor
@Observable
final class PhoneModel {
    enum Tab: Hashable, CaseIterable {
        case calendar, memo, todo, settings

        var label: String {
            switch self {
            case .calendar: "달력"
            case .memo: "메모"
            case .todo: "할 일"
            case .settings: "설정"
            }
        }
    }

    enum CalendarMode: String, Hashable {
        case month, week
    }

    private(set) var calendar: Calendar
    private(set) var today: Date
    private(set) var selectedDay: Date
    /// The month the grid shows; follows the picked day.
    private(set) var month: Period
    var tab: Tab = .calendar {
        // Leaving 메모 or 할 일 (a link, the tab bar) ends writing there, even when its page is not on screen to say so.
        didSet { if tab != oldValue, oldValue == .memo || oldValue == .todo { isEditingMemo = false } }
    }
    /// 오늘 / 이번 주 / 이번 달 in 메모; 할 일 shows all three at once and steps by the day.
    var scope: PeriodScope = .day
    /// 할 일's groups (day, week, month) folded to their head line. Kept while the app runs; all open at first.
    var foldedTodos: Set<PeriodScope> = []
    var calendarMode = CalendarMode(rawValue: UserDefaults.standard.string(forKey: "phoneCalendarMode") ?? "") ?? .month {
        didSet { UserDefaults.standard.set(calendarMode.rawValue, forKey: "phoneCalendarMode") }
    }
    /// A memo is being written (the keyboard is up).
    var isEditingMemo = false
    /// The month folded by a swipe up: small cells and a long list of the picked day. Kept while
    /// the app runs; it opens on the large grid.
    var isMonthFolded = false
    /// A memo a link asked for, opened by the memo page once it shows that period.
    var requestedNote: UUID?

    init(calendar: Calendar = .simplify, now: Date = .now) {
        self.calendar = calendar
        let day = calendar.startOfDay(for: now)
        today = day
        selectedDay = day
        month = Period(containing: day, scope: .month, calendar: calendar)
    }

    var period: Period { Period(containing: selectedDay, scope: scope, calendar: calendar) }
    var grid: MonthGrid { MonthGrid(month: month.start, calendar: calendar) }
    var shownWeek: Period { Period(containing: selectedDay, scope: .week, calendar: calendar) }

    func select(_ day: Date) {
        selectedDay = calendar.startOfDay(for: day)
        if !month.contains(selectedDay) { month = Period(containing: selectedDay, scope: .month, calendar: calendar) }
    }

    /// ‹ › in 메모 (by its scope) and 할 일 (by the day); the calendar follows.
    func step(by steps: Int, scope: PeriodScope? = nil) {
        select(DayFollow.step(selectedDay, scope: scope ?? self.scope, by: steps, calendar: calendar))
    }

    /// A month on the grid (‹ ›); the picked day keeps its number where it can.
    func turnMonth(by months: Int) {
        select(DayFollow.step(selectedDay, scope: .month, by: months, calendar: calendar))
    }

    /// ‹ › over the week list.
    func turnWeek(by weeks: Int) {
        select(DayFollow.step(selectedDay, scope: .week, by: weeks, calendar: calendar))
    }

    func goToToday() { select(today) }

    func refreshToday(now: Date = .now) {
        let old = today
        today = calendar.startOfDay(for: now)
        // Left on today overnight, the page moves on with it.
        if selectedDay == old, today != old { select(today) }
    }

    func isRedDay(_ day: Date) -> Bool { calendar.component(.weekday, from: day) == 1 }

    /// A widget or another app opened `simplify://…` (`AppLink`).
    func open(_ url: URL) {
        refreshToday()
        guard let target = AppLink.target(from: url, calendar: calendar) else { return }
        select(target.day)
        switch target.tab {
        case .calendar: tab = .calendar
        case .memo:
            scope = target.scope
            requestedNote = target.note
            tab = .memo
        case .todo:
            // 할 일 shows the day, its week and month together; the link's scope would only change 메모's.
            tab = .todo
        }
    }

    // MARK: Shared settings (설정 › 보기)

    var weekStart: Int {
        get { calendar.firstWeekday }
        set {
            guard newValue != calendar.firstWeekday else { return }
            SyncedSettings.set(.int(newValue), forKey: SharedSettings.firstWeekday, in: SharedSettings.defaults)
            rebuildCalendar()
            WidgetRefresh.request()
        }
    }

    var showsPatterns = SharedSettings.showsPatterns(in: SharedSettings.defaults) {
        didSet {
            guard showsPatterns != oldValue else { return }
            SyncedSettings.set(.bool(showsPatterns), forKey: SharedSettings.showsPatterns, in: SharedSettings.defaults)
            WidgetRefresh.request()
        }
    }

    /// Another device's settings arrived (`PhoneSync`).
    func takeSyncedSettings() {
        let patterns = SharedSettings.showsPatterns(in: SharedSettings.defaults)
        if patterns != showsPatterns { showsPatterns = patterns }
        if SharedSettings.firstWeekday(in: SharedSettings.defaults) != calendar.firstWeekday { rebuildCalendar() }
    }

    /// A new `Calendar.simplify` (another zone or first weekday) keeping the same calendar dates.
    func rebuildCalendar(now: Date = .now) {
        let old = calendar
        let new = Calendar.simplify
        func carry(_ date: Date) -> Date { new.date(from: old.dateComponents([.year, .month, .day], from: date))! }
        calendar = new
        selectedDay = carry(selectedDay)
        month = Period(containing: carry(month.start), scope: .month, calendar: new)
        today = new.startOfDay(for: now)
    }
}
