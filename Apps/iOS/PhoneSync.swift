import Foundation
import Observation
import OSLog
import SimplifyKit
import UIKit

/// 설정 › 메모·할 일 동기화 on the phone: the same `DiarySync` (format 3) as the Mac's `DeviceSync`,
/// through an iCloud Drive folder picked with the document picker and kept as a security-scoped
/// bookmark. Attached files go through the same folder's `Attachments` (`AttachmentSync`), in the
/// Mac's order.
@MainActor
@Observable
final class PhoneSync {
    enum Problem: Equatable {
        case folderLost
        case iCloudOff
        case outsideICloud
        case failed

        var message: String {
            switch self {
            case .folderLost: "고른 폴더를 열 수 없어요. 폴더를 다시 골라 주세요."
            case .iCloudOff: "iCloud Drive가 꺼져 있어요. 설정 앱에서 켜 주세요."
            case .outsideICloud: "iCloud Drive 밖의 폴더라 다른 기기와 맞출 수 없어요."
            case .failed: "맞추지 못했어요. 다음에 다시 해 볼게요."
            }
        }
    }

    private(set) var folderName: String?
    private(set) var isSyncing = false
    private(set) var lastSyncedAt: Date?
    private(set) var problem: Problem?
    var isOn: Bool { folderName != nil }

    @ObservationIgnored private var engine: DiarySync?
    @ObservationIgnored private var folder: URL?
    @ObservationIgnored private let memos: PhoneMemos
    @ObservationIgnored private let isEnabled: Bool
    @ObservationIgnored private let model: PhoneModel
    @ObservationIgnored private let calendars: CalendarController
    @ObservationIgnored private var pushTask: Task<Void, Never>?
    @ObservationIgnored private var pullTask: Task<Void, Never>?
    @ObservationIgnored private var isBusy = false
    @ObservationIgnored private var waitingPull = false
    @ObservationIgnored private var waitingPush = false
    @ObservationIgnored private var observer: NSObjectProtocol?
    /// The launch's sweep of unused attachments waits for the first pull, so a memo another
    /// device changed meanwhile counts.
    @ObservationIgnored private var sweepsAfterPull = false

    /// The Mac's keys, in this phone's own App Group.
    static let bookmarkKey = "syncFolderBookmark"
    static let folderNameKey = "syncFolderName"
    private static let log = Logger(subsystem: "dev.yoom.simplify", category: "device-sync")
    private var defaults: UserDefaults { SharedSettings.defaults }

    /// `isEnabled` false (sample runs) leaves syncing off: no saved folder is opened.
    init(memos: PhoneMemos, model: PhoneModel, calendars: CalendarController, isEnabled: Bool = true) {
        self.memos = memos
        self.isEnabled = isEnabled
        self.model = model
        self.calendars = calendars
        // A store that would not open is never synced, so an empty one cannot go over the others.
        guard memos.isSaved, isEnabled else { return }
        memos.onLocalChange = { [weak self] in self?.localChanged() }
        observer = NotificationCenter.default.addObserver(forName: SyncedSettings.didChange, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.localChanged() }
        }
        lastSyncedAt = DiarySync.lastSyncedAt(in: defaults)
        folderName = defaults.string(forKey: Self.folderNameKey)
        openSavedFolder()
        // Attachments an earlier run left unused: cleared now, or after the first pull when syncing.
        if engine == nil { memos.sweepAttachments() } else { sweepsAfterPull = true }
    }

    // MARK: The folder

    /// The document picker's answer: the folder to sync through.
    func use(_ url: URL) {
        guard memos.isSaved, isEnabled else { return }
        guard url.startAccessingSecurityScopedResource() else {
            problem = .folderLost
            return
        }
        // iOS keeps no app-scope bookmarks; a plain one carries the picker's grant across launches.
        guard let bookmark = try? url.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil) else {
            url.stopAccessingSecurityScopedResource()
            problem = .folderLost
            return
        }
        if engine != nil || defaults.data(forKey: Self.bookmarkKey) != nil { disconnect() }
        defaults.set(bookmark, forKey: Self.bookmarkKey)
        folderName = Self.name(of: url)
        defaults.set(folderName, forKey: Self.folderNameKey)
        open(url)
    }

    /// 끄기: this phone stops syncing; the folder and every device's files stay as they are.
    func disconnect() {
        close()
        defaults.removeObject(forKey: Self.bookmarkKey)
        defaults.removeObject(forKey: Self.folderNameKey)
        DiarySync.forget(in: defaults)
        memos.attachmentsSynced(waiting: [], changed: [])
        folderName = nil
        lastSyncedAt = nil
        problem = nil
    }

    private func openSavedFolder() {
        guard let bookmark = defaults.data(forKey: Self.bookmarkKey) else { return }
        var isStale = false
        guard let url = try? URL(resolvingBookmarkData: bookmark, options: [], relativeTo: nil, bookmarkDataIsStale: &isStale),
              url.startAccessingSecurityScopedResource() else {
            problem = .folderLost
            return
        }
        if isStale, let fresh = try? url.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil) {
            defaults.set(fresh, forKey: Self.bookmarkKey)
        }
        folderName = Self.name(of: url)
        open(url)
    }

    private func open(_ url: URL) {
        folder = url
        problem = Self.iCloudProblem(url)
        let engine = DiarySync(folder: url, container: memos.container, defaults: defaults)
        self.engine = engine
        engine.startWatching { [weak self] in self?.folderChanged() }
        Task { await run(pull: true, force: true) }
    }

    private func close() {
        pushTask?.cancel()
        pullTask?.cancel()
        engine?.stopWatching()
        engine = nil
        folder?.stopAccessingSecurityScopedResource()
        folder = nil
    }

    private static func name(of url: URL) -> String {
        (try? url.resourceValues(forKeys: [.localizedNameKey]))?.localizedName ?? url.lastPathComponent
    }

    private static func iCloudProblem(_ url: URL) -> Problem? {
        guard (try? url.resourceValues(forKeys: [.isUbiquitousItemKey]))?.isUbiquitousItem == false else { return nil }
        return url.path.contains("/Mobile Documents/") ? .iCloudOff : .outsideICloud
    }

    // MARK: When to sync

    func localChanged() {
        guard engine != nil else { return }
        pushTask?.cancel()
        pushTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(3))
            guard !Task.isCancelled else { return }
            self?.pushTask = nil
            await self?.run(pull: false)
        }
    }

    private func folderChanged() {
        guard engine != nil else { return }
        pullTask?.cancel()
        pullTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(1))
            guard !Task.isCancelled else { return }
            await self?.run(pull: true)
        }
    }

    func appBecameActive() {
        guard engine != nil else { return }
        if problem != .failed { problem = folder.flatMap(Self.iCloudProblem) }
        Task { await run(pull: true) }
    }

    /// Going to the background: a change still waiting is written now, with time asked of the
    /// system to finish it.
    func flushNow() {
        // A push waiting in its timer, or put off behind a pull (`run`).
        guard let engine, pushTask != nil || waitingPush else { return }
        pushTask?.cancel()
        pushTask = nil
        waitingPush = false
        let background = UIApplication.shared.beginBackgroundTask(withName: "device-sync")
        // Files first, as `run` does, so the other devices never read a memo before its files.
        if let referenced = memos.attachmentsInUse() {
            _ = try? AttachmentSync.pass(store: memos.attachmentStore, syncFolder: engine.folder, referenced: referenced, uploadsOnly: true)
        }
        try? engine.pushNow()
        if background != .invalid { UIApplication.shared.endBackgroundTask(background) }
    }

    private func run(pull: Bool, force: Bool = false) async {
        guard let engine else { return }
        if isBusy {
            if pull { waitingPull = true } else { waitingPush = true }
            return
        }
        isBusy = true
        isSyncing = true
        do {
            // Attached files go up before the memos that use them, and come down after.
            await syncAttachments(engine, uploadsOnly: pull)
            if pull {
                let applied = try await engine.sync(force: force, prepare: { [weak self] in self?.prepare() ?? false },
                                                    took: { [weak self] in self?.take($0) })
                if applied == nil { folderChanged() }
                // Files left unused in an earlier run are cleared once this one has the others' memos.
                if sweepsAfterPull, applied != nil {
                    sweepsAfterPull = false
                    memos.sweepAttachments()
                }
                await syncAttachments(engine)
            } else {
                try await engine.push()
            }
            if self.engine === engine {
                lastSyncedAt = .now
                if problem == .failed { problem = folder.flatMap(Self.iCloudProblem) }
            }
        } catch {
            Self.log.error("Sync failed: \(String(describing: error), privacy: .private)")
            if self.engine === engine { problem = .failed }
        }
        isBusy = false
        isSyncing = false
        if waitingPull {
            waitingPull = false
            waitingPush = false
            await run(pull: true)
        } else if waitingPush {
            waitingPush = false
            await run(pull: false)
        }
    }

    /// One pass over `Simplify Sync/Attachments` (`AttachmentSync`) for the files the stored memos
    /// use, inside the folder's security scope. Nothing when a memo cannot be read, as nothing is
    /// then known to be unused.
    private func syncAttachments(_ engine: DiarySync, uploadsOnly: Bool = false) async {
        guard let referenced = memos.attachmentsInUse() else { return }
        let store = memos.attachmentStore, folder = engine.folder
        do {
            let report = try await Task.detached {
                try AttachmentSync.pass(store: store, syncFolder: folder, referenced: referenced, uploadsOnly: uploadsOnly)
            }.value
            // Before the others' memos are read, nothing is known to be on its way yet.
            if uploadsOnly { return }
            guard self.engine === engine else { return }
            memos.attachmentsSynced(waiting: report.waiting, changed: report.changed)
        } catch {
            Self.log.error("Attachment sync failed: \(String(describing: error), privacy: .private)")
        }
    }

    /// Letters typed a moment ago are saved first, so they take part. Not while a syllable is being
    /// composed, which saving would break up: the pass is put off and tried again (`run`).
    private func prepare() -> Bool {
        if memos.isComposing?() == true { return false }
        memos.flush()
        return true
    }

    private func take(_ applied: SyncRecords.Applied) {
        guard !applied.isEmpty else { return }
        if !applied.notes.isEmpty || applied.todosChanged { memos.readAfresh(notes: applied.notes) }
        if !applied.notes.isEmpty { memos.sweepAttachments() }
        if !applied.settings.isEmpty {
            model.takeSyncedSettings()
            calendars.takeSyncedSettings()
        }
        WidgetRefresh.request()
    }
}
