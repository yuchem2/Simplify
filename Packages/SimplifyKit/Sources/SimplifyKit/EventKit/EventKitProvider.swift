#if canImport(EventKit)
import EventKit
import Foundation

/// The iCloud calendars the device already has (the Calendar app's, through EventKit) as a
/// `CalendarProvider`: no app-specific password, and changes land in the Calendar app at once.
///
/// Only calendars of the iCloud account are listed; other accounts in the Calendar app (Google,
/// Exchange, subscriptions) stay out, as Google is read on its own. EventKit reads a local copy, so
/// every sync reads each calendar in full over a window around today, and the sync token is a digest
/// of what was read (as `RemindersProvider`). A series comes as its rule with skipped days and changed
/// occurrences, as CalDAV gives it; one whose rule the engine reads differently comes as every
/// occurrence EventKit lists, as a CalDAV series the engine cannot expand.
public actor EventKitProvider: CalendarProvider {
    /// The account these calendars are kept under. Its kind is `.icloud`, so the calendars' keys
    /// (`apple:icloud:<name>`) match those of the same calendars read over CalDAV.
    public static let accountID = "apple:icloud"
    /// How far around today events are read, in years; as far as CalDAV writes a series out.
    static let window: (past: Int, future: Int) = (1, 2)

    public static var isAuthorized: Bool { EKEventStore.authorizationStatus(for: .event) == .fullAccess }

    /// The iCloud accounts read over CalDAV (`icloud:<principal>`), which this provider can take over.
    public static func calDAVAccounts(_ accounts: [CalendarAccount]) -> [CalendarAccount] {
        accounts.filter { $0.provider == .icloud && $0.id != accountID }
    }

    private let store: any EventKitStore
    /// New events by the id the app gave them (`EventDraft.newID()`) → EventKit's, so changes queued
    /// before the next read find them. shortcut: kept in memory only; a change to a new event still
    /// queued when the app quits fails as a conflict after restart. Persist it if that shows up.
    private var created: [String: String] = [:]

    public init(store: any EventKitStore = SystemEventKitStore()) {
        self.store = store
    }

    public func requestAccess() async -> Bool {
        await store.requestAccess()
    }

    /// EventKit has no "is iCloud" flag. iCloud's account is a CalDAV source the system titles
    /// `iCloud` in every language; other CalDAV accounts carry the name given in Settings, and
    /// Exchange, subscriptions, birthdays and local calendars are other source types.
    static func isICloud(_ calendar: EventKitCalendar) -> Bool {
        calendar.sourceType == .calDAV && calendar.sourceTitle == "iCloud"
    }

    public func calendars() async throws -> [RemoteCalendar] {
        guard store.isAuthorized else { throw CalendarSyncError.calendarAccessDenied }
        let main = store.defaultCalendarID
        return store.calendars().filter(Self.isICloud).map { calendar in
            var remote = RemoteCalendar(id: calendar.id, name: calendar.title)
            remote.colorHex = calendar.colorHex
            remote.isReadOnly = calendar.isReadOnly
            remote.isPrimary = calendar.id == main
            return remote
        }
    }

    public func changes(in remote: RemoteCalendar.Reference, syncToken: String?, calendar: Calendar) async throws -> CalendarChanges {
        guard store.isAuthorized else { throw CalendarSyncError.calendarAccessDenied }
        let now = Date.now
        let window = DateInterval(start: calendar.date(byAdding: .year, value: -Self.window.past, to: now)!,
                                  end: calendar.date(byAdding: .year, value: Self.window.future, to: now)!)
        var snapshots: [EventSnapshot] = []
        var series: [String: [EventKitEvent]] = [:]
        for event in store.events(in: remote.remoteID, during: window) {
            if event.occurrenceDate == nil {
                snapshots.append(Self.snapshot(event, id: event.id, sourceID: remote.sourceID, calendar: calendar))
            } else {
                series[event.id, default: []].append(event)
            }
        }
        for (id, occurrences) in series {
            snapshots += Self.series(store.event(id: id), occurrences, sourceID: remote.sourceID, window: window, calendar: calendar)
        }
        return RemindersProvider.changes(for: snapshots, syncToken: syncToken)
    }

    // MARK: - Writing

    public func createEvent(_ draft: EventDraft, id: String, in remote: RemoteCalendar.Reference, calendar: Calendar) async throws {
        guard store.isAuthorized else { throw CalendarSyncError.calendarAccessDenied }
        // A retry of one already made.
        guard created[id] == nil else { return }
        var event = EventKitEvent(id: "", calendarID: remote.remoteID, title: "", start: draft.start, end: draft.end)
        Self.fill(&event, with: draft, start: draft.start, end: draft.end, calendar: calendar)
        event.recurrence = draft.recurrence(calendar: calendar).map { Self.eventKitRule($0, isAllDay: draft.isAllDay, calendar: calendar) }
        event.repeats = event.recurrence != nil
        created[id] = try store.save(event, span: .thisEvent)
    }

    public func updateEvent(_ event: EventSnapshot, to draft: EventDraft, scope: EditScope, in remote: RemoteCalendar.Reference, calendar: Calendar) async throws {
        guard store.isAuthorized else { throw CalendarSyncError.calendarAccessDenied }
        let id = created[event.seriesRemoteID] ?? event.seriesRemoteID
        switch event.isSeriesMember ? scope : .allOccurrences {
        case .allOccurrences:
            guard var whole = try whole(id, in: remote) else { throw CalendarSyncError.conflict }
            let isSeries = whole.repeats
            // A series moves by as many days as the draft moved its occurrence, at the draft's time.
            let span = isSeries ? draft.seriesSpan(masterDay: Self.firstDay(of: whole, draft: draft, calendar: calendar), calendar: calendar)
                : (start: draft.start, end: draft.end)
            Self.fill(&whole, with: draft, start: span.start, end: span.end, calendar: calendar)
            Self.setRule(&whole, draft: draft, event: event, before: 0, calendar: calendar)
            _ = try store.save(whole, span: isSeries ? .futureEvents : .thisEvent)
        case .thisOccurrence(let originalStart):
            var occurrence = try self.occurrence(id, of: event, originalStart: originalStart, in: remote, calendar: calendar)
            Self.fill(&occurrence, with: draft, start: draft.start, end: draft.end, calendar: calendar)
            _ = try store.save(occurrence, span: .thisEvent)
        case .thisAndFollowing(let originalStart):
            // EventKit splits the series itself; a COUNT is cut down here (`setRule`).
            var occurrence = try self.occurrence(id, of: event, originalStart: originalStart, in: remote, calendar: calendar)
            let before = occurrences(of: id, before: occurrence.occurrenceDate ?? originalStart, calendar: calendar)
            Self.fill(&occurrence, with: draft, start: draft.start, end: draft.end, calendar: calendar)
            Self.setRule(&occurrence, draft: draft, event: event, before: before, calendar: calendar)
            _ = try store.save(occurrence, span: .futureEvents)
        }
    }

    public func deleteEvent(_ event: EventSnapshot, scope: EditScope, in remote: RemoteCalendar.Reference, calendar: Calendar) async throws {
        guard store.isAuthorized else { throw CalendarSyncError.calendarAccessDenied }
        let id = created[event.seriesRemoteID] ?? event.seriesRemoteID
        switch event.isSeriesMember ? scope : .allOccurrences {
        case .allOccurrences:
            // Already gone is what was asked for.
            guard let whole = try whole(id, in: remote) else { return }
            try store.remove(whole, span: whole.repeats ? .futureEvents : .thisEvent)
        case .thisOccurrence(let originalStart):
            try store.remove(occurrence(id, of: event, originalStart: originalStart, in: remote, calendar: calendar), span: .thisEvent)
        case .thisAndFollowing(let originalStart):
            try store.remove(occurrence(id, of: event, originalStart: originalStart, in: remote, calendar: calendar), span: .futureEvents)
        }
    }

    /// The event or series `id`, nil when gone. One now in another calendar (moved in the Calendar
    /// app) is a conflict, not something to change or delete there.
    private func whole(_ id: String, in remote: RemoteCalendar.Reference) throws -> EventKitEvent? {
        guard let found = store.event(id: id) else { return nil }
        guard found.calendarID == remote.remoteID else { throw CalendarSyncError.conflict }
        return found
    }

    /// The occurrence of series `id` meant to start at `originalStart`, looked up around that date
    /// and where the event shows now.
    private func occurrence(_ id: String, of event: EventSnapshot, originalStart: Date, in remote: RemoteCalendar.Reference, calendar: Calendar) throws -> EventKitEvent {
        let key = OccurrenceKey(event: event, originalStart: originalStart, calendar: calendar)
        let shown = event.start ?? event.startDay.flatMap { DayKey.date($0, calendar: calendar) } ?? key.date
        let range = DateInterval(start: calendar.date(byAdding: .day, value: -1, to: min(key.date, shown))!,
                                 end: calendar.date(byAdding: .day, value: 2, to: max(key.date, shown))!)
        let found = store.events(in: remote.remoteID, during: range).first { candidate in
            guard candidate.id == id, let date = candidate.occurrenceDate else { return false }
            return key.day.map { DayKey.key(date, calendar: calendar) == $0 } ?? (abs(date.timeIntervalSince(key.date)) < 1)
        }
        guard let found else { throw CalendarSyncError.conflict }
        return found
    }

    /// How many occurrences series `id` has before `split`, so a COUNT written after a split keeps
    /// counting from the series' first.
    private func occurrences(of id: String, before split: Date, calendar: Calendar) -> Int {
        guard let whole = store.event(id: id), let rule = whole.recurrence, split > whole.start else { return 0 }
        var head = Self.snapshot(whole, id: id, sourceID: "", calendar: calendar)
        head.recurrence = Self.engineRule(rule, isAllDay: whole.isAllDay, calendar: calendar)
        return OccurrenceBuilder.occurrences(from: [head], in: DateInterval(start: whole.start, end: split), calendar: calendar)
            .filter { $0.start < split }.count
    }

    // MARK: - Mapping

    /// A single event, or a series as a whole, as the engine stores it.
    static func snapshot(_ event: EventKitEvent, id: String, sourceID: String, calendar: Calendar) -> EventSnapshot {
        let title = event.title.trimmingCharacters(in: .whitespacesAndNewlines)
        var snapshot = EventSnapshot(id: sourceID + ":" + id, sourceID: sourceID, remoteID: event.id,
                                     title: title.isEmpty ? "(제목 없음)" : title, isAllDay: event.isAllDay)
        snapshot.location = event.location.flatMap { $0.isEmpty ? nil : $0 }
        snapshot.notes = event.notes.flatMap { $0.isEmpty ? nil : $0 }
        if event.isAllDay {
            snapshot.startDay = DayKey.key(event.start, calendar: calendar)
            // EventKit ends on the last day's last second; the engine on the day after.
            let last = calendar.startOfDay(for: max(event.start, event.end.addingTimeInterval(-1)))
            snapshot.endDay = DayKey.key(calendar.date(byAdding: .day, value: 1, to: last)!, calendar: calendar)
        } else {
            snapshot.start = event.start
            snapshot.end = event.end
            snapshot.timeZone = event.timeZone
        }
        return snapshot
    }

    /// A series: its rule, the days EventKit lists no occurrence on as skipped, and its changed
    /// occurrences. When the rule makes occurrences EventKit does not list (or `whole` is unknown),
    /// every occurrence comes one by one instead.
    static func series(_ whole: EventKitEvent?, _ occurrences: [EventKitEvent], sourceID: String, window: DateInterval, calendar: Calendar) -> [EventSnapshot] {
        guard let whole = whole ?? occurrences.first else { return [] }
        let isAllDay = whole.isAllDay
        var head = snapshot(whole, id: whole.id, sourceID: sourceID, calendar: calendar)
        func key(_ date: Date) -> String { isAllDay ? DayKey.key(date, calendar: calendar) : String(Int(date.timeIntervalSince1970.rounded())) }
        if whole.occurrenceDate == nil, let rule = whole.recurrence {
            head.recurrence = engineRule(rule, isAllDay: isAllDay, calendar: calendar)
            let expected = OccurrenceBuilder.occurrences(from: [head], in: window, calendar: calendar).map(\.start)
            let expectedKeys = Set(expected.map(key))
            let listed = Set(occurrences.compactMap(\.occurrenceDate).map(key))
            if listed.isSubset(of: expectedKeys) {
                // All-day skipped days are kept as UTC midnights (`DayKey.utc`), timed ones as the starts.
                head.exceptionDates = expected.filter { !listed.contains(key($0)) }
                    .map { isAllDay ? DayKey.date(DayKey.key($0, calendar: calendar), calendar: DayKey.utc)! : $0 }
                return [head] + occurrences.filter(\.isDetached).map { occurrence($0, of: whole, sourceID: sourceID, calendar: calendar) }
            }
        }
        head.recurrence = nil
        head.recurrenceUnsupported = true
        return [head] + occurrences.map {
            var expanded = occurrence($0, of: whole, sourceID: sourceID, calendar: calendar)
            expanded.isExpandedInstance = true
            return expanded
        }
    }

    /// One occurrence of `whole`, keyed by where it was meant to start.
    static func occurrence(_ event: EventKitEvent, of whole: EventKitEvent, sourceID: String, calendar: Calendar) -> EventSnapshot {
        let original = event.occurrenceDate ?? event.start
        var snapshot = snapshot(event, id: event.id + "@" + String(Int(original.timeIntervalSince1970)), sourceID: sourceID, calendar: calendar)
        snapshot.recurringEventID = event.id
        if whole.isAllDay { snapshot.originalStartDay = DayKey.key(original, calendar: calendar) } else { snapshot.originalStart = original }
        return snapshot
    }

    /// EventKit's rule as the engine reads rules: an all-day UNTIL as that day in UTC.
    static func engineRule(_ rule: Recurrence, isAllDay: Bool, calendar: Calendar) -> Recurrence {
        guard isAllDay, let until = rule.until else { return rule }
        var rule = rule
        rule.until = DayKey.date(DayKey.key(until, calendar: calendar), calendar: DayKey.utc)
        return rule
    }

    /// The engine's rule in EventKit's terms: an all-day UNTIL as that day's last second here.
    static func eventKitRule(_ rule: Recurrence, isAllDay: Bool, calendar: Calendar) -> Recurrence {
        guard isAllDay, let until = rule.until, let day = DayKey.date(DayKey.key(until, calendar: DayKey.utc), calendar: calendar) else { return rule }
        var rule = rule
        rule.until = calendar.date(byAdding: DateComponents(day: 1, second: -1), to: day)
        return rule
    }

    static func fill(_ event: inout EventKitEvent, with draft: EventDraft, start: Date, end: Date, calendar: Calendar) {
        event.title = draft.title
        event.location = draft.location.flatMap { $0.isEmpty ? nil : $0 }
        event.notes = draft.notes.flatMap { $0.isEmpty ? nil : $0 }
        event.isAllDay = draft.isAllDay
        event.start = start
        event.end = draft.isAllDay ? max(start, end.addingTimeInterval(-1)) : end
        event.timeZone = draft.isAllDay ? nil : draft.zoneID(calendar)
    }

    /// A new rule only when the person picked another preset, or the stored one ending elsewhere;
    /// otherwise the rule stays as it is. A COUNT counts `before` occurrences left before a split,
    /// also when the rule is kept: EventKit does not shorten it for the new series.
    static func setRule(_ event: inout EventKitEvent, draft: EventDraft, event snapshot: EventSnapshot, before: Int, calendar: Calendar) {
        let zoned = draft.isAllDay ? DayKey.utc : draft.zoned(calendar)
        func rule(_ line: String) -> Recurrence? {
            Recurrence(rrule: draft.ending(line, calendar: calendar, before: before), calendar: zoned)
                .map { eventKitRule($0, isAllDay: draft.isAllDay, calendar: calendar) }
        }
        if draft.changesPreset(of: snapshot) {
            event.recurrence = draft.repeatRule.rrule.flatMap(rule)
            event.repeats = event.recurrence != nil
        } else if draft.changesEnd(of: snapshot, calendar: calendar), event.recurrence != nil, let end = rule("RRULE:FREQ=DAILY") {
            event.recurrence?.until = end.until
            event.recurrence?.count = end.count
        } else if before > 0, let count = event.recurrence?.count {
            event.recurrence?.count = max(1, count - before)
        }
    }

    /// The day a series starts on, in the zone the draft reads days in.
    private static func firstDay(of whole: EventKitEvent, draft: EventDraft, calendar: Calendar) -> DateComponents {
        (whole.isAllDay ? calendar : draft.zoned(calendar)).dateComponents([.year, .month, .day], from: whole.start)
    }
}
#endif
