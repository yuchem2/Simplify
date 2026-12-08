import AppKit
import AuthenticationServices
import Foundation
import Observation
import OSLog
import SwiftUI
import SimplifyKit

/// 설정 › 일반 › 다른 기기와 맞추기: memos, ToDos and the shared settings kept in step with this
/// person's other devices (`DiarySync`) through a folder they picked in iCloud Drive, or through
/// Google Drive's app folder with one of their Google accounts.
///
/// A change made here is written out a few seconds later; other devices' files are read when
/// Simplify comes to the front and whenever the folder changes. Google Drive cannot be watched:
/// it is read after each change here instead, and every five minutes while Simplify is in front.
/// The store (a folder kept as a security-scoped bookmark, or an account) is this Mac's own choice.
@MainActor
@Observable
final class DeviceSync {
    static let shared = DeviceSync()

    enum Problem: Equatable {
        /// The picked folder can no longer be opened (moved, deleted, or access lost).
        case folderLost
        /// The folder is in iCloud Drive's place but iCloud Drive is off (signed out, or turned off).
        case iCloudOff
        /// The picked folder is not in iCloud Drive, so nothing leaves this Mac.
        case outsideICloud
        /// The last read or write failed; the next one tries again.
        case failed
        /// Google no longer takes the Drive account's sign-in: 다시 연결.
        case signedOut
        /// The Drive account signed in without allowing the app folder: 다시 연결, allowing it.
        case noDrivePermission
        /// The Drive account's storage is full.
        case storageFull
    }

    /// The picked folder's name, while one is picked (even one that can no longer be opened).
    private(set) var folderName: String?
    /// The Google account's email, while memos sync through Google Drive.
    private(set) var driveEmail: String?
    /// Signing in to Google for Drive; what went wrong when that failed.
    private(set) var isSigningIn = false
    private(set) var signInProblem: String?
    private(set) var isSyncing = false
    private(set) var lastSyncedAt: Date?
    private(set) var problem: Problem?

    @ObservationIgnored private var engine: DiarySync?
    /// The picked folder, opened for this run (security scope).
    @ObservationIgnored private var folder: URL?
    @ObservationIgnored private weak var memos: MemoBook?
    @ObservationIgnored private weak var model: AppModel?
    @ObservationIgnored private weak var calendars: CalendarController?
    @ObservationIgnored private var pushTask: Task<Void, Never>?
    @ObservationIgnored private var pullTask: Task<Void, Never>?
    /// Google Drive's timer.
    @ObservationIgnored private var pollTask: Task<Void, Never>?
    @ObservationIgnored private var quitPushDone = false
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

    static let bookmarkKey = "syncFolderBookmark"
    static let folderNameKey = "syncFolderName"
    /// The Drive account's id, also read by `CalendarController`, and its email.
    static let driveAccountKey = CalendarController.driveAccountKey
    static let driveEmailKey = "syncDriveEmail"
    /// How long a change waits for more changes before it is written out.
    static let pushDelay: Duration = .seconds(3)
    /// How often Google Drive is read while Simplify is in front.
    static let pollInterval: Duration = .seconds(300)
    private static let log = Logger(subsystem: "dev.yoom.simplify", category: "device-sync")
    private var defaults: UserDefaults {
        #if DEBUG
        if DriveCheck.isOn { return DriveCheck.defaults }
        #endif
        return SharedSettings.defaults
    }

    private init() {}

    /// Starts with the app's books, from the window. A book that is not saved (the store would not
    /// open) is never synced, so an empty memory store cannot be written over the others.
    func attach(memos: MemoBook, model: AppModel, calendars: CalendarController) {
        guard self.memos == nil, memos.isSaved else { return }
        self.memos = memos
        self.model = model
        self.calendars = calendars
        memos.onLocalChange = { DeviceSync.shared.localChanged() }
        observer = NotificationCenter.default.addObserver(forName: SyncedSettings.didChange, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { DeviceSync.shared.localChanged() }
        }
        lastSyncedAt = DiarySync.lastSyncedAt(in: defaults)
        if let account = defaults.string(forKey: Self.driveAccountKey) {
            driveEmail = defaults.string(forKey: Self.driveEmailKey)
            openDrive(account)
        } else {
            folderName = defaults.string(forKey: Self.folderNameKey)
            openSavedFolder()
        }
    }

    // MARK: The folder

    /// At launch: attachments an earlier run left unused are cleared now, or after the first pull
    /// when this Mac syncs.
    func sweepAttachmentsWhenReady() {
        guard let memos else { return }
        if engine == nil { memos.sweepAttachments() } else { sweepsAfterPull = true }
    }

    /// 고르기… › iCloud Drive 폴더…: a folder in iCloud Drive, opened at iCloud Drive's top.
    func chooseFolder() {
        let panel = NSOpenPanel()
        panel.canChooseDirectories = true
        panel.canChooseFiles = false
        panel.canCreateDirectories = true
        panel.allowsMultipleSelection = false
        panel.prompt = "고르기"
        panel.message = "다른 기기와 함께 쓸 iCloud Drive 폴더를 골라 주세요. 그 안에 Simplify Sync 폴더를 만들어요."
        panel.directoryURL = Self.iCloudDrive
        panel.begin { response in
            MainActor.assumeIsolated {
                guard response == .OK, let url = panel.url else { return }
                DeviceSync.shared.use(url)
            }
        }
    }

    /// 연결 끊기: this Mac stops syncing. The folder or Drive and every device's file stay as they
    /// are, and nothing here is deleted; connecting again later, to the same store or another,
    /// joins the other devices afresh. Drive's account is signed out unless it is a calendar one.
    func disconnect() {
        close()
        // Nothing is on its way any more.
        AttachmentShelf.shared.synced(waiting: [], changed: [])
        if let account = defaults.string(forKey: Self.driveAccountKey) { calendars?.forgetDriveSignIn(account) }
        for key in [Self.bookmarkKey, Self.folderNameKey, Self.driveAccountKey, Self.driveEmailKey] { defaults.removeObject(forKey: key) }
        // Histories go as when leaving a folder. The new store may hold devices that went on
        // without this Mac, or none of the old ones; texts are then joined as written apart
        // rather than one replacing the other, so none is lost. The same holds for Google Drive.
        DiarySync.forget(in: defaults)
        folderName = nil
        driveEmail = nil
        lastSyncedAt = nil
        problem = nil
        signInProblem = nil
    }

    /// Google Drive with `account` (a Google calendar account), or with the account signed in to
    /// now when it is nil (다른 계정으로 로그인, or 다시 연결 with `loginHint`). A calendar account
    /// whose sign-in does not allow Drive yet signs in again for it. This Mac's files go to Drive
    /// on the first pass; the store left behind keeps its files.
    func useDrive(_ account: (id: String, email: String)?, loginHint: String? = nil,
                  authenticate: (URL, String) async throws -> URL) async {
        guard memos != nil, let calendars else { return }
        signInProblem = nil
        var chosen = account
        if chosen == nil || !calendars.allowsDrive(chosen!.id) {
            isSigningIn = true
            defer { isSigningIn = false }
            do {
                chosen = try await calendars.signInToDrive(loginHint: account?.email ?? loginHint, authenticate: authenticate)
            } catch let error as ASWebAuthenticationSessionError where error.code == .canceledLogin {
                return // The person closed the sign-in sheet.
            } catch DriveSyncError.missingPermission {
                signInProblem = "Google Drive 권한이 허용되지 않았어요. 다시 로그인하면서 Google Drive 항목에 체크해 주세요."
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

    private func use(_ url: URL) {
        guard memos != nil else { return }
        // The same folder again: nothing to start over.
        if engine != nil, folder?.standardizedFileURL == url.standardizedFileURL { return }
        signInProblem = nil
        guard let bookmark = try? url.bookmarkData(options: .withSecurityScope, includingResourceValuesForKeys: nil, relativeTo: nil) else {
            problem = .folderLost
            return
        }
        if engine != nil || defaults.data(forKey: Self.bookmarkKey) != nil || defaults.string(forKey: Self.driveAccountKey) != nil { disconnect() }
        defaults.set(bookmark, forKey: Self.bookmarkKey)
        defaults.set(Self.name(of: url), forKey: Self.folderNameKey)
        folderName = Self.name(of: url)
        guard url.startAccessingSecurityScopedResource() else {
            problem = .folderLost
            return
        }
        open(url)
    }

    private func openSavedFolder() {
        guard let bookmark = defaults.data(forKey: Self.bookmarkKey) else { return }
        var isStale = false
        guard let url = try? URL(resolvingBookmarkData: bookmark, options: .withSecurityScope, relativeTo: nil, bookmarkDataIsStale: &isStale),
              url.startAccessingSecurityScopedResource() else {
            problem = .folderLost
            return
        }
        // Moved or renamed since: keep the new place.
        if isStale, let fresh = try? url.bookmarkData(options: .withSecurityScope, includingResourceValuesForKeys: nil, relativeTo: nil) {
            defaults.set(fresh, forKey: Self.bookmarkKey)
        }
        folderName = Self.name(of: url)
        defaults.set(folderName, forKey: Self.folderNameKey)
        open(url)
    }

    private func open(_ url: URL) {
        guard let memos else { return }
        folder = url
        problem = Self.iCloudProblem(url)
        let engine = DiarySync(folder: url, container: memos.container, defaults: defaults)
        self.engine = engine
        engine.startWatching { DeviceSync.shared.folderChanged() }
        Task { await run(pull: true, force: true) }
    }

    private func openDrive(_ accountID: String) {
        guard let memos, let session = calendars?.driveSession(accountID) else { return }
        let engine = DiarySync(store: DriveSyncStore(session: session), container: memos.container, defaults: defaults)
        self.engine = engine
        pollTask = Task {
            while !Task.isCancelled {
                try? await Task.sleep(for: Self.pollInterval)
                if NSApplication.shared.isActive { await DeviceSync.shared.run(pull: true) }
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

    /// As Finder shows it: `iCloud Drive` rather than `com~apple~CloudDocs`.
    private static func name(of url: URL) -> String {
        (try? url.resourceValues(forKeys: [.localizedNameKey]))?.localizedName ?? url.lastPathComponent
    }

    /// iCloud Drive's top folder in the person's home (not the sandbox's).
    private static var iCloudDrive: URL? {
        guard let home = getpwuid(getuid())?.pointee.pw_dir else { return nil }
        return URL(fileURLWithPath: String(cString: home)).appending(path: "Library/Mobile Documents/com~apple~CloudDocs", directoryHint: .isDirectory)
    }

    /// Judged by the folder itself: an app without an iCloud container cannot ask iCloud whether
    /// someone is signed in.
    private static func iCloudProblem(_ url: URL) -> Problem? {
        guard (try? url.resourceValues(forKeys: [.isUbiquitousItemKey]))?.isUbiquitousItem == false else { return nil }
        return url.path.contains("/Library/Mobile Documents/") ? .iCloudOff : .outsideICloud
    }

    // MARK: When to sync

    /// Something changed here: written out once changes pause. With Google Drive, which cannot
    /// be watched, the others' files are read then too.
    func localChanged() {
        guard engine != nil else { return }
        pushTask?.cancel()
        pushTask = Task {
            try? await Task.sleep(for: Self.pushDelay)
            guard !Task.isCancelled else { return }
            pushTask = nil
            await run(pull: driveEmail != nil)
        }
    }

    /// The folder changed: read once the changes settle.
    private func folderChanged() {
        guard engine != nil else { return }
        pullTask?.cancel()
        pullTask = Task {
            try? await Task.sleep(for: .seconds(1))
            guard !Task.isCancelled else { return }
            await run(pull: true)
        }
    }

    /// Simplify came to the front.
    func appBecameActive() {
        guard engine != nil else { return }
        // iCloud Drive may have been turned on or off meanwhile.
        if let folder, problem != .failed { problem = Self.iCloudProblem(folder) }
        Task { await run(pull: true) }
    }

    /// The app is quitting: a change still waiting is written now.
    func flushOnQuit() {
        // A push waiting in its timer, or put off behind a pass (`run`). With Google Drive a save
        // turns into a pull (`localChanged`), which may be waiting or running too.
        guard let engine, pushTask != nil || waitingPush || (driveEmail != nil && (waitingPull || isBusy)) else { return }
        pushTask?.cancel()
        pushTask = nil
        guard driveEmail != nil else {
            waitingPush = false
            try? engine.pushNow()
            return
        }
        // Google Drive cannot be written without waiting: the run loop turns for at most three
        // seconds while the push (files first, as in `run`) goes out, so quitting is never held up
        // for long. What does not make it goes out with the next launch's first pass.
        quitPushDone = false
        Task {
            await run(pull: false)
            // A pass already running does the push after it (`run`).
            while isBusy { try? await Task.sleep(for: .milliseconds(100)) }
            quitPushDone = true
        }
        let deadline = Date.now.addingTimeInterval(3)
        while !quitPushDone, Date.now < deadline { RunLoop.main.run(mode: .default, before: .now.addingTimeInterval(0.05)) }
    }

    /// One pass at a time; one asked for meanwhile runs right after.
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
                let applied = try await engine.sync(force: force, prepare: { DeviceSync.shared.prepare() },
                                                    took: { DeviceSync.shared.take($0) })
                if applied == nil {
                    // A letter was being composed; try again in a moment.
                    folderChanged()
                }
                // Files left unused in an earlier run are cleared once this one has the others' memos.
                if sweepsAfterPull, applied != nil {
                    sweepsAfterPull = false
                    memos?.sweepAttachments()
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

    /// One pass over `Simplify Sync/Attachments` (`AttachmentSync`) for the files the stored
    /// memos use. Nothing when a memo cannot be read, as nothing is then known to be unused.
    private func syncAttachments(_ engine: DiarySync, uploadsOnly: Bool = false) async {
        #if DEBUG
        // The format check puts a test folder in the store's place; none of it goes to the real folder.
        if ProcessInfo.processInfo.environment["SIMPLIFY_MEMO_CHECK"] != nil { return }
        #endif
        guard let memos, let referenced = memos.attachmentsInUse() else { return }
        let store = AttachmentShelf.shared.store
        do {
            // A store left meanwhile (`close`) is not touched again.
            guard self.engine === engine else { return }
            let report = try await AttachmentSync.pass(store: store, remote: engine.store, referenced: referenced, uploadsOnly: uploadsOnly)
            // Before the others' memos are read, nothing is known to be on its way yet.
            if uploadsOnly { return }
            guard self.engine === engine else { return }
            AttachmentShelf.shared.synced(waiting: report.waiting, changed: report.changed)
        } catch {
            if case DriveSyncError.storageFull = error { attachmentsFull = true }
            Self.log.error("Attachment sync failed: \(String(describing: error), privacy: .private)")
        }
    }

    /// Right before the store is read: letters typed a moment ago are saved first, so they take
    /// part. Not while a syllable is being composed, which a new text would break up.
    private func prepare() -> Bool {
        guard let memos else { return false }
        if memos.draft.isComposing { return false }
        memos.draft.flush()
        return true
    }

    private func take(_ applied: SyncRecords.Applied) {
        guard !applied.isEmpty else { return }
        if !applied.notes.isEmpty || applied.todosChanged {
            memos?.takeSynced(notes: applied.notes, periods: applied.periods, todosChanged: applied.todosChanged, calendar: model?.calendar ?? .simplify)
        }
        if !applied.settings.isEmpty {
            model?.takeSyncedSettings()
            calendars?.takeSyncedSettings()
        }
        WidgetRefresh.request()
    }
}

/// 설정 › 일반 › 기기: the store, how syncing stands, and changing or leaving it.
struct DeviceSyncRow: View {
    let calendars: CalendarController
    @Bindable private var sync = DeviceSync.shared
    @Environment(\.webAuthenticationSession) private var webAuth
    @State private var isStoreMenuOpen = false

    var body: some View {
        VStack(alignment: .leading, spacing: Metrics.spaceS) {
            HStack(spacing: Metrics.spaceL) {
                VStack(alignment: .leading, spacing: Metrics.spaceXxs) {
                    Text("다른 기기와 맞추기").textStyle(.item)
                    // Redrawn now and then so 방금 맞춤 turns into a time.
                    TimelineView(.periodic(from: .now, by: 30)) { _ in
                        Text(note)
                            .textStyle(.small)
                            .foregroundStyle(.inkSoft)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                Spacer()
                if sync.problem == .signedOut || sync.problem == .noDrivePermission {
                    // As a calendar account's: the same account, asked for Drive again.
                    Button("다시 연결") { useDrive(nil, loginHint: sync.driveEmail) }
                        .buttonStyle(DrawnButtonStyle(.primary))
                        .disabled(sync.isSigningIn)
                }
                Button(isOn ? "바꾸기…" : "고르기…") { isStoreMenuOpen = true }
                    .buttonStyle(DrawnButtonStyle(active: isStoreMenuOpen))
                    .fixedSize()
                    .disabled(sync.isSigningIn)
                    .accessibilityLabel(isOn ? "동기화 저장소 바꾸기" : "동기화 저장소 고르기")
                    .inkMenu(isPresented: $isStoreMenuOpen) { storeMenu }
                if isOn {
                    // Not while signing in: the sign-in finishing would connect again what was just left.
                    Button("연결 끊기") { sync.disconnect() }
                        .buttonStyle(DrawnButtonStyle())
                        .disabled(sync.isSigningIn)
                }
            }
            if let warning {
                Label(warning, systemImage: "exclamationmark.triangle")
                    .textStyle(.small)
                    .foregroundStyle(Tokens.error)
            }
        }
    }

    private var isOn: Bool { sync.folderName != nil || sync.driveEmail != nil }

    /// An iCloud Drive folder, or Google Drive with a connected Google calendar account or another.
    private var storeMenu: [InkMenuEntry] {
        let google = calendars.accounts.filter { $0.provider == .google }
        // The Drive account signed in with 다른 계정으로 로그인 is no calendar account.
        let own: [InkMenuEntry] = sync.driveEmail.flatMap { email in
            google.contains { $0.email == email } ? nil : [.item(email, checked: true) {}]
        } ?? []
        return [.item("iCloud Drive 폴더…", checked: sync.folderName != nil) { sync.chooseFolder() },
                .divider, .section("Google Drive")]
            + own
            + google.map { account in
                .item(account.email, checked: sync.driveEmail == account.email, isEnabled: calendars.canUseGoogle) {
                    useDrive((account.id, account.email))
                }
            }
            + [.item("다른 계정으로 로그인…", isEnabled: calendars.canUseGoogle) { useDrive(nil) }]
    }

    private func useDrive(_ account: (id: String, email: String)?, loginHint: String? = nil) {
        Task {
            await sync.useDrive(account, loginHint: loginHint) { url, scheme in
                try await webAuth.authenticate(using: url, callbackURLScheme: scheme, preferredBrowserSession: .shared)
            }
        }
    }

    private var note: String {
        if sync.isSigningIn { return "Google에 로그인하는 중…" }
        let status = sync.isSyncing ? "맞추는 중…" : SyncStatusView.syncedText(sync.lastSyncedAt)
        if let email = sync.driveEmail { return "Google Drive · \(email) · " + status }
        guard let name = sync.folderName else {
            return "iCloud Drive 폴더나 Google Drive를 고르면 다른 기기와 메모·할 일·설정을 맞춰요. 모든 기기가 같은 저장소를 골라야 서로 보여요."
        }
        if sync.problem == .folderLost { return "\(name) 폴더" }
        return "\(name) 폴더 · " + status
    }

    private var warning: String? {
        if let signIn = sync.signInProblem { return signIn }
        return switch sync.problem {
        case .folderLost: "폴더를 열 수 없어요. 폴더를 다시 골라 주세요."
        case .iCloudOff: "iCloud Drive를 쓸 수 없어요. 시스템 설정에서 iCloud Drive를 켜 주세요."
        case .outsideICloud: "고른 폴더가 iCloud Drive 밖에 있어서 이 Mac에만 남아요."
        case .failed: "맞추지 못했어요. 다음에 다시 맞춰 볼게요."
        case .signedOut: "Google 로그인이 만료됐어요. 다시 연결해 주세요."
        case .noDrivePermission: "Google Drive 권한이 허용되지 않았어요. 다시 연결하면서 Google Drive 항목에 체크해 주세요."
        case .storageFull: "Google Drive 저장 공간이 가득 찼어요."
        case nil: nil
        }
    }
}
