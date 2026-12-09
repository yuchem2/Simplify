package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.swiftDate
import dev.yoom.simplify.core.store.AttachmentStore
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.sync.AttachmentSync
import dev.yoom.simplify.core.sync.DiarySync
import dev.yoom.simplify.core.sync.DriveSyncError
import dev.yoom.simplify.core.sync.DriveSyncStore
import dev.yoom.simplify.core.sync.DriveSyncStore.DriveFile
import dev.yoom.simplify.core.sync.SyncPresence
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Port of DriveSyncTests.swift, its store-free parts: names read as paths, the newest of one name, and
 * Google's answers. Skipped (HTTP requests, the Android Drive store's, A2): ownFilesAreMadeReplacedReadAndRemoved,
 * aNewerFormatIsNotWrittenOver, aFileGoneSinceTheListIsListedAgain, anExpiredTokenIsRefreshedOnceThenAsksToSignIn,
 * aLargeAttachmentGoesUpInAResumableSession; (the engine with SwiftData) aRetiredEngineLeavesTheStateToTheNextOne,
 * twoDevicesTradeThroughDrive; (FolderSyncStore) aFolderStoreTradesAttachmentsToo.
 * anAttachmentTravelsAndIsClearedThroughDrive runs through [MemorySyncStore], laid out by Drive's names.
 */
class DriveSyncTest {
    private val device = UUID.randomUUID().toString().uppercase()
    private val other = UUID.randomUUID().toString().uppercase()
    private var clock = 0L

    private fun file(name: String, modified: Instant? = null, id: String? = null): DriveFile {
        clock += 1
        return DriveFile(id ?: "f$clock", name, (modified ?: swiftDate(800_000_000.0 + clock)).toString())
    }

    @Test fun pagesAreListedAndNamesReadAsPaths() {
        val waiting = UUID.randomUUID().toString().uppercase()
        val files = listOf("notes.json", "todos.json", "settings.json").map { file("Simplify Sync/$other/$it") } + listOf(
            file("Simplify Sync/$waiting/notes.json"),
            file("Simplify Sync/$device/notes.json"),
            file("Simplify Sync/old.json"),
            file("Simplify Sync/$other.json"),
            file("Simplify Sync/Attachments/${UUID.randomUUID().toString().uppercase()}/a.pdf"),
            file("Simplify Sync/$other/a/b.json"),
            file("다른 앱/파일.json"),
        )
        val listing = DriveSyncStore.listing(DriveSyncStore.byName(files), device)
        assertEquals(setOf(other, waiting), listing.folders.keys)
        assertEquals(1, listing.folders[waiting]?.size)
        // A device's old file is not read beside its folder; this device's own are not listed.
        assertEquals(setOf("old"), listing.oldFiles.keys)

        val (fingerprint, readable) = DiarySync.toRead(listing)
        assertEquals(setOf("old", other), readable.keys)
        assertEquals(5, fingerprint.size)
    }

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

    @Test fun limitsAndHiccupsWaitForTheNextPass() {
        for ((status, body) in listOf(429 to "{}", 403 to """{"error":{"errors":[{"reason":"userRateLimitExceeded"}]}}""",
            403 to """{"error":{"errors":[{"reason":"dailyLimitExceeded"}]}}""", 503 to "")) {
            assertTrue(DriveSyncStore.isTryLater(status, body.toByteArray()), "$status $body")
        }
        val denied = """{"error":{"errors":[{"reason":"insufficientPermissions"}]}}""".toByteArray()
        assertTrue(!DriveSyncStore.isTryLater(403, denied))
        assertEquals(DriveSyncError.MissingPermission, DriveSyncStore.failure(403, denied))
        assertEquals(DriveSyncError.MissingPermission,
            DriveSyncStore.failure(403, """{"error":{"details":[{"reason":"ACCESS_TOKEN_SCOPE_INSUFFICIENT"}],"status":"PERMISSION_DENIED"}}""".toByteArray()))
        assertEquals(DriveSyncError.Http(404, "notFound"),
            DriveSyncStore.failure(404, """{"error":{"code":404,"errors":[{"reason":"notFound"}]}}""".toByteArray()))
    }

    @Test fun aFullDriveSaysSo() {
        assertEquals(DriveSyncError.StorageFull,
            DriveSyncStore.failure(403, """{"error":{"errors":[{"reason":"storageQuotaExceeded"}]}}""".toByteArray()))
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

    @Test fun anAttachmentTravelsAndIsClearedThroughDrive() {
        val root = Files.createTempDirectory("drive-attach-").toFile()
        try {
            val drive = MemorySyncStore()
            val mac = AttachmentStore(File(root, "mac/Attachments"))
            val pad = AttachmentStore(File(root, "pad/Attachments"))
            val a = mac.add("견적".toByteArray(), "견적서.pdf")

            blocking { AttachmentSync.pass(mac, drive, mapOf(a.id to a)) }
            assertEquals("견적", drive.files["Simplify Sync/Attachments/${a.id}/견적서.pdf"]?.first?.toString(Charsets.UTF_8))
            val report = blocking { AttachmentSync.pass(pad, drive, mapOf(a.id to a)) }
            assertTrue(report.changed == setOf(a.id) && pad.file(a).readText() == "견적")

            assertTrue(mac.sweep(emptySet(), "next", Instant.now()).isEmpty())
            assertEquals(setOf(a.id), mac.sweep(emptySet(), "later", Instant.now()))
            blocking { AttachmentSync.pass(mac, drive, emptyMap()) }
            assertTrue("Simplify Sync/Attachments/${a.id}/견적서.pdf" !in drive.files)
            assertEquals(0, drive.files["Simplify Sync/Attachments/${a.id}.deleted"]?.first?.size)
            blocking { AttachmentSync.pass(pad, drive, emptyMap()) }
            assertTrue(!pad.exists(a) && pad.marks() == setOf(a.id))

            // Used again: the marks are taken back.
            blocking { AttachmentSync.pass(pad, drive, mapOf(a.id to a)) }
            assertTrue("Simplify Sync/Attachments/${a.id}.deleted" !in drive.files && pad.marks().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }
}
