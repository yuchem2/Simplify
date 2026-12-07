import Foundation
import Testing
@testable import SimplifyKit

/// Holds the sync files (`docs/SYNC_FORMAT.md`) to the bytes in `Fixtures/sync-format3/`, which
/// other apps (iOS, Android) are built against. `Fixtures/sync-format2.json`, the same records in
/// the one-file format before, is only read. A failure here means the format changed: change
/// the document and the fixture with it, and bump `SyncFile.currentFormat` when older versions
/// could no longer read the file.
struct SyncFormatTests {
    static let todoID = UUID(uuidString: "3F2504E0-4F89-11D3-9A0C-0305E82C3301")!
    static let attachmentID = "6F9619FF-8B86-D011-B42D-00C04FC964FF"

    /// Every formatting key `MemoText` writes, each on its own run.
    static let memoBody = """
    {"runs":[\
    {"b":true,"c":"red","h":"yellow","t":"견적서"},{"t":" 보내기\\n"},\
    {"p":"heading","t":"제목"},{"t":"\\n"},\
    {"i":true,"t":"기울임","u":true,"x":true},{"t":" "},{"kc":true,"t":"code"},{"t":"\\n"},\
    {"al":"center","t":"가운데"},{"t":"\\n"},\
    {"k":true,"t":"let x = 1"},{"t":"\\n"},\
    {"m":true,"t":"E=mc"},{"m":true,"s":"raised","t":"2"},{"t":"\\n"},\
    {"t":"A\\tB","tl":"T1"},{"t":"\\n"},\
    {"fa":"\(attachmentID)/견적서.pdf","t":"\u{FFFC}"},{"t":"\\n"},\
    {"t":"□ ","tb":true,"td":"\(todoID.uuidString)","tx":true},{"t":"전화하기","td":"\(todoID.uuidString)","tx":true},{"t":"\\n"},\
    {"ln":"https://example.com","t":"링크"}\
    ],"v":2}
    """

    static let date = Date(timeIntervalSinceReferenceDate: 800_000_000)

    static let weekBody = MemoText.encode(AttributedString("주간"))!

    static var file: SyncFile {
        let noteID = UUID(uuidString: "E621E1F8-C36C-495A-93FC-0C247A3E6E5F")!
        let body = MemoText.encode(MemoText.decode(Data(memoBody.utf8)))!
        let snapshot = SyncSnapshot(
            notes: [
                SyncNote(id: noteID, scope: "day", periodKey: "2026-11-03", body: body, updatedAt: date.addingTimeInterval(60),
                         history: [SyncMerge.digest(body)], title: "회의", createdAt: date, order: 1.5),
                // A week memo never dragged: no `order`. A time with a fraction, as edits have.
                SyncNote(id: UUID(uuidString: "0B9E5C2A-1D6F-4E1A-8C3B-2A7D9F0E4B11")!, scope: "week", periodKey: "2026-W45",
                         body: weekBody, updatedAt: date.addingTimeInterval(0.123456), history: [SyncMerge.digest(weekBody)],
                         createdAt: date),
            ],
            todos: [
                SyncTodo(id: todoID, title: "전화하기", isDone: true, scope: "day", periodKey: "2026-11-03", order: 1,
                         colorLabel: "blue", sourceNoteID: noteID, createdAt: date, updatedAt: date.addingTimeInterval(30)),
                // Places between and before others: tiny and negative numbers. No colour, no memo.
                SyncTodo(id: UUID(uuidString: "5E6F7A8B-9C0D-4E1F-8A2B-3C4D5E6F7A8B")!, title: "장보기", isDone: false, scope: "week",
                         periodKey: "2026-W45", order: 0.00009, colorLabel: nil, sourceNoteID: nil, createdAt: date, updatedAt: date),
            ],
            links: [
                SyncLink(id: UUID(uuidString: "9A1B2C3D-4E5F-4A6B-8C7D-0E1F2A3B4C5D")!, todoID: todoID, scope: "month",
                         periodKey: "2026-11", order: -1.5, createdAt: date, updatedAt: date),
            ],
            deletions: [
                SyncDeletion(kind: .note, key: "B1C2D3E4-F5A6-4B7C-8D9E-0F1A2B3C4D5E", deletedAt: date),
                SyncDeletion(kind: .note, key: "month|2026-10", deletedAt: date),
                SyncDeletion(kind: .todo, key: "C1D2E3F4-A5B6-4C7D-8E9F-0A1B2C3D4E5F", deletedAt: date),
                SyncDeletion(kind: .link, key: "D1E2F3A4-B5C6-4D7E-8F9A-0B1C2D3E4F5A", deletedAt: date),
            ],
            settings: [
                SharedSettings.showsPatterns: SyncSetting(value: .bool(true), changedAt: date),
                SharedSettings.firstWeekday: SyncSetting(value: .int(2), changedAt: date),
                NewEventCalendar.preferredKey: SyncSetting(value: .string("google:104857600123456789012|primary"), changedAt: date),
                SharedSettings.showsCellTimes: SyncSetting(value: nil, changedAt: SyncedSettings.neverChosen),
                SharedSettings.showsCompletedReminders: SyncSetting(value: .bool(false), changedAt: SyncedSettings.chosenLongAgo),
                "calendarStyles|icloud:/123456789/principal/|https://p01-caldav.icloud.com/123456789/calendars/home/": SyncSetting(value: .style(CalendarStyle(palette: .teal, hex: "#3366CC", shape: .diamond)),
                                                          changedAt: date),
            ])
        return SyncFile(device: "A1B2C3D4-0000-4000-8000-000000000001", data: snapshot)
    }

    static func fixture(_ name: String, in folder: String = "Fixtures") throws -> Data {
        let url = Bundle.module.url(forResource: name, withExtension: "json", subdirectory: folder)
        return try Data(contentsOf: #require(url))
    }

    @Test func memoBodyKeepsEveryKey() throws {
        let body = try #require(MemoText.encode(MemoText.decode(Data(Self.memoBody.utf8))))
        #expect(MemoText.encode(MemoText.decode(body)) == body)
        let json = String(decoding: body, as: UTF8.self)
        for key in ["al", "b", "c", "fa", "h", "i", "k", "kc", "ln", "m", "p", "s", "tb", "td", "tl", "tx", "u", "x"] {
            #expect(json.contains("\"\(key)\":"), "\(key) lost")
        }
    }

    @Test func writesEachPart() throws {
        for part in SyncPart.allCases {
            let written = try SyncFile(device: Self.file.device, data: part.slice(Self.file.data)).encoded()
            #expect(written == (try Self.fixture(part.rawValue, in: "Fixtures/sync-format3")), "\(part)")
        }
    }

    @Test func readsThePartsBackWhole() throws {
        var parts: [SyncSnapshot] = []
        for part in SyncPart.allCases {
            guard case .file(let file) = SyncFile.decode(try Self.fixture(part.rawValue, in: "Fixtures/sync-format3")) else {
                Issue.record("\(part) unreadable")
                return
            }
            #expect(file.format == 3 && file.device == Self.file.device)
            parts.append(file.data)
        }
        #expect(SyncSnapshot.joining(parts).sorted == Self.file.data.sorted)
    }

    @Test func readsFormatTwo() throws {
        guard case .file(let file) = SyncFile.decode(try Self.fixture("sync-format2")) else {
            Issue.record("format 2 unreadable")
            return
        }
        #expect(file.format == 2 && file.device == Self.file.device)
        #expect(file.data == Self.file.data.sorted)
    }
}

