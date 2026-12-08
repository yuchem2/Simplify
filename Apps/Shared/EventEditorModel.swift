import SwiftUI
import SimplifyKit

/// What the editor holds while an event is being made or changed.
@MainActor
@Observable
final class EventEditorModel {
    enum RepeatChoice: Hashable, CaseIterable {
        case none, daily, weekly, monthly, yearly
        /// A rule the presets do not cover (every other week, on two weekdays …); kept as it is unless changed.
        case custom

        /// The preset `recurrence` matches when it repeats every period on `start`'s own day. How it
        /// ends (a count, a date) is the 반복 종료 row's, not the preset's.
        init(_ recurrence: Recurrence, start: Date, calendar: Calendar) {
            switch RepeatPreset.matching(recurrence, start: start, calendar: calendar) {
            case .daily?: self = .daily
            case .weekly?: self = .weekly
            case .monthly?: self = .monthly
            case .yearly?: self = .yearly
            case .none?, nil: self = .custom
            }
        }

        /// `매주 (수요일)`, `매월 (28일)` …, named after the day the event starts.
        func label(start: Date, calendar: Calendar) -> String {
            let day = { (format: String) in DateText.string(start, format, timeZone: calendar.timeZone) }
            switch self {
            case .none: return "안 함"
            case .daily: return "매일"
            case .weekly: return "매주 (\(day("EEEE")))"
            case .monthly: return "매월 (\(day("d일")))"
            case .yearly: return "매년 (\(day("M월 d일")))"
            case .custom: return "사용자 지정"
            }
        }

        static let presets: [RepeatChoice] = [.none, .daily, .weekly, .monthly, .yearly]

        /// The engine's preset; nil for "사용자 지정", which keeps the stored rule.
        var preset: RepeatPreset? {
            switch self {
            case .none: RepeatPreset.none
            case .daily: .daily
            case .weekly: .weekly
            case .monthly: .monthly
            case .yearly: .yearly
            case .custom: nil
            }
        }
    }

    enum Phase: Equatable {
        case editing
        case saving
        case failed(String)
    }

    /// How the 반복 종료 row reads: 안 함, 날짜, 횟수.
    enum EndKind: Hashable, CaseIterable {
        case never, date, count

        var label: String {
            switch self {
            case .never: "안 함"
            case .date: "날짜"
            case .count: "횟수"
            }
        }
    }

    struct Fields: Equatable {
        var title = ""
        var isAllDay = false
        var start: Date
        /// Exclusive: an all-day event ends at midnight after its last day.
        var end: Date
        var repeatChoice = RepeatChoice.none
        var endKind = EndKind.never
        /// The last day it may repeat on (midnight); used when `endKind` is `.date`.
        var endDay: Date
        /// What the count box holds, as typed; used when `endKind` is `.count`.
        var endCount = "10"
        var sourceID: String
        var location = ""
        var notes = ""

        /// The fields with the end values the row does not show set aside, so picking 날짜 and
        /// going back to 안 함 is no change.
        var compared: Fields {
            var fields = self
            let shows = repeatChoice.preset.map { $0 != .none } ?? false
            if !shows { fields.endKind = .never }
            if fields.endKind != .date { fields.endDay = .distantPast }
            // As a number: "010" is the 10 it was.
            fields.endCount = fields.endKind == .count ? Int(fields.endCount.trimmingCharacters(in: .whitespaces)).map(String.init) ?? fields.endCount : ""
            return fields
        }
    }

    /// The occurrence being edited; nil for a new event.
    let occurrence: EventOccurrence?
    let event: EventSnapshot?
    let calendar: Calendar
    private(set) var initial: Fields
    var fields: Fields
    var phase = Phase.editing

    init(editing occurrence: EventOccurrence, event: EventSnapshot, calendar: Calendar) {
        self.occurrence = occurrence
        self.event = event
        self.calendar = calendar
        // Providers show an untitled event as "(제목 없음)"; it must not be saved back as its title.
        var fields = Fields(title: occurrence.title == "(제목 없음)" ? "" : occurrence.title, isAllDay: occurrence.isAllDay, start: occurrence.start, end: occurrence.end,
                            endDay: Self.monthLater(occurrence.start, calendar: calendar),
                            sourceID: occurrence.sourceID, location: occurrence.location ?? "", notes: event.notes ?? "")
        if event.recurrenceUnsupported {
            fields.repeatChoice = .custom
        } else if let recurrence = event.recurrence {
            fields.repeatChoice = RepeatChoice(recurrence, start: occurrence.start, calendar: calendar)
            switch RepeatEnd(of: event, calendar: calendar) {
            case .never: break
            case .until(let day):
                fields.endKind = .date
                fields.endDay = day
            case .count(let count):
                fields.endKind = .count
                fields.endCount = String(count)
            }
        }
        initial = fields
        self.fields = fields
    }

    /// A new event on `day`, from the next full hour for an hour.
    init(newOn day: Date, sourceID: String, calendar: Calendar, now: Date = .now) {
        occurrence = nil
        event = nil
        self.calendar = calendar
        let hour = min(calendar.component(.hour, from: now) + 1, 23)
        let start = calendar.date(bySettingHour: hour, minute: 0, second: 0, of: day)!
        let fields = Fields(start: start, end: start.addingTimeInterval(3600), endDay: Self.monthLater(start, calendar: calendar), sourceID: sourceID)
        initial = fields
        self.fields = fields
    }

    var isNew: Bool { occurrence == nil }
    var isDirty: Bool { fields.compared != initial.compared }

    /// Part of a series, so a change asks how far it reaches.
    var isRepeating: Bool { event.map(Self.isRepeating) ?? false }
    /// A changed occurrence of a series has no rule of its own, so its repeat row is hidden.
    var showsRepeat: Bool { event?.recurringEventID == nil }
    /// 반복 종료 shows under a preset; a custom rule is kept as it is, end and all.
    var showsEnd: Bool { showsRepeat && fields.repeatChoice.preset.map { $0 != .none } == true }
    var repeatChanged: Bool { fields.repeatChoice != initial.repeatChoice || endChanged }
    private var endChanged: Bool {
        let now = fields.compared, before = initial.compared
        return (now.endKind, now.endDay, now.endCount) != (before.endKind, before.endDay, before.endCount)
    }

    /// Only where the series stops changed: that goes to the whole series without asking how far.
    var changesOnlyEnd: Bool {
        guard !isNew, endChanged, fields.repeatChoice == initial.repeatChoice else { return false }
        var rest = fields
        rest.endKind = initial.endKind
        rest.endDay = initial.endDay
        rest.endCount = initial.endCount
        return rest.compared == initial.compared
    }

    /// The end the row says, or nil while the count box holds something other than 1–999.
    var repeatEnd: RepeatEnd? {
        switch fields.endKind {
        case .never: return .never
        case .date: return .until(calendar.startOfDay(for: fields.endDay))
        case .count:
            guard let count = Int(fields.endCount.trimmingCharacters(in: .whitespaces)), RepeatEnd.counts.contains(count) else { return nil }
            return .count(count)
        }
    }

    /// Why the 반복 종료 row stops a save.
    var endProblem: String? {
        guard showsEnd else { return nil }
        switch fields.endKind {
        case .never: return nil
        case .date:
            return calendar.startOfDay(for: fields.endDay) < calendar.startOfDay(for: fields.start) ? "반복 종료일이 시작보다 빨라요." : nil
        case .count:
            return repeatEnd == nil ? "반복 횟수는 1–999회로 적어 주세요." : nil
        }
    }

    /// Why 저장 is off, when it is for a reason the person can fix.
    var problem: String? {
        if fields.end <= fields.start { return "끝이 시작보다 빨라요." }
        if let endProblem { return endProblem }
        if fields.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return "제목을 적으면 저장할 수 있어요." }
        return nil
    }

    // MARK: Repeat end

    /// 날짜 starts a month after the start, 횟수 at 10, unless the series already ended that way.
    func setEndKind(_ kind: EndKind) {
        guard kind != fields.endKind else { return }
        if kind == .date, initial.endKind != .date { fields.endDay = Self.monthLater(fields.start, calendar: calendar) }
        if kind == .count, initial.endKind != .count { fields.endCount = "10" }
        if kind == initial.endKind {
            fields.endDay = initial.endDay
            fields.endCount = initial.endCount
        }
        fields.endKind = kind
    }

    /// The day the last occurrence falls on, for the count picked: counted from the series' first
    /// occurrence (moved as far as this one was), as COUNT is.
    var lastCounted: Date? {
        guard fields.endKind == .count, case .count(let count)? = repeatEnd, let preset = fields.repeatChoice.preset,
              let frequency = Self.frequency(preset) else { return nil }
        var first = fields.start
        if let event, let occurrence, event.recurringEventID == nil {
            let seriesStart = event.startDay.flatMap { DayKey.date($0, calendar: calendar) } ?? event.start ?? occurrence.start
            let moved = calendar.dateComponents([.day], from: calendar.startOfDay(for: occurrence.start), to: calendar.startOfDay(for: fields.start)).day ?? 0
            first = calendar.date(byAdding: .day, value: moved, to: seriesStart) ?? fields.start
        }
        var rule = Recurrence(frequency: frequency)
        rule.count = count
        return RecurrenceExpander.occurrences(of: rule, start: first, calendar: calendar, in: DateInterval(start: first, end: .distantFuture)).last
    }

    private static func frequency(_ preset: RepeatPreset) -> Recurrence.Frequency? {
        switch preset {
        case .none: nil
        case .daily: .daily
        case .weekly: .weekly
        case .monthly: .monthly
        case .yearly: .yearly
        }
    }

    static func monthLater(_ start: Date, calendar: Calendar) -> Date {
        calendar.date(byAdding: .month, value: 1, to: calendar.startOfDay(for: start))!
    }

    var canSave: Bool { problem == nil && phase != .saving && (isNew || isDirty) }

    // MARK: Saving

    /// What goes to the write engine. A change starts from the stored event, so what the editor
    /// does not show (its zone, a richer repeat rule) stays as it was.
    func draft() -> EventDraft {
        var draft: EventDraft
        if let event, let occurrence {
            draft = EventDraft(editing: event, occurrenceStart: occurrence.start, calendar: calendar)
        } else {
            draft = EventDraft(title: "", isAllDay: false, start: fields.start, end: fields.end)
        }
        draft.title = fields.title.trimmingCharacters(in: .whitespacesAndNewlines)
        draft.isAllDay = fields.isAllDay
        draft.start = fields.start
        draft.end = fields.end
        let location = fields.location.trimmingCharacters(in: .whitespacesAndNewlines)
        draft.location = location.isEmpty ? nil : location
        let notes = fields.notes.trimmingCharacters(in: .whitespacesAndNewlines)
        draft.notes = notes.isEmpty ? nil : notes
        // "사용자 지정" leaves the rule alone: the engine keeps a rule whose preset did not change.
        if let preset = fields.repeatChoice.preset, showsRepeat {
            draft.repeatRule = preset
            draft.repeatEnd = showsEnd ? repeatEnd ?? .never : .never
        }
        return draft
    }

    // MARK: Changing times

    /// Moving the start carries the end along, so the event keeps its length.
    func setStart(_ date: Date) {
        let length = fields.end.timeIntervalSince(fields.start)
        fields.start = date
        fields.end = date.addingTimeInterval(max(length, 0))
    }

    /// For an all-day event `day` is the last day; it ends at midnight after it.
    func setEndDay(_ day: Date) {
        if fields.isAllDay {
            fields.end = calendar.date(byAdding: .day, value: 1, to: calendar.startOfDay(for: day))!
        } else {
            fields.end = Self.combine(day: day, time: fields.end, calendar: calendar)
        }
    }

    func setStartDay(_ day: Date) {
        setStart(fields.isAllDay ? calendar.startOfDay(for: day) : Self.combine(day: day, time: fields.start, calendar: calendar))
    }

    func setAllDay(_ on: Bool) {
        guard on != fields.isAllDay else { return }
        let firstDay = calendar.startOfDay(for: fields.start)
        if on {
            let lastDay = calendar.startOfDay(for: max(fields.start, fields.end.addingTimeInterval(-1)))
            fields.start = firstDay
            fields.end = calendar.date(byAdding: .day, value: 1, to: lastDay)!
        } else {
            // Back to a time: the original one when there was one, else 9 to 10 on the first day.
            if !initial.isAllDay, calendar.isDate(initial.start, inSameDayAs: firstDay) {
                fields.start = initial.start
                fields.end = initial.end
            } else {
                fields.start = calendar.date(bySettingHour: 9, minute: 0, second: 0, of: firstDay)!
                fields.end = fields.start.addingTimeInterval(3600)
            }
        }
        fields.isAllDay = on
    }

    /// The last day an all-day event covers.
    var lastDay: Date {
        calendar.date(byAdding: .day, value: -1, to: fields.end) ?? fields.start
    }

    private static func combine(day: Date, time: Date, calendar: Calendar) -> Date {
        let t = calendar.dateComponents([.hour, .minute], from: time)
        return calendar.date(bySettingHour: t.hour ?? 0, minute: t.minute ?? 0, second: 0, of: day)!
    }

    // MARK: Series

    static func isRepeating(_ event: EventSnapshot) -> Bool {
        event.recurrence != nil || event.recurrenceUnsupported || event.recurringEventID != nil
    }

    /// The series' first occurrence: there, "this and following" would be every occurrence.
    static func isFirstOccurrence(_ occurrence: EventOccurrence, of event: EventSnapshot, calendar: Calendar) -> Bool {
        if event.recurringEventID != nil { return false }
        let seriesStart = event.isAllDay ? event.startDay.flatMap { DayKey.date($0, calendar: calendar) } : event.start
        return seriesStart.map { abs($0.timeIntervalSince(occurrence.start)) < 1 } ?? false
    }

}

extension Error {
    /// The reason shown when a save or a delete fails.
    var eventWriteMessage: String {
        (self as? CalendarSyncError)?.message ?? "잠시 뒤 다시 시도해 주세요."
    }
}
