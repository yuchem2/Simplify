import Foundation

/// The sync store as a folder the person picked, normally in iCloud Drive (stage 9; a free
/// developer account has no CloudKit): `Simplify Sync/` itself. Reads and writes go through a file
/// coordinator so iCloud Drive sees each change whole, and files it has not brought down yet are
/// asked for. Its watch (`startWatching`) is how a pass learns of another device's file arriving.
public final class FolderSyncStore: SyncStore, @unchecked Sendable {
    /// `Simplify Sync`.
    public let folder: URL
    private let lock = NSLock()
    /// While watching: the file presenter the coordinated reads and writes name, so the watch is
    /// not told of this device's own writes.
    private var watcher: SyncFolderWatcher?

    public init(folder: URL) {
        self.folder = folder
    }

    init(folder: URL, presenter: SyncFolderWatcher?) {
        self.folder = folder
        watcher = presenter
    }

    private var presenter: SyncFolderWatcher? { lock.withLock { watcher } }
    private var attachmentsFolder: URL { folder.appending(path: AttachmentStore.folderName, directoryHint: .isDirectory) }

    // MARK: Watching

    /// Calls `onChange` when something in the folder changes: another device's file arriving
    /// through iCloud Drive, or a file or device folder put there by hand.
    func startWatching(_ onChange: @escaping @Sendable () -> Void) {
        stopWatching()
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let watcher = SyncFolderWatcher(folder: folder, onChange: onChange)
        watcher.start()
        lock.withLock { self.watcher = watcher }
    }

    func stopWatching() {
        let watcher = lock.withLock {
            defer { self.watcher = nil }
            return self.watcher
        }
        watcher?.stop()
    }

    // MARK: SyncStore

    public func list(except own: String) async throws -> SyncListing { try listNow(except: own) }
    public func read(_ path: String) async throws -> Data? { readNow(path) }
    public func write(_ data: Data, to path: String) async throws { try writeNow(data, to: path) }
    public func remove(_ path: String) async throws { removeNow(path) }
    public func attachments() async throws -> (ids: Set<String>, downloaded: Set<String>, marks: Set<String>) { try attachmentsNow() }
    public func upload(_ ref: MemoAttachments.Ref, from file: URL) async throws { try uploadNow(ref, from: file) }
    public func download(_ ref: MemoAttachments.Ref, to file: URL) async throws -> Bool { try downloadNow(ref, to: file) }
    public func removeAttachment(_ id: String) async throws { removeAttachmentNow(id) }
    public func mark(_ id: String) async throws { AttachmentStore(root: attachmentsFolder).mark(id) }
    public func unmark(_ id: String) async throws { AttachmentStore(root: attachmentsFolder).unmark(id) }

    // MARK: Without waiting
    // The same, on the calling thread: `DiarySync.pushNow` as the app quits, and the folder's own
    // attachment pass (`AttachmentSync.pass(store:syncFolder:…)`).

    func listNow(except own: String) throws -> SyncListing {
        let fm = FileManager.default
        try fm.createDirectory(at: folder, withIntermediateDirectories: true)
        var folders: Set<String> = [], oldFiles: Set<String> = []
        for name in try fm.contentsOfDirectory(atPath: folder.path) {
            // An older iCloud Drive leaves `.<name>.icloud` in place of a file not downloaded.
            if name.hasPrefix(".") {
                if name.hasSuffix(".json.icloud") { oldFiles.insert(String(name.dropFirst().dropLast(".json.icloud".count))) }
            } else if name.hasSuffix(".json") {
                oldFiles.insert(String(name.dropLast(".json".count)))
            } else if UUID(uuidString: name) != nil {
                folders.insert(name)
            }
        }
        folders.remove(own)
        oldFiles.remove(own)
        oldFiles.subtract(folders)

        var listing = SyncListing()
        for device in oldFiles {
            listing.oldFiles[device] = presence(of: folder.appending(path: device + ".json"))
        }
        for device in folders {
            var parts: [SyncPart: SyncPresence] = [:]
            for part in SyncPart.allCases {
                parts[part] = presence(of: folder.appending(path: device, directoryHint: .isDirectory).appending(path: part.fileName))
            }
            listing.folders[device] = parts
        }
        return listing
    }

    /// Whether a file is here to read (nil: not there at all); one iCloud Drive has not brought
    /// down yet is asked for.
    private func presence(of url: URL) -> SyncPresence? {
        let fm = FileManager.default
        let placeholder = url.deletingLastPathComponent().appending(path: "." + url.lastPathComponent + ".icloud")
        if fm.fileExists(atPath: placeholder.path) {
            try? fm.startDownloadingUbiquitousItem(at: url)
            return .coming
        }
        guard fm.fileExists(atPath: url.path) else { return nil }
        let values = try? url.resourceValues(forKeys: [.contentModificationDateKey, .ubiquitousItemDownloadingStatusKey])
        if values?.ubiquitousItemDownloadingStatus == .notDownloaded {
            try? fm.startDownloadingUbiquitousItem(at: url)
            return .coming
        }
        return .here(modified: values?.contentModificationDate ?? .distantPast)
    }

    func readNow(_ path: String) -> Data? {
        var data: Data?
        var error: NSError?
        NSFileCoordinator(filePresenter: presenter).coordinate(readingItemAt: folder.appending(path: path), options: [], error: &error) {
            data = try? Data(contentsOf: $0)
        }
        return data
    }

    /// Replaces the file in one step, unless it holds a format this version does not know.
    func writeNow(_ data: Data, to path: String) throws {
        let url = folder.appending(path: path)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        var coordination: NSError?
        var failure: (any Error)?
        NSFileCoordinator(filePresenter: presenter).coordinate(writingItemAt: url, options: .forReplacing, error: &coordination) { url in
            if let old = try? Data(contentsOf: url), case .unknownFormat = SyncFile.decode(old) {
                failure = DiarySync.Failure.newerFormat
                return
            }
            do { try data.write(to: url, options: .atomic) } catch { failure = error }
        }
        if let error = coordination ?? failure { throw error }
    }

    func removeNow(_ path: String) {
        let url = folder.appending(path: path)
        guard FileManager.default.fileExists(atPath: url.path) else { return }
        var error: NSError?
        NSFileCoordinator(filePresenter: presenter).coordinate(writingItemAt: url, options: .forDeleting, error: &error) {
            try? FileManager.default.removeItem(at: $0)
        }
    }

    func attachmentsNow() throws -> (ids: Set<String>, downloaded: Set<String>, marks: Set<String>) {
        try FileManager.default.createDirectory(at: attachmentsFolder, withIntermediateDirectories: true)
        return AttachmentStore.list(attachmentsFolder)
    }

    func uploadNow(_ ref: MemoAttachments.Ref, from file: URL) throws {
        try AttachmentSync.copy(file, to: AttachmentStore(root: attachmentsFolder).url(for: ref))
    }

    /// Copied when iCloud Drive has it here in full; otherwise asked for, and the folder watch
    /// brings the next pass when it is down.
    func downloadNow(_ ref: MemoAttachments.Ref, to file: URL) throws -> Bool {
        let source = AttachmentStore(root: attachmentsFolder).url(for: ref)
        let status = (try? source.resourceValues(forKeys: [.ubiquitousItemDownloadingStatusKey]))?.ubiquitousItemDownloadingStatus
        guard FileManager.default.fileExists(atPath: source.path), status == nil || status == .current || status == .downloaded else {
            try? FileManager.default.startDownloadingUbiquitousItem(at: source)
            return false
        }
        try AttachmentSync.copy(source, to: file)
        return true
    }

    func removeAttachmentNow(_ id: String) {
        AttachmentSync.coordinatedRemove(attachmentsFolder.appending(path: id, directoryHint: .isDirectory))
    }
}

/// Reports changes in the sync folder: as a file presenter, which iCloud Drive tells when it
/// brings down another device's file, and by watching the folder itself, which also catches a file
/// or device folder moved into it by hand.
public final class SyncFolderWatcher: NSObject, NSFilePresenter, @unchecked Sendable {
    public let presentedItemURL: URL?
    public let presentedItemOperationQueue = OperationQueue()
    private let onChange: @Sendable () -> Void
    private var source: (any DispatchSourceFileSystemObject)?

    init(folder: URL, onChange: @escaping @Sendable () -> Void) {
        presentedItemURL = folder
        self.onChange = onChange
        presentedItemOperationQueue.maxConcurrentOperationCount = 1
    }

    func start() {
        NSFileCoordinator.addFilePresenter(self)
        guard let path = presentedItemURL?.path else { return }
        let descriptor = open(path, O_EVTONLY)
        guard descriptor >= 0 else { return }
        let source = DispatchSource.makeFileSystemObjectSource(fileDescriptor: descriptor, eventMask: [.write, .rename, .delete], queue: .global())
        let onChange = onChange
        source.setEventHandler { onChange() }
        source.setCancelHandler { close(descriptor) }
        source.resume()
        self.source = source
    }

    func stop() {
        NSFileCoordinator.removeFilePresenter(self)
        source?.cancel()
        source = nil
    }

    public func presentedItemDidChange() { onChange() }
    public func presentedSubitemDidChange(at url: URL) { onChange() }
    public func presentedSubitemDidAppear(at url: URL) { onChange() }
}
