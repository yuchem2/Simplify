package dev.yoom.simplify.core.sync

import dev.yoom.simplify.core.calendar.DISTANT_PAST
import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.google.GoogleCalendarAPI
import dev.yoom.simplify.core.google.GoogleSession
import dev.yoom.simplify.core.google.HTTPTransport
import dev.yoom.simplify.core.google.HttpRequest
import dev.yoom.simplify.core.google.HttpResponse
import dev.yoom.simplify.core.store.AttachmentStore
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.parseUuid
import dev.yoom.simplify.core.store.swiftString
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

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
 * The sync store in Google Drive's hidden app folder (appDataFolder, scope `drive.appdata`), for devices
 * that share no folder. It holds no folders: each file's name is its path in the folder layout,
 * `Simplify Sync/<device>/notes.json`, so the files and the rules are the same as in a folder
 * (docs/SYNC_FORMAT.md §1.1). Changes are found by listing, the files' modified times being the
 * fingerprint; there is nothing to watch, so the app asks again now and then.
 *
 * Drive lets two files have one name (two devices making it at once, a lost answer retried). The newest
 * is the one read; when this device writes its own file it deletes the older ones. Other devices' are
 * never deleted, and two attachments or marks of one name hold the same thing.
 *
 * Requests go out one at a time and block (Swift's actor); one pass at a time is assumed, as two puts of
 * one name at once could each make a file.
 */
class DriveSyncStore(private val http: HTTPTransport, private val session: GoogleSession) : SyncStore {
    /** The files by name as last listed (and changed since by this device), newest first. */
    private var files: MutableMap<String, List<DriveFile>>? = null
    /** By file id, the MD5 of what this device last wrote there: its own file is only brought down to check its format when someone else wrote it since. */
    private val written = mutableMapOf<String, String>()
    private val lock = Any()

    override suspend fun list(except: String): SyncListing = synchronized(lock) { listing(listAll(), except) }

    override suspend fun read(path: String): ByteArray? = synchronized(lock) {
        repeat(2) {
            val file = newest(ROOT + path) ?: return null
            download(file)?.let { return it }
            // Gone since the list: list again, once.
            listAll()
        }
        null
    }

    override suspend fun write(data: ByteArray, path: String) = synchronized(lock) { put(ROOT + path, data, own = true) }

    override suspend fun remove(path: String) = synchronized(lock) { deleteAll(ROOT + path) }

    override suspend fun attachments(): AttachmentStore.Listing = synchronized(lock) { attachments(listAll().keys) }

    override suspend fun upload(ref: MemoAttachments.Ref, from: File) = synchronized(lock) {
        if (from.length() > MemoAttachments.LIMIT) throw AttachmentStore.AttachmentException(AttachmentStore.Failure.TOO_LARGE)
        // shortcut: the file is read whole and goes up in one go (a resumable session over 5 MB); a dropped
        // connection starts it over on the next pass rather than resuming.
        put(attachmentName(ref), from.readBytes(), own = false)
    }

    override suspend fun download(ref: MemoAttachments.Ref, to: File): Boolean = synchronized(lock) {
        val remote = newest(attachmentName(ref)) ?: return false
        if ((remote.size?.toLongOrNull() ?: 0) > MemoAttachments.LIMIT) throw AttachmentStore.AttachmentException(AttachmentStore.Failure.TOO_LARGE)
        val data = download(remote) ?: return false
        to.parentFile.mkdirs()
        val part = File(to.parentFile, ".${UUID.randomUUID()}.part")
        part.writeBytes(data)
        Files.move(part.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        true
    }

    override suspend fun removeAttachment(id: String) = synchronized(lock) {
        val folder = ATTACHMENTS + id + "/"
        if (files == null) listAll()
        files.orEmpty().keys.filter { it.startsWith(folder) }.forEach(::deleteAll)
    }

    override suspend fun mark(id: String) = synchronized(lock) {
        val name = markName(id)
        if (newest(name) == null) create(name, ByteArray(0))
    }

    override suspend fun unmark(id: String) = synchronized(lock) { deleteAll(markName(id)) }

    // Files

    /** Every file in the app folder, by name, newest first; kept for the writes that follow. */
    private fun listAll(): Map<String, List<DriveFile>> {
        val all = mutableListOf<DriveFile>()
        var pageToken: String? = null
        do {
            val query = mutableMapOf("spaces" to "appDataFolder", "fields" to "nextPageToken,files($FILE_FIELDS)", "pageSize" to "1000")
            pageToken?.let { query["pageToken"] = it }
            val answer = send(request("GET", API, query))
            if (answer.status != 200) throw failure(answer.status, answer.body)
            val page = decode(Page.serializer(), answer.body)
            all += page.files.orEmpty()
            pageToken = page.nextPageToken
        } while (pageToken != null)
        return byName(all).toMutableMap().also { files = it }
    }

    /** The newest file named [name], listing first when nothing is known yet. */
    private fun newest(name: String): DriveFile? {
        if (files == null) listAll()
        return files?.get(name)?.firstOrNull()
    }

    /** Replaces the newest file named [name], or makes it. [own]: one of this device's parts, kept from being written over in a newer format, and the only one with its duplicates deleted. */
    private fun put(name: String, data: ByteArray, own: Boolean) {
        for (attempt in 0 until 2) {
            val file = newest(name) ?: break
            if (own) {
                val newer = isNewerFormat(file)
                if (newer == true) throw DiarySync.NewerFormat()
                if (newer == null) {
                    listAll()
                    continue
                }
            }
            val updated = update(file, data)
            if (updated == null) {
                // Gone since the list: list again, once.
                listAll()
                continue
            }
            if (own) files?.get(name).orEmpty().drop(1).forEach(::delete)
            files?.let { it[name] = listOf(updated) + it[name].orEmpty().drop(1) }
            return
        }
        create(name, data)
    }

    /** Whether this device's file holds a format this version does not know (null: gone). Brought down only when someone else wrote it since this device did. */
    private fun isNewerFormat(file: DriveFile): Boolean? {
        val answer = send(request("GET", "$API/${file.id}", mapOf("fields" to "id,name,md5Checksum")))
        if (answer.status == 404) return null
        if (answer.status != 200) throw failure(answer.status, answer.body)
        val current = decode(DriveFile.serializer(), answer.body)
        if (written[file.id]?.let { it == current.md5Checksum } == true) return false
        val old = download(file) ?: return null
        return SyncFile.decode(old) is SyncFile.Contents.UnknownFormat
    }

    /** The file's bytes; null when it is gone. */
    private fun download(file: DriveFile): ByteArray? {
        val answer = send(request("GET", "$API/${file.id}", mapOf("alt" to "media")))
        if (answer.status == 404) return null
        if (answer.status != 200) throw failure(answer.status, answer.body)
        return answer.body
    }

    private fun create(name: String, data: ByteArray): DriveFile {
        val metadata = buildJsonObject {
            put("name", name)
            putJsonArray("parents") { add("appDataFolder") }
        }.toString().toByteArray()
        val answer = if (data.size > ONE_REQUEST_LIMIT) {
            resumable("POST", UPLOAD_API, metadata, data)
        } else {
            val boundary = "simplify-${UUID.randomUUID().swiftString}"
            val body = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n".toByteArray() + metadata +
                "\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray() + data +
                "\r\n--$boundary--\r\n".toByteArray()
            send(request("POST", UPLOAD_API, mapOf("uploadType" to "multipart", "fields" to FILE_FIELDS), body,
                "multipart/related; boundary=$boundary"))
        }
        if (answer.status != 200 && answer.status != 201) throw failure(answer.status, answer.body)
        val file = decode(DriveFile.serializer(), answer.body)
        written[file.id] = md5(data)
        files?.let { it[name] = listOf(file) + it[name].orEmpty() }
        return file
    }

    /** Null when the file is gone. */
    private fun update(file: DriveFile, data: ByteArray): DriveFile? {
        val url = "$UPLOAD_API/${file.id}"
        val answer = if (data.size > ONE_REQUEST_LIMIT) {
            resumable("PATCH", url, null, data)
        } else {
            send(request("PATCH", url, mapOf("uploadType" to "media", "fields" to FILE_FIELDS), data, "application/octet-stream"))
        }
        if (answer.status == 404) return null
        if (answer.status != 200 && answer.status != 201) throw failure(answer.status, answer.body)
        val updated = decode(DriveFile.serializer(), answer.body)
        written[updated.id] = md5(data)
        return updated
    }

    /**
     * A file over 5 MB in a resumable session, all at once: opened with [method] on [url] (with the
     * metadata when making a file), then the bytes put to the session it answers with. The answer is the
     * put's, or the opening's when that was refused (404: the file is gone).
     */
    private fun resumable(method: String, url: String, metadata: ByteArray?, data: ByteArray): HttpResponse {
        val open = request(method, url, mapOf("uploadType" to "resumable", "fields" to FILE_FIELDS), metadata,
            if (metadata == null) null else "application/json; charset=UTF-8")
        val opened = send(HttpRequest(open.method, open.url,
            open.headers + mapOf("X-Upload-Content-Type" to "application/octet-stream", "X-Upload-Content-Length" to data.size.toString()), open.body))
        if (opened.status != 200) return opened
        val session = opened.header("Location") ?: throw DriveSyncError.InvalidResponse
        return send(HttpRequest("PUT", session, mapOf("Content-Type" to "application/octet-stream"), data))
    }

    private fun deleteAll(name: String) {
        if (files == null) listAll()
        files?.get(name).orEmpty().forEach(::delete)
    }

    /** A file already gone counts as deleted. */
    private fun delete(file: DriveFile) {
        val answer = send(request("DELETE", "$API/${file.id}"))
        if (answer.status !in setOf(200, 204, 404)) throw failure(answer.status, answer.body)
        files?.let { all ->
            val left = all[file.name].orEmpty().filter { it.id != file.id }
            if (left.isEmpty()) all.remove(file.name) else all[file.name] = left
        }
        written.remove(file.id)
    }

    // Requests

    private fun request(method: String, url: String, query: Map<String, String> = emptyMap(), body: ByteArray? = null, type: String? = null): HttpRequest {
        val search = query.entries.sortedWith { a, b -> codePointCompare(a.key, b.key) }.joinToString("&") { "${encode(it.key)}=${encode(it.value)}" }
        return HttpRequest(method, if (search.isEmpty()) url else "$url?$search", type?.let { mapOf("Content-Type" to it) } ?: emptyMap(), body)
    }

    private fun encode(s: String) = URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20")

    /**
     * Sends one request, refreshing the token once on 401. Rate limits, server hiccups and a lost network
     * end the pass at once ([DriveSyncError.TryLater]) rather than waiting: the next pass comes soon
     * enough, and nothing half read is taken in. Any other answer comes back for the caller.
     */
    private fun send(request: HttpRequest): HttpResponse {
        var refresh = false
        while (true) {
            val token = try {
                session.accessToken(refresh)
            } catch (e: CalendarSyncError) {
                throw when {
                    e == CalendarSyncError.NeedsReauth -> DriveSyncError.NeedsReauth
                    // Google's sign-in server hiccuped, or there is no network.
                    e == CalendarSyncError.Offline || (e is CalendarSyncError.Http && e.status >= 500) -> DriveSyncError.TryLater
                    else -> e
                }
            }
            val response = try {
                http.send(HttpRequest(request.method, request.url, request.headers + ("Authorization" to "Bearer $token"), request.body))
            } catch (_: IOException) {
                throw DriveSyncError.TryLater
            }
            when {
                response.status == 401 && !refresh -> refresh = true
                response.status == 401 -> throw DriveSyncError.NeedsReauth
                isTryLater(response.status, response.body) -> throw DriveSyncError.TryLater
                else -> return response
            }
        }
    }

    private fun <T> decode(serializer: KSerializer<T>, data: ByteArray): T = try {
        SwiftJson.decodeFromString(serializer, data.toString(Charsets.UTF_8))
    } catch (_: IllegalArgumentException) {
        throw DriveSyncError.InvalidResponse
    }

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

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        const val ROOT = "Simplify Sync/"
        const val ATTACHMENTS = ROOT + AttachmentStore.FOLDER_NAME + "/"
        const val API = "https://www.googleapis.com/drive/v3/files"
        const val UPLOAD_API = "https://www.googleapis.com/upload/drive/v3/files"
        const val FILE_FIELDS = "id,name,modifiedTime,size,md5Checksum"
        /** Drive takes up to 5 MB in one request (multipart, media); more goes in a resumable session. */
        const val ONE_REQUEST_LIMIT = 5 * 1024 * 1024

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
}
