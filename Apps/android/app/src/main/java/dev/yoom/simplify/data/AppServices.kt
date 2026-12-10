package dev.yoom.simplify.data

import android.content.Context
import dev.yoom.simplify.core.caldav.CalDAVCredentials
import dev.yoom.simplify.core.google.CalDAVCredentialStore
import dev.yoom.simplify.core.google.HTTPTransport
import java.io.IOException
import dev.yoom.simplify.core.caldav.CalDAVClient
import dev.yoom.simplify.core.caldav.CalDAVProvider
import dev.yoom.simplify.core.calendar.CalendarProvider
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.CalendarSyncEngine
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.google.GoogleCalendarAPI
import dev.yoom.simplify.core.google.GoogleProvider
import dev.yoom.simplify.core.store.AttachmentStore
import dev.yoom.simplify.core.widget.Defaults
import dev.yoom.simplify.core.widget.MemoryDefaults
import java.io.File
import java.net.URI

/**
 * The app's one set of stores and connections, opened once per process. [isSample] (debug screenshots,
 * PhoneSample) keeps everything in memory and a throwaway folder: the app's own databases, preferences and
 * files are not opened.
 */
class AppServices(context: Context, val isSample: Boolean = false) {
    val app: Context = context.applicationContext
    // The sample reaches no network at all: an account connected in it by mistake (it looks like the app)
    // must not sync the sample's memos into the person's real Google Drive or calendars.
    val http: HTTPTransport = if (isSample) HTTPTransport { throw IOException("sample mode has no network") } else OkHttpTransport()
    /** Where the app keeps its files (pending event writes, attachments). */
    val files: File = if (isSample) File(app.cacheDir, "sample").apply { deleteRecursively(); mkdirs() } else app.filesDir
    val defaults: Defaults = if (isSample) MemoryDefaults() else PreferenceDefaults(app)
    val diary = if (isSample) RoomDiaryStore.inMemory(app) else RoomDiaryStore.open(app)
    val cache = if (isSample) RoomCalendarCache.inMemory(app) else RoomCalendarCache.open(app)
    val passwords: CalDAVCredentialStore = if (isSample) SampleCredentials() else KeystoreCredentialStore(app)
    val engine = CalendarSyncEngine(cache)
    val attachments = AttachmentStore(File(files, "Attachments"))

    /** The network side of a calendar account; an iCloud account whose password is gone needs connecting again. */
    fun provider(accountID: String): CalendarProvider {
        val account = cache.account(accountID) ?: throw CalendarSyncError.NeedsReauth
        return when (account.provider) {
            CalendarProviderKind.GOOGLE -> GoogleProvider(GoogleCalendarAPI(http, PlayGoogleSession(app, account.email, GoogleScopes.CALENDAR)))
            CalendarProviderKind.ICLOUD -> {
                val credentials = passwords.load(accountID) ?: throw CalendarSyncError.NeedsReauth
                CalDAVProvider(CalDAVClient(http, credentials), URI(credentials.home ?: throw CalendarSyncError.NeedsReauth))
            }
            CalendarProviderKind.REMINDERS -> error("no reminders on Android")
        }
    }
}

/** The sample's passwords, in memory only. */
private class SampleCredentials : CalDAVCredentialStore {
    private val saved = mutableMapOf<String, CalDAVCredentials>()
    override fun load(accountID: String) = saved[accountID]
    override fun save(credentials: CalDAVCredentials, accountID: String) { saved[accountID] = credentials }
    override fun delete(accountID: String) { saved -= accountID }
}
