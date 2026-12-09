package dev.yoom.simplify.core.sync

import dev.yoom.simplify.core.calendar.DISTANT_PAST
import dev.yoom.simplify.core.google.GoogleCalendarAPI
import dev.yoom.simplify.core.store.AttachmentStore
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.parseUuid
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime

/** Why a pass through Google Drive stopped. */
sealed class DriveSyncError : Exception() {
    /** Google no longer takes the sign-in: the account has to be connected again. */
    data object NeedsReauth : DriveSyncError()
    /** Signed in, but the app-folder permission (`drive.appdata`) was left unchecked. */
    data object MissingPermission : DriveSyncError()
    /** Rate limited, a server hiccup or no network: nothing was taken in, the next pass tries again. */
    data object TryLater : DriveSyncError()
    /** The account's Google Drive is full. */
    data object StorageFull : DriveSyncError()
    /** Any other answer Drive gave; [reason] is its machine-readable one. */
    data class Http(val status: Int, val reason: String?) : DriveSyncError()
    data object InvalidResponse : DriveSyncError()
}

/**
 * The pure parts of the sync store in Google Drive's app folder (docs/SYNC_FORMAT.md §1.1): names are
 * paths (`Simplify Sync/<device>/notes.json`, no folders), the newest of one name is the one read, and
 * Google's answers map to [DriveSyncError]. The requests themselves come with the Android store (A2).
 */
object DriveSyncStore {
    const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
    const val ROOT = "Simplify Sync/"
    const val ATTACHMENTS = ROOT + AttachmentStore.FOLDER_NAME + "/"
    const val API = "https://www.googleapis.com/drive/v3/files"
    const val UPLOAD_API = "https://www.googleapis.com/upload/drive/v3/files"
    const val FILE_FIELDS = "id,name,modifiedTime,size,md5Checksum"
    /** Drive takes up to 5 MB in one request (multipart, media); more goes in a resumable session. */
    const val ONE_REQUEST_LIMIT = 5 * 1024 * 1024

    /** One file of a listing, as Drive answers it (`files(id,name,modifiedTime,size,md5Checksum)`). */
    @Serializable
    data class DriveFile(
        val id: String,
        val name: String,
        val modifiedTime: String? = null,
        /** Bytes, as a string (int64). */
        val size: String? = null,
        val md5Checksum: String? = null,
    ) {
        /** [modifiedTime] read as ISO 8601; the distant past when missing or unreadable. */
        val modified: Instant
            get() = modifiedTime?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() } ?: DISTANT_PAST
    }

    /** One page of `files.list`. */
    @Serializable
    data class Page(val files: List<DriveFile>? = null, val nextPageToken: String? = null)

    /** Every listed file by name, newest first (by modified time, then id in byte order). */
    fun byName(files: List<DriveFile>): Map<String, List<DriveFile>> = files.groupBy { it.name }.mapValues { (_, versions) ->
        versions.sortedWith { a, b -> if (a.modified != b.modified) b.modified.compareTo(a.modified) else codePointCompare(b.id, a.id) }
    }

    /** The other devices' files among [files] ([byName]); any file one level under a device id makes it a folder. */
    fun listing(files: Map<String, List<DriveFile>>, except: String): SyncListing {
        val folders = mutableMapOf<String, MutableMap<SyncPart, SyncPresence>>()
        val oldFiles = mutableMapOf<String, SyncPresence>()
        for ((name, versions) in files) {
            val newest = versions.firstOrNull() ?: continue
            if (!name.startsWith(ROOT)) continue
            val path = name.removePrefix(ROOT).split("/")
            if (path.size == 1 && path[0].endsWith(".json")) {
                oldFiles[path[0].removeSuffix(".json")] = SyncPresence.Here(newest.modified)
            } else if (path.size == 2 && parseUuid(path[0]) != null) {
                val parts = folders.getOrPut(path[0]) { mutableMapOf() }
                SyncPart.entries.firstOrNull { it.fileName == path[1] }?.let { parts[it] = SyncPresence.Here(newest.modified) }
            }
        }
        folders.remove(except)
        oldFiles.remove(except)
        folders.keys.forEach(oldFiles::remove)
        return SyncListing(folders, oldFiles)
    }

    /** `Attachments/` among the file names: an attachment with a plain file name in it, and the marks. All listed can be brought down. */
    fun attachments(names: Collection<String>): AttachmentStore.Listing {
        val ids = mutableSetOf<String>()
        val marks = mutableSetOf<String>()
        for (name in names) {
            if (!name.startsWith(ATTACHMENTS)) continue
            val rest = name.removePrefix(ATTACHMENTS)
            val path = rest.split("/", limit = 2)
            if (path.size == 1 && rest.endsWith(AttachmentStore.DELETED_SUFFIX)) {
                val id = rest.removeSuffix(AttachmentStore.DELETED_SUFFIX)
                if (parseUuid(id) != null) marks += id
            } else if (path.size == 2 && parseUuid(path[0]) != null && path[1].isNotEmpty() && !path[1].startsWith(".")) {
                ids += path[0]
            }
        }
        return AttachmentStore.Listing(ids, ids, marks)
    }

    fun attachmentName(ref: MemoAttachments.Ref): String = ATTACHMENTS + ref.id + "/" + ref.name

    /** The name of an attachment's mark. */
    fun markName(id: String): String = ATTACHMENTS + id + AttachmentStore.DELETED_SUFFIX

    /** Lower-case hex, as Drive's `md5Checksum`. */
    fun md5(data: ByteArray): String = MessageDigest.getInstance("MD5").digest(data).joinToString("") { "%02x".format(it) }

    /**
     * An answer that ends the pass at once rather than waiting: 429, 5xx, and 403 for a rate or daily
     * limit. (401 refreshes the token once first; a second 401 is [DriveSyncError.NeedsReauth].)
     */
    fun isTryLater(status: Int, body: ByteArray): Boolean = status == 429 || status in 500..599 ||
        (status == 403 && (GoogleCalendarAPI.isRateLimit(body) || GoogleCalendarAPI.reason(body) == "dailyLimitExceeded"))

    /** Any other answer than the one asked for. */
    fun failure(status: Int, body: ByteArray): DriveSyncError {
        val reason = GoogleCalendarAPI.reason(body)
        if (status == 403 && reason in setOf("insufficientPermissions", "ACCESS_TOKEN_SCOPE_INSUFFICIENT")) return DriveSyncError.MissingPermission
        if (status == 403 && reason == "storageQuotaExceeded") return DriveSyncError.StorageFull
        return DriveSyncError.Http(status, reason)
    }
}
