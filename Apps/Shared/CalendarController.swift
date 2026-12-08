#if os(macOS)
import AppKit
#else
import UIKit
#endif
import AuthenticationServices
import EventKit
import Foundation
import Network
import Observation
import OSLog
import SwiftData
import SimplifyKit

/// Accounts, calendars, sync, and the events on screen.
///
/// Sync writes through `CalendarSyncEngine` on its own actor; this controller then re-reads the
/// cache into plain values, so views never hold objects another context is changing.
@MainActor
@Observable
final class CalendarController {
    struct Account: Identifiable, Hashable {
        let id: String
        let provider: CalendarProviderKind
        let email: String
        let status: CalendarAccount.Status
        let lastSyncedAt: Date?
        let calendarCount: Int

        /// `Google · me@example.com`; plain `iCloud` for the iCloud read through EventKit, which has no Apple ID to show.
        var title: String { email == provider.label ? email : "\(provider.label) · \(email)" }
    }

    struct Source: Identifiable, Hashable {
        let id: String
        let accountID: String
        /// The provider's calendar id and zone, for writing to it.
        let remoteID: String
        let timeZone: String?
        let name: String
        /// How it is drawn: `style` over the provider's colour.
        let look: CalendarLook
        /// The palette colour nearest the provider's own.
        let autoPalette: Palette
        /// The colour and shape picked on this Mac (설정 › 캘린더); empty fields follow the provider.
        let style: CalendarStyle
        let isVisible: Bool
        let isReadOnly: Bool
        let isHoliday: Bool
        /// A list from the Mac's reminders; its entries get a round mark and never a band.
        let isReminderList: Bool

        func restyled(_ style: CalendarStyle) -> Source {
            Source(id: id, accountID: accountID, remoteID: remoteID, timeZone: timeZone, name: name,
                   look: style.look(auto: autoPalette, isHoliday: isHoliday), autoPalette: autoPalette, style: style,
                   isVisible: isVisible, isReadOnly: isReadOnly, isHoliday: isHoliday, isReminderList: isReminderList)
        }

        /// `파랑`, `자동 · 파랑` while the colour follows the provider, the shape after it once picked (`파랑 · 세모`).
        var styleLabel: String {
            var parts = style.hasColor ? [look.name] : ["자동", look.name]
            if let shape = style.shape { parts.append(shape.name) }
            return parts.joined(separator: " · ")
        }
    }

    enum Status: Equatable {
        case noAccounts
        case syncing
        case upToDate(Date?)
        case needsReauth(email: String)
        case offline(lastSynced: Date?)
        case failed(email: String)
    }

    enum AddState: Equatable {
        case idle
        case signingIn
        case importing(email: String)
        case done(email: String, calendars: Int)
        case failed(String)
    }

    private(set) var accounts: [Account] = [] {
        didSet { if accounts.isEmpty != oldValue.isEmpty { WidgetRefresh.request() } }
    }
    private(set) var sources: [String: Source] = [:] {
        didSet { if sources != oldValue { WidgetRefresh.request() } }
    }
    /// Each calendar's key across devices and engines (`CalendarKey`), by calendar id.
    private(set) var calendarKeys: [String: String] = [:]
    private(set) var status: Status = .noAccounts
    private(set) var addState: AddState = .idle
    /// The kind of account `addState` is about.
    private(set) var addingKind: CalendarProviderKind = .google
    /// Ticked-off reminders stay on the calendar, struck through (설정 › 일반). Remembered across launches.
    var showsCompletedReminders: Bool {
        didSet {
            SyncedSettings.set(.bool(showsCompletedReminders), forKey: SharedSettings.showsCompletedReminders, in: defaults)
            rebuildSlots()
            WidgetRefresh.request()
        }
    }
    /// Occurrences overlapping the days on screen, and the same by day.
    private(set) var occurrences: [EventOccurrence] = []
    private(set) var slots: [Date: [OccurrenceBuilder.Slot]] = [:]
    /// Band rows for each week on screen, by the week's first day.
    private(set) var lanes: [Date: BandLanes] = [:]
    private(set) var holidayDays: Set<Date> = []
    /// The last sync error of each account, in words, until a sync of that account succeeds.
    private(set) var problems: [String: String] = [:]
    /// Changes that have not reached their provider yet: waiting, or refused.
    private(set) var unsentWrites: [PendingWrite] = [] {
        didSet {
            updateUnsentShown()
            unsentByKey = [:]
            for write in unsentWrites {
                let key: String? = if case .create(let id) = write.kind { write.calendar.sourceID + ":" + id }
                    else { write.event.map { write.calendar.sourceID + ":" + ($0.recurringEventID ?? $0.remoteID) } }
                // A refused write says more than the waiting ones behind it.
                if let key, unsentByKey[key].map({ !$0.isFailed }) ?? true { unsentByKey[key] = write }
            }
        }
    }
    /// The unsent change of each event, by `sourceID:series id`.
    private var unsentByKey: [String: PendingWrite] = [:]
    /// Unsent changes worth a word in the title bar: while offline, once refused, or after they
    /// have waited `unsentGrace`. A save that goes out at once never shows there.
    private(set) var showsUnsentWrites = false
    static let unsentGrace: Duration = .seconds(3)
    /// Changes the calendar refused since last time, for the toast (`WriteFailureToast`).
    private(set) var newFailure: WriteFailure?
    /// Refused changes already told about; nil until the queue is first read, so ones refused
    /// before this launch do not pop up again.
    private var knownFailures: Set<UUID>?
    /// The 보내지 못한 일정 list under the title bar button, opened from there or from the toast.
    var showsUnsentList = false
    /// Something sent or waiting is laid over the cache.
    private var hasOverlay = false
    /// Counts reloads, so an overlay worked out for an older one is dropped.
    private var reloadGeneration = 0

    private let container: ModelContainer
    /// Made off the main actor so its context does its work off the main thread too.
    private let engineTask: Task<CalendarSyncEngine, Never>
    private let tokens: TokenStore
    private let credentials: CalDAVCredentialStore
    private let reminders = RemindersProvider()
    /// One for the app's life: it remembers new events' ids until the next read finds them.
    private let eventKit = EventKitProvider()
    /// Every event change goes through here, so offline changes wait and go out in order.
    private let writer: EventWriter
    private let oauth: GoogleOAuth?
    private var calendar: Calendar
    private var shownDays: [Date] = []
    /// The visible calendars' events with unsent changes on top; a month change only re-expands them.
    private var snapshots: [EventSnapshot] = [] {
        didSet {
            snapshotsByID = Dictionary(snapshots.map { ($0.id, $0) }) { first, _ in first }
            // The widgets read the same cache and unsent changes; a sync that changed nothing leaves them be.
            if snapshots != oldValue { WidgetRefresh.request() }
        }
    }
    private var snapshotsByID: [String: EventSnapshot] = [:]
    /// The same, as the cache has them.
    private var cachedSnapshots: [EventSnapshot] = []
    private var isSyncing = false
    private var syncAllPending = false
    /// Accounts read from this device (reminders, iCloud through EventKit) with a read queued.
    private var deviceSyncPending: Set<String> = []
    /// The Calendar or Reminders app's changes come in storms (and after every write of ours): read once they settle.
    private var deviceChangeDebounce: Task<Void, Never>?
    /// What the network monitor says; the only thing that gates syncing.
    private var networkReachable = true
    /// The last request failed for lack of network; shown, but never stops the next try.
    private var lastTryWasOffline = false
    private let pathMonitor = NWPathMonitor()
    private static let log = Logger(subsystem: "dev.yoom.simplify", category: "sync")
    private var loop: Task<Void, Never>?
    /// Sync, add and disconnect run one after another, never interleaved.
    private var queue: Task<Void, Never>?
    /// Kept so "다시 시도" after a failed reconnect signs in to the same account.
    private var lastLoginHint: String?

    /// Shared with the widgets (App Group), so they follow the same setting.
    private let defaults: UserDefaults

    init(container: ModelContainer, calendar: Calendar, tokens: TokenStore = KeychainTokenStore(),
         credentials: CalDAVCredentialStore = KeychainCredentialStore(), defaults: UserDefaults = SharedSettings.defaults,
         writer: EventWriter = EventWriter()) {
        self.defaults = defaults
        self.writer = writer
        showsCompletedReminders = defaults.bool(forKey: SharedSettings.showsCompletedReminders)
        preferredNewEventSource = defaults.string(forKey: NewEventCalendar.preferredKey)
        self.container = container
        self.calendar = calendar
        self.tokens = tokens
        self.credentials = credentials
        engineTask = Task.detached { CalendarSyncEngine(modelContainer: container) }
        let clientID = Bundle.main.object(forInfoDictionaryKey: "GoogleClientID") as? String ?? ""
        oauth = clientID.hasSuffix(".apps.googleusercontent.com") ? GoogleOAuth(clientID: clientID) : nil
        reload()
    }

    /// This build carries a Google client ID, so Google accounts can be added and synced.
    var canUseGoogle: Bool { oauth != nil }

    var sourcesByAccount: [(Account, [Source])] {
        accounts.map { account in
            (account, sources.values.filter { $0.accountID == account.id }.sorted { $0.name < $1.name })
        }
    }

    // MARK: - Showing days

    /// The days on screen changed (another month, or the calendar's zone).
    func show(days: [Date], calendar: Calendar) {
        self.calendar = calendar
        shownDays = days
        rebuildSlots()
    }

    func reload() {
        let context = ModelContext(container)
        let sourceModels = (try? context.fetch(FetchDescriptor<CalendarSource>(sortBy: [SortDescriptor(\.order)]))) ?? []
        let accountModels = (try? context.fetch(FetchDescriptor<CalendarAccount>(sortBy: [SortDescriptor(\.createdAt)]))) ?? []
        let reminderAccounts = Set(accountModels.filter { $0.provider == .reminders }.map(\.id))
        calendarKeys = CalendarKey.keys(sources: sourceModels, accounts: accountModels)
        // Choices kept by calendar id before keys move to the key; nothing happens once they have.
        CalendarStyles.migrate(keys: calendarKeys, in: defaults)
        NewEventCalendar.migrate(keys: calendarKeys, in: defaults)
        let preferred = defaults.string(forKey: NewEventCalendar.preferredKey)
        if preferred != preferredNewEventSource { preferredNewEventSource = preferred }
        let styles = CalendarStyles.all(in: defaults)
        sources = Dictionary(uniqueKeysWithValues: sourceModels.map {
            let style = $0.isHoliday ? CalendarStyle() : CalendarStyles.style(for: $0.id, key: calendarKeys[$0.id], in: styles) ?? CalendarStyle()
            return ($0.id, Source(id: $0.id, accountID: $0.accountID, remoteID: $0.remoteID, timeZone: $0.timeZone, name: $0.name,
                           look: style.look(auto: $0.palette, isHoliday: $0.isHoliday), autoPalette: $0.palette, style: style, isVisible: $0.isVisible, isReadOnly: $0.isReadOnly, isHoliday: $0.isHoliday,
                           isReminderList: reminderAccounts.contains($0.accountID)))
        })
        accounts = accountModels.map { model in
            Account(id: model.id, provider: model.provider, email: model.email, status: model.status, lastSyncedAt: model.lastSyncedAt,
                    calendarCount: sourceModels.filter { $0.accountID == model.id }.count)
        }
        cachedSnapshots = CalendarCache.visibleSnapshots(context: context)
        if !isSyncing { status = settledStatus() }
        // Without anything to lay on top there is no reason to draw twice.
        if !hasOverlay { snapshots = cachedSnapshots }
        rebuildSlots()
        reloadGeneration += 1
        let generation = reloadGeneration
        Task { await applyUnsentWrites(generation) }
    }

    /// Lays the changes that have not come back from the provider over the cache.
    private func applyUnsentWrites(_ generation: Int) async {
        let cache = cachedSnapshots
        let pending = await writer.pending
        let shown = await writer.overlay(cache, calendar: calendar)
        // A newer reload has started meanwhile; it brings its own.
        guard generation == reloadGeneration else { return }
        hasOverlay = !pending.isEmpty
        unsentWrites = pending.filter { if case .sent = $0.status { false } else { true } }
        noteNewFailures()
        let visible = shown.filter { sources[$0.sourceID]?.isVisible == true }
        guard visible != snapshots else { return }
        snapshots = visible
        rebuildSlots()
    }

    private func rebuildSlots() {
        guard let first = shownDays.first, let last = shownDays.last else { return }
        let range = DateInterval(start: first, end: calendar.date(byAdding: .day, value: 1, to: last)!)
        let shown = showsCompletedReminders ? snapshots : snapshots.filter { !$0.isCompleted }
        occurrences = OccurrenceBuilder.occurrences(from: shown, in: range, calendar: calendar)
        slots = OccurrenceBuilder.byDay(occurrences, days: shownDays, calendar: calendar)
        // The days on screen are whole weeks of the month grid.
        lanes = Dictionary(uniqueKeysWithValues: stride(from: 0, to: shownDays.count, by: 7).map { index in
            let week = Array(shownDays[index..<min(index + 7, shownDays.count)])
            return (week[0], BandLanes(occurrences, days: week, calendar: calendar))
        })
        holidayDays = Set(slots.compactMap { day, daySlots in
            daySlots.contains { sources[$0.occurrence.sourceID]?.isHoliday == true } ? day : nil
        })
    }

    private func settledStatus() -> Status {
        if accounts.isEmpty { return .noAccounts }
        if let stale = accounts.first(where: { $0.status == .needsReauth }) { return .needsReauth(email: stale.email) }
        if let failing = accounts.first(where: { problems[$0.id] != nil }) { return .failed(email: failing.email) }
        let last = accounts.compactMap(\.lastSyncedAt).min()
        return networkReachable && !lastTryWasOffline ? .upToDate(last) : .offline(lastSynced: last)
    }

    // MARK: - Sync

    /// Syncs now, then every minute while the app is in front and every five minutes behind.
    /// Safe to call again (a second window, a re-run task): it starts only once.
    func startAutoSync() {
        guard loop == nil else { return }
        pathMonitor.pathUpdateHandler = { [weak self] path in
            Task { @MainActor in
                guard let self else { return }
                let cameBack = !self.networkReachable && path.status == .satisfied
                self.networkReachable = path.status == .satisfied
                self.updateUnsentShown()
                if cameBack { await self.syncAll() } else { self.reload() }
            }
        }
        pathMonitor.start(queue: .main)
        // The Reminders or Calendar app (or iCloud behind them) changed something: show it now, not next minute.
        // The notice does not say which store changed, so both are read, once per burst.
        NotificationCenter.default.addObserver(forName: .EKEventStoreChanged, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in
                guard let self else { return }
                self.deviceChangeDebounce?.cancel()
                self.deviceChangeDebounce = Task { [weak self] in
                    try? await Task.sleep(for: .milliseconds(700))
                    guard !Task.isCancelled, let self else { return }
                    // syncOnDevice queues behind a running sync and merges repeats; reading fires no new notice.
                    for account in self.accounts where !Self.usesNetwork(account) {
                        await self.syncOnDevice(account.id)
                    }
                }
            }
        }
        loop = Task { [weak self] in
            // An earlier switch to EventKit cut short leaves CalDAV iCloud accounts behind.
            await self?.replaceCalDAVICloud()
            while !Task.isCancelled {
                await self?.syncAll()
                #if os(macOS)
                let active = NSApplication.shared.isActive
                #else
                let active = UIApplication.shared.applicationState == .active
                #endif
                try? await Task.sleep(for: .seconds(active ? 60 : 300))
            }
        }
    }

    /// The app came to the front: catch up unless a sync just ran.
    func appBecameActive() {
        if case .upToDate(let last?) = status, Date.now.timeIntervalSince(last) < 30 { return }
        Task { await syncAll() }
    }

    func syncAll() async {
        // A timer tick or a return to the app while a sync is queued or running adds nothing.
        guard !syncAllPending else { return }
        syncAllPending = true
        await serially { [self] in
            syncAllPending = false
            let ready = accounts.filter { account in
                // Reminders and EventKit need no network, and come back by themselves once access is turned on again.
                if account.provider == .reminders { return account.status != .needsReauth || RemindersProvider.isAuthorized }
                if account.id == EventKitProvider.accountID { return account.status != .needsReauth || EventKitProvider.isAuthorized }
                // A build without a Google client ID leaves Google accounts as they are.
                if account.provider == .google, oauth == nil { return false }
                return account.status != .needsReauth && networkReachable
            }
            guard !ready.isEmpty else { reload(); return }
            isSyncing = true
            status = .syncing
            // Changes still waiting go out first, so this round brings them back. One being sent
            // already (a save just made) comes back with that save's own sync. Offline too: EventKit
            // and reminders need no network; a network account answering offline holds only its own.
            await sendUnsentWrites()
            for account in ready {
                await sync(account.id)
            }
            isSyncing = false
            reload()
        }
    }

    /// Runs `work` after everything queued before it has finished.
    private func serially(_ work: @escaping @MainActor () async -> Void) async {
        let previous = queue
        let task = Task { @MainActor in
            await previous?.value
            await work()
        }
        queue = task
        await task.value
    }

    /// Reads the reminders again after a change in the Reminders app.
    private func syncReminders() async {
        guard let account = accounts.first(where: { $0.provider == .reminders }) else { return }
        await syncOnDevice(account.id)
    }

    /// Reads an account kept on this device again after a change in the Reminders or Calendar app.
    /// Changes arrive in bursts (typing there, an iCloud download); one queued read covers them all.
    private func syncOnDevice(_ accountID: String) async {
        guard !deviceSyncPending.contains(accountID) else { return }
        deviceSyncPending.insert(accountID)
        await serially { [self] in
            deviceSyncPending.remove(accountID)
            await sync(accountID)
            reload()
            // A reminder ticked here was already drawn before the cache had it; the widgets read the cache.
            WidgetRefresh.request()
        }
    }

    /// Ticks a reminder off (or back on) in the Reminders app from its ring, shows the change at
    /// once, then reads the lists again. Nil when it worked, otherwise what to tell the person.
    func setReminderDone(_ occurrence: EventOccurrence, _ isDone: Bool) async -> String? {
        guard let event = snapshotsByID[occurrence.eventID], sources[event.sourceID]?.isReminderList == true else { return nil }
        do {
            try await reminders.setCompleted(isDone, reminderID: event.remoteID)
        } catch {
            return (error as? CalendarSyncError)?.message ?? "미리알림을 바꾸지 못했어요."
        }
        snapshots = snapshots.map { snapshot in
            guard snapshot.id == event.id else { return snapshot }
            var changed = snapshot
            changed.isCompleted = isDone
            return changed
        }
        rebuildSlots()
        await syncReminders()
        return nil
    }

    /// Reminders and iCloud through EventKit are read from this device, with or without a network.
    static func usesNetwork(_ account: Account) -> Bool {
        account.provider != .reminders && account.id != EventKitProvider.accountID
    }

    /// An iCloud account still read over CalDAV (another Apple ID, or one not taken over yet).
    /// Apple devices no longer connect it that way, so 다시 연결 explains instead.
    static func isCalDAVICloud(_ account: Account) -> Bool {
        account.provider == .icloud && account.id != EventKitProvider.accountID
    }

    static let calDAVReconnectNotice = "이 기기에 로그인된 iCloud가 아니에요. 연결을 끊거나 그 Apple ID로 이 기기에 로그인해 주세요."

    /// A failure to add that only the system's privacy settings can fix.
    static func isAccessDenial(_ message: String) -> Bool {
        message == CalendarSyncError.calendarAccessDenied.message || message == CalendarSyncError.remindersAccessDenied.message
    }

    private func provider(for accountID: String) throws -> any CalendarProvider {
        if accountID == EventKitProvider.accountID { return eventKit }
        switch accounts.first(where: { $0.id == accountID })?.provider ?? .google {
        case .google:
            guard let oauth else { throw CalendarSyncError.needsReauth }
            return GoogleCalendarAPI(session: GoogleSession(accountID: accountID, oauth: oauth, store: tokens))
        case .icloud:
            guard let saved = try credentials.load(accountID), let home = saved.home else { throw CalendarSyncError.needsReauth }
            return CalDAVProvider(client: CalDAVClient(credentials: saved), home: home)
        case .reminders:
            return reminders
        }
    }

    /// True when the account was read in full just now.
    @discardableResult
    private func sync(_ accountID: String) async -> Bool {
        // Only network accounts say anything about being offline; reminders and EventKit sync without one.
        let usesNetwork = accounts.first { $0.id == accountID }.map(Self.usesNetwork) ?? true
        do {
            let provider: any CalendarProvider
            do {
                provider = try self.provider(for: accountID)
            } catch CalendarSyncError.needsReauth {
                // The sign-in is gone (no password in the keychain): mark the account so 다시 연결 shows.
                try? await engineTask.value.markNeedsReauth(accountID)
                throw CalendarSyncError.needsReauth
            }
            let started = Date.now
            try await engineTask.value.sync(accountID, provider: provider, calendar: calendar)
            // What was written before this sync is in the cache now.
            await writer.didSync(accountID, startedAt: started)
            problems[accountID] = nil
            if usesNetwork { lastTryWasOffline = false }
            reload()
            return true
        } catch CalendarSyncError.offline {
            lastTryWasOffline = true
        } catch {
            // Shown on the account and in the toolbar; the next round tries again.
            problems[accountID] = (error as? CalendarSyncError)?.message ?? "일정을 맞추지 못했어요."
            // Error details can carry calendar ids (often email addresses), so they stay private.
            Self.log.error("Sync of \(accountID, privacy: .private) failed: \(String(describing: error), privacy: .private)")
        }
        reload()
        return false
    }

    // MARK: - Accounts

    /// Runs Google sign-in through `authenticate` (the system web-auth sheet), then imports the account.
    /// Pass `loginHint` to reconnect a known account.
    func addGoogleAccount(loginHint: String? = nil, authenticate: (URL, String) async throws -> URL) async {
        guard let oauth else {
            addState = .failed("Google 클라이언트 ID가 설정되지 않았어요.")
            return
        }
        lastLoginHint = loginHint
        addingKind = .google
        addState = .signingIn
        do {
            let pkce = GoogleOAuth.PKCE()
            let state = UUID().uuidString
            let callback = try await authenticate(oauth.authorizationURL(pkce: pkce, state: state, loginHint: loginHint), oauth.callbackScheme)
            guard let code = oauth.code(fromCallback: callback, state: state) else {
                addState = .failed("로그인 응답을 확인하지 못했어요. 다시 시도해 주세요.")
                return
            }
            let newTokens = try await oauth.exchange(code: code, pkce: pkce)
            guard let identity = newTokens.identity else {
                addState = .failed("계정 정보를 읽지 못했어요. 다시 시도해 주세요.")
                return
            }
            let accountID = "google:" + identity.id
            try tokens.save(newTokens, for: accountID)
            try await importAccount(accountID, provider: .google, email: identity.email)
        } catch let error as ASWebAuthenticationSessionError where error.code == .canceledLogin {
            addState = .idle // The person closed the sign-in sheet.
        } catch let error as CalendarSyncError {
            addState = .failed(error.message)
        } catch {
            addState = .failed("로그인하지 못했어요. 인터넷 연결을 확인하고 다시 시도해 주세요.")
        }
    }

    /// Asks for access to the device's calendars (the system prompt, the first time), then imports
    /// the iCloud calendars the device is signed in to, and lets them take over iCloud accounts
    /// connected with an app-specific password. Also how an iCloud account is connected again.
    func addICloud() async {
        addingKind = .icloud
        addState = .signingIn
        guard await eventKit.requestAccess() else {
            addState = .failed(CalendarSyncError.calendarAccessDenied.message)
            return
        }
        do {
            try await importAccount(EventKitProvider.accountID, provider: .icloud, email: "iCloud")
        } catch {
            addState = .failed("iCloud 캘린더를 가져오지 못했어요. 다시 시도해 주세요.")
            return
        }
        await replaceCalDAVICloud()
    }

    /// Once the iCloud calendars read through EventKit are in, the same calendars read over CalDAV
    /// go, with their app-specific passwords. Their picked colours and the new event's calendar
    /// stay, as both read the same calendars under the same keys (`CalendarKey`). Nothing is revoked
    /// at Apple; the password just stops being used. An account kept here is tried again at the
    /// next launch or 연결; meanwhile its calendars show twice.
    private func replaceCalDAVICloud() async {
        let context = ModelContext(container)
        let models = (try? context.fetch(FetchDescriptor<CalendarAccount>())) ?? []
        // With two or more, one is another Apple ID, and its default calendars ("캘린더") share keys with
        // this one's: none is replaced, all keep working.
        let old = EventKitProvider.calDAVAccounts(models).map(\.id)
        guard old.count == 1, let id = old.first, EventKitProvider.isAuthorized, accounts.contains(where: { $0.id == EventKitProvider.accountID }) else { return }
        // Only over a read just made, with calendars in it: an iPhone signed out of iCloud would otherwise lose them.
        // Its reload also moves keys and styles first, so 연결 해제 below finds them shared and keeps them.
        var fresh = false
        await serially { [self] in fresh = await sync(EventKitProvider.accountID) }
        guard fresh, let new = accounts.first(where: { $0.id == EventKitProvider.accountID }), new.calendarCount > 0 else { return }
        // Changes still waiting for that account go out over CalDAV first.
        if networkReachable { await sendUnsentWrites() }
        let signedIn = Set(calendarKeys.filter { $0.key.hasPrefix(EventKitProvider.accountID + "|") }.values)
        // Calendars this device's iCloud does not have are another Apple ID's: that account stays on CalDAV.
        guard Set(calendarKeys.filter { $0.key.hasPrefix(id + "|") }.values).isSubset(of: signedIn) else { return }
        // A change that could not go (offline, refused), or one saved during the waits above, is never
        // dropped: the account stays until it is sent or discarded.
        guard await !writer.pending.contains(where: { write in
            guard write.accountID == id else { return false }
            if case .sent = write.status { return false }
            return true
        }) else { return }
        Self.log.info("Replacing CalDAV iCloud account \(id, privacy: .private) with EventKit")
        await disconnect(id)
    }

    /// Asks for access to the Mac's reminders (the system prompt, the first time), then imports the lists.
    func addReminders() async {
        addingKind = .reminders
        addState = .signingIn
        guard await reminders.requestAccess() else {
            addState = .failed(CalendarSyncError.remindersAccessDenied.message)
            return
        }
        do {
            try await importAccount("reminders:local", provider: .reminders, email: "미리알림")
        } catch {
            addState = .failed("미리알림을 가져오지 못했어요. 다시 시도해 주세요.")
        }
    }

    /// Records the account and runs its first sync, reporting progress in `addState`.
    private func importAccount(_ accountID: String, provider: CalendarProviderKind, email: String) async throws {
        problems[accountID] = nil
        try await engineTask.value.upsertAccount(id: accountID, provider: provider, email: email)
        addState = .importing(email: email)
        reload()
        await serially { [self] in
            isSyncing = true
            status = .syncing
            await sync(accountID)
            isSyncing = false
            reload()
        }
        // The person may have closed the page meanwhile; then there is nothing to report.
        if addState == .importing(email: email) {
            addState = .done(email: email, calendars: accounts.first { $0.id == accountID }?.calendarCount ?? 0)
        }
    }

    /// "다시 시도" on a failed Google sign-in: same account as before when it was a reconnect.
    func retryAdd(authenticate: (URL, String) async throws -> URL) async {
        await addGoogleAccount(loginHint: lastLoginHint, authenticate: authenticate)
    }

    func resetAddState() {
        addState = .idle
    }

    /// Waits for any sync in progress, then removes the account and its cache.
    func disconnect(_ accountID: String) async {
        await serially { [self] in
            switch accounts.first(where: { $0.id == accountID })?.provider {
            case .google?:
                // Memos still sync through Google Drive with this account: its sign-in stays for that
                // (`forgetDriveSignIn` clears it once they stop).
                guard defaults.string(forKey: Self.driveAccountKey) != accountID else { break }
                if let saved = tokens.load(accountID), let oauth { await oauth.revoke(saved) }
                tokens.delete(accountID)
            case .icloud?:
                credentials.delete(accountID)
            case .reminders?, nil:
                break
            }
            // With no network account left, an old timeout no longer says anything.
            if !accounts.contains(where: { $0.id != accountID && Self.usesNetwork($0) }) { lastTryWasOffline = false }
            problems[accountID] = nil
            try? await engineTask.value.removeAccount(id: accountID)
            CalendarStyles.remove(account: accountID, keys: calendarKeys, in: defaults)
            reload()
        }
    }

    // MARK: - Google Drive for memos

    /// The Google account memos and ToDos sync through (`DeviceSync`, `PhoneSync`), by account id.
    /// Read here too, so 연결 해제 of that calendar account keeps the sign-in Drive still uses.
    static let driveAccountKey = "syncDriveAccount"

    /// Whether the account's sign-in already allows Drive's app folder. A token saved before the
    /// permissions were kept counts as not: signing in once more tells.
    func allowsDrive(_ accountID: String) -> Bool {
        tokens.load(accountID)?.scopes?.contains(DriveSyncStore.scope) == true
    }

    /// Google sign-in for Drive's app folder, as `addGoogleAccount` for the calendar. The tokens go
    /// under the same id a calendar account of the same person has, and keep its permissions, so
    /// one sign-in serves both. Such an account is not added to the calendars.
    func signInToDrive(loginHint: String?, authenticate: (URL, String) async throws -> URL) async throws -> (id: String, email: String) {
        guard let oauth else { throw CalendarSyncError.needsReauth }
        let drive = GoogleOAuth(clientID: oauth.clientID, purpose: .drive)
        let pkce = GoogleOAuth.PKCE()
        let state = UUID().uuidString
        let callback = try await authenticate(drive.authorizationURL(pkce: pkce, state: state, loginHint: loginHint), drive.callbackScheme)
        guard let code = drive.code(fromCallback: callback, state: state) else { throw CalendarSyncError.invalidResponse }
        let newTokens = try await drive.exchange(code: code, pkce: pkce)
        guard let identity = newTokens.identity else { throw CalendarSyncError.invalidResponse }
        let accountID = "google:" + identity.id
        try tokens.save(newTokens, for: accountID)
        return (accountID, identity.email)
    }

    /// Access tokens for Drive; refreshing them asks for the app folder, not the calendar.
    func driveSession(_ accountID: String) -> GoogleSession? {
        oauth.map { GoogleSession(accountID: accountID, oauth: GoogleOAuth(clientID: $0.clientID, purpose: .drive), store: tokens) }
    }

    /// Drive no longer uses the account: its sign-in goes too, unless it is a calendar account. Only
    /// forgotten here, not revoked as 연결 해제 does: a revoke takes the app's whole access to the
    /// account away, which this person's other devices may still sync with.
    func forgetDriveSignIn(_ accountID: String) {
        guard !accounts.contains(where: { $0.id == accountID }) else { return }
        tokens.delete(accountID)
    }

    // MARK: - Writing events

    /// How much of a repeating event a change or a delete reaches.
    enum WriteScope: Hashable { case thisOccurrence, thisAndFollowing, allOccurrences }

    /// Calendars a new or changed event can go to: Google and iCloud calendars that are not
    /// read-only, of accounts that are still signed in.
    var writableSources: [(Account, [Source])] {
        sourcesByAccount
            .filter { account, _ in account.provider != .reminders && account.status != .needsReauth }
            .map { account, sources in (account, sources.filter { !$0.isReadOnly && !$0.isHoliday }) }
            .filter { !$0.1.isEmpty }
    }

    func isWritable(_ sourceID: String) -> Bool {
        writableSources.contains { $0.1.contains { $0.id == sourceID } }
    }

    /// Why an event in a calendar that `isWritable` turns down cannot be changed here.
    func readOnlyReason(_ sourceID: String) -> String {
        let source = sources[sourceID]
        if source?.isReminderList == true { return "미리알림 앱에서 고쳐 주세요" }
        if source?.isHoliday == true { return "읽기 전용 캘린더예요" }
        if let source, accounts.first(where: { $0.id == source.accountID })?.status == .needsReauth {
            return "계정을 다시 연결하면 고칠 수 있어요"
        }
        return "보기만 할 수 있는 캘린더예요"
    }

    /// `09:30` before a timed title in a month cell; nil for a reminder with no time of day.
    func cellTime(_ occurrence: EventOccurrence, calendar: Calendar) -> String? {
        let start = occurrence.start
        if sources[occurrence.sourceID]?.isReminderList == true, start == calendar.startOfDay(for: start) { return nil }
        return DateText.shortClock(start, calendar: calendar)
    }

    /// The stored event an occurrence on screen came from.
    func event(id: String) -> EventSnapshot? {
        snapshotsByID[id]
    }

    var isOffline: Bool { !networkReachable }

    /// The change to this event that has not reached its calendar yet, if there is one.
    func unsentWrite(for occurrence: EventOccurrence) -> PendingWrite? {
        guard !unsentByKey.isEmpty, let event = event(id: occurrence.eventID) else { return nil }
        return unsentByKey[event.sourceID + ":" + (event.recurringEventID ?? event.remoteID)]
    }

    func isUnsent(_ occurrence: EventOccurrence) -> Bool {
        unsentWrite(for: occurrence) != nil
    }

    /// The calendar new events start in (설정 › 일반), or nil for the one saved to last. Set to a
    /// calendar id; kept as that calendar's key, so other devices and engines find the same calendar.
    var preferredNewEventSource: String? {
        didSet {
            let key = preferredNewEventSource.map { calendarKeys[$0] ?? $0 }
            SyncedSettings.set(key.map(SettingValue.string), forKey: NewEventCalendar.preferredKey, in: defaults)
        }
    }

    /// The calendar picked in 설정 while it can still be written; nil reads 마지막으로 쓴 캘린더.
    var chosenNewEventSource: Source? {
        preferredSourceID.flatMap { isWritable($0) ? sources[$0] : nil }
    }

    /// The calendar id the kept choice (a key, or an id from before keys) means here.
    private var preferredSourceID: String? {
        NewEventCalendar.sourceID(for: preferredNewEventSource, keys: calendarKeys, writable: writableSources.flatMap { $0.1.map(\.id) })
    }

    /// Another device's settings arrived (`DeviceSync`): reminders, the new event's calendar and
    /// the calendars' colours as stored now.
    func takeSyncedSettings() {
        let completed = defaults.bool(forKey: SharedSettings.showsCompletedReminders)
        if completed != showsCompletedReminders { showsCompletedReminders = completed }
        let preferred = defaults.string(forKey: NewEventCalendar.preferredKey)
        if preferred != preferredNewEventSource { preferredNewEventSource = preferred }
        reload()
    }

    /// The calendar a new event starts in: the one chosen in 설정 while it can still be written,
    /// otherwise the one saved to last, while that can.
    var defaultSourceForNewEvent: String? {
        NewEventCalendar.pick(preferred: preferredSourceID, last: defaults.string(forKey: NewEventCalendar.lastKey),
                              writable: writableSources.flatMap { $0.1.map(\.id) })
    }

    func rememberSource(_ sourceID: String) {
        defaults.set(sourceID, forKey: NewEventCalendar.lastKey)
    }

    /// Syncs the account of `sourceID` now, after whatever is queued.
    func resync(sourceID: String) async {
        guard let accountID = sources[sourceID]?.accountID else { return }
        await serially { [self] in
            await sync(accountID)
            reload()
        }
    }

    /// Saves the editor's event. It shows at once (laid over the cache) and goes to the provider
    /// behind the screen; a refusal comes back later as a failed unsent change and a toast.
    func save(_ editor: EventEditorModel, scope: WriteScope) async throws {
        guard let source = sources[editor.fields.sourceID] else { throw CalendarSyncError.readOnly }
        try checkCanSend(source.accountID)
        let draft = editor.draft()
        if let event = editor.event, let occurrence = editor.occurrence {
            let scope = Self.editScope(scope, occurrence: occurrence, event: event, calendar: calendar)
            await writer.update(event, to: draft, scope: scope, in: reference(source), accountID: source.accountID)
        } else {
            await writer.create(draft, in: reference(source), accountID: source.accountID)
        }
        saved()
    }

    func delete(_ occurrence: EventOccurrence, scope: WriteScope) async throws {
        guard let source = sources[occurrence.sourceID], let event = event(id: occurrence.eventID) else { throw CalendarSyncError.readOnly }
        try checkCanSend(source.accountID)
        await writer.delete(event, scope: Self.editScope(scope, occurrence: occurrence, event: event, calendar: calendar),
                            in: reference(source), accountID: source.accountID)
        saved()
    }

    /// An account that must be connected again would hold the change unsent with no word, so it
    /// is refused here, in the editor, as before.
    private func checkCanSend(_ accountID: String) throws {
        if accounts.first(where: { $0.id == accountID })?.status == .needsReauth { throw CalendarSyncError.needsReauth }
        _ = try provider(for: accountID)
    }

    /// Shows a change just saved, then sends it.
    private func saved() {
        reload()
        Task {
            try? await Task.sleep(for: Self.unsentGrace)
            updateUnsentShown()
        }
        Task { await sendWaitingWrites() }
    }

    /// Sends what waits and brings the accounts it reached back in, behind any sync running.
    func sendWaitingWrites() async {
        // Not held back offline: an EventKit change is written on the device itself, and an
        // offline network account holds only its own changes.
        let reached = await sendUnsentWrites()
        // Sent or refused shows now, not after the sync queued behind others.
        reload()
        await serially { [self] in
            for accountID in reached { await sync(accountID) }
            reload()
        }
    }

    private func updateUnsentShown() {
        let now = Date.now
        // Offline holds back only network accounts' changes; EventKit and reminders write on the device.
        let onDevice = Set(accounts.filter { !Self.usesNetwork($0) }.map(\.id))
        showsUnsentWrites = unsentWrites.contains {
            (isOffline && !onDevice.contains($0.accountID)) || $0.isFailed || now.timeIntervalSince($0.createdAt) >= Double(Self.unsentGrace.components.seconds)
        }
        if !showsUnsentWrites { showsUnsentList = false }
    }

    struct WriteFailure: Equatable {
        let id = UUID()
        let message: String
    }

    /// Raises the toast for changes refused since the queue was last read.
    private func noteNewFailures() {
        let failed = unsentWrites.filter(\.isFailed)
        defer { knownFailures = Set(failed.map(\.id)) }
        guard let known = knownFailures else { return }
        let fresh = failed.filter { !known.contains($0.id) }
        guard let first = fresh.first else { return }
        let title = first.draft?.title ?? first.event?.title ?? ""
        newFailure = WriteFailure(message: fresh.count == 1
            ? "\(title.isEmpty ? "제목 없는" : "'\(title)'") 일정을 캘린더에 보내지 못했어요."
            : "일정 \(fresh.count)건을 캘린더에 보내지 못했어요.")
    }

    #if DEBUG
    /// For `WriteCheck`: sends until nothing that can go now still waits.
    func settleWrites() async {
        for _ in 0..<50 {
            await sendWaitingWrites()
            if await !writer.pending.contains(where: { $0.status == .waiting }) { return }
            try? await Task.sleep(for: .milliseconds(200))
        }
    }
    #endif

    /// Clears the toast, unless a newer one took its place meanwhile.
    func dismissFailure(_ failure: WriteFailure) {
        if newFailure == failure { newFailure = nil }
    }

    /// Gives a refused change another go on the next round.
    func retryWrite(_ id: UUID) {
        Task {
            await writer.retry(id)
            // Refused again, it is news again.
            knownFailures?.remove(id)
            reload()
            await syncAll()
        }
    }

    /// Drops a change that will not be sent (and later changes to the same event).
    func discardWrite(_ id: UUID) {
        Task {
            await writer.discard(id)
            reload()
        }
    }

    private func reference(_ source: Source) -> RemoteCalendar.Reference {
        RemoteCalendar.Reference(sourceID: source.id, remoteID: source.remoteID, timeZone: source.timeZone)
    }

    /// Sends the queue and returns the accounts it reached, for the sync that follows.
    @discardableResult
    private func sendUnsentWrites() async -> [String] {
        await writer.flush(calendar: calendar) { [weak self] accountID in
            guard let self else { throw CalendarSyncError.offline }
            return try await MainActor.run { try self.provider(for: accountID) }
        }
    }

    /// The occurrence as the provider knows it: a changed occurrence by where it was meant to start.
    private static func editScope(_ scope: WriteScope, occurrence: EventOccurrence, event: EventSnapshot, calendar: Calendar) -> EditScope {
        var original = occurrence.start
        if event.recurringEventID != nil {
            original = event.originalStartDay.flatMap { DayKey.date($0, calendar: calendar) } ?? event.originalStart ?? original
        }
        switch scope {
        case .thisOccurrence: return .thisOccurrence(originalStart: original)
        case .thisAndFollowing: return .thisAndFollowing(originalStart: original)
        case .allOccurrences: return .allOccurrences
        }
    }

    /// Draws a calendar with `style`; an empty style follows the provider again. Other devices follow through the synced settings.
    /// Kept in the shared defaults: the event cache and the calendar sync are not touched.
    func setStyle(_ sourceID: String, _ style: CalendarStyle) {
        guard let source = sources[sourceID], !source.isHoliday, source.style != style else { return }
        CalendarStyles.set(style, for: sourceID, key: calendarKeys[sourceID], in: defaults)
        sources[sourceID] = source.restyled(style)
    }

    func setVisible(_ sourceID: String, _ visible: Bool) {
        let context = ModelContext(container)
        guard let source = try? context.fetch(FetchDescriptor<CalendarSource>(predicate: #Predicate { $0.id == sourceID })).first else { return }
        source.isVisible = visible
        try? context.save()
        reload()
    }
}

extension CalendarProviderKind {
    /// The tag beside an account: `Google`, `iCloud`, `이 Mac`.
    var label: String {
        switch self {
        case .google: "Google"
        case .icloud: "iCloud"
        case .reminders: "이 Mac"
        }
    }
}
