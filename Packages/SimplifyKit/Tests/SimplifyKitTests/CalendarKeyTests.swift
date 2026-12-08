import Foundation
import Testing
@testable import SimplifyKit

/// Calendar keys (`apple:icloud:집`): the styles and the new event's calendar follow a calendar
/// across devices and across CalDAV and EventKit.
@MainActor
struct CalendarKeyTests {
    static let caldav = "icloud:/123456789/principal/"
    static let home = caldav + "|https://p01-caldav.icloud.com/123456789/calendars/home/"

    static func models() -> (sources: [CalendarSource], accounts: [CalendarAccount]) {
        let accounts = [
            CalendarAccount(id: caldav, provider: .icloud, email: "me@icloud.com"),
            CalendarAccount(id: EventKitProvider.accountID, provider: .icloud, email: "iCloud"),
            CalendarAccount(id: "google:1", provider: .google, email: "Me@Example.com"),
            CalendarAccount(id: "reminders:local", provider: .reminders, email: ""),
        ]
        func source(_ account: String, _ remote: String, _ name: String, order: Int) -> CalendarSource {
            let source = CalendarSource(accountID: account, remoteID: remote, name: name)
            source.order = order
            return source
        }
        let sources = [
            // "집" decomposed (NFD) and with spaces around it, as a server may send it.
            source(caldav, "https://p01-caldav.icloud.com/123456789/calendars/home/", " \u{110C}\u{1175}\u{11B8}\n", order: 0),
            source(caldav, "https://p01-caldav.icloud.com/123456789/calendars/work/", "업무", order: 1),
            source(caldav, "https://p01-caldav.icloud.com/123456789/calendars/work2/", "업무", order: 2),
            source(EventKitProvider.accountID, "EK-WORK-2", "업무", order: 2),
            source(EventKitProvider.accountID, "EK-HOME", "집", order: 0),
            source(EventKitProvider.accountID, "EK-WORK", "업무", order: 1),
            source("google:1", "primary", "Me@Example.com", order: -1),
            source("reminders:local", "LIST", "장보기", order: 0),
            source("gone:1", "x", "주인 없음", order: 0),
        ]
        return (sources, accounts)
    }

    @Test func keysNameCalendarsAlikeEverywhere() {
        let (sources, accounts) = Self.models()
        let keys = CalendarKey.keys(sources: sources, accounts: accounts)
        #expect(keys[Self.home] == "apple:icloud:집")
        #expect(keys[EventKitProvider.accountID + "|EK-HOME"] == "apple:icloud:집")
        // Twins within one account are numbered in the provider's order, per account.
        #expect(keys[Self.caldav + "|https://p01-caldav.icloud.com/123456789/calendars/work/"] == "apple:icloud:업무")
        #expect(keys[Self.caldav + "|https://p01-caldav.icloud.com/123456789/calendars/work2/"] == "apple:icloud:업무#2")
        #expect(keys[EventKitProvider.accountID + "|EK-WORK"] == "apple:icloud:업무")
        #expect(keys[EventKitProvider.accountID + "|EK-WORK-2"] == "apple:icloud:업무#2")
        #expect(keys["google:1|primary"] == "google:me@example.com:Me@Example.com")
        #expect(keys["reminders:local|LIST"] == "apple:reminders:장보기")
        // A calendar whose account is unknown has no key.
        #expect(keys["gone:1|x"] == nil)
    }

    // MARK: Styles

    @Test func oldStylesMoveToTheKeyOnce() {
        let defaults = WidgetStoreTests().defaults()
        let keys = CalendarKey.keys(sources: Self.models().sources, accounts: Self.models().accounts)
        let teal = CalendarStyle(palette: .teal)
        CalendarStyles.set(teal, for: Self.home, in: defaults)
        let picked = SyncedSettings.snapshot(in: defaults)["calendarStyles|" + Self.home]!.changedAt

        CalendarStyles.migrate(keys: keys, in: defaults)
        #expect(CalendarStyles.all(in: defaults)["apple:icloud:집"] == teal)
        // The id's copy stays for older apps; the key's carries the time it was picked.
        #expect(CalendarStyles.all(in: defaults)[Self.home] == teal)
        let settings = SyncedSettings.snapshot(in: defaults)
        #expect(settings["calendarStyles|apple:icloud:집"] == SyncSetting(value: .style(teal), changedAt: picked))
        // The EventKit calendar of the same name reads it.
        #expect(CalendarStyles.style(for: EventKitProvider.accountID + "|EK-HOME", key: "apple:icloud:집", in: CalendarStyles.all(in: defaults)) == teal)

        // Again: nothing changes.
        CalendarStyles.migrate(keys: keys, in: defaults)
        #expect(SyncedSettings.snapshot(in: defaults) == settings)

        // A newer choice under the key is not overwritten by the old one.
        CalendarStyles.set(CalendarStyle(palette: .pink), for: EventKitProvider.accountID + "|EK-HOME", key: "apple:icloud:집", in: defaults)
        CalendarStyles.migrate(keys: keys, in: defaults)
        #expect(CalendarStyles.all(in: defaults)["apple:icloud:집"] == CalendarStyle(palette: .pink))
    }

    @Test func aStyleSetByKeyDropsTheOldOne() {
        let defaults = WidgetStoreTests().defaults()
        CalendarStyles.set(CalendarStyle(palette: .teal), for: Self.home, in: defaults)
        // Not migrated yet: read through the id.
        #expect(CalendarStyles.style(for: Self.home, key: "apple:icloud:집", in: CalendarStyles.all(in: defaults)) == CalendarStyle(palette: .teal))
        CalendarStyles.set(CalendarStyle(palette: .green), for: Self.home, key: "apple:icloud:집", in: defaults)
        #expect(CalendarStyles.all(in: defaults) == ["apple:icloud:집": CalendarStyle(palette: .green)])
        // Back to 자동 by key: the old colour does not show through.
        CalendarStyles.set(CalendarStyle(), for: Self.home, key: "apple:icloud:집", in: defaults)
        #expect(CalendarStyles.style(for: Self.home, key: "apple:icloud:집", in: CalendarStyles.all(in: defaults)) == nil)
        #expect(SyncedSettings.snapshot(in: defaults)["calendarStyles|" + Self.home]?.value == nil)
    }

    @Test func disconnectingKeepsKeysAnotherAccountStillHas() {
        let defaults = WidgetStoreTests().defaults()
        let keys = CalendarKey.keys(sources: Self.models().sources, accounts: Self.models().accounts)
        CalendarStyles.set(CalendarStyle(palette: .teal), for: Self.home, key: "apple:icloud:집", in: defaults)
        CalendarStyles.set(CalendarStyle(palette: .pink), for: "google:1|primary", key: keys["google:1|primary"], in: defaults)
        CalendarStyles.set(CalendarStyle(palette: .red), for: "google:1|old", in: defaults)
        // CalDAV goes, EventKit still has 집.
        CalendarStyles.remove(account: Self.caldav, keys: keys, in: defaults)
        #expect(CalendarStyles.all(in: defaults)["apple:icloud:집"] == CalendarStyle(palette: .teal))
        CalendarStyles.remove(account: "google:1", keys: keys, in: defaults)
        #expect(CalendarStyles.all(in: defaults).keys.sorted() == ["apple:icloud:집"])
    }

    // MARK: New event's calendar

    @Test func theNewEventCalendarIsKeptByKey() throws {
        let defaults = WidgetStoreTests().defaults()
        let keys = CalendarKey.keys(sources: Self.models().sources, accounts: Self.models().accounts)
        SyncedSettings.set(.string(Self.home), forKey: NewEventCalendar.preferredKey, in: defaults, now: Date(timeIntervalSinceReferenceDate: 10))
        NewEventCalendar.migrate(keys: keys, in: defaults)
        let migrated = try #require(SyncedSettings.snapshot(in: defaults)[NewEventCalendar.preferredKey])
        #expect(migrated.value == .string("apple:icloud:집"))
        // Just after the old choice: a device still holding the id loses the tie, a newer choice still wins.
        #expect(migrated.changedAt == Date(timeIntervalSinceReferenceDate: 10.001))
        NewEventCalendar.migrate(keys: keys, in: defaults)
        #expect(SyncedSettings.snapshot(in: defaults)[NewEventCalendar.preferredKey] == migrated, "once moved, nothing changes")

        // Both engines have 집: the writable one is meant.
        let ek = EventKitProvider.accountID + "|EK-HOME"
        #expect(NewEventCalendar.sourceID(for: "apple:icloud:집", keys: keys, writable: [ek]) == ek)
        #expect(NewEventCalendar.sourceID(for: "apple:icloud:집", keys: keys, writable: [Self.home]) == Self.home)
        // An id from an older app, and nothing chosen.
        #expect(NewEventCalendar.sourceID(for: "google:1|primary", keys: [:], writable: []) == "google:1|primary")
        #expect(NewEventCalendar.sourceID(for: nil, keys: keys, writable: [ek]) == nil)
    }

    // MARK: Sync format

    /// The settings with keys, as `docs/SYNC_FORMAT.md` shows them; format 3 still, as older apps
    /// skip keys they do not know (`Fixtures/sync-format3/settings.json` keeps the old ids).
    static var keyedSettings: SyncFile {
        let date = SyncFormatTests.date
        return SyncFile(device: SyncFormatTests.file.device, data: SyncSnapshot(settings: [
            NewEventCalendar.preferredKey: SyncSetting(value: .string("google:me@example.com:업무"), changedAt: date),
            "calendarStyles|apple:icloud:집": SyncSetting(value: .style(CalendarStyle(palette: .teal, hex: "#3366CC", shape: .diamond)), changedAt: date),
            "calendarStyles|apple:reminders:장보기": SyncSetting(value: nil, changedAt: date),
        ]))
    }

    @Test func writesAndReadsKeyedSettings() throws {
        let fixture = try SyncFormatTests.fixture("settings-keys", in: "Fixtures/sync-format3")
        #expect(try Self.keyedSettings.encoded() == fixture)
        guard case .file(let file) = SyncFile.decode(fixture) else {
            Issue.record("unreadable")
            return
        }
        #expect(file.format == 3)
        #expect(file.data == Self.keyedSettings.data.sorted)

        let defaults = WidgetStoreTests().defaults()
        SyncedSettings.apply(file.data.settings, in: defaults)
        #expect(CalendarStyles.all(in: defaults) == ["apple:icloud:집": CalendarStyle(palette: .teal, hex: "#3366CC", shape: .diamond)])
        #expect(defaults.string(forKey: NewEventCalendar.preferredKey) == "google:me@example.com:업무")
    }
}
