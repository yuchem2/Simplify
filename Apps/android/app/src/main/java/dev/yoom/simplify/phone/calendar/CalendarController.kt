package dev.yoom.simplify.phone.calendar

import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.yoom.simplify.core.caldav.CalDAVClient
import dev.yoom.simplify.core.caldav.CalDAVCredentials
import dev.yoom.simplify.core.calendar.CalendarAccount
import dev.yoom.simplify.core.calendar.CalendarCache
import dev.yoom.simplify.core.calendar.CalendarChanges
import dev.yoom.simplify.core.calendar.CalendarKey
import dev.yoom.simplify.core.calendar.CalendarLook
import dev.yoom.simplify.core.calendar.CalendarProvider
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.CalendarStyle
import dev.yoom.simplify.core.calendar.CalendarStyles
import dev.yoom.simplify.core.calendar.DayKey
import dev.yoom.simplify.core.calendar.EditScope
import dev.yoom.simplify.core.calendar.EventDraft
import dev.yoom.simplify.core.calendar.EventEditor
import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.EventWriter
import dev.yoom.simplify.core.calendar.NewEventCalendar
import dev.yoom.simplify.core.calendar.OccurrenceBuilder
import dev.yoom.simplify.core.calendar.PendingOverlay
import dev.yoom.simplify.core.calendar.PendingWrite
import dev.yoom.simplify.core.calendar.RemoteCalendar
import dev.yoom.simplify.core.calendar.UnsentWrites
import dev.yoom.simplify.core.calendar.isFailed
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.sync.SettingValue
import dev.yoom.simplify.core.sync.SyncedSettings
import dev.yoom.simplify.data.GoogleAuthorizer
import dev.yoom.simplify.data.GoogleScopes
import dev.yoom.simplify.phone.PhoneApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * Accounts, calendars, sync, and the events on screen (Swift's `CalendarController`, without reminders and
 * EventKit: on Android Google signs in through Play services and iCloud over CalDAV with an app-specific
 * password). Compose state, read and changed on the main thread; the cache and the network are used on
 * `Dispatchers.IO`. Sync, add and disconnect run one after another ([queue]).
 */
class CalendarController(private val app: PhoneApp) {
    /** Account work outlives the sheet or tab that started it: leaving mid-way must not strand it. */
    val work: kotlinx.coroutines.CoroutineScope get() = app.scope

    data class Account(
        val id: String,
        val provider: CalendarProviderKind,
        val email: String,
        val status: CalendarAccount.Status,
        val lastSyncedAt: Instant?,
        val calendarCount: Int,
    ) {
        /** `Google · me@example.com`. */
        val title: String get() = "${provider.label} · $email"
    }

    data class Source(
        val id: String,
        val accountID: String,
        /** The provider's calendar id and zone, for writing to it. */
        val remoteID: String,
        val timeZone: String?,
        val name: String,
        /** How it is drawn: [style] over the provider's colour. */
        val look: CalendarLook,
        /** The palette colour nearest the provider's own. */
        val autoPalette: Palette,
        /** The colour and shape picked (설정 › 캘린더); empty fields follow the provider. */
        val style: CalendarStyle,
        val isVisible: Boolean,
        val isReadOnly: Boolean,
        val isHoliday: Boolean,
    ) {
        fun restyled(style: CalendarStyle) = copy(look = style.look(autoPalette, isHoliday), style = style)

        /** `파랑`, `자동 · 파랑` while the colour follows the provider, the shape after it once picked (`파랑 · 세모`). */
        val styleLabel: String
            get() = (if (style.hasColor) listOf(look.name) else listOf("자동", look.name)).plus(listOfNotNull(style.shape?.label)).joinToString(" · ")
    }

    sealed interface Status {
        data object NoAccounts : Status
        data object Syncing : Status
        data class UpToDate(val last: Instant?) : Status
        data class NeedsReauth(val email: String) : Status
        data class Offline(val lastSynced: Instant?) : Status
        data class Failed(val email: String) : Status
    }

    sealed interface AddState {
        data object Idle : AddState
        data object SigningIn : AddState
        data class Importing(val email: String) : AddState
        data class Done(val email: String, val calendars: Int) : AddState
        data class Failed(val message: String) : AddState
    }

    /** How much of a repeating event a change or a delete reaches. */
    enum class WriteScope { THIS_OCCURRENCE, THIS_AND_FOLLOWING, ALL_OCCURRENCES }

    data class WriteFailure(val message: String, val id: UUID = UUID.randomUUID())

    private val services get() = app.services
    private val defaults get() = app.services.defaults

    var accounts by mutableStateOf(emptyList<Account>()); private set
    var sources by mutableStateOf(emptyMap<String, Source>()); private set
    /** Each calendar's key across devices and engines ([CalendarKey]), by calendar id. */
    private var calendarKeys = emptyMap<String, String>()
    var status by mutableStateOf<Status>(Status.NoAccounts); private set
    var addState by mutableStateOf<AddState>(AddState.Idle); private set
    /** The kind of account [addState] is about. */
    var addingKind by mutableStateOf(CalendarProviderKind.GOOGLE); private set
    /** The shown days' occurrences, by day. */
    var slots by mutableStateOf(emptyMap<Instant, List<OccurrenceBuilder.Slot>>()); private set
    var holidayDays by mutableStateOf(emptySet<Instant>()); private set
    /** The last sync error of each account, in words, until a sync of that account succeeds. */
    var problems by mutableStateOf(emptyMap<String, String>()); private set
    /** Changes that have not reached their provider yet: waiting, or refused. */
    var unsentWrites by mutableStateOf(emptyList<PendingWrite>()); private set
    /** Unsent changes worth a word in the header: while offline, once refused, or after [UnsentWrites.GRACE]. */
    var showsUnsentWrites by mutableStateOf(false); private set
    /** Changes the calendar refused since last time, for the toast. */
    var newFailure by mutableStateOf<WriteFailure?>(null); private set
    /** The 보내지 못한 일정 list, opened from the header or the toast. */
    var showsUnsentList by mutableStateOf(false)
    /** The calendar new events start in (설정 › 새 일정), kept as its key; null for the one saved to last. */
    var preferredNewEventSource by mutableStateOf(defaults[NewEventCalendar.PREFERRED_KEY] as? String); private set
    var isOffline by mutableStateOf(false); private set

    /** Refused changes already told about; null until the queue is first read, so older ones do not pop up again. */
    private var knownFailures: Set<UUID>? = null
    private var unsentByKey = emptyMap<String, PendingWrite>()
    /** The visible calendars' events with unsent changes on top. */
    private var snapshots = emptyList<EventSnapshot>()
    private var snapshotsByID = emptyMap<String, EventSnapshot>()
    private var shownDays = emptyList<Instant>()
    private var calendar: SimplifyCalendar = app.model.calendar
    private var isSyncing = false
    private var syncAllPending = false
    /** The last request failed for lack of network; shown, but never stops the next try. */
    private var lastTryWasOffline = false
    private var loop: Job? = null
    private val queue = Mutex()
    private var reloadGeneration = 0
    private var slotGeneration = 0
    /** Every event change goes through here, so offline changes wait and go out in order. Used on the main thread. */
    private val writer = EventWriter(File(services.files, "PendingWrites.json"))

    init {
        val connectivity = services.app.getSystemService(ConnectivityManager::class.java)
        isOffline = connectivity.activeNetwork == null
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                app.scope.launch { networkChanged(true) }
            }

            override fun onLost(network: Network) {
                app.scope.launch { networkChanged(false) }
            }
        })
        reload()
    }

    private suspend fun networkChanged(reachable: Boolean) {
        val cameBack = isOffline && reachable
        isOffline = !reachable
        updateUnsentShown()
        if (cameBack) syncAll() else reloadNow()
    }

    val sourcesByAccount: List<Pair<Account, List<Source>>>
        get() = accounts.map { account -> account to sources.values.filter { it.accountID == account.id }.sortedBy { it.name } }

    // Showing days

    /** The days on screen changed (another month, or the calendar's first weekday). */
    fun show(days: List<Instant>, calendar: SimplifyCalendar) {
        if (days == shownDays && calendar == this.calendar) return
        this.calendar = calendar
        shownDays = days
        app.scope.launch { rebuildSlots() }
    }

    fun reload() {
        app.scope.launch { reloadNow() }
    }

    private class Read(val accounts: List<CalendarAccount>, val sources: List<dev.yoom.simplify.core.calendar.CalendarSource>,
                       val keys: Map<String, String>, val styles: Map<String, CalendarStyle>, val snapshots: List<EventSnapshot>)

    private suspend fun reloadNow() {
        val generation = ++reloadGeneration
        val read = withContext(Dispatchers.IO) {
            val cache = services.cache
            val accountRows = cache.accounts().sortedBy { it.createdAt }
            val sourceRows = cache.sources()
            val keys = CalendarKey.keys(sourceRows, accountRows)
            // Choices kept by calendar id before keys move to the key; nothing happens once they have.
            CalendarStyles.migrate(keys, defaults)
            NewEventCalendar.migrate(keys, defaults)
            Read(accountRows, sourceRows, keys, CalendarStyles.all(defaults), CalendarCache.visibleSnapshots(cache))
        }
        // A newer reload has started meanwhile; it brings its own.
        if (generation != reloadGeneration) return
        val shownBefore = snapshots
        val sourcesBefore = sources
        calendarKeys = read.keys
        preferredNewEventSource = defaults[NewEventCalendar.PREFERRED_KEY] as? String
        sources = read.sources.associate { s ->
            val style = if (s.isHoliday) CalendarStyle() else CalendarStyles.style(s.id, read.keys[s.id], read.styles) ?: CalendarStyle()
            s.id to Source(s.id, s.accountID, s.remoteID, s.timeZone, s.name, style.look(s.palette, s.isHoliday), s.palette, style,
                s.isVisible, s.isReadOnly, s.isHoliday)
        }
        accounts = read.accounts.filter { it.provider != CalendarProviderKind.REMINDERS }.map { a ->
            Account(a.id, a.provider, a.email, a.status, a.lastSyncedAt, read.sources.count { it.accountID == a.id })
        }
        if (!isSyncing) status = settledStatus()
        // The changes that have not come back from the provider, laid over the cache.
        val pending = writer.pending
        val shownWrites = pending.filter { it.isWaiting || it.isSent }
        val calendar = calendar
        val shown = if (shownWrites.isEmpty()) read.snapshots
            else withContext(Dispatchers.Default) { PendingOverlay.apply(shownWrites, read.snapshots, calendar) }
        if (generation != reloadGeneration) return
        setUnsent(pending.filter { !it.isSent })
        noteNewFailures()
        val visible = shown.filter { sources[it.sourceID]?.isVisible == true }
        if (visible != snapshots) {
            snapshots = visible
            snapshotsByID = visible.groupBy { it.id }.mapValues { it.value.first() }
        }
        if (visible != shownBefore || sources != sourcesBefore) dev.yoom.simplify.widget.SimplifyWidgets.refresh(services.app)
        rebuildSlots()
    }

    private fun setUnsent(writes: List<PendingWrite>) {
        unsentWrites = writes
        updateUnsentShown()
        val byKey = mutableMapOf<String, PendingWrite>()
        for (write in writes) {
            val kind = write.kind
            val key = if (kind is PendingWrite.Kind.Create) write.calendar.sourceID + ":" + kind.id
                else write.event?.let { write.calendar.sourceID + ":" + (it.recurringEventID ?: it.remoteID) }
            // A refused write says more than the waiting ones behind it.
            if (key != null && byKey[key]?.isFailed != true) byKey[key] = write
        }
        unsentByKey = byKey
    }

    private suspend fun rebuildSlots() {
        val days = shownDays
        if (days.isEmpty()) return
        val generation = ++slotGeneration
        val calendar = calendar
        val shown = snapshots
        val holidaySources = sources.values.filter { it.isHoliday }.map { it.id }.toSet()
        val (bySlot, holidays) = withContext(Dispatchers.Default) {
            val range = DateInterval(days.first(), calendar.addDays(days.last(), 1))
            val occurrences = OccurrenceBuilder.occurrences(shown, range, calendar)
            val byDay = OccurrenceBuilder.byDay(occurrences, days, calendar)
            byDay to byDay.filterValues { list -> list.any { it.occurrence.sourceID in holidaySources } }.keys
        }
        if (generation != slotGeneration) return
        slots = bySlot
        holidayDays = holidays
    }

    private fun settledStatus(): Status {
        if (accounts.isEmpty()) return Status.NoAccounts
        accounts.firstOrNull { it.status == CalendarAccount.Status.NEEDS_REAUTH }?.let { return Status.NeedsReauth(it.email) }
        accounts.firstOrNull { problems[it.id] != null }?.let { return Status.Failed(it.email) }
        val last = accounts.mapNotNull { it.lastSyncedAt }.minOrNull()
        return if (!isOffline && !lastTryWasOffline) Status.UpToDate(last) else Status.Offline(last)
    }

    // Sync

    /** The app came to the front: syncs now (unless one just ran), then every minute while it stays there. */
    fun resumed() {
        if (loop != null) return
        loop = app.scope.launch {
            val recent = (status as? Status.UpToDate)?.last?.let { Duration.between(it, Instant.now()) < Duration.ofSeconds(30) } == true
            if (recent) delay(60_000)
            while (isActive) {
                // Its own job: going behind stops the timer, never a round half way through sending a change.
                app.scope.launch { syncAll() }
                delay(60_000)
            }
        }
    }

    /** Behind: the minute timer stops; a sync under way finishes. */
    fun paused() {
        loop?.cancel()
        loop = null
    }

    suspend fun syncAll() {
        // The screenshot sample's calendars are made up: nothing to reach.
        if (services.isSample) return
        // A timer tick or a return to the app while a sync is queued or running adds nothing.
        if (syncAllPending) return
        syncAllPending = true
        // Cancelled while waiting its turn, the flag must not stay up and stop every later round.
        try {
            serially {
                syncAllPending = false
                val ready = accounts.filter { it.status != CalendarAccount.Status.NEEDS_REAUTH && !isOffline }
                if (ready.isEmpty()) {
                    reloadNow()
                    return@serially
                }
                isSyncing = true
                status = Status.Syncing
                try {
                    // Changes still waiting go out first, so this round brings them back.
                    sendUnsentWrites()
                    for (account in ready) sync(account.id)
                } finally {
                    isSyncing = false
                }
                reloadNow()
            }
        } finally {
            syncAllPending = false
        }
    }

    /** Runs [work] after everything queued before it has finished. */
    private suspend fun serially(work: suspend () -> Unit) = queue.withLock { work() }

    /** True when the account was read in full just now. */
    private suspend fun sync(accountID: String): Boolean {
        try {
            val provider = try {
                withContext(Dispatchers.IO) { services.provider(accountID) }
            } catch (e: CalendarSyncError.NeedsReauth) {
                // The sign-in is gone (no password kept): mark the account so 다시 연결 shows.
                withContext(Dispatchers.IO) { services.engine.markNeedsReauth(accountID) }
                throw e
            }
            val started = Instant.now()
            withContext(Dispatchers.IO) { services.engine.sync(accountID, provider, calendar) }
            // What was written before this sync is in the cache now.
            writer.didSync(accountID, started)
            problems = problems - accountID
            lastTryWasOffline = false
            reloadNow()
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: CalendarSyncError.Offline) {
            lastTryWasOffline = true
        } catch (e: Exception) {
            // Shown on the account; the next round tries again.
            problems = problems + (accountID to ((e as? CalendarSyncError)?.message ?: "일정을 맞추지 못했어요."))
            android.util.Log.w("CalendarSync", "sync failed: ${e::class.simpleName}")
        }
        reloadNow()
        return false
    }

    // Accounts

    /**
     * Google sign-in for the calendar through Play services, then the account's first import. [loginHint]
     * reconnects a known account.
     */
    suspend fun addGoogleAccount(authorizer: GoogleAuthorizer, loginHint: String? = null) {
        addingKind = CalendarProviderKind.GOOGLE
        addState = AddState.SigningIn
        try {
            val result = authorizer.authorize(GoogleScopes.CALENDAR, loginHint)
            if (result == null) {
                addState = AddState.Idle // The person closed Google's screen.
                return
            }
            if (GoogleScopes.CALENDAR !in result.grantedScopes) {
                addState = AddState.Failed(CalendarSyncError.MissingCalendarPermission.message)
                return
            }
            val token = result.accessToken ?: throw CalendarSyncError.InvalidResponse
            val identity = withContext(Dispatchers.IO) { GoogleAuthorizer.userInfo(services.http, token) }
            if (identity == null) {
                addState = AddState.Failed("계정 정보를 읽지 못했어요. 다시 시도해 주세요.")
                return
            }
            importAccount("google:${identity.first}", CalendarProviderKind.GOOGLE, identity.second)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CalendarSyncError) {
            addState = AddState.Failed(e.message)
        } catch (e: Exception) {
            addState = AddState.Failed("로그인하지 못했어요. 인터넷 연결을 확인하고 다시 시도해 주세요.")
        }
    }

    /** iCloud over CalDAV with an Apple ID and an app-specific password, kept on this device only. Also how it is connected again. */
    suspend fun addICloudAccount(appleID: String, password: String) {
        addingKind = CalendarProviderKind.ICLOUD
        addState = AddState.SigningIn
        val login = CalDAVCredentials(appleID.trim(), password.filter { !it.isWhitespace() })
        try {
            val accountID = withContext(Dispatchers.IO) {
                val found = CalDAVClient(services.http, login).discover()
                val id = "icloud:${found.principal}"
                services.passwords.save(login.copy(home = found.home.toString()), id)
                id
            }
            importAccount(accountID, CalendarProviderKind.ICLOUD, login.username)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CalendarSyncError.NeedsReauth) {
            addState = AddState.Failed("Apple ID나 앱 전용 암호가 맞지 않아요. Apple ID 암호가 아니라 앱 전용 암호를 넣어 주세요.")
        } catch (e: CalendarSyncError) {
            addState = AddState.Failed(e.message)
        } catch (e: Exception) {
            addState = AddState.Failed("연결하지 못했어요. 인터넷 연결을 확인하고 다시 시도해 주세요.")
        }
    }

    /** Records the account and runs its first sync, reporting progress in [addState]. */
    private suspend fun importAccount(accountID: String, provider: CalendarProviderKind, email: String) {
        problems = problems - accountID
        withContext(Dispatchers.IO) { services.engine.upsertAccount(accountID, provider, email) }
        addState = AddState.Importing(email)
        reloadNow()
        serially {
            isSyncing = true
            status = Status.Syncing
            try {
                sync(accountID)
            } finally {
                isSyncing = false
            }
            reloadNow()
        }
        // The person may have left meanwhile; then there is nothing to report.
        if (addState == AddState.Importing(email)) {
            addState = AddState.Done(email, accounts.firstOrNull { it.id == accountID }?.calendarCount ?: 0)
        }
    }

    fun resetAddState() {
        addState = AddState.Idle
    }

    /** Waits for any sync in progress, then removes the account and its cache. */
    suspend fun disconnect(accountID: String) = serially {
        val account = accounts.firstOrNull { it.id == accountID }
        withContext(Dispatchers.IO) {
            when (account?.provider) {
                // Memos still sync through Google Drive with this account: its access stays for that.
                CalendarProviderKind.GOOGLE -> if (defaults[DRIVE_ACCOUNT_KEY] != accountID) GoogleAuthorizer.revoke(services.app, account.email)
                CalendarProviderKind.ICLOUD -> services.passwords.delete(accountID)
                else -> {}
            }
            services.engine.removeAccount(accountID)
        }
        // With no account left, an old timeout no longer says anything.
        if (accounts.none { it.id != accountID }) lastTryWasOffline = false
        problems = problems - accountID
        CalendarStyles.remove(accountID, calendarKeys, defaults)
        reloadNow()
    }

    // Writing events

    /** Calendars a new or changed event can go to: ones that are not read-only, of accounts still signed in. */
    val writableSources: List<Pair<Account, List<Source>>>
        get() = sourcesByAccount
            .filter { (account, _) -> account.status != CalendarAccount.Status.NEEDS_REAUTH }
            .map { (account, list) -> account to list.filter { !it.isReadOnly && !it.isHoliday } }
            .filter { it.second.isNotEmpty() }

    fun isWritable(sourceID: String): Boolean = writableSources.any { (_, list) -> list.any { it.id == sourceID } }

    /** Why an event in a calendar that [isWritable] turns down cannot be changed here. */
    fun readOnlyReason(sourceID: String): String {
        val source = sources[sourceID]
        if (source?.isHoliday == true) return "읽기 전용 캘린더예요"
        if (source != null && accounts.firstOrNull { it.id == source.accountID }?.status == CalendarAccount.Status.NEEDS_REAUTH) {
            return "계정을 다시 연결하면 고칠 수 있어요"
        }
        return "보기만 할 수 있는 캘린더예요"
    }

    /** The stored event an occurrence on screen came from. */
    fun event(id: String): EventSnapshot? = snapshotsByID[id]

    /** The change to this event that has not reached its calendar yet, if there is one. */
    fun unsentWrite(occurrence: EventOccurrence): PendingWrite? {
        if (unsentByKey.isEmpty()) return null
        val event = event(occurrence.eventID) ?: return null
        return unsentByKey[event.sourceID + ":" + (event.recurringEventID ?: event.remoteID)]
    }

    fun isUnsent(occurrence: EventOccurrence) = unsentWrite(occurrence) != null

    /** Sets the calendar new events start in (null: the one saved to last), kept as its key so other devices find it. */
    fun choosePreferred(sourceID: String?) {
        val key = sourceID?.let { calendarKeys[it] ?: it }
        preferredNewEventSource = key
        SyncedSettings.set(key?.let { SettingValue.Str(it) }, NewEventCalendar.PREFERRED_KEY, defaults)
    }

    /** The calendar id the kept choice means here. */
    private val preferredSourceID: String?
        get() = NewEventCalendar.sourceID(preferredNewEventSource, calendarKeys, writableSources.flatMap { it.second.map(Source::id) })

    /** The calendar picked in 설정 while it can still be written; null reads 마지막으로 쓴 캘린더. */
    val chosenNewEventSource: Source? get() = preferredSourceID?.let { if (isWritable(it)) sources[it] else null }

    /** The calendar a new event starts in: the one chosen while it can still be written, otherwise the one saved to last. */
    val defaultSourceForNewEvent: String?
        get() = NewEventCalendar.pick(preferredSourceID, defaults[NewEventCalendar.LAST_KEY] as? String,
            writableSources.flatMap { it.second.map(Source::id) })

    fun rememberSource(sourceID: String) {
        defaults[NewEventCalendar.LAST_KEY] = sourceID
    }

    /** Another device's settings arrived: the new event's calendar and the calendars' colours as stored now. Writes nothing back. */
    fun takeSyncedSettings() {
        preferredNewEventSource = defaults[NewEventCalendar.PREFERRED_KEY] as? String
        reload()
    }

    /**
     * Saves the editor's event. It shows at once (laid over the cache) and goes to the provider behind the
     * screen; a refusal comes back later as a failed unsent change and a toast.
     */
    suspend fun save(editor: EventEditor, scope: WriteScope) {
        val source = sources[editor.fields.sourceID] ?: throw CalendarSyncError.ReadOnly
        checkCanSend(source.accountID)
        val draft = editor.draft()
        val event = editor.event
        val occurrence = editor.occurrence
        if (event != null && occurrence != null) {
            writer.update(event, draft, editScope(scope, occurrence, event), reference(source), source.accountID)
        } else {
            writer.create(draft, reference(source), source.accountID)
        }
        saved()
    }

    suspend fun delete(occurrence: EventOccurrence, scope: WriteScope) {
        val source = sources[occurrence.sourceID] ?: throw CalendarSyncError.ReadOnly
        val event = event(occurrence.eventID) ?: throw CalendarSyncError.ReadOnly
        checkCanSend(source.accountID)
        writer.delete(event, editScope(scope, occurrence, event), reference(source), source.accountID)
        saved()
    }

    /** An account that must be connected again would hold the change unsent with no word, so it is refused in the editor. */
    private suspend fun checkCanSend(accountID: String) {
        if (accounts.firstOrNull { it.id == accountID }?.status == CalendarAccount.Status.NEEDS_REAUTH) throw CalendarSyncError.NeedsReauth
        withContext(Dispatchers.IO) { services.provider(accountID) }
    }

    /** Shows a change just saved, then sends it. */
    private fun saved() {
        reload()
        app.scope.launch {
            delay(UnsentWrites.GRACE.toMillis())
            updateUnsentShown()
        }
        app.scope.launch { sendWaitingWrites() }
    }

    /** Sends what waits and brings the accounts it reached back in, behind any sync running. */
    private suspend fun sendWaitingWrites() {
        val reached = sendUnsentWrites()
        // Sent or refused shows now, not after the sync queued behind others.
        reloadNow()
        serially {
            for (accountID in reached) sync(accountID)
            reloadNow()
        }
    }

    private fun updateUnsentShown() {
        showsUnsentWrites = UnsentWrites.isShown(unsentWrites, isOffline)
        if (!showsUnsentWrites) showsUnsentList = false
    }

    /** Raises the toast for changes refused since the queue was last read. */
    private fun noteNewFailures() {
        val failed = unsentWrites.filter { it.isFailed }
        val known = knownFailures
        knownFailures = failed.map { it.id }.toSet()
        if (known == null) return
        UnsentWrites.failureMessage(failed.filter { it.id !in known })?.let { newFailure = WriteFailure(it) }
    }

    /** Clears the toast, unless a newer one took its place meanwhile. */
    fun dismissFailure(failure: WriteFailure) {
        if (newFailure == failure) newFailure = null
    }

    /** Gives a refused change another go on the next round. */
    fun retryWrite(id: UUID) {
        app.scope.launch {
            writer.retry(id)
            // Refused again, it is news again.
            knownFailures = knownFailures?.minus(id)
            reloadNow()
            syncAll()
        }
    }

    /** Drops a change that will not be sent (and later changes to the same event). */
    fun discardWrite(id: UUID) {
        writer.discard(id)
        reload()
    }

    private fun reference(source: Source) = RemoteCalendar.Reference(source.id, source.remoteID, source.timeZone)

    /** Sends the queue and returns the accounts it reached, for the sync that follows. */
    private suspend fun sendUnsentWrites(): List<String> =
        writer.flush(calendar) { accountID -> OffMain(withContext(Dispatchers.IO) { services.provider(accountID) }) }

    /** The occurrence as the provider knows it: a changed occurrence by where it was meant to start. */
    private fun editScope(scope: WriteScope, occurrence: EventOccurrence, event: EventSnapshot): EditScope {
        var original = occurrence.start
        if (event.recurringEventID != null) {
            original = event.originalStartDay?.let { DayKey.date(it, calendar) } ?: event.originalStart ?: original
        }
        return when (scope) {
            WriteScope.THIS_OCCURRENCE -> EditScope.ThisOccurrence(original)
            WriteScope.THIS_AND_FOLLOWING -> EditScope.ThisAndFollowing(original)
            WriteScope.ALL_OCCURRENCES -> EditScope.AllOccurrences
        }
    }

    /** Draws a calendar with [style]; an empty style follows the provider again. Other devices follow through the synced settings. */
    fun setStyle(sourceID: String, style: CalendarStyle) {
        val source = sources[sourceID] ?: return
        if (source.isHoliday || source.style == style) return
        CalendarStyles.set(style, sourceID, calendarKeys[sourceID], defaults)
        sources = sources + (sourceID to source.restyled(style))
    }

    fun setVisible(sourceID: String, visible: Boolean) {
        app.scope.launch {
            withContext(Dispatchers.IO) {
                services.cache.source(sourceID)?.let { services.cache.putSource(it.copy(isVisible = visible)) }
            }
            reloadNow()
        }
    }

    /** The writer runs on the main thread; the providers' calls block on the network, so they go to IO. */
    private class OffMain(private val provider: CalendarProvider) : CalendarProvider {
        override suspend fun calendars() = withContext(Dispatchers.IO) { provider.calendars() }
        override suspend fun changes(remote: RemoteCalendar.Reference, syncToken: String?, calendar: SimplifyCalendar): CalendarChanges =
            withContext(Dispatchers.IO) { provider.changes(remote, syncToken, calendar) }
        override suspend fun createEvent(draft: EventDraft, id: String, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) =
            withContext(Dispatchers.IO) { provider.createEvent(draft, id, remote, calendar) }
        override suspend fun updateEvent(event: EventSnapshot, draft: EventDraft, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) =
            withContext(Dispatchers.IO) { provider.updateEvent(event, draft, scope, remote, calendar) }
        override suspend fun deleteEvent(event: EventSnapshot, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) =
            withContext(Dispatchers.IO) { provider.deleteEvent(event, scope, remote, calendar) }
    }

    companion object {
        /** The Google account memos and ToDos sync through ([dev.yoom.simplify.phone.settings.PhoneSync]), by account id. */
        const val DRIVE_ACCOUNT_KEY = "syncDriveAccount"
    }
}

/** The tag beside an account: `Google`, `iCloud`. */
val CalendarProviderKind.label: String
    get() = when (this) {
        CalendarProviderKind.GOOGLE -> "Google"
        CalendarProviderKind.ICLOUD -> "iCloud"
        CalendarProviderKind.REMINDERS -> "미리알림"
    }
