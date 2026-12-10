package dev.yoom.simplify.data

import android.content.Context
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
    val http = OkHttpTransport()
    /** Where the app keeps its files (pending event writes, attachments). */
    val files: File = if (isSample) File(app.cacheDir, "sample").apply { deleteRecursively(); mkdirs() } else app.filesDir
    val defaults: Defaults = if (isSample) MemoryDefaults() else PreferenceDefaults(app)
    val diary = if (isSample) RoomDiaryStore.inMemory(app) else RoomDiaryStore.open(app)
    val cache = if (isSample) RoomCalendarCache.inMemory(app) else RoomCalendarCache.open(app)
    val passwords = KeystoreCredentialStore(app)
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
