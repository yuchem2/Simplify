import EventKit
import Foundation
import Testing
@testable import SimplifyKit

/// EventKit stood in by a fake: the events it lists, and every save and remove asked of it.
final class FakeEventKitStore: EventKitStore, @unchecked Sendable {
    var isAuthorized = true
    var calendarList: [EventKitCalendar] = []
    var defaultCalendarID: String? = "home"
    /// What `events(in:)` lists: single events and occurrences.
    var listed: [EventKitEvent] = []
    /// Series as a whole, by id.
    var wholes: [String: EventKitEvent] = [:]
    var saved: [(event: EventKitEvent, span: EKSpan)] = []
    var removed: [(event: EventKitEvent, span: EKSpan)] = []

    func requestAccess() async -> Bool { isAuthorized }
    func calendars() -> [EventKitCalendar] { calendarList }

    func events(in calendarID: String, during range: DateInterval) -> [EventKitEvent] {
        listed.filter { $0.calendarID == calendarID && $0.start < range.end && $0.end > range.start }
    }

    func event(id: String) -> EventKitEvent? {
        wholes[id] ?? listed.first { $0.id == id && $0.occurrenceDate == nil }
    }

    func save(_ event: EventKitEvent, span: EKSpan) throws -> String {
        saved.append((event, span))
        guard event.id.isEmpty else { return event.id }
        var made = event
        made.id = "EK-NEW"
        wholes[made.id] = made
        return made.id
    }

    func remove(_ event: EventKitEvent, span: EKSpan) throws {
        removed.append((event, span))
    }
}

struct EventKitProviderTests {
    let cal: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Seoul")!
        return calendar
    }()
    var today: Date { cal.startOfDay(for: .now) }
    let reference = RemoteCalendar.Reference(sourceID: "apple:icloud|home", remoteID: "home", timeZone: nil)

    func at(day: Int, hour: Int) -> Date {
        cal.date(byAdding: DateComponents(day: day, hour: hour), to: today)!
    }

    /// Weekly at 9:00 for five weeks from today: the third skipped, the fourth moved to 10:00.
    func weekly(readable: Bool = true) -> FakeEventKitStore {
        let store = FakeEventKitStore()
        var rule = Recurrence(frequency: .weekly)
        rule.until = at(day: 29, hour: 0)
        let whole = EventKitEvent(id: "S", calendarID: "home", title: "운동", start: at(day: 0, hour: 9), end: at(day: 0, hour: 10),
                                  timeZone: "Asia/Seoul", recurrence: readable ? rule : nil, repeats: true)
        store.wholes["S"] = whole
        for week in [0, 1, 3, 4] {
            var occurrence = whole
            occurrence.occurrenceDate = at(day: week * 7, hour: 9)
            occurrence.start = at(day: week * 7, hour: week == 3 ? 10 : 9)
            occurrence.end = occurrence.start.addingTimeInterval(3600)
            occurrence.isDetached = week == 3
            store.listed.append(occurrence)
        }
        return store
    }

    func snapshots(_ changes: CalendarChanges) -> [EventSnapshot] {
        changes.changes.compactMap { if case .upsert(let snapshot) = $0 { snapshot } else { nil } }
    }

    // MARK: Reading

    @Test func listsOnlyICloudCalendars() async throws {
        let store = FakeEventKitStore()
        store.calendarList = [
            EventKitCalendar(id: "home", title: "집", colorHex: "#ff2968", sourceType: .calDAV, sourceTitle: "iCloud"),
            EventKitCalendar(id: "shared", title: "가족", isReadOnly: true, sourceType: .calDAV, sourceTitle: "iCloud"),
            EventKitCalendar(id: "google", title: "업무", sourceType: .calDAV, sourceTitle: "Google"),
            EventKitCalendar(id: "local", title: "이 Mac", sourceType: .local, sourceTitle: "나의 Mac"),
            EventKitCalendar(id: "holidays", title: "공휴일", sourceType: .subscribed, sourceTitle: "iCloud"),
        ]
        let provider = EventKitProvider(store: store)
        let remotes = try await provider.calendars()
        #expect(remotes.map(\.id) == ["home", "shared"])
        #expect(remotes[0].isPrimary && remotes[0].colorHex == "#ff2968" && !remotes[0].isReadOnly)
        #expect(remotes[1].isReadOnly)

        store.isAuthorized = false
        await #expect(throws: CalendarSyncError.calendarAccessDenied) { try await provider.calendars() }
        #expect(CalendarSyncError.calendarAccessDenied.needsReconnect)
    }

    @Test func readsEventsInFullAndSkipsAnUnchangedCalendar() async throws {
        let store = FakeEventKitStore()
        store.listed = [
            EventKitEvent(id: "A", calendarID: "home", title: " 회의 ", location: "", notes: "메모", start: at(day: 1, hour: 14),
                          end: at(day: 1, hour: 15), timeZone: "Asia/Seoul"),
            // Two days, as EventKit keeps them: to the last day's last second.
            EventKitEvent(id: "B", calendarID: "home", title: "", isAllDay: true, start: at(day: 2, hour: 0),
                          end: at(day: 4, hour: 0).addingTimeInterval(-1)),
        ]
        let provider = EventKitProvider(store: store)
        let first = try await provider.changes(in: reference, syncToken: nil, calendar: cal)
        #expect(first.isFullFetch)
        let events = snapshots(first).sorted { $0.id < $1.id }
        #expect(events.map(\.id) == ["apple:icloud|home:A", "apple:icloud|home:B"])
        #expect(events[0].title == "회의" && events[0].location == nil && events[0].notes == "메모" && events[0].timeZone == "Asia/Seoul")
        #expect(events[1].title == "(제목 없음)")
        #expect(events[1].startDay == DayKey.key(at(day: 2, hour: 0), calendar: cal))
        #expect(events[1].endDay == DayKey.key(at(day: 4, hour: 0), calendar: cal))

        let again = try await provider.changes(in: reference, syncToken: first.nextSyncToken, calendar: cal)
        #expect(!again.isFullFetch && again.changes.isEmpty)
    }

    @Test func aSeriesComesAsItsRuleWithSkippedAndChangedOccurrences() async throws {
        let provider = EventKitProvider(store: weekly())
        let events = snapshots(try await provider.changes(in: reference, syncToken: nil, calendar: cal))
        let master = try #require(events.first { $0.recurringEventID == nil })
        #expect(master.recurrence?.frequency == .weekly && !master.recurrenceUnsupported)
        #expect(master.exceptionDates == [at(day: 14, hour: 9)])
        let moved = try #require(events.first { $0.recurringEventID == "S" })
        #expect(moved.originalStart == at(day: 21, hour: 9) && moved.start == at(day: 21, hour: 10) && !moved.isExpandedInstance)
        #expect(events.count == 2)

        let shown = OccurrenceBuilder.occurrences(from: events, in: DateInterval(start: today, end: at(day: 60, hour: 0)), calendar: cal)
        #expect(shown.map(\.start) == [at(day: 0, hour: 9), at(day: 7, hour: 9), at(day: 21, hour: 10), at(day: 28, hour: 9)])
    }

    @Test func aRuleTheEngineCannotReadComesOccurrenceByOccurrence() async throws {
        let provider = EventKitProvider(store: weekly(readable: false))
        let events = snapshots(try await provider.changes(in: reference, syncToken: nil, calendar: cal))
        let master = try #require(events.first { $0.recurringEventID == nil })
        #expect(master.recurrenceUnsupported && master.recurrence == nil)
        #expect(events.filter(\.isExpandedInstance).count == 4)
        let shown = OccurrenceBuilder.occurrences(from: events, in: DateInterval(start: today, end: at(day: 60, hour: 0)), calendar: cal)
        #expect(shown.map(\.start) == [at(day: 0, hour: 9), at(day: 7, hour: 9), at(day: 21, hour: 10), at(day: 28, hour: 9)])
    }

    // MARK: Writing

    @Test func aNewEventIsFoundByTheAppsIDUntilTheNextRead() async throws {
        let store = FakeEventKitStore()
        let provider = EventKitProvider(store: store)
        let draft = EventDraft(title: "점심", isAllDay: true, start: at(day: 1, hour: 0), end: at(day: 2, hour: 0), repeatRule: .weekly)
        try await provider.createEvent(draft, id: "app-id", in: reference, calendar: cal)
        // A retry does not make a second.
        try await provider.createEvent(draft, id: "app-id", in: reference, calendar: cal)
        #expect(store.saved.count == 1)
        let made = store.saved[0]
        #expect(made.event.id.isEmpty && made.event.calendarID == "home" && made.span == .thisEvent)
        #expect(made.event.isAllDay && made.event.end == at(day: 2, hour: 0).addingTimeInterval(-1) && made.event.timeZone == nil)
        #expect(made.event.repeats && made.event.recurrence?.frequency == .weekly)

        // The overlay knows it as `app-id`; the change reaches EventKit's event.
        let shown = PendingOverlay.snapshot(of: draft, remoteID: "app-id", in: reference, calendar: cal)
        var renamed = draft
        renamed.title = "저녁"
        try await provider.updateEvent(shown, to: renamed, scope: .allOccurrences, in: reference, calendar: cal)
        #expect(store.saved.last?.event.id == "EK-NEW" && store.saved.last?.event.title == "저녁")
    }

    @Test func scopesMapToEventKitSpans() async throws {
        let store = weekly()
        let provider = EventKitProvider(store: store)
        let events = snapshots(try await provider.changes(in: reference, syncToken: nil, calendar: cal))
        let master = try #require(events.first { $0.recurringEventID == nil })
        let second = at(day: 7, hour: 9)
        var draft = EventDraft(editing: master, occurrenceStart: second, calendar: cal)
        draft.start = at(day: 8, hour: 11)
        draft.end = at(day: 8, hour: 12)

        try await provider.updateEvent(master, to: draft, scope: .thisOccurrence(originalStart: second), in: reference, calendar: cal)
        #expect(store.saved.last?.span == .thisEvent)
        #expect(store.saved.last?.event.occurrenceDate == second && store.saved.last?.event.start == at(day: 8, hour: 11))
        #expect(store.saved.last?.event.recurrence?.frequency == .weekly)

        try await provider.updateEvent(master, to: draft, scope: .thisAndFollowing(originalStart: second), in: reference, calendar: cal)
        #expect(store.saved.last?.span == .futureEvents && store.saved.last?.event.occurrenceDate == second)

        // Every occurrence: the series moves a day later, to 11:00, from its own first day; and repeats daily now.
        draft.repeatRule = .daily
        try await provider.updateEvent(master, to: draft, scope: .allOccurrences, in: reference, calendar: cal)
        let whole = try #require(store.saved.last)
        #expect(whole.span == .futureEvents && whole.event.occurrenceDate == nil)
        #expect(whole.event.start == at(day: 1, hour: 11) && whole.event.end == at(day: 1, hour: 12))
        #expect(whole.event.recurrence?.frequency == .daily && whole.event.recurrence?.until != nil)

        // The moved occurrence is found where it was meant to be.
        let moved = try #require(events.first { $0.recurringEventID == "S" })
        try await provider.deleteEvent(moved, scope: .thisOccurrence(originalStart: at(day: 21, hour: 10)), in: reference, calendar: cal)
        #expect(store.removed.last?.span == .thisEvent && store.removed.last?.event.occurrenceDate == at(day: 21, hour: 9))
        try await provider.deleteEvent(master, scope: .thisAndFollowing(originalStart: second), in: reference, calendar: cal)
        #expect(store.removed.last?.span == .futureEvents && store.removed.last?.event.occurrenceDate == second)
        try await provider.deleteEvent(master, scope: .allOccurrences, in: reference, calendar: cal)
        #expect(store.removed.last?.span == .futureEvents && store.removed.last?.event.occurrenceDate == nil)

        // An occurrence that is not there any more.
        await #expect(throws: CalendarSyncError.conflict) {
            try await provider.updateEvent(master, to: draft, scope: .thisOccurrence(originalStart: at(day: 14, hour: 9)), in: reference, calendar: cal)
        }
    }

    @Test func aNewEndKeepsTheRulesShape() async throws {
        let store = weekly()
        let provider = EventKitProvider(store: store)
        let master = try #require(snapshots(try await provider.changes(in: reference, syncToken: nil, calendar: cal)).first { $0.recurringEventID == nil })
        var draft = EventDraft(editing: master, occurrenceStart: at(day: 0, hour: 9), calendar: cal)
        draft.repeatEnd = .count(3)
        try await provider.updateEvent(master, to: draft, scope: .allOccurrences, in: reference, calendar: cal)
        let rule = try #require(store.saved.last?.event.recurrence)
        #expect(rule.frequency == .weekly && rule.count == 3 && rule.until == nil)
    }

    /// "This and following" on a COUNT series: the new series counts only what is left, even with the rule kept.
    @Test func aSplitCountSeriesCountsWhatIsLeft() async throws {
        let store = weekly()
        var rule = Recurrence(frequency: .weekly)
        rule.count = 5
        store.wholes["S"]?.recurrence = rule
        for index in store.listed.indices { store.listed[index].recurrence = rule }
        let provider = EventKitProvider(store: store)
        let master = try #require(snapshots(try await provider.changes(in: reference, syncToken: nil, calendar: cal)).first { $0.recurringEventID == nil })
        let second = at(day: 7, hour: 9)
        var draft = EventDraft(editing: master, occurrenceStart: second, calendar: cal)
        draft.title = "수영"
        try await provider.updateEvent(master, to: draft, scope: .thisAndFollowing(originalStart: second), in: reference, calendar: cal)
        #expect(store.saved.last?.span == .futureEvents && store.saved.last?.event.recurrence?.count == 4)
    }

    /// A series moved to another calendar in the Calendar app is not changed or deleted there.
    @Test func anEventInAnotherCalendarIsAConflict() async throws {
        let store = weekly()
        let provider = EventKitProvider(store: store)
        let master = try #require(snapshots(try await provider.changes(in: reference, syncToken: nil, calendar: cal)).first { $0.recurringEventID == nil })
        store.wholes["S"]?.calendarID = "work"
        let draft = EventDraft(editing: master, occurrenceStart: at(day: 0, hour: 9), calendar: cal)
        await #expect(throws: CalendarSyncError.conflict) {
            try await provider.updateEvent(master, to: draft, scope: .allOccurrences, in: reference, calendar: cal)
        }
        await #expect(throws: CalendarSyncError.conflict) {
            try await provider.deleteEvent(master, scope: .allOccurrences, in: reference, calendar: cal)
        }
        #expect(store.saved.isEmpty && store.removed.isEmpty)
    }

    @Test func rulesRoundTripThroughEventKit() throws {
        var monthly = Recurrence(frequency: .monthly)
        monthly.interval = 2
        monthly.byWeekday = [.init(weekday: 3, ordinal: 2)]
        monthly.count = 5
        var weekly = Recurrence(frequency: .weekly)
        weekly.byWeekday = [.init(weekday: 2), .init(weekday: 4)]
        weekly.until = at(day: 30, hour: 0)
        var yearly = Recurrence(frequency: .yearly)
        yearly.byMonth = [3]
        yearly.byMonthDay = [-1]
        for rule in [monthly, weekly, yearly] {
            #expect(Recurrence(rule.eventKitRule) == rule)
        }
    }
}
