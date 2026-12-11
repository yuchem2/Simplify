package dev.yoom.simplify.phone.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.sync.AttachmentSync
import dev.yoom.simplify.core.sync.DiarySync
import dev.yoom.simplify.core.sync.DriveSyncError
import dev.yoom.simplify.core.sync.DriveSyncStore
import dev.yoom.simplify.core.sync.SyncRecords
import dev.yoom.simplify.core.sync.SyncedSettings
import dev.yoom.simplify.data.GoogleAuthorizer
import dev.yoom.simplify.data.GoogleScopes
import dev.yoom.simplify.data.PlayGoogleSession
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.calendar.CalendarController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/**
 * 설정 › 메모·할 일 동기화 (Swift's `PhoneSync`, Google Drive only): the same [DiarySync] as the Mac's, through
 * Google Drive's app folder with a Google account. Attached files go through the same store ([AttachmentSync]),
 * up before the memos that use them and down after. Drive cannot be watched: it is read on resume, 3 seconds
 * after each change here, and every five minutes while the app is in front. Compose state, main thread.
 */
class PhoneSync(private val app: PhoneApp) {
    /** Account work outlives the sheet or tab that started it: leaving mid-way must not strand it. */
    val work: kotlinx.coroutines.CoroutineScope get() = app.scope

    enum class Problem(val message: String) {
        FAILED("맞추지 못했어요. 다음에 다시 해 볼게요."),
        /** Google no longer takes the Drive account's sign-in: 다시 연결. */
        SIGNED_OUT("Google 로그인이 만료됐어요. 다시 연결해 주세요."),
        /** The Drive account signed in without allowing the app folder: 다시 연결, allowing it. */
        NO_DRIVE_PERMISSION("Google Drive 권한이 허용되지 않았어요. 다시 연결하면서 Google Drive 항목에 체크해 주세요."),
        STORAGE_FULL("Google Drive 저장 공간이 가득 찼어요.");

        val needsSignIn: Boolean get() = this == SIGNED_OUT || this == NO_DRIVE_PERMISSION
    }

    /** The Google account's email, while memos sync through Google Drive. */
    var driveEmail by mutableStateOf<String?>(null); private set
    var isSyncing by mutableStateOf(false); private set
    var lastSyncedAt by mutableStateOf<Instant?>(null); private set
    var problem by mutableStateOf<Problem?>(null); private set
    /** Signing in to Google for Drive; what went wrong when that failed. */
    var isSigningIn by mutableStateOf(false); private set
    var signInProblem by mutableStateOf<String?>(null); private set
    val isOn: Boolean get() = driveEmail != null

    private val defaults get() = app.services.defaults
    private var engine: DiarySync? = null
    private var pushJob: Job? = null
    private var pollJob: Job? = null
    private var isBusy = false
    /** This pass could not put an attached file on a full Google Drive: said, though the memos went. */
    private var attachmentsFull = false
    private var sweepsAfterPull = false
    private var waitingPull = false
    private var waitingPush = false
    /** The pull put off is a store's first (`force`). */
    private var waitingForce = false

    init {
        // Changes to the shared settings here go out like memo changes; taking another device's in does not call this.
        SyncedSettings.didChange = {
            app.scope.launch { localChanged() }
            // 무늬, the first weekday and calendar colours show in the widgets too.
            dev.yoom.simplify.widget.SimplifyWidgets.refresh(app.services.app)
        }
        app.model.onSettingChanged = { localChanged() }
        lastSyncedAt = DiarySync.lastSyncedAt(defaults)
        (defaults[DRIVE_ACCOUNT_KEY] as? String)?.let {
            driveEmail = defaults[DRIVE_EMAIL_KEY] as? String
            open()
        }
        // Attachments an earlier run left unused: cleared now, or after the first pull when syncing, so a memo
        // another device changed meanwhile counts.
        if (engine == null) app.memos.sweepAttachments() else sweepsAfterPull = true
    }

    /** 끄기: this phone stops syncing; Drive and every device's files stay as they are. */
    fun disconnect() {
        close()
        // Play services keeps the sign-in per Google account on the device; nothing of it is this app's to forget.
        for (key in listOf(DRIVE_ACCOUNT_KEY, DRIVE_EMAIL_KEY)) defaults[key] = null
        // Histories go whichever store is left, as on the Mac (`DeviceSync.disconnect`).
        DiarySync.forget(defaults)
        app.memos.attachmentsSynced(emptySet(), emptySet())
        driveEmail = null
        lastSyncedAt = null
        problem = null
        signInProblem = null
    }

    /**
     * Google Drive with [account] (a Google calendar account's id and email), or with the account signed in to
     * now when it is null (다른 계정으로 로그인, or 다시 연결 with [loginHint]). Google's consent shows only
     * when that account has not allowed the app folder yet. This phone's files go to Drive on the first pass.
     */
    suspend fun useDrive(account: Pair<String, String>?, authorizer: GoogleAuthorizer, loginHint: String? = null) {
        signInProblem = null
        isSigningIn = true
        val chosen: Pair<String, String>
        try {
            val result = authorizer.authorize(GoogleScopes.DRIVE, account?.second ?: loginHint) ?: return
            if (GoogleScopes.DRIVE !in result.grantedScopes) {
                signInProblem = Problem.NO_DRIVE_PERMISSION.message
                return
            }
            chosen = account ?: run {
                val token = result.accessToken ?: throw CalendarSyncError.InvalidResponse
                val (sub, email) = withContext(Dispatchers.IO) { GoogleAuthorizer.userInfo(app.services.http, token) } ?: throw CalendarSyncError.InvalidResponse
                "google:$sub" to email
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            signInProblem = (e as? CalendarSyncError)?.message ?: "로그인하지 못했어요. 인터넷 연결을 확인하고 다시 시도해 주세요."
            return
        } finally {
            isSigningIn = false
        }
        if (engine != null && defaults[DRIVE_ACCOUNT_KEY] == chosen.first) {
            // The same account again (다시 연결): carry on with it.
            problem = null
            app.scope.launch { run(pull = true) }
            return
        }
        if (engine != null || defaults[DRIVE_ACCOUNT_KEY] != null) disconnect()
        defaults[DRIVE_ACCOUNT_KEY] = chosen.first
        defaults[DRIVE_EMAIL_KEY] = chosen.second
        driveEmail = chosen.second
        open()
    }

    private fun open() {
        val email = driveEmail ?: return
        val services = app.services
        engine = DiarySync(DriveSyncStore(services.http, PlayGoogleSession(services.app, email, GoogleScopes.DRIVE)), services.diary, defaults)
        if (app.isResumed) startPolling()
        app.scope.launch { run(pull = true, force = true) }
    }

    private fun close() {
        pushJob?.cancel()
        pollJob?.cancel()
        pushJob = null
        pollJob = null
        // A pass of it still on its way leaves the sync state and the store to the next engine.
        engine?.retire()
        engine = null
    }

    private fun startPolling() {
        if (pollJob != null || engine == null) return
        pollJob = app.scope.launch {
            while (isActive) {
                delay(POLL_INTERVAL)
                run(pull = true)
            }
        }
    }

    // When to sync

    /** Something here changed memos, ToDos or a synced setting: push after a short wait (Drive is read then too). */
    fun localChanged() {
        if (engine == null) return
        pushJob?.cancel()
        pushJob = app.scope.launch {
            delay(3_000)
            pushJob = null
            run(pull = true)
        }
    }

    /** The app came to the front: read Drive now, then every five minutes. */
    fun resumed() {
        if (engine == null) return
        startPolling()
        app.scope.launch { run(pull = true) }
    }

    /** Going behind: the timer stops and a change still waiting goes out now. What does not make it goes next time. */
    fun paused() {
        pollJob?.cancel()
        pollJob = null
        if (engine == null || (pushJob == null && !waitingPush && !isBusy)) return
        pushJob?.cancel()
        pushJob = null
        app.scope.launch { run(pull = false) }
    }

    private suspend fun run(pull: Boolean, force: Boolean = false) {
        val engine = engine ?: return
        if (isBusy) {
            if (pull) waitingPull = true else waitingPush = true
            waitingForce = waitingForce || force
            return
        }
        isBusy = true
        isSyncing = true
        attachmentsFull = false
        try {
            // Attached files go up before the memos that use them, and come down after.
            syncAttachments(engine, uploadsOnly = pull)
            if (pull) {
                // `took` runs on the pass's thread right after the store changed: the screen takes it in before
                // another edit lands on the old records.
                // Letters typed a moment ago are saved first, so they take part; mid-composition the pass waits a second.
                val prepare = { runBlocking(Dispatchers.Main) { app.memos.flushUnlessComposing() } }
                val done = withContext(Dispatchers.IO) {
                    engine.sync(force = force, prepare = prepare, took = { applied -> runBlocking(Dispatchers.Main) { take(applied) } })
                }
                if (done == null && this.engine === engine) app.scope.launch {
                    delay(1_000)
                    run(pull = true, force = force)
                }
                syncAttachments(engine)
                if (sweepsAfterPull) {
                    sweepsAfterPull = false
                    app.memos.sweepAttachments()
                }
            } else {
                app.memos.flushUnlessComposing()
                withContext(Dispatchers.IO) { engine.push() }
            }
            if (this.engine === engine) {
                lastSyncedAt = Instant.now()
                problem = if (attachmentsFull) Problem.STORAGE_FULL else null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DriveSyncError.TryLater) {
            // Offline, or Google busy: quiet, the next pass tries again and the time shows the last one.
        } catch (e: Exception) {
            android.util.Log.w("DriveSync", "sync failed: ${e::class.simpleName}")
            if (this.engine === engine) {
                problem = when (e) {
                    DriveSyncError.NeedsReauth -> Problem.SIGNED_OUT
                    DriveSyncError.MissingPermission -> Problem.NO_DRIVE_PERMISSION
                    DriveSyncError.StorageFull -> Problem.STORAGE_FULL
                    else -> Problem.FAILED
                }
            }
        } finally {
            isBusy = false
            isSyncing = false
        }
        if (waitingPull) {
            val again = waitingForce
            waitingPull = false
            waitingPush = false
            waitingForce = false
            run(pull = true, force = again)
        } else if (waitingPush) {
            waitingPush = false
            run(pull = false)
        }
    }

    /**
     * One pass over `Attachments` in Drive for the files the stored memos use. Nothing when a memo cannot be
     * read, as nothing is then known to be unused.
     */
    private suspend fun syncAttachments(engine: DiarySync, uploadsOnly: Boolean = false) {
        try {
            val report = withContext(Dispatchers.IO) {
                val referenced = Memos.attachmentsInUse(app.services.diary) ?: return@withContext null
                // A store left meanwhile is not touched again.
                if (this@PhoneSync.engine !== engine) return@withContext null
                AttachmentSync.pass(app.services.attachments, engine.store, referenced, uploadsOnly)
            }
            // Before the others' memos are read, nothing is known to be on its way yet.
            if (!uploadsOnly && this.engine === engine) report?.let { app.memos.attachmentsSynced(it.waiting, it.changed) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e == DriveSyncError.StorageFull) attachmentsFull = true
            android.util.Log.w("DriveSync", "attachments failed: ${e::class.simpleName}")
        }
    }

    /** Another device's changes are in the store: the pages read again. A pull writes nothing back, so no push follows. */
    private fun take(applied: SyncRecords.Applied) {
        if (applied.isEmpty) return
        if (applied.notes.isNotEmpty() || applied.todosChanged) app.memos.readAfresh(applied.notes)
        if (applied.notes.isNotEmpty()) app.memos.sweepAttachments()
        app.model.diaryChanged()
        if (applied.settings.isNotEmpty()) {
            app.model.takeSyncedSettings()
            app.wide.takeSyncedSettings()
            app.calendars.takeSyncedSettings()
        }
    }

    companion object {
        /** The Mac's and iPhone's keys, by account id and email. */
        const val DRIVE_ACCOUNT_KEY = CalendarController.DRIVE_ACCOUNT_KEY
        const val DRIVE_EMAIL_KEY = "syncDriveEmail"
        /** How often Google Drive is read while the app is in front. */
        const val POLL_INTERVAL = 300_000L
    }
}
