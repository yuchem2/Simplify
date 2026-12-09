import Foundation
import Observation
import OSLog
import SwiftData
import SimplifyKit

/// The diary store's ToDos for the window: each period's rows, the counts on the month and week,
/// and the small drawn pop over the panel (가져오기, `[[` search, ⌘⇧T, a date to pass to).
@MainActor
@Observable
final class TodoBook {
    /// Unfinished ToDos per period key, for ✓N on the month and week.
    private(set) var remaining: [String: Int] = [:]
    /// Bumped on every change, so views reading rows draw again.
    private(set) var revision = 0
    var pop: PanelPop?
    /// The row picked with a click (a `TodoEntry.id`); ⌫, Return and Space act on it.
    var selectedRow: UUID?
    /// The memo line a memo pop belongs to, in window coordinates (top-left origin), read while the
    /// memo still had focus. Nil puts the pop at the top of the panel.
    @ObservationIgnored var popAnchor: CGRect?
    @ObservationIgnored private var context: ModelContext
    /// Called after every change, for `DeviceSync`.
    @ObservationIgnored var onChange: (() -> Void)?
    private static let log = Logger(subsystem: "dev.yoom.simplify", category: "todos")

    init(context: ModelContext) {
        self.context = context
        remaining = (try? Todos.remaining(in: context)) ?? [:]
    }

    /// The store was changed by another process (a widget): read it through `fresh` from now on,
    /// since a context keeps the values it already loaded.
    func use(_ fresh: ModelContext) {
        context = fresh
        // Pops hold ToDos read through the old context.
        pop = nil
        selectedRow = nil
        revision += 1
        let counts = (try? Todos.remaining(in: context)) ?? remaining
        if counts != remaining { remaining = counts }
    }

    // MARK: Reading

    func entries(for period: Period) -> [TodoEntry] {
        _ = revision
        return (try? Todos.entries(for: period, in: context)) ?? []
    }

    func remaining(on day: Date, calendar: Calendar) -> Int {
        remaining[Period(containing: day, scope: .day, calendar: calendar).key] ?? 0
    }

    func tally(for month: Period) -> (done: Int, total: Int) {
        _ = revision
        return (try? Todos.tally(for: month, in: context)) ?? (0, 0)
    }

    func open(notIn period: Period) -> [TodoItem] {
        (try? Todos.open(notIn: period, in: context)) ?? []
    }

    func search(_ query: String) -> [TodoItem] {
        (try? Todos.search(query, in: context)) ?? []
    }

    func item(_ id: UUID) -> TodoItem? {
        try? Todos.item(id, in: context)
    }

    // MARK: Changing

    @discardableResult
    func add(_ title: String, to period: Period, sourceNoteID: UUID? = nil) -> TodoItem? {
        var made: TodoItem?
        change { made = try Todos.add(title, to: period, sourceNoteID: sourceNoteID, in: context) }
        return made
    }

    func setDone(_ id: UUID, _ isDone: Bool) {
        change { try Todos.setDone(id, isDone, in: context) }
    }

    func rename(_ id: UUID, to title: String) {
        change { try Todos.rename(id, to: title, in: context) }
    }

    func setLabel(_ id: UUID, _ label: Palette?) {
        change { try Todos.setLabel(id, label, in: context) }
    }

    func remove(_ entry: TodoEntry) {
        change { try Todos.remove(entry, in: context) }
        if selectedRow == entry.id { selectedRow = nil }
    }

    func pass(_ entry: TodoEntry, to target: Period) {
        change { try Todos.pass(entry, to: target, in: context) }
    }

    func link(_ id: UUID, to period: Period) {
        change { try Todos.link(id, to: period, in: context) }
    }

    func move(_ entry: TodoEntry, to index: Int, in period: Period) {
        change { try Todos.move(entry, to: index, in: period, in: context) }
    }

    /// 가져오기's memo lines: each becomes a new ToDo in `period` and a chip in its memo, through
    /// `rewrite` (the app's way of changing a stored memo). Lines of one memo go in one rewrite,
    /// bottom first, so line numbers stay put.
    func bring(_ lines: [Memos.FoundLine], to period: Period, rewrite: (UUID, (inout AttributedString) -> Void) -> Void) {
        for (noteID, group) in Dictionary(grouping: lines, by: \.note) {
            let made = group.compactMap { found in
                add(found.line.title, to: period, sourceNoteID: noteID).map { (found.line.line, $0) }
            }
            rewrite(noteID) { text in
                for (line, item) in made.sorted(by: { $0.0 > $1.0 }) {
                    MemoTodoLines.replaceLine(line, in: &text, with: MemoChips.chip(id: item.id, title: item.title, isDone: false))
                }
            }
        }
    }

    /// Runs a store change; a failed one is rolled back so the screen keeps showing what is stored.
    private func change(_ body: () throws -> Void) {
        do {
            try body()
        } catch {
            context.rollback()
            Self.log.error("ToDo change failed: \(String(describing: error), privacy: .private)")
        }
        revision += 1
        let counts = (try? Todos.remaining(in: context)) ?? remaining
        if counts != remaining { remaining = counts }
        WidgetRefresh.request()
        onChange?()
    }
}

/// The drawn pop over the panel and what it is for.
enum PanelPop: Equatable {
    /// 할 일 › 가져오기 for this period.
    case importer(Period)
    /// `[[` in the memo, or 할 일 가져오기…: pick a ToDo to put at this offset of the memo's
    /// letters. `typed` when the brackets were typed, so closing puts them back.
    case search(at: Int, typed: Bool)
    /// ⌘⇧T: which period the picked memo lines become ToDos in.
    case makeTodos(lines: [Int])
    /// 다른 날짜…: a day to pass a row to, or to file the picked memo lines under.
    case pickDay(DayPurpose)
    /// ⌘K: a link's address for the memo's letters at `location` (UTF-16; none picked when
    /// `length` is 0), `address` the link's own when they are in one.
    case link(location: Int, length: Int, address: String?)

    enum DayPurpose: Equatable {
        case pass(TodoEntry, from: Period)
        case makeTodos(lines: [Int])
    }
}

/// Short names for periods under ToDos and in 넘기기.
enum TodoNames {
    /// `11/2`, `11월 1주차`, `11월`; today's day reads `11/6 오늘`.
    static func short(_ period: Period, now: Date = .now) -> String {
        let c = period.calendar.dateComponents([.month, .day], from: period.start)
        switch period.scope {
        case .day: return "\(c.month!)/\(c.day!)" + (period.contains(now) ? " 오늘" : "")
        case .week: return period.title
        case .month: return "\(c.month!)월"
        }
    }

    /// `11월 2일`, `11월 1주차`, `2026년 11월`, for lists that mix periods; the period holding
    /// today says so after it (`11월 6일 · 오늘`, `11월 1주차 · 이번 주`, `2026년 11월 · 이번 달`).
    static func long(_ period: Period, now: Date = .now) -> String {
        let c = period.calendar.dateComponents([.month, .day], from: period.start)
        let name = switch period.scope {
        case .day: "\(c.month!)월 \(c.day!)일"
        case .week, .month: period.title
        }
        guard period.contains(now) else { return name }
        let current = switch period.scope {
        case .day: "오늘"
        case .week: "이번 주"
        case .month: "이번 달"
        }
        return "\(name) · \(current)"
    }

    /// The right column of a menu line: `11.4`, `11월 2주차`, `12월`.
    static func menuDetail(_ period: Period) -> String {
        let c = period.calendar.dateComponents([.month, .day], from: period.start)
        switch period.scope {
        case .day: return "\(c.month!).\(c.day!)"
        case .week: return period.title
        case .month: return "\(c.month!)월"
        }
    }

    struct PassTarget: Identifiable {
        var name: String
        var period: Period
        var id: String { period.key }
    }

    /// 넘기기's quick choices, in groups: the next period of each size, then this row's own week
    /// and month. The period the row is in is left out.
    static func passTargets(from period: Period) -> [[PassTarget]] {
        let week = Period(containing: period.start, scope: .week, calendar: period.calendar)
        let month = Period(containing: period.start, scope: .month, calendar: period.calendar)
        switch period.scope {
        case .day:
            return [[PassTarget(name: "내일", period: period.advanced(by: 1)), PassTarget(name: "다음 주", period: week.advanced(by: 1)),
                     PassTarget(name: "다음 달", period: month.advanced(by: 1))],
                    [PassTarget(name: "이번 주로", period: week), PassTarget(name: "이번 달로", period: month)]]
        case .week:
            return [[PassTarget(name: "다음 주", period: period.advanced(by: 1)), PassTarget(name: "다음 달", period: month.advanced(by: 1))],
                    [PassTarget(name: "이번 달로", period: month)]]
        case .month:
            return [[PassTarget(name: "다음 달", period: period.advanced(by: 1))]]
        }
    }
}

/// Where ⌘⇧T and the right-click menu offer to file new ToDos, from the memo's own period: the
/// day, its week and its month (a week's memo starts at its week).
enum TodoTargets {
    struct Target: Identifiable {
        var name: String
        var detail: String
        var period: Period
        var id: String { period.key }
    }

    static func choices(for memo: Period) -> [Target] {
        let calendar = memo.calendar
        var result: [Target] = []
        if memo.scope == .day {
            let c = calendar.dateComponents([.month, .day], from: memo.start)
            result.append(Target(name: "이날", detail: "\(c.month!)월 \(c.day!)일", period: memo))
        }
        if memo.scope != .month {
            let week = Period(containing: memo.start, scope: .week, calendar: calendar)
            result.append(Target(name: "이번 주", detail: week.title, period: week))
        }
        let month = Period(containing: memo.start, scope: .month, calendar: calendar)
        result.append(Target(name: "이번 달", detail: "\(calendar.component(.month, from: month.start))월", period: month))
        return result
    }
}
