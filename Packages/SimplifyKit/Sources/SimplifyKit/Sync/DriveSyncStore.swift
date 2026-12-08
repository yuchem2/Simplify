import CryptoKit
import Foundation

/// Why a pass through Google Drive stopped.
public enum DriveSyncError: Error, Equatable, Sendable {
    /// Google no longer takes the sign-in: the account has to be connected again.
    case needsReauth
    /// Signed in, but the app-folder permission (`drive.appdata`) was left unchecked.
    case missingPermission
    /// Rate limited, a server hiccup or no network: nothing was taken in, the next pass tries again.
    case tryLater
    /// The account's Google Drive is full: nothing more can be written until room is made.
    case storageFull
    /// Any other answer Drive gave; `reason` is its machine-readable one.
    case http(status: Int, reason: String?)
    case invalidResponse
}

/// The sync store in Google Drive's hidden app folder (appDataFolder, scope `drive.appdata`), for
/// devices that share no iCloud Drive folder. It holds no folders: each file's name is its path in
/// the folder layout, `Simplify Sync/<device>/notes.json`, so the files and the rules are the same
/// as in a folder (docs/SYNC_FORMAT.md). Changes are found by listing, the files' modified times
/// being the fingerprint; there is nothing to watch, so the apps ask again now and then.
///
/// Drive lets two files have one name (two devices making it at once, a lost answer retried). The
/// newest is the one read; when this device writes its own file it deletes the older ones. Other
/// devices' are never deleted, and two attachments or marks of one name hold the same thing.
///
/// One pass at a time is assumed: two `put`s of one name at once could each make a file. The
/// apps run their passes one after another (`isBusy`).
public actor DriveSyncStore: SyncStore {
    public static let scope = "https://www.googleapis.com/auth/drive.appdata"
    /// Hands out an access token; true asks for a fresh one, the last having been refused.
    public typealias AccessToken = @Sendable (_ forceRefresh: Bool) async throws -> String

    let http: HTTPTransport
    let accessToken: AccessToken
    /// The files by name as last listed (and changed since by this device), newest first.
    private var files: [String: [DriveFile]]?
    /// By file id, the MD5 of what this device last wrote there: its own file is only brought down
    /// to check its format when someone else wrote it since.
    private var written: [String: String] = [:]

    public init(http: HTTPTransport = URLSessionTransport(), accessToken: @escaping AccessToken) {
        self.http = http
        self.accessToken = accessToken
    }

    public init(http: HTTPTransport = URLSessionTransport(), session: GoogleSession) {
        self.init(http: http) { try await session.accessToken(forceRefresh: $0) }
    }

    static let root = "Simplify Sync/"
    static let attachments = root + AttachmentStore.folderName + "/"
    private static let api = "https://www.googleapis.com/drive/v3/files"
    private static let uploadAPI = "https://www.googleapis.com/upload/drive/v3/files"
    private static let fileFields = "id,name,modifiedTime,size,md5Checksum"
    /// Drive takes up to 5 MB in one request (multipart, media); more goes in a resumable session.
    static let oneRequestLimit = 5 * 1024 * 1024

    struct DriveFile: Decodable, Sendable {
        var id: String
        var name: String
        var modifiedTime: String?
        /// Bytes, as a string (int64).
        var size: String?
        var md5Checksum: String?

        var modified: Date {
            guard let modifiedTime else { return .distantPast }
            return (try? Date.ISO8601FormatStyle(includingFractionalSeconds: true).parse(modifiedTime))
                ?? (try? Date.ISO8601FormatStyle().parse(modifiedTime))
                ?? .distantPast
        }
    }

    // MARK: SyncStore

    public func list(except own: String) async throws -> SyncListing {
        var listing = SyncListing()
        for (name, versions) in try await listAll() {
            guard name.hasPrefix(Self.root), let newest = versions.first else { continue }
            let path = name.dropFirst(Self.root.count).split(separator: "/", omittingEmptySubsequences: false).map(String.init)
            if path.count == 1, path[0].hasSuffix(".json") {
                listing.oldFiles[String(path[0].dropLast(".json".count))] = .here(modified: newest.modified)
            } else if path.count == 2, UUID(uuidString: path[0]) != nil {
                // Any file under a device id is its folder, as in a folder store.
                var parts = listing.folders[path[0]] ?? [:]
                if let part = SyncPart.allCases.first(where: { $0.fileName == path[1] }) { parts[part] = .here(modified: newest.modified) }
                listing.folders[path[0]] = parts
            }
        }
        listing.folders[own] = nil
        listing.oldFiles[own] = nil
        for device in listing.folders.keys { listing.oldFiles[device] = nil }
        return listing
    }

    public func read(_ path: String) async throws -> Data? {
        let name = Self.root + path
        for _ in 0..<2 {
            guard let file = try await newest(name) else { return nil }
            if let data = try await download(file) { return data }
            // Gone since the list: list again, once.
            _ = try await listAll()
        }
        return nil
    }

    public func write(_ data: Data, to path: String) async throws {
        try await put(Self.root + path, data, own: true)
    }

    public func remove(_ path: String) async throws {
        try await deleteAll(named: Self.root + path)
    }

    public func attachments() async throws -> (ids: Set<String>, downloaded: Set<String>, marks: Set<String>) {
        var ids: Set<String> = [], marks: Set<String> = []
        for name in try await listAll().keys where name.hasPrefix(Self.attachments) {
            let rest = name.dropFirst(Self.attachments.count)
            let path = rest.split(separator: "/", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
            if path.count == 1, rest.hasSuffix(AttachmentStore.deletedSuffix) {
                let id = String(rest.dropLast(AttachmentStore.deletedSuffix.count))
                if UUID(uuidString: id) != nil { marks.insert(id) }
            } else if path.count == 2, UUID(uuidString: path[0]) != nil, !path[1].isEmpty, !path[1].hasPrefix(".") {
                ids.insert(path[0])
            }
        }
        // Nothing is ever only half here: what is listed can be brought down.
        return (ids, ids, marks)
    }

    public func upload(_ ref: MemoAttachments.Ref, from file: URL) async throws {
        let size = (try? FileManager.default.attributesOfItem(atPath: file.path)[.size] as? NSNumber)?.int64Value ?? 0
        guard size <= MemoAttachments.limit else { throw AttachmentStore.Failure.tooLarge }
        // shortcut: the file is mapped, not copied, and goes up in one go (a resumable session over
        // 5 MB); a dropped connection starts it over on the next pass rather than resuming.
        let data = try Data(contentsOf: file, options: .mappedIfSafe)
        try await put(Self.attachmentName(ref), data, own: false)
    }

    public func download(_ ref: MemoAttachments.Ref, to file: URL) async throws -> Bool {
        guard let remote = try await newest(Self.attachmentName(ref)) else { return false }
        if let size = remote.size.flatMap(Int64.init), size > MemoAttachments.limit { throw AttachmentStore.Failure.tooLarge }
        guard let data = try await download(remote) else { return false }
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: file, options: .atomic)
        return true
    }

    public func removeAttachment(_ id: String) async throws {
        let folder = Self.attachments + id + "/"
        if files == nil { _ = try await listAll() }
        for name in (files ?? [:]).keys where name.hasPrefix(folder) { try await deleteAll(named: name) }
    }

    public func mark(_ id: String) async throws {
        let name = Self.attachments + id + AttachmentStore.deletedSuffix
        guard try await newest(name) == nil else { return }
        _ = try await create(name, Data())
    }

    public func unmark(_ id: String) async throws {
        try await deleteAll(named: Self.attachments + id + AttachmentStore.deletedSuffix)
    }

    static func attachmentName(_ ref: MemoAttachments.Ref) -> String {
        attachments + ref.id + "/" + ref.name
    }

    // MARK: Files

    /// Every file in the app folder, by name, newest first; kept for the writes that follow.
    @discardableResult
    private func listAll() async throws -> [String: [DriveFile]] {
        var all: [DriveFile] = []
        var pageToken: String?
        repeat {
            var query = ["spaces": "appDataFolder", "fields": "nextPageToken,files(\(Self.fileFields))", "pageSize": "1000"]
            query["pageToken"] = pageToken
            let (data, status) = try await send(request("GET", Self.api, query))
            guard status == 200 else { throw Self.failure(status, data) }
            let page: Page = try Self.decode(data)
            all += page.files ?? []
            pageToken = page.nextPageToken
        } while pageToken != nil
        let byName = Dictionary(grouping: all, by: \.name).mapValues {
            $0.sorted { ($0.modified, $0.id) > ($1.modified, $1.id) }
        }
        files = byName
        return byName
    }

    private struct Page: Decodable {
        var files: [DriveFile]?
        var nextPageToken: String?
    }

    /// The newest file named `name`, listing first when nothing is known yet.
    private func newest(_ name: String) async throws -> DriveFile? {
        if files == nil { try await listAll() }
        return files?[name]?.first
    }

    /// Replaces the newest file named `name`, or makes it. `own`: one of this device's parts, kept
    /// from being written over in a newer format, and the only one with its duplicates deleted.
    private func put(_ name: String, _ data: Data, own: Bool) async throws {
        for _ in 0..<2 {
            guard let file = try await newest(name) else { break }
            if own {
                switch try await isNewerFormat(file) {
                case true?: throw DiarySync.Failure.newerFormat
                case nil:
                    try await listAll()
                    continue
                case false?: break
                }
            }
            guard let updated = try await update(file, data) else {
                // Gone since the list: list again, once.
                try await listAll()
                continue
            }
            if own {
                for older in files?[name]?.dropFirst() ?? [] { try await delete(older) }
            }
            let others = files?[name]?.dropFirst() ?? []
            files?[name] = [updated] + others
            return
        }
        _ = try await create(name, data)
    }

    /// Whether this device's file holds a format this version does not know (nil: gone). Its
    /// content is only brought down when someone else wrote it since this device did.
    private func isNewerFormat(_ file: DriveFile) async throws -> Bool? {
        let (data, status) = try await send(request("GET", "\(Self.api)/\(file.id)", ["fields": "id,name,md5Checksum"]))
        if status == 404 { return nil }
        guard status == 200 else { throw Self.failure(status, data) }
        let current: DriveFile = try Self.decode(data)
        if let mine = written[file.id], mine == current.md5Checksum { return false }
        guard let old = try await download(file) else { return nil }
        if case .unknownFormat = SyncFile.decode(old) { return true }
        return false
    }

    /// The file's bytes; nil when it is gone.
    private func download(_ file: DriveFile) async throws -> Data? {
        let (data, status) = try await send(request("GET", "\(Self.api)/\(file.id)", ["alt": "media"]))
        if status == 404 { return nil }
        guard status == 200 else { throw Self.failure(status, data) }
        return data
    }

    private func create(_ name: String, _ data: Data) async throws -> DriveFile {
        let metadata = try JSONSerialization.data(withJSONObject: ["name": name, "parents": ["appDataFolder"]], options: [.sortedKeys])
        let (answer, status): (Data, Int)
        if data.count > Self.oneRequestLimit {
            (answer, status) = try await resumable("POST", Self.uploadAPI, metadata: metadata, data)
        } else {
            let boundary = "simplify-\(UUID().uuidString)"
            var body = Data("--\(boundary)\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n".utf8)
            body += metadata
            body += Data("\r\n--\(boundary)\r\nContent-Type: application/octet-stream\r\n\r\n".utf8)
            body += data
            body += Data("\r\n--\(boundary)--\r\n".utf8)
            (answer, status) = try await send(request("POST", Self.uploadAPI, ["uploadType": "multipart", "fields": Self.fileFields],
                                                      body: body, type: "multipart/related; boundary=\(boundary)"))
        }
        guard status == 200 || status == 201 else { throw Self.failure(status, answer) }
        let file: DriveFile = try Self.decode(answer)
        written[file.id] = Self.md5(data)
        files?[name, default: []].insert(file, at: 0)
        return file
    }

    /// Nil when the file is gone.
    private func update(_ file: DriveFile, _ data: Data) async throws -> DriveFile? {
        let url = "\(Self.uploadAPI)/\(file.id)"
        let (answer, status) = try await data.count > Self.oneRequestLimit
            ? resumable("PATCH", url, metadata: nil, data)
            : send(request("PATCH", url, ["uploadType": "media", "fields": Self.fileFields], body: data, type: "application/octet-stream"))
        if status == 404 { return nil }
        guard status == 200 || status == 201 else { throw Self.failure(status, answer) }
        let updated: DriveFile = try Self.decode(answer)
        written[updated.id] = Self.md5(data)
        return updated
    }

    /// A file over 5 MB in a resumable session, all at once: opened with `method` on `url` (with
    /// the metadata when making a file), then the bytes put to the session it answers with. The
    /// answer is the put's, or the opening's when that was refused (404: the file is gone).
    private func resumable(_ method: String, _ url: String, metadata: Data?, _ data: Data) async throws -> (Data, Int) {
        var open = request(method, url, ["uploadType": "resumable", "fields": Self.fileFields], body: metadata,
                           type: metadata == nil ? nil : "application/json; charset=UTF-8")
        open.setValue("application/octet-stream", forHTTPHeaderField: "X-Upload-Content-Type")
        open.setValue(String(data.count), forHTTPHeaderField: "X-Upload-Content-Length")
        let (answer, opened) = try await exchange(open)
        guard opened.statusCode == 200 else { return (answer, opened.statusCode) }
        guard let location = opened.value(forHTTPHeaderField: "Location"), let session = URL(string: location) else {
            throw DriveSyncError.invalidResponse
        }
        var put = URLRequest(url: session)
        put.httpMethod = "PUT"
        put.timeoutInterval = 60
        put.httpBody = data
        put.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        let (done, response) = try await exchange(put)
        return (done, response.statusCode)
    }

    private func deleteAll(named name: String) async throws {
        if files == nil { try await listAll() }
        for file in files?[name] ?? [] { try await delete(file) }
    }

    /// A file already gone counts as deleted.
    private func delete(_ file: DriveFile) async throws {
        let (data, status) = try await send(request("DELETE", "\(Self.api)/\(file.id)"))
        guard [200, 204, 404].contains(status) else { throw Self.failure(status, data) }
        files?[file.name]?.removeAll { $0.id == file.id }
        if files?[file.name]?.isEmpty == true { files?[file.name] = nil }
        written[file.id] = nil
    }

    // MARK: Requests

    private func request(_ method: String, _ url: String, _ query: [String: String] = [:], body: Data? = nil, type: String? = nil) -> URLRequest {
        var components = URLComponents(string: url)!
        components.queryItems = query.isEmpty ? nil : query.sorted { $0.key < $1.key }.map { URLQueryItem(name: $0.key, value: $0.value) }
        var request = URLRequest(url: components.url!)
        request.httpMethod = method
        request.timeoutInterval = 60
        request.httpBody = body
        if let type { request.setValue(type, forHTTPHeaderField: "Content-Type") }
        return request
    }

    /// Sends one request, refreshing the token once on 401. Rate limits, server hiccups and a lost
    /// network end the pass at once (`tryLater`) rather than waiting: the next pass comes soon
    /// enough, and nothing half read is taken in. Any other answer comes back for the caller.
    private func send(_ request: URLRequest) async throws -> (Data, Int) {
        let (data, response) = try await exchange(request)
        return (data, response.statusCode)
    }

    /// `send` with the answer's headers.
    private func exchange(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        var request = request
        var refresh = false
        while true {
            do {
                request.setValue("Bearer \(try await accessToken(refresh))", forHTTPHeaderField: "Authorization")
            } catch CalendarSyncError.needsReauth {
                throw DriveSyncError.needsReauth
            } catch CalendarSyncError.offline {
                throw DriveSyncError.tryLater
            } catch CalendarSyncError.http(let status, _) where status >= 500 {
                // Google's sign-in server hiccuped.
                throw DriveSyncError.tryLater
            }
            let (data, response): (Data, HTTPURLResponse)
            do {
                (data, response) = try await http.send(request)
            } catch is URLError {
                throw DriveSyncError.tryLater
            }
            switch response.statusCode {
            case 401 where !refresh:
                refresh = true
            case 401:
                throw DriveSyncError.needsReauth
            case 403 where GoogleCalendarAPI.isRateLimit(data) || GoogleCalendarAPI.reason(data) == "dailyLimitExceeded", 429, 500...599:
                throw DriveSyncError.tryLater
            default:
                return (data, response)
            }
        }
    }

    static func failure(_ status: Int, _ data: Data) -> DriveSyncError {
        let reason = GoogleCalendarAPI.reason(data)
        if status == 403, ["insufficientPermissions", "ACCESS_TOKEN_SCOPE_INSUFFICIENT"].contains(reason ?? "") { return .missingPermission }
        if status == 403, reason == "storageQuotaExceeded" { return .storageFull }
        return .http(status: status, reason: reason)
    }

    private static func decode<T: Decodable>(_ data: Data) throws -> T {
        do { return try JSONDecoder().decode(T.self, from: data) } catch { throw DriveSyncError.invalidResponse }
    }

    /// Lowercase hex, as Drive's `md5Checksum`.
    static func md5(_ data: Data) -> String {
        Insecure.MD5.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }
}
