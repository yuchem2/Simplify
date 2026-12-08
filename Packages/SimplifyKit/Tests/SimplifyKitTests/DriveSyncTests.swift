import Foundation
import SwiftData
import Testing
@testable import SimplifyKit

/// Google Drive's app folder in memory, answering what `DriveSyncStore` sends over `FakeHTTP`.
/// Contents are text, as FakeHTTP answers with strings.
final class FakeDrive: @unchecked Sendable {
    struct File {
        var id: String
        var name: String
        var data: Data
        var modified: Date
    }

    /// Touched only inside FakeHTTP's lock.
    var files: [String: File] = [:]
    var pageSize = 1000
    /// The token Drive takes; any other is answered 401.
    var token = "t"
    /// Answers given before any other, one per request (a 429, say).
    var scripted: [(Int, String)] = []
    private var count = 0
    private var clock = Date(timeIntervalSinceReferenceDate: 800_000_000)
    /// Resumable sessions opened and not yet put to, by upload id: the file's name (a new one) or id.
    private var sessions: [String: (name: String?, id: String?, length: Int)] = [:]
    private(set) lazy var http = FakeHTTP(headers: { [unowned self] request in
        if let answer = self.resumable(request) { return answer }
        let (status, body) = self.answer(request)
        return (status, body, [:])
    })

    var requests: [URLRequest] { http.requests }

    /// A file put there by someone else.
    @discardableResult
    func add(_ name: String, _ text: String, modified: Date? = nil) -> String {
        count += 1
        let id = "f\(count)"
        clock += 1
        files[id] = File(id: id, name: name, data: Data(text.utf8), modified: modified ?? clock)
        return id
    }

    func contents(_ name: String) -> [String] {
        files.values.filter { $0.name == name }.sorted { $0.modified > $1.modified }.map { String(decoding: $0.data, as: UTF8.self) }
    }

    /// A resumable upload's two steps (over 5 MB); nil for any other request.
    private func resumable(_ request: URLRequest) -> (Int, String, [String: String])? {
        guard scripted.isEmpty, request.value(forHTTPHeaderField: "Authorization") == "Bearer \(token)" else { return nil }
        let items = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)!.queryItems ?? []
        if let upload = items.first(where: { $0.name == "upload_id" })?.value {
            #expect(request.httpMethod == "PUT")
            guard let session = sessions.removeValue(forKey: upload) else { return (404, "", [:]) }
            #expect(request.httpBody?.count == session.length)
            let id = session.id ?? add(session.name!, "")
            clock += 1
            files[id]!.data = request.httpBody!
            files[id]!.modified = clock
            return (200, string(json(files[id]!)), [:])
        }
        guard items.contains(where: { $0.name == "uploadType" && $0.value == "resumable" }) else { return nil }
        #expect(request.value(forHTTPHeaderField: "X-Upload-Content-Type") == "application/octet-stream")
        let length = Int(request.value(forHTTPHeaderField: "X-Upload-Content-Length") ?? "")!
        #expect(length > DriveSyncStore.oneRequestLimit)
        let upload = UUID().uuidString
        switch request.httpMethod {
        case "POST":
            let metadata = try! JSONSerialization.jsonObject(with: request.httpBody!) as! [String: Any]
            #expect(metadata["parents"] as? [String] == ["appDataFolder"])
            sessions[upload] = (metadata["name"] as? String, nil, length)
        default:
            let id = String(request.url!.path().split(separator: "/").last!)
            guard files[id] != nil else { return (404, #"{"error":{"code":404,"errors":[{"reason":"notFound"}]}}"#, [:]) }
            sessions[upload] = (nil, id, length)
        }
        return (200, "", ["Location": "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&upload_id=\(upload)"])
    }

    private func answer(_ request: URLRequest) -> (Int, String) {
        if !scripted.isEmpty { return scripted.removeFirst() }
        guard request.value(forHTTPHeaderField: "Authorization") == "Bearer \(token)" else { return (401, "{}") }
        let url = request.url!
        let query = Dictionary(uniqueKeysWithValues: (URLComponents(url: url, resolvingAgainstBaseURL: false)!.queryItems ?? []).map { ($0.name, $0.value ?? "") })
        let path = url.path()
        switch (request.httpMethod!, path) {
        case ("GET", "/drive/v3/files"):
            #expect(query["spaces"] == "appDataFolder")
            let all = files.values.sorted { $0.id.count != $1.id.count ? $0.id.count < $1.id.count : $0.id < $1.id }
            let start = Int(query["pageToken"] ?? "0")!
            let page = all[start..<min(start + pageSize, all.count)]
            var body: [String: Any] = ["files": page.map(json)]
            if start + pageSize < all.count { body["nextPageToken"] = String(start + pageSize) }
            return (200, string(body))
        case ("POST", "/upload/drive/v3/files"):
            #expect(query["uploadType"] == "multipart")
            #expect(request.httpBody!.count <= DriveSyncStore.oneRequestLimit + 1000)
            let boundary = request.value(forHTTPHeaderField: "Content-Type")!.components(separatedBy: "boundary=")[1]
            let sections = String(decoding: request.httpBody!, as: UTF8.self).components(separatedBy: "--" + boundary)
            func content(_ section: String) -> String {
                // Less the line break before the next boundary ("\r\n" is one Character, so by bytes).
                String(decoding: section.components(separatedBy: "\r\n\r\n").dropFirst().joined(separator: "\r\n\r\n").utf8.dropLast(2), as: UTF8.self)
            }
            let metadata = try! JSONSerialization.jsonObject(with: Data(content(sections[1]).utf8)) as! [String: Any]
            #expect(metadata["parents"] as? [String] == ["appDataFolder"])
            let id = add(metadata["name"] as! String, content(sections[2]))
            return (200, string(json(files[id]!)))
        default: break
        }
        let id = String(path.split(separator: "/").last!)
        guard var file = files[id] else { return (404, #"{"error":{"code":404,"errors":[{"reason":"notFound"}]}}"#) }
        switch request.httpMethod! {
        case "PATCH":
            #expect(path.hasPrefix("/upload/") && query["uploadType"] == "media")
            #expect(request.httpBody!.count <= DriveSyncStore.oneRequestLimit)
            clock += 1
            file.data = request.httpBody!
            file.modified = clock
            files[id] = file
            return (200, string(json(file)))
        case "DELETE":
            files[id] = nil
            return (204, "")
        default:
            return query["alt"] == "media" ? (200, String(decoding: file.data, as: UTF8.self)) : (200, string(json(file)))
        }
    }

    private func json(_ file: File) -> [String: Any] {
        ["id": file.id, "name": file.name, "size": String(file.data.count), "md5Checksum": DriveSyncStore.md5(file.data),
         "modifiedTime": Date.ISO8601FormatStyle(includingFractionalSeconds: true).format(file.modified)]
    }

    private func string(_ object: Any) -> String {
        String(decoding: try! JSONSerialization.data(withJSONObject: object), as: UTF8.self)
    }

    func store() -> DriveSyncStore {
        DriveSyncStore(http: http) { [unowned self] _ in token }
    }
}

@MainActor
struct DriveSyncTests {
    let device = UUID().uuidString, other = UUID().uuidString

    private func part(_ device: String, _ part: SyncPart, _ snapshot: SyncSnapshot = SyncSnapshot()) throws -> String {
        String(decoding: try SyncFile(device: device, data: part.slice(snapshot)).encoded(), as: UTF8.self)
    }

    private func requests(_ drive: FakeDrive, _ method: String, _ query: String? = nil) -> Int {
        drive.requests.filter { request in
            request.httpMethod == method && (query.map { request.url!.query()?.contains($0) == true } ?? true)
        }.count
    }

    @Test func pagesAreListedAndNamesReadAsPaths() async throws {
        let drive = FakeDrive()
        drive.pageSize = 2
        for part in SyncPart.allCases { drive.add("Simplify Sync/\(other)/\(part.fileName)", try self.part(other, part)) }
        let waiting = UUID().uuidString
        drive.add("Simplify Sync/\(waiting)/notes.json", "{}")
        drive.add("Simplify Sync/\(device)/notes.json", "{}")
        drive.add("Simplify Sync/old.json", "{}")
        drive.add("Simplify Sync/\(other).json", "{}")
        drive.add("Simplify Sync/Attachments/\(UUID().uuidString)/a.pdf", "a")
        drive.add("다른 앱/파일.json", "{}")

        let listing = try await drive.store().list(except: device)
        #expect(requests(drive, "GET", "pageToken") == 4)
        #expect(Set(listing.folders.keys) == [other, waiting])
        #expect(listing.folders[waiting]?.count == 1)
        // A device's old file is not read beside its folder; this device's own are not listed.
        #expect(Array(listing.oldFiles.keys) == ["old"])

        let (fingerprint, readable) = DiarySync.toRead(listing)
        #expect(Set(readable.keys) == ["old", other])
        #expect(fingerprint.count == 5)
    }

    @Test func ownFilesAreMadeReplacedReadAndRemoved() async throws {
        let drive = FakeDrive()
        let store = drive.store()
        let first = try part(device, .notes), second = try part(device, .notes, SyncSnapshot(notes: [
            SyncNote(id: UUID(), scope: "day", periodKey: "2026-11-03", body: Data(), updatedAt: .now)]))
        try await store.write(Data(first.utf8), to: "\(device)/notes.json")
        #expect(drive.contents("Simplify Sync/\(device)/notes.json") == [first])
        // Written here last, so it is not brought down to check its format.
        try await store.write(Data(second.utf8), to: "\(device)/notes.json")
        #expect(drive.contents("Simplify Sync/\(device)/notes.json") == [second])
        #expect(requests(drive, "POST") == 1 && requests(drive, "PATCH") == 1 && requests(drive, "GET", "alt=media") == 0)
        #expect(try await store.read("\(device)/notes.json") == Data(second.utf8))
        #expect(try await store.read("\(device)/todos.json") == nil)

        drive.add("Simplify Sync/\(device).json", "{}")
        try await drive.store().remove("\(device).json")
        #expect(drive.contents("Simplify Sync/\(device).json").isEmpty)
    }

    /// Written by someone else since: brought down first, and left alone in a newer format.
    @Test func aNewerFormatIsNotWrittenOver() async throws {
        let drive = FakeDrive()
        let newer = #"{"format":4,"device":"X","everything":"else"}"#
        drive.add("Simplify Sync/\(device)/notes.json", newer)
        await #expect(throws: DiarySync.Failure.newerFormat) {
            try await drive.store().write(Data(try part(device, .notes).utf8), to: "\(device)/notes.json")
        }
        #expect(drive.contents("Simplify Sync/\(device)/notes.json") == [newer])

        drive.add("Simplify Sync/\(device)/todos.json", "깨진 파일")
        try await drive.store().write(Data(try part(device, .todos).utf8), to: "\(device)/todos.json")
        #expect(drive.contents("Simplify Sync/\(device)/todos.json") == [try part(device, .todos)])
        #expect(requests(drive, "GET", "alt=media") == 2)
    }

    @Test func theNewestOfOneNameIsReadAndOwnOlderOnesGo() async throws {
        let drive = FakeDrive()
        drive.add("Simplify Sync/\(other)/notes.json", "새것", modified: Date(timeIntervalSinceReferenceDate: 900_000_000))
        drive.add("Simplify Sync/\(other)/notes.json", "옛것", modified: Date(timeIntervalSinceReferenceDate: 100))
        drive.add("Simplify Sync/\(device)/notes.json", try part(device, .notes))
        drive.add("Simplify Sync/\(device)/notes.json", try part(device, .notes))
        let store = drive.store()
        #expect(try await store.read("\(other)/notes.json") == Data("새것".utf8))
        try await store.write(Data(try part(device, .notes, SyncSnapshot(deletions: [SyncDeletion(kind: .note, key: "k", deletedAt: .now)])).utf8),
                              to: "\(device)/notes.json")
        #expect(drive.contents("Simplify Sync/\(device)/notes.json").count == 1)
        // Another device's are never deleted.
        #expect(drive.contents("Simplify Sync/\(other)/notes.json").count == 2)
    }

    @Test func aFileGoneSinceTheListIsListedAgain() async throws {
        let drive = FakeDrive()
        let id = drive.add("Simplify Sync/\(device)/notes.json", try part(device, .notes))
        let store = drive.store()
        _ = try await store.list(except: device)
        drive.files[id] = nil
        try await store.write(Data(try part(device, .notes).utf8), to: "\(device)/notes.json")
        #expect(drive.contents("Simplify Sync/\(device)/notes.json") == [try part(device, .notes)])
        #expect(requests(drive, "GET", "spaces") == 2)
    }

    @Test func anExpiredTokenIsRefreshedOnceThenAsksToSignIn() async throws {
        let drive = FakeDrive()
        drive.token = "new"
        let tokens = MemoryTokenStore()
        try tokens.save(GoogleTokens(accessToken: "old", refreshToken: "r", expiresAt: .distantFuture), for: "acct")
        let oauth = GoogleOAuth(clientID: GoogleTests.clientID, http: FakeHTTP { _ in (200, #"{"access_token":"new","expires_in":3600}"#) })
        let store = DriveSyncStore(http: drive.http, session: GoogleSession(accountID: "acct", oauth: oauth, store: tokens))
        #expect(try await store.list(except: device) == SyncListing())
        #expect(tokens.load("acct")?.accessToken == "new")

        drive.token = "누구도 못 가진 토큰"
        await #expect(throws: DriveSyncError.needsReauth) { try await store.list(except: device) }
    }

    @Test func limitsAndHiccupsWaitForTheNextPass() async throws {
        let drive = FakeDrive()
        for answer in [(429, "{}"), (403, #"{"error":{"errors":[{"reason":"userRateLimitExceeded"}]}}"#),
                       (403, #"{"error":{"errors":[{"reason":"dailyLimitExceeded"}]}}"#), (503, "")] {
            drive.scripted = [answer]
            await #expect(throws: DriveSyncError.tryLater) { try await drive.store().list(except: device) }
        }
        let unplugged = FakeHTTP { _ -> (Int, String) in throw URLError(.notConnectedToInternet) }
        let offline = DriveSyncStore(http: unplugged, accessToken: { _ in "t" })
        await #expect(throws: DriveSyncError.tryLater) { try await offline.read("x.json") }
        drive.scripted = [(403, #"{"error":{"errors":[{"reason":"insufficientPermissions"}]}}"#)]
        await #expect(throws: DriveSyncError.missingPermission) { try await drive.store().list(except: device) }

        // Google's sign-in server hiccuping is no reason to sign in again.
        let tokens = MemoryTokenStore()
        try tokens.save(GoogleTokens(accessToken: "old", refreshToken: "r", expiresAt: .distantPast), for: "acct")
        let oauth = GoogleOAuth(clientID: GoogleTests.clientID, http: FakeHTTP { _ in (503, "") })
        let signingIn = DriveSyncStore(http: drive.http, session: GoogleSession(accountID: "acct", oauth: oauth, store: tokens))
        await #expect(throws: DriveSyncError.tryLater) { try await signingIn.list(except: device) }
    }

    @Test func aFullDriveSaysSo() async throws {
        let drive = FakeDrive()
        let store = drive.store()
        _ = try await store.list(except: device)
        drive.scripted = [(403, #"{"error":{"errors":[{"reason":"storageQuotaExceeded"}]}}"#)]
        await #expect(throws: DriveSyncError.storageFull) {
            try await store.write(Data(try part(device, .notes).utf8), to: "\(device)/notes.json")
        }
    }

    /// Over Drive's 5 MB for one request: made and replaced through resumable sessions.
    @Test func aLargeAttachmentGoesUpInAResumableSession() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: "drive-large-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let drive = FakeDrive()
        let mac = AttachmentStore(root: root.appending(path: "Attachments"))
        let big = Data(repeating: UInt8(ascii: "a"), count: DriveSyncStore.oneRequestLimit + 1)
        let a = try mac.add(data: big, name: "큰 파일.pdf")
        let store = drive.store()
        try await store.upload(a, from: mac.url(for: a))
        #expect(drive.contents(DriveSyncStore.attachmentName(a)) == [String(decoding: big, as: UTF8.self)])

        let other = root.appending(path: "other.pdf")
        let bigger = Data(repeating: UInt8(ascii: "b"), count: DriveSyncStore.oneRequestLimit + 2)
        try bigger.write(to: other)
        try await store.upload(a, from: other)
        #expect(drive.contents(DriveSyncStore.attachmentName(a)) == [String(decoding: bigger, as: UTF8.self)])
        #expect(requests(drive, "POST", "uploadType=resumable") == 1 && requests(drive, "PATCH", "uploadType=resumable") == 1)
        #expect(requests(drive, "PUT") == 2 && requests(drive, "POST", "uploadType=multipart") == 0)
    }

    /// The app moved to another store while a pass read: nothing is taken in, remembered or written.
    @Test func aRetiredEngineLeavesTheStateToTheNextOne() async throws {
        let drive = FakeDrive()
        let storeA = try SimplifyStore.makeContainer(inMemory: true), storeB = try SimplifyStore.makeContainer(inMemory: true)
        let defaultsB = WidgetStoreTests().defaults()
        let a = DiarySync(store: drive.store(), container: storeA, defaults: WidgetStoreTests().defaults())
        let b = DiarySync(store: drive.store(), container: storeB, defaults: defaultsB)
        let day = Period(containing: PeriodTests.date(2026, 11, 3, in: PeriodTests.calendar()), scope: .day, calendar: PeriodTests.calendar())
        try Memos.save(AttributedString("A에서 쓴 메모"), for: day, in: storeA.mainContext)
        try await a.sync()

        var took = false
        #expect(try await b.sync(prepare: { b.retire(); return true }, took: { _ in took = true }) == nil)
        #expect(!took)
        #expect(try Memos.note(for: day, in: ModelContext(storeB)) == nil)
        for key in [DiarySync.historyKey, DiarySync.takenKey, DiarySync.lastSyncedKey] { #expect(defaultsB.object(forKey: key) == nil) }
        try await b.push()
        #expect(drive.contents("Simplify Sync/\(b.deviceID)/notes.json").isEmpty)
    }

    // MARK: Two devices, one app folder

    @Test func twoDevicesTradeThroughDrive() async throws {
        let drive = FakeDrive()
        let storeA = try SimplifyStore.makeContainer(inMemory: true), storeB = try SimplifyStore.makeContainer(inMemory: true)
        let defaultsA = WidgetStoreTests().defaults(), defaultsB = WidgetStoreTests().defaults()
        let a = DiarySync(store: drive.store(), container: storeA, defaults: defaultsA)
        let b = DiarySync(store: drive.store(), container: storeB, defaults: defaultsB)
        let day = Period(containing: PeriodTests.date(2026, 11, 3, in: PeriodTests.calendar()), scope: .day, calendar: PeriodTests.calendar())

        try Memos.save(AttributedString("A에서 쓴 메모"), for: day, in: storeA.mainContext)
        let item = try #require(try Todos.add("A의 할 일", to: day, in: storeA.mainContext))
        SyncedSettings.set(.int(2), forKey: SharedSettings.firstWeekday, in: defaultsA)
        try await a.sync()
        #expect(SyncPart.allCases.allSatisfy { !drive.contents("Simplify Sync/\(a.deviceID)/\($0.fileName)").isEmpty })

        try await b.sync()
        let contextB = ModelContext(storeB)
        #expect(String(try Memos.text(for: day, in: contextB).characters) == "A에서 쓴 메모")
        #expect(try Todos.entries(for: day, in: contextB).map(\.title) == ["A의 할 일"])
        #expect(SharedSettings.firstWeekday(in: defaultsB) == 2)

        try Todos.setDone(item.id, true, in: contextB)
        try Memos.save(AttributedString(), for: day, in: contextB)
        try await b.sync()
        try await a.sync()
        let contextA = ModelContext(storeA)
        #expect(try Todos.item(item.id, in: contextA)?.isDone == true)
        #expect(try Memos.note(for: day, in: contextA) == nil)
        // Nothing changed on Drive: the parts are not read again.
        let reads = requests(drive, "GET", "alt=media")
        #expect(try await a.sync() == SyncRecords.Applied())
        #expect(requests(drive, "GET", "alt=media") == reads)
    }

    @Test func anAttachmentTravelsAndIsClearedThroughDrive() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: "drive-attach-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let drive = FakeDrive()
        let mac = AttachmentStore(root: root.appending(path: "mac/Attachments")), pad = AttachmentStore(root: root.appending(path: "pad/Attachments"))
        let macDrive = drive.store(), padDrive = drive.store()
        let a = try mac.add(data: Data("견적".utf8), name: "견적서.pdf")

        _ = try await AttachmentSync.pass(store: mac, remote: macDrive, referenced: [a.id: a])
        #expect(drive.contents("Simplify Sync/Attachments/\(a.id)/견적서.pdf") == ["견적"])
        let report = try await AttachmentSync.pass(store: pad, remote: padDrive, referenced: [a.id: a])
        #expect(report.changed == [a.id] && (try? Data(contentsOf: pad.url(for: a))) == Data("견적".utf8))

        #expect(mac.sweep(referenced: [], launch: "next", now: .now).isEmpty)
        #expect(mac.sweep(referenced: [], launch: "later", now: .now) == [a.id])
        _ = try await AttachmentSync.pass(store: mac, remote: macDrive, referenced: [:])
        #expect(drive.contents("Simplify Sync/Attachments/\(a.id)/견적서.pdf").isEmpty)
        #expect(drive.contents("Simplify Sync/Attachments/\(a.id).deleted") == [""])
        _ = try await AttachmentSync.pass(store: pad, remote: padDrive, referenced: [:])
        #expect(!pad.exists(a) && pad.marks() == [a.id])

        // Used again: the marks are taken back.
        _ = try await AttachmentSync.pass(store: pad, remote: padDrive, referenced: [a.id: a])
        #expect(drive.contents("Simplify Sync/Attachments/\(a.id).deleted").isEmpty && pad.marks().isEmpty)
    }

    /// The folder through the same seam: the async pass matches the folder's own.
    @Test func aFolderStoreTradesAttachmentsToo() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: "folder-attach-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let remote = FolderSyncStore(folder: root.appending(path: "Simplify Sync"))
        let mac = AttachmentStore(root: root.appending(path: "mac/Attachments")), pad = AttachmentStore(root: root.appending(path: "pad/Attachments"))
        let a = try mac.add(data: Data("견적".utf8), name: "견적서.pdf")
        _ = try await AttachmentSync.pass(store: mac, remote: remote, referenced: [a.id: a])
        let report = try await AttachmentSync.pass(store: pad, remote: remote, referenced: [a.id: a])
        #expect(report.changed == [a.id] && pad.exists(a))
        _ = try await AttachmentSync.pass(store: pad, remote: remote, referenced: [:])
        #expect(try await remote.attachments().marks.isEmpty)
        pad.clear(a.id)
        _ = try await AttachmentSync.pass(store: pad, remote: remote, referenced: [:])
        #expect(try await remote.attachments() == ([], [], [a.id]))
    }
}
