package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.swiftDate
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.google.GoogleSession
import dev.yoom.simplify.core.google.HTTPTransport
import dev.yoom.simplify.core.google.HttpRequest
import dev.yoom.simplify.core.google.HttpResponse
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.AttachmentStore
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.core.sync.AttachmentSync
import dev.yoom.simplify.core.sync.DiarySync
import dev.yoom.simplify.core.sync.DriveSyncError
import dev.yoom.simplify.core.sync.DriveSyncStore
import dev.yoom.simplify.core.sync.DriveSyncStore.DriveFile
import dev.yoom.simplify.core.sync.SettingValue
import dev.yoom.simplify.core.sync.SyncDeletion
import dev.yoom.simplify.core.sync.SyncFile
import dev.yoom.simplify.core.sync.SyncKind
import dev.yoom.simplify.core.sync.SyncListing
import dev.yoom.simplify.core.sync.SyncNote
import dev.yoom.simplify.core.sync.SyncPart
import dev.yoom.simplify.core.sync.SyncPresence
import dev.yoom.simplify.core.sync.SyncRecords
import dev.yoom.simplify.core.sync.SyncSnapshot
import dev.yoom.simplify.core.sync.SyncedSettings
import dev.yoom.simplify.core.widget.SharedSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Google Drive's app folder in memory, answering what [DriveSyncStore] sends. Contents are text. */
internal class FakeDrive : HTTPTransport {
    class DriveItem(val id: String, val name: String, var data: ByteArray, var modified: Instant)

    val files = mutableMapOf<String, DriveItem>()
    var pageSize = 1000
    /** The token Drive takes; any other is answered 401. */
    var token = "t"
    /** Answers given before any other, one per request (a 429, say). */
    val scripted = ArrayDeque<Pair<Int, String>>()
    val requests = mutableListOf<HttpRequest>()
    private var count = 0
    private var clock = swiftDate(800_000_000.0)
    /** Resumable sessions opened and not yet put to, by upload id: the file's name (a new one) or id, and the length. */
    private val sessions = mutableMapOf<String, Triple<String?, String?, Int>>()

    /** A file put there by someone else. */
    fun add(name: String, text: String, modified: Instant? = null): String {
        count += 1
        val id = "f$count"
        clock = clock.plusSeconds(1)
        files[id] = DriveItem(id, name, text.toByteArray(), modified ?: clock)
        return id
    }

    fun contents(name: String): List<String> =
        files.values.filter { it.name == name }.sortedByDescending { it.modified }.map { it.data.toString(Charsets.UTF_8) }

    fun store() = DriveSyncStore(this) { token }

    fun requests(method: String, query: String? = null): Int =
        requests.count { it.method == method && (query == null || URI(it.url).rawQuery?.contains(query) == true) }

    override fun send(request: HttpRequest): HttpResponse = synchronized(this) {
        requests += request
        resumable(request) ?: answer(request).let { (status, body) -> HttpResponse(status, body.toByteArray()) }
    }

    private fun query(request: HttpRequest): Map<String, String> = URI(request.url).rawQuery.orEmpty().split("&").filter { it.isNotEmpty() }
        .associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), Charsets.UTF_8) }

    private val notFound = """{"error":{"code":404,"errors":[{"reason":"notFound"}]}}"""

    /** A resumable upload's two steps (over 5 MB); null for any other request. */
    private fun resumable(request: HttpRequest): HttpResponse? {
        if (scripted.isNotEmpty() || request.headers["Authorization"] != "Bearer $token") return null
        val items = query(request)
        items["upload_id"]?.let { upload ->
            assertEquals("PUT", request.method)
            val session = sessions.remove(upload) ?: return HttpResponse(404, ByteArray(0))
            assertEquals(session.third, request.body?.size)
            val id = session.second ?: add(session.first!!, "")
            clock = clock.plusSeconds(1)
            files.getValue(id).data = request.body!!
            files.getValue(id).modified = clock
            return HttpResponse(200, json(files.getValue(id)).toByteArray())
        }
        if (items["uploadType"] != "resumable") return null
        assertEquals("application/octet-stream", request.headers["X-Upload-Content-Type"])
        val length = request.headers["X-Upload-Content-Length"]!!.toInt()
        assertTrue(length > DriveSyncStore.ONE_REQUEST_LIMIT)
        val upload = UUID.randomUUID().toString()
        if (request.method == "POST") {
            val metadata = Json.parseToJsonElement(request.body!!.toString(Charsets.UTF_8)).jsonObject
            assertEquals(JsonArray(listOf(JsonPrimitive("appDataFolder"))), metadata["parents"])
            sessions[upload] = Triple(metadata["name"]!!.jsonPrimitive.content, null, length)
        } else {
            val id = URI(request.url).path.split("/").last()
            if (id !in files) return HttpResponse(404, notFound.toByteArray())
            sessions[upload] = Triple(null, id, length)
        }
        return HttpResponse(200, ByteArray(0),
            mapOf("location" to "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&upload_id=$upload"))
    }

    private fun answer(request: HttpRequest): Pair<Int, String> {
        scripted.removeFirstOrNull()?.let { return it }
        if (request.headers["Authorization"] != "Bearer $token") return 401 to "{}"
        val query = query(request)
        val path = URI(request.url).path
        when (request.method to path) {
            "GET" to "/drive/v3/files" -> {
                assertEquals("appDataFolder", query["spaces"])
                val all = files.values.sortedWith(compareBy({ it.id.length }, { it.id }))
                val start = query["pageToken"]?.toInt() ?: 0
                val page = all.subList(start, minOf(start + pageSize, all.size))
                val body = buildJsonObject {
                    put("files", JsonArray(page.map { Json.parseToJsonElement(json(it)) }))
                    if (start + pageSize < all.size) put("nextPageToken", (start + pageSize).toString())
                }
                return 200 to body.toString()
            }
            "POST" to "/upload/drive/v3/files" -> {
                assertEquals("multipart", query["uploadType"])
                assertTrue(request.body!!.size <= DriveSyncStore.ONE_REQUEST_LIMIT + 1000)
                val boundary = request.headers["Content-Type"]!!.substringAfter("boundary=")
                val sections = request.body.toString(Charsets.UTF_8).split("--$boundary")
                // Less the line break before the next boundary.
                fun content(section: String) = section.split("\r\n\r\n").drop(1).joinToString("\r\n\r\n").dropLast(2)
                val metadata = Json.parseToJsonElement(content(sections[1])).jsonObject
                assertEquals(JsonArray(listOf(JsonPrimitive("appDataFolder"))), metadata["parents"])
                val id = add(metadata["name"]!!.jsonPrimitive.content, content(sections[2]))
                return 200 to json(files.getValue(id))
            }
        }
        val id = path.split("/").last()
        val file = files[id] ?: return 404 to notFound
        return when (request.method) {
            "PATCH" -> {
                assertTrue(path.startsWith("/upload/") && query["uploadType"] == "media")
                assertTrue(request.body!!.size <= DriveSyncStore.ONE_REQUEST_LIMIT)
                clock = clock.plusSeconds(1)
                file.data = request.body
                file.modified = clock
                200 to json(file)
            }
            "DELETE" -> {
                files.remove(id)
                204 to ""
            }
            else -> if (query["alt"] == "media") 200 to file.data.toString(Charsets.UTF_8) else 200 to json(file)
        }
    }

    private fun json(file: DriveItem): String = buildJsonObject {
        put("id", file.id)
        put("name", file.name)
        put("size", file.data.size.toString())
        put("md5Checksum", DriveSyncStore.md5(file.data))
        put("modifiedTime", file.modified.toString())
    }.toString()
}

/**
 * Port of DriveSyncTests.swift, over [FakeDrive]. anExpiredTokenIsRefreshedOnceThenAsksToSignIn and the sign-in
 * hiccup in limitsAndHiccupsWaitForTheNextPass use a fake [GoogleSession] (Play services keeps the tokens on
 * Android). Skipped: aFolderStoreTradesAttachmentsToo (FolderSyncStore, not ported).
 */
class DriveSyncTest {
    private val device = UUID.randomUUID().toString().uppercase()
    private val other = UUID.randomUUID().toString().uppercase()
    private val cal = PeriodTest.calendar()
    private val day = Period(PeriodTest.date(2026, 11, 3), PeriodScope.DAY, cal)
    private var clock = 0L

    private fun part(device: String, part: SyncPart, snapshot: SyncSnapshot = SyncSnapshot()): String =
        SyncFile(device, part.slice(snapshot)).encoded().toString(Charsets.UTF_8)

    private fun file(name: String, modified: Instant? = null, id: String? = null): DriveFile {
        clock += 1
        return DriveFile(id ?: "f$clock", name, (modified ?: swiftDate(800_000_000.0 + clock)).toString())
    }

    @Test fun pagesAreListedAndNamesReadAsPaths() {
        val drive = FakeDrive()
        drive.pageSize = 2
        for (part in SyncPart.entries) drive.add("Simplify Sync/$other/${part.fileName}", part(other, part))
        val waiting = UUID.randomUUID().toString().uppercase()
        drive.add("Simplify Sync/$waiting/notes.json", "{}")
        drive.add("Simplify Sync/$device/notes.json", "{}")
        drive.add("Simplify Sync/old.json", "{}")
        drive.add("Simplify Sync/$other.json", "{}")
        drive.add("Simplify Sync/Attachments/${UUID.randomUUID().toString().uppercase()}/a.pdf", "a")
        drive.add("Simplify Sync/$other/a/b.json", "{}")
        drive.add("다른 앱/파일.json", "{}")

        val listing = blocking { drive.store().list(device) }
        assertEquals(4, drive.requests("GET", "pageToken"))
        assertEquals(setOf(other, waiting), listing.folders.keys)
        assertEquals(1, listing.folders[waiting]?.size)
        // A device's old file is not read beside its folder; this device's own are not listed.
        assertEquals(setOf("old"), listing.oldFiles.keys)

        val (fingerprint, readable) = DiarySync.toRead(listing)
        assertEquals(setOf("old", other), readable.keys)
        assertEquals(5, fingerprint.size)
    }

    @Test fun ownFilesAreMadeReplacedReadAndRemoved() {
        val drive = FakeDrive()
        val store = drive.store()
        val first = part(device, SyncPart.NOTES)
        val second = part(device, SyncPart.NOTES, SyncSnapshot(notes = listOf(
            SyncNote(UUID.randomUUID(), "day", "2026-11-03", ByteArray(0), Instant.now()))))
        blocking { store.write(first.toByteArray(), "$device/notes.json") }
        assertEquals(listOf(first), drive.contents("Simplify Sync/$device/notes.json"))
        // Written here last, so it is not brought down to check its format.
        blocking { store.write(second.toByteArray(), "$device/notes.json") }
        assertEquals(listOf(second), drive.contents("Simplify Sync/$device/notes.json"))
        assertTrue(drive.requests("POST") == 1 && drive.requests("PATCH") == 1 && drive.requests("GET", "alt=media") == 0)
        assertEquals(second, blocking { store.read("$device/notes.json") }?.toString(Charsets.UTF_8))
        assertNull(blocking { store.read("$device/todos.json") })

        drive.add("Simplify Sync/$device.json", "{}")
        blocking { drive.store().remove("$device.json") }
        assertTrue(drive.contents("Simplify Sync/$device.json").isEmpty())
    }

    /** Written by someone else since: brought down first, and left alone in a newer format. */
    @Test fun aNewerFormatIsNotWrittenOver() {
        val drive = FakeDrive()
        val newer = """{"format":4,"device":"X","everything":"else"}"""
        drive.add("Simplify Sync/$device/notes.json", newer)
        assertFailsWith<DiarySync.NewerFormat> { blocking { drive.store().write(part(device, SyncPart.NOTES).toByteArray(), "$device/notes.json") } }
        assertEquals(listOf(newer), drive.contents("Simplify Sync/$device/notes.json"))

        drive.add("Simplify Sync/$device/todos.json", "깨진 파일")
        blocking { drive.store().write(part(device, SyncPart.TODOS).toByteArray(), "$device/todos.json") }
        assertEquals(listOf(part(device, SyncPart.TODOS)), drive.contents("Simplify Sync/$device/todos.json"))
        assertEquals(2, drive.requests("GET", "alt=media"))
    }

    @Test fun theNewestOfOneNameIsReadAndOwnOlderOnesGo() {
        val drive = FakeDrive()
        drive.add("Simplify Sync/$other/notes.json", "새것", swiftDate(900_000_000.0))
        drive.add("Simplify Sync/$other/notes.json", "옛것", swiftDate(100.0))
        drive.add("Simplify Sync/$device/notes.json", part(device, SyncPart.NOTES))
        drive.add("Simplify Sync/$device/notes.json", part(device, SyncPart.NOTES))
        val store = drive.store()
        assertEquals("새것", blocking { store.read("$other/notes.json") }?.toString(Charsets.UTF_8))
        val deleted = SyncSnapshot(deletions = listOf(SyncDeletion(SyncKind.NOTE, "k", Instant.now())))
        blocking { store.write(part(device, SyncPart.NOTES, deleted).toByteArray(), "$device/notes.json") }
        assertEquals(1, drive.contents("Simplify Sync/$device/notes.json").size)
        // Another device's are never deleted.
        assertEquals(2, drive.contents("Simplify Sync/$other/notes.json").size)
    }

    /** Kotlin only: the order of one name's versions and Drive's times, without a store. */
    @Test fun theNewestOfOneNameIsRead() {
        val name = "Simplify Sync/$other/notes.json"
        val versions = DriveSyncStore.byName(listOf(
            file(name, swiftDate(100.0), "old"),
            file(name, swiftDate(900_000_000.0), "new"),
            // Made at the same moment: the larger id, in byte order.
            file(name, swiftDate(900_000_000.0), "a-new"),
        ))[name]!!
        assertEquals(listOf("new", "a-new", "old"), versions.map { it.id })
        val listing = DriveSyncStore.listing(mapOf(name to versions), device)
        assertEquals(SyncPresence.Here(swiftDate(900_000_000.0)), listing.folders[other]?.values?.single())
        // Drive's times with and without a fraction, and none.
        assertEquals(Instant.parse("2026-05-09T06:13:20.5Z"), DriveFile("x", "x", "2026-05-09T06:13:20.500Z").modified)
        assertEquals(Instant.parse("2026-05-09T06:13:20Z"), DriveFile("x", "x", "2026-05-09T06:13:20Z").modified)
        assertEquals(swiftDate(-63_114_076_800.0), DriveFile("x", "x").modified)
    }

    @Test fun aFileGoneSinceTheListIsListedAgain() {
        val drive = FakeDrive()
        val id = drive.add("Simplify Sync/$device/notes.json", part(device, SyncPart.NOTES))
        val store = drive.store()
        blocking { store.list(device) }
        drive.files.remove(id)
        blocking { store.write(part(device, SyncPart.NOTES).toByteArray(), "$device/notes.json") }
        assertEquals(listOf(part(device, SyncPart.NOTES)), drive.contents("Simplify Sync/$device/notes.json"))
        assertEquals(2, drive.requests("GET", "spaces"))
    }

    @Test fun anExpiredTokenIsRefreshedOnceThenAsksToSignIn() {
        val drive = FakeDrive()
        drive.token = "new"
        var held = "old"
        val store = DriveSyncStore(drive) { refresh -> if (refresh) held = "new"; held }
        assertEquals(SyncListing(), blocking { store.list(device) })
        assertEquals("new", held)

        drive.token = "누구도 못 가진 토큰"
        assertFailsWith<DriveSyncError.NeedsReauth> { blocking { store.list(device) } }
    }

    @Test fun limitsAndHiccupsWaitForTheNextPass() {
        val drive = FakeDrive()
        for (answer in listOf(429 to "{}", 403 to """{"error":{"errors":[{"reason":"userRateLimitExceeded"}]}}""",
            403 to """{"error":{"errors":[{"reason":"dailyLimitExceeded"}]}}""", 503 to "")) {
            drive.scripted += answer
            assertFailsWith<DriveSyncError.TryLater>("$answer") { blocking { drive.store().list(device) } }
        }
        val offline = DriveSyncStore({ throw IOException("not connected") }) { "t" }
        assertFailsWith<DriveSyncError.TryLater> { blocking { offline.read("x.json") } }
        drive.scripted += 403 to """{"error":{"errors":[{"reason":"insufficientPermissions"}]}}"""
        assertFailsWith<DriveSyncError.MissingPermission> { blocking { drive.store().list(device) } }

        // Google's sign-in server hiccuping is no reason to sign in again.
        val signingIn = DriveSyncStore(drive, GoogleSession { throw CalendarSyncError.Http(503) })
        assertFailsWith<DriveSyncError.TryLater> { blocking { signingIn.list(device) } }

        // Kotlin only: the newer way Google names a missing scope, and any other answer.
        assertEquals(DriveSyncError.MissingPermission,
            DriveSyncStore.failure(403, """{"error":{"details":[{"reason":"ACCESS_TOKEN_SCOPE_INSUFFICIENT"}],"status":"PERMISSION_DENIED"}}""".toByteArray()))
        assertEquals(DriveSyncError.Http(404, "notFound"),
            DriveSyncStore.failure(404, """{"error":{"code":404,"errors":[{"reason":"notFound"}]}}""".toByteArray()))
    }

    @Test fun aFullDriveSaysSo() {
        val drive = FakeDrive()
        val store = drive.store()
        blocking { store.list(device) }
        drive.scripted += 403 to """{"error":{"errors":[{"reason":"storageQuotaExceeded"}]}}"""
        assertFailsWith<DriveSyncError.StorageFull> { blocking { store.write(part(device, SyncPart.NOTES).toByteArray(), "$device/notes.json") } }
    }

    /** Over Drive's 5 MB for one request: made and replaced through resumable sessions. */
    @Test fun aLargeAttachmentGoesUpInAResumableSession() = inTemp { root ->
        val drive = FakeDrive()
        val mac = AttachmentStore(File(root, "Attachments"))
        val big = ByteArray(DriveSyncStore.ONE_REQUEST_LIMIT + 1) { 'a'.code.toByte() }
        val a = mac.add(big, "큰 파일.pdf")
        val store = drive.store()
        blocking { store.upload(a, mac.file(a)) }
        assertEquals(listOf(big.toString(Charsets.UTF_8)), drive.contents(DriveSyncStore.attachmentName(a)))

        val other = File(root, "other.pdf")
        val bigger = ByteArray(DriveSyncStore.ONE_REQUEST_LIMIT + 2) { 'b'.code.toByte() }
        other.writeBytes(bigger)
        blocking { store.upload(a, other) }
        assertEquals(listOf(bigger.toString(Charsets.UTF_8)), drive.contents(DriveSyncStore.attachmentName(a)))
        assertTrue(drive.requests("POST", "uploadType=resumable") == 1 && drive.requests("PATCH", "uploadType=resumable") == 1)
        assertTrue(drive.requests("PUT") == 2 && drive.requests("POST", "uploadType=multipart") == 0)
    }

    /** The app moved to another store while a pass read: nothing is taken in, remembered or written. */
    @Test fun aRetiredEngineLeavesTheStateToTheNextOne() {
        val drive = FakeDrive()
        val a = Device(drive.store())
        val b = Device(drive.store())
        Memos.save(AttributedText("A에서 쓴 메모"), day, a.diary)
        blocking { a.sync.sync() }

        var took = false
        assertNull(blocking { b.sync.sync(prepare = { b.sync.retire(); true }, took = { took = true }) })
        assertTrue(!took)
        assertNull(Memos.note(day, b.diary))
        for (key in listOf(DiarySync.HISTORY_KEY, DiarySync.TAKEN_KEY, DiarySync.LAST_SYNCED_KEY)) assertNull(b.defaults[key])
        blocking { b.sync.push() }
        assertTrue(drive.contents("Simplify Sync/${b.sync.deviceID}/notes.json").isEmpty())
    }

    // Two devices, one app folder

    @Test fun twoDevicesTradeThroughDrive() {
        val drive = FakeDrive()
        val a = Device(drive.store())
        val b = Device(drive.store())

        Memos.save(AttributedText("A에서 쓴 메모"), day, a.diary)
        val item = Todos.add("A의 할 일", day, store = a.diary)!!
        SyncedSettings.set(SettingValue.Int(2), SharedSettings.FIRST_WEEKDAY, a.defaults)
        blocking { a.sync.sync() }
        assertTrue(SyncPart.entries.all { drive.contents("Simplify Sync/${a.sync.deviceID}/${it.fileName}").isNotEmpty() })

        blocking { b.sync.sync() }
        assertEquals("A에서 쓴 메모", Memos.text(day, b.diary).string)
        assertEquals(listOf("A의 할 일"), Todos.entries(day, b.diary).map { it.title })
        assertEquals(2, SharedSettings.firstWeekday(b.defaults))

        Todos.setDone(item.id, true, b.diary)
        Memos.save(AttributedText(), day, b.diary)
        blocking { b.sync.sync() }
        blocking { a.sync.sync() }
        assertEquals(true, Todos.item(item.id, a.diary)?.isDone)
        assertNull(Memos.note(day, a.diary))
        // Nothing changed on Drive: the parts are not read again.
        val reads = drive.requests("GET", "alt=media")
        assertEquals(SyncRecords.Applied(), blocking { a.sync.sync() })
        assertEquals(reads, drive.requests("GET", "alt=media"))
    }

    @Test fun anAttachmentTravelsAndIsClearedThroughDrive() = inTemp { root ->
        val drive = FakeDrive()
        val mac = AttachmentStore(File(root, "mac/Attachments"))
        val pad = AttachmentStore(File(root, "pad/Attachments"))
        val macDrive = drive.store()
        val padDrive = drive.store()
        val a = mac.add("견적".toByteArray(), "견적서.pdf")

        blocking { AttachmentSync.pass(mac, macDrive, mapOf(a.id to a)) }
        assertEquals(listOf("견적"), drive.contents("Simplify Sync/Attachments/${a.id}/견적서.pdf"))
        val report = blocking { AttachmentSync.pass(pad, padDrive, mapOf(a.id to a)) }
        assertTrue(report.changed == setOf(a.id) && pad.file(a).readText() == "견적")

        assertTrue(mac.sweep(emptySet(), "next", Instant.now()).isEmpty())
        assertEquals(setOf(a.id), mac.sweep(emptySet(), "later", Instant.now()))
        blocking { AttachmentSync.pass(mac, macDrive, emptyMap()) }
        assertTrue(drive.contents("Simplify Sync/Attachments/${a.id}/견적서.pdf").isEmpty())
        assertEquals(listOf(""), drive.contents("Simplify Sync/Attachments/${a.id}.deleted"))
        blocking { AttachmentSync.pass(pad, padDrive, emptyMap()) }
        assertTrue(!pad.exists(a) && pad.marks() == setOf(a.id))

        // Used again: the marks are taken back.
        blocking { AttachmentSync.pass(pad, padDrive, mapOf(a.id to a)) }
        assertTrue(drive.contents("Simplify Sync/Attachments/${a.id}.deleted").isEmpty() && pad.marks().isEmpty())
    }

    /** Kotlin only: the attachment names Drive holds (docs/SYNC_FORMAT.md §1.1), and the checksum it keeps. */
    @Test fun attachmentNamesAndChecksums() {
        val id = UUID.randomUUID().toString().uppercase()
        val marked = UUID.randomUUID().toString().uppercase()
        val listing = DriveSyncStore.attachments(listOf(
            "Simplify Sync/Attachments/$id/견적서.pdf",
            "Simplify Sync/Attachments/${UUID.randomUUID().toString().uppercase()}/.part",
            "Simplify Sync/Attachments/not-an-id/a.pdf",
            "Simplify Sync/Attachments/$marked.deleted",
            "Simplify Sync/Attachments/nope.deleted",
            "Simplify Sync/$id/notes.json",
        ))
        assertEquals(AttachmentStore.Listing(setOf(id), setOf(id), setOf(marked)), listing)
        assertEquals("Simplify Sync/Attachments/$id/견적서.pdf", DriveSyncStore.attachmentName(MemoAttachments.Ref(id, "견적서.pdf")))
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", DriveSyncStore.md5(ByteArray(0)))
    }

    private fun <T> inTemp(body: (File) -> T): T {
        val root = Files.createTempDirectory("drive-").toFile()
        try { return body(root) } finally { root.deleteRecursively() }
    }
}
