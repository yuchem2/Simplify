#if canImport(EventKit)
import EventKit
import Foundation

/// What `EventKitProvider` needs of the device's calendars, as plain values, so tests can stand a
/// fake in for EventKit.
public protocol EventKitStore: AnyObject, Sendable {
    var isAuthorized: Bool { get }
    /// Shows the system's access prompt the first time; afterwards answers with the saved choice.
    func requestAccess() async -> Bool
    func calendars() -> [EventKitCalendar]
    /// The calendar new events go to in the Calendar app.
    var defaultCalendarID: String? { get }
    /// Every event and occurrence of a series in the calendar that overlaps `range`.
    func events(in calendarID: String, during range: DateInterval) -> [EventKitEvent]
    /// A single event, or a series as a whole (its first occurrence, `occurrenceDate` nil).
    func event(id: String) -> EventKitEvent?
    /// Writes `event` (a new one when its id is empty) over `span`, and returns its id.
    func save(_ event: EventKitEvent, span: EKSpan) throws -> String
    func remove(_ event: EventKitEvent, span: EKSpan) throws
}

public struct EventKitCalendar: Sendable, Hashable {
    public var id: String
    public var title: String
    public var colorHex: String?
    public var isReadOnly = false
    public var sourceType: EKSourceType
    /// The account's name in the Calendar app: `iCloud`, `Google`, `회사`.
    public var sourceTitle: String
}

/// One event, or one occurrence of a series, as EventKit keeps it.
public struct EventKitEvent: Sendable, Hashable {
    /// `calendarItemIdentifier`, shared by a series and its occurrences; empty for one not saved yet.
    public var id: String
    public var calendarID: String
    public var title: String
    public var location: String?
    public var notes: String?
    public var isAllDay = false
    /// All-day: the first day's midnight, and the last day's last second, as EventKit keeps them.
    public var start: Date
    public var end: Date
    /// Timed events; nil is floating.
    public var timeZone: String?
    /// An occurrence of a series: where it was meant to start. Nil for a single event or a series as a whole.
    public var occurrenceDate: Date?
    /// An occurrence changed on its own.
    public var isDetached = false
    /// The series' rule in EventKit's terms, when it has exactly one the engine reads.
    public var recurrence: Recurrence?
    /// Has any rule, read or not.
    public var repeats = false
}

/// `EventKitStore` on the real EventKit.
///
/// `@unchecked Sendable`: only `EventKitProvider` (one actor) calls it, so `read` is never touched
/// from two threads at once. Give it a lock before sharing it.
public final class SystemEventKitStore: EventKitStore, @unchecked Sendable {
    private let store = EKEventStore()
    /// The occurrences read last, so a save finds the very one even when it was moved from its date.
    private var read: [String: EKEvent] = [:]

    public init() {}

    public var isAuthorized: Bool { EKEventStore.authorizationStatus(for: .event) == .fullAccess }

    public func requestAccess() async -> Bool {
        let granted = (try? await store.requestFullAccessToEvents()) ?? false
        // A store made before access was granted can keep answering with no calendars.
        if granted { store.reset() }
        return granted
    }

    public func calendars() -> [EventKitCalendar] {
        store.calendars(for: .event).map {
            EventKitCalendar(id: $0.calendarIdentifier, title: $0.title, colorHex: RemindersProvider.hex($0.cgColor),
                             isReadOnly: !$0.allowsContentModifications, sourceType: $0.source?.sourceType ?? .local,
                             sourceTitle: $0.source?.title ?? "")
        }
    }

    public var defaultCalendarID: String? { store.defaultCalendarForNewEvents?.calendarIdentifier }

    public func events(in calendarID: String, during range: DateInterval) -> [EventKitEvent] {
        guard let calendar = store.calendar(withIdentifier: calendarID) else { return [] }
        let found = store.events(matching: store.predicateForEvents(withStart: range.start, end: range.end, calendars: [calendar]))
        read = Dictionary(found.map { (Self.key($0.calendarItemIdentifier, $0.occurrenceDate), $0) }) { first, _ in first }
        return found.map { EventKitEvent($0) }
    }

    public func event(id: String) -> EventKitEvent? {
        (store.calendarItem(withIdentifier: id) as? EKEvent).map { EventKitEvent($0, whole: true) }
    }

    public func save(_ event: EventKitEvent, span: EKSpan) throws -> String {
        let target: EKEvent
        if event.id.isEmpty {
            guard let calendar = store.calendar(withIdentifier: event.calendarID) else { throw CalendarSyncError.conflict }
            target = EKEvent(eventStore: store)
            target.calendar = calendar
        } else {
            target = try find(event)
        }
        guard target.calendar?.allowsContentModifications == true else { throw CalendarSyncError.readOnly }
        target.title = event.title
        target.location = event.location
        target.notes = event.notes
        target.isAllDay = event.isAllDay
        target.startDate = event.start
        target.endDate = event.end
        target.timeZone = event.isAllDay ? nil : event.timeZone.flatMap(TimeZone.init(identifier:))
        // Only a changed rule is written: one the engine cannot read stays as it is.
        let rules = target.recurrenceRules ?? []
        if event.repeats != !rules.isEmpty || event.recurrence != (rules.count == 1 ? Recurrence(rules[0]) : nil) {
            target.recurrenceRules = event.recurrence.map { [$0.eventKitRule] }
        }
        try store.save(target, span: span, commit: true)
        return target.calendarItemIdentifier
    }

    public func remove(_ event: EventKitEvent, span: EKSpan) throws {
        let target = try find(event)
        guard target.calendar?.allowsContentModifications == true else { throw CalendarSyncError.readOnly }
        try store.remove(target, span: span, commit: true)
    }

    private func find(_ event: EventKitEvent) throws -> EKEvent {
        if let occurrence = event.occurrenceDate {
            guard let found = read[Self.key(event.id, occurrence)], found.calendar?.calendarIdentifier == event.calendarID else {
                throw CalendarSyncError.conflict
            }
            return found
        }
        // Moved to another calendar since it was read: not this calendar's to change.
        guard let found = store.calendarItem(withIdentifier: event.id) as? EKEvent,
              found.calendar?.calendarIdentifier == event.calendarID else { throw CalendarSyncError.conflict }
        return found
    }

    private static func key(_ id: String, _ occurrence: Date?) -> String {
        id + "@" + String(Int(occurrence?.timeIntervalSince1970 ?? 0))
    }
}

extension EventKitEvent {
    /// `whole` reads a series as a whole rather than as the occurrence EventKit handed over.
    init(_ event: EKEvent, whole: Bool = false) {
        let rules = event.recurrenceRules ?? []
        self.init(id: event.calendarItemIdentifier, calendarID: event.calendar?.calendarIdentifier ?? "", title: event.title ?? "",
                  location: event.location, notes: event.notes, isAllDay: event.isAllDay, start: event.startDate, end: event.endDate,
                  timeZone: event.isAllDay ? nil : event.timeZone?.identifier,
                  occurrenceDate: !whole && (!rules.isEmpty || event.isDetached) ? event.occurrenceDate : nil,
                  isDetached: event.isDetached, recurrence: rules.count == 1 ? Recurrence(rules[0]) : nil, repeats: !rules.isEmpty)
    }
}

extension Recurrence {
    /// EventKit's rule, or nil for one with parts the engine does not expand (weeks or days of the year).
    init?(_ rule: EKRecurrenceRule) {
        guard (rule.weeksOfTheYear ?? []).isEmpty, (rule.daysOfTheYear ?? []).isEmpty else { return nil }
        switch rule.frequency {
        case .daily: self.init(frequency: .daily)
        case .weekly: self.init(frequency: .weekly)
        case .monthly: self.init(frequency: .monthly)
        case .yearly: self.init(frequency: .yearly)
        @unknown default: return nil
        }
        interval = max(1, rule.interval)
        if let end = rule.recurrenceEnd {
            if end.occurrenceCount > 0 { count = end.occurrenceCount } else { until = end.endDate }
        }
        byWeekday = (rule.daysOfTheWeek ?? []).map { WeekdayRule(weekday: $0.dayOfTheWeek.rawValue, ordinal: $0.weekNumber == 0 ? nil : $0.weekNumber) }
        byMonthDay = (rule.daysOfTheMonth ?? []).map(\.intValue)
        byMonth = (rule.monthsOfTheYear ?? []).map(\.intValue)
        bySetPosition = (rule.setPositions ?? []).map(\.intValue)
        if rule.firstDayOfTheWeek != 0 { weekStart = rule.firstDayOfTheWeek }
    }

    var eventKitRule: EKRecurrenceRule {
        let frequency: EKRecurrenceFrequency = switch self.frequency {
        case .daily: .daily
        case .weekly: .weekly
        case .monthly: .monthly
        case .yearly: .yearly
        }
        let weekdays = byWeekday.compactMap { rule in
            EKWeekday(rawValue: rule.weekday).map { day in rule.ordinal.map { EKRecurrenceDayOfWeek(day, weekNumber: $0) } ?? EKRecurrenceDayOfWeek(day) }
        }
        func numbers(_ values: [Int]) -> [NSNumber]? { values.isEmpty ? nil : values.map { NSNumber(value: $0) } }
        let end = count.map { EKRecurrenceEnd(occurrenceCount: $0) } ?? until.map { EKRecurrenceEnd(end: $0) }
        return EKRecurrenceRule(recurrenceWith: frequency, interval: interval, daysOfTheWeek: weekdays.isEmpty ? nil : weekdays,
                                daysOfTheMonth: numbers(byMonthDay), monthsOfTheYear: numbers(byMonth), weeksOfTheYear: nil,
                                daysOfTheYear: nil, setPositions: numbers(bySetPosition), end: end)
    }
}
#endif
