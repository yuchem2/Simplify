import AuthenticationServices
import Foundation
import Observation
import OSLog
import SimplifyKit
import UIKit

/// 설정 › 메모·할 일 동기화 on the phone: the same `DiarySync` (format 3) as the Mac's `DeviceSync`,
/// through an iCloud Drive folder picked with the document picker and kept as a security-scoped
/// bookmark, or through Google Drive's app folder with a Google account. Attached files go through
/// the same store's `Attachments` (`AttachmentSync`), in the Mac's order. Google Drive cannot be
/// watched: it is read after each change here, and every five minutes while the app is open.
@MainActor
@Observable
final class PhoneSync {
    enum Problem: Equatable {
        case folderLost
        case iCloudOff
        case outsideICloud
        case failed
        /// Google no longer takes the Drive account's sign-in: 다시 연결.
        case signedOut
        /// The Drive account signed in without allowing the app folder: 다시 연결, allowing it.
        case noDrivePermission
        /// The Drive account's storage is full.
        case storageFull

        var message: String {
            switch self {
            case .folderLost: "고른 폴더를 열 수 없어요. 폴더를 다시 골라 주세요."
            case .iCloudOff: "iCloud Drive가 꺼져 있어요. 설정 앱에서 켜 주세요."
            case .outsideICloud: "iCloud Drive 밖의 폴더라 다른 기기와 맞출 수 없어요."
            case .failed: "맞추지 못했어요. 다음에 다시 해 볼게요."
            case .signedOut: "Google 로그인이 만료됐어요. 다시 연결해 주세요."
            case .noDrivePermission: "Google Drive 권한이 허용되지 않았어요. 다시 연결하면서 Google Drive 항목에 체크해 주세요."
            case .storageFull: "Google Drive 저장 공간이 가득 찼어요."
            }
        }

        var needsSignIn: Bool { self == .signedOut || self == .noDrivePermission }
    }

    private(set) var folderName: String?
    /// The Google account's email, while memos sync through Google Drive.
    private(set) var driveEmail: String?
    private(set) var isSyncing = false
    private(set) var lastSyncedAt: Date?
    private(set) var problem: Problem?
    /// Signing in to Google for Drive; what went wrong when that failed.
    private(set) var isSigningIn = false
    private(set) var signInProblem: String?
    var isOn: Bool { folderName != nil || driveEmail != nil }

    @ObservationIgnored private var engine: DiarySync?
    @ObservationIgnored private var folder: URL?
    @ObservationIgnored private let memos: PhoneMemos
    @ObservationIgnored private let isEnabled: Bool
    @ObservationIgnored private let model: PhoneModel
    @ObservationIgnored private let calendars: CalendarController
    /// Another device's settings arrived: the iPad's wide screen (`AppModel`) takes them too.
    @ObservationIgnored var onSettings: (() -> Void)?
    @ObservationIgnored private var pushTask: Task<Void, Never>?
    @ObservationIgnored private var pullTask: Task<Void, Never>?
    /// Google Drive's timer.
    @ObservationIgnored private var pollTask: Task<Void, Never>?
    /// The time asked of the system to finish a push to Google Drive in the background.
    @ObservationIgnored private var flushTask = UIBackgroundTaskIdentifier.invalid
    @ObservationIgnored private var isBusy = false
    /// This pass could not put an attached file on a full Google Drive: said, though the memos went.
    @ObservationIgnored private var attachmentsFull = false
    @ObservationIgnored private var waitingPull = false
    @ObservationIgnored private var waitingPush = false
    /// The pull put off is a store's first (`force`).
    @ObservationIgnored private var waitingForce = false
    @ObservationIgnored private var observer: NSObjectProtocol?
    /// The launch's sweep of unused attachments waits for the first pull, so a memo another
    /// device changed meanwhile counts.
    @ObservationIgnored private var sweepsAfterPull = false

    /// The Mac's keys, in this phone's own App Group.
    static let bookmarkKey = "syncFolderBookmark"
    static let folderNameKey = "syncFolderName"
    static let driveAccountKey = CalendarController.driveAccountKey
    static let driveEmailKey = "syncDriveEmail"
    /// How often Google Drive is read while the app is open.
    static let pollInterval: Duration = .seconds(300)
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
        if let account = defaults.string(forKey: Self.driveAccountKey) {
            driveEmail = defaults.string(forKey: Self.driveEmailKey)
            openDrive(account)
        } else {
            folderName = defaults.string(forKey: Self.folderNameKey)
            openSavedFolder()
        }
        // Attachments an earlier run left unused: cleared now, or after the first pull when syncing.
        if engine == nil { memos.sweepAttachments() } else { sweepsAfterPull = true }
    }

    // MARK: The folder

    /// The document picker's answer: the folder to sync through.
    func use(_ url: URL) {
        guard memos.isSaved, isEnabled else { return }
        signInProblem = nil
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
        if engine != nil || defaults.data(forKey: Self.bookmarkKey) != nil || defaults.string(forKey: Self.driveAccountKey) != nil { disconnect() }
        defaults.set(bookmark, forKey: Self.bookmarkKey)
        folderName = Self.name(of: url)
        defaults.set(folderName, forKey: Self.folderNameKey)
        open(url)
    }

    /// 끄기: this phone stops syncing; the folder or Drive and every device's files stay as they
    /// are. Drive's account is signed out unless it is a calendar one.
    func disconnect() {
        close()
        if let account = defaults.string(forKey: Self.driveAccountKey) { calendars.forgetDriveSignIn(account) }
        for key in [Self.bookmarkKey, Self.folderNameKey, Self.driveAccountKey, Self.driveEmailKey] { defaults.removeObject(forKey: key) }
        // Histories go whichever store is left, as on the Mac (`DeviceSync.disconnect`).
        DiarySync.forget(in: defaults)
        memos.attachmentsSynced(waiting: [], changed: [])
        folderName = nil
        driveEmail = nil
        lastSyncedAt = nil
        problem = nil
        signInProblem = nil
    }

    /// Google Drive with `account` (a Google calendar account), or with the account signed in to
    /// now when it is nil (다른 계정으로 로그인, or 다시 연결 with `loginHint`), as on the Mac
    /// (`DeviceSync.useDrive`). This phone's files go to Drive on the first pass; the store left
    /// behind keeps its files.
    func useDrive(_ account: (id: String, email: String)?, loginHint: String? = nil,
                  authenticate: (URL, String) async throws -> URL) async {
        guard memos.isSaved, isEnabled else { return }
        signInProblem = nil
        var chosen = account
        if chosen == nil || !calendars.allowsDrive(chosen!.id) {
            isSigningIn = true
            defer { isSigningIn = false }
            do {
                chosen = try await calendars.signInToDrive(loginHint: account?.email ?? loginHint, authenticate: authenticate)
            } catch let error as ASWebAuthenticationSessionError where error.code == .canceledLogin {
                return
            } catch DriveSyncError.missingPermission {
                signInProblem = Problem.noDrivePermission.message
                return
            } catch {
                signInProblem = (error as? CalendarSyncError)?.message ?? "로그인하지 못했어요. 인터넷 연결을 확인하고 다시 시도해 주세요."
                return
            }
        }
        guard let chosen else { return }
        if engine != nil, defaults.string(forKey: Self.driveAccountKey) == chosen.id {
            // The same account again (다시 연결): carry on with it.
            problem = nil
            Task { await run(pull: true) }
            return
        }
        if engine != nil || defaults.data(forKey: Self.bookmarkKey) != nil || defaults.string(forKey: Self.driveAccountKey) != nil { disconnect() }
        defaults.set(chosen.id, forKey: Self.driveAccountKey)
        defaults.set(chosen.email, forKey: Self.driveEmailKey)
        driveEmail = chosen.email
        openDrive(chosen.id)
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

    private func openDrive(_ accountID: String) {
        guard let session = calendars.driveSession(accountID) else { return }
        let engine = DiarySync(store: DriveSyncStore(session: session), container: memos.container, defaults: defaults)
        self.engine = engine
        pollTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: Self.pollInterval)
                if UIApplication.shared.applicationState == .active { await self?.run(pull: true) }
            }
        }
        Task { await run(pull: true, force: true) }
    }

    private func close() {
        pushTask?.cancel()
        pullTask?.cancel()
        pollTask?.cancel()
        engine?.stopWatching()
        // A pass of it still on its way leaves the sync state and the store to the next engine.
        engine?.retire()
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
            // Google Drive, which cannot be watched, is read then too.
            await self?.run(pull: self?.driveEmail != nil)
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
        if let folder, problem != .failed { problem = Self.iCloudProblem(folder) }
        Task { await run(pull: true) }
    }

    /// Going to the background: a change still waiting is written now, with time asked of the
    /// system to finish it.
    func flushNow() {
        // A push waiting in its timer, put off behind a pass (`run`), or a pass still going.
        guard let engine, pushTask != nil || waitingPush || isBusy else { return }
        pushTask?.cancel()
        pushTask = nil
        if driveEmail != nil || isBusy {
            flushAfterPass()
            return
        }
        waitingPush = false
        let background = UIApplication.shared.beginBackgroundTask(withName: "device-sync")
        // Files first, as `run` does, so the other devices never read a memo before its files.
        if let referenced = memos.attachmentsInUse() {
            _ = try? AttachmentSync.pass(store: memos.attachmentStore, syncFolder: engine.folder, referenced: referenced, uploadsOnly: true)
        }
        try? engine.pushNow()
        if background != .invalid { UIApplication.shared.endBackgroundTask(background) }
    }

    /// Google Drive cannot be written without waiting, nor a pass still going cut short: the push
    /// (files first, as `run` does) goes out after it within the time the system gives. What does
    /// not make it goes with the next pass.
    private func flushAfterPass() {
        guard flushTask == .invalid else { return }
        flushTask = UIApplication.shared.beginBackgroundTask(withName: "device-sync") { [weak self] in self?.endFlush() }
        Task {
            await run(pull: false)
            // A pass already running does the push after it (`run`).
            while isBusy { try? await Task.sleep(for: .milliseconds(100)) }
            endFlush()
        }
    }

    private func endFlush() {
        guard flushTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(flushTask)
        flushTask = .invalid
    }

    private func run(pull: Bool, force: Bool = false) async {
        guard let engine else { return }
        if isBusy {
            if pull { waitingPull = true } else { waitingPush = true }
            waitingForce = waitingForce || force
            return
        }
        isBusy = true
        isSyncing = true
        attachmentsFull = false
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
                if problem == .failed || driveEmail != nil { problem = attachmentsFull ? .storageFull : folder.flatMap(Self.iCloudProblem) }
            }
        } catch DriveSyncError.tryLater {
            // Offline, or Google busy: quiet, the next pass tries again and the time shows the last one.
        } catch {
            Self.log.error("Sync failed: \(String(describing: error), privacy: .private)")
            if self.engine === engine {
                switch error {
                case DriveSyncError.needsReauth: problem = .signedOut
                case DriveSyncError.missingPermission: problem = .noDrivePermission
                case DriveSyncError.storageFull: problem = .storageFull
                default: problem = .failed
                }
            }
        }
        isBusy = false
        isSyncing = false
        if waitingPull {
            let force = waitingForce
            waitingPull = false
            waitingPush = false
            waitingForce = false
            await run(pull: true, force: force)
        } else if waitingPush {
            waitingPush = false
            await run(pull: false)
        }
    }

    /// One pass over `Simplify Sync/Attachments` (`AttachmentSync`) for the files the stored memos
    /// use, in the folder (inside its security scope) or Google Drive. Nothing when a memo cannot be
    /// read, as nothing is then known to be unused.
    private func syncAttachments(_ engine: DiarySync, uploadsOnly: Bool = false) async {
        guard let referenced = memos.attachmentsInUse() else { return }
        let store = memos.attachmentStore
        do {
            // A store left meanwhile (`close`) is not touched again.
            guard self.engine === engine else { return }
            let report = try await AttachmentSync.pass(store: store, remote: engine.store, referenced: referenced, uploadsOnly: uploadsOnly)
            // Before the others' memos are read, nothing is known to be on its way yet.
            if uploadsOnly { return }
            guard self.engine === engine else { return }
            memos.attachmentsSynced(waiting: report.waiting, changed: report.changed)
        } catch {
            if case DriveSyncError.storageFull = error { attachmentsFull = true }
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
            onSettings?()
        }
        WidgetRefresh.request()
    }
}
