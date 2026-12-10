package dev.yoom.simplify.core

import dev.yoom.simplify.core.store.AttachmentStore
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.MemoAttachments.Ref
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoChips
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.MemoryDiaryStore
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.calendar.swiftDate
import dev.yoom.simplify.core.sync.AttachmentSync
import dev.yoom.simplify.core.sync.DriveSyncStore
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of AttachmentTests.swift; aDeletedMemosAttachmentIsSweptAway runs over [MemoryDiaryStore].
 * aPassCopiesBothWaysAndCarriesMarks runs through [MemorySyncStore] (FolderSyncStore is not ported).
 */
class AttachmentTest {
    private val id = "0E5B7C2A-1111-4222-8333-944455556666"
    private val other = "1F6C8D3B-2222-4333-9444-A55566667777"

    private fun attachment(value: String) = AttributedText(MemoAttachments.PLACEHOLDER, MemoAttrs(attachment = value))

    private fun <T> inTemp(body: (File) -> T): T {
        val root = Files.createTempDirectory("attach-").toFile()
        try { return body(root) } finally { root.deleteRecursively() }
    }

    @Test fun anAttachmentIsSavedAsFaOnItsPlaceholderAndReadBack() {
        val text = AttributedText("자료\n") + attachment("$id/견적서_v3.pdf") + AttributedText("\n끝")
        val data = MemoText.encode(text)!!
        val json = data.toString(Charsets.UTF_8)
        assertTrue(json.contains(""""fa":"$id\/견적서_v3.pdf""""))
        assertTrue(json.contains(""""v":2"""))
        val back = MemoText.decode(data)
        assertEquals(text, back)
        assertEquals(listOf(Ref(id, "견적서_v3.pdf")), MemoAttachments.attachments(back).map { it.ref })
        assertEquals(setOf(id), MemoAttachments.ids(back))
    }

    @Test fun faStaysApartFromTheTodoBoxAndTableKeys() {
        val chip = MemoAttrs(todo = dev.yoom.simplify.core.store.MemoTodo(UUID.randomUUID(), false), todoBox = true)
        val text = AttributedText("가\t나", MemoAttrs(table = "t1")) + AttributedText("\n") + AttributedText(MemoChips.OPEN_BOX, chip) +
            AttributedText("\n") + attachment("$id/a.png")
        val back = MemoText.decode(MemoText.encode(text))
        assertEquals(text, back)
        assertEquals(1, back.runs.count { it.attributes.attachment != null })
    }

    @Test fun aMarkThatCannotBeReadOrOnOtherLettersIsDropped() {
        val p = MemoAttachments.PLACEHOLDER
        for (bad in listOf(""""fa":"abc/x.pdf"""", """"fa":"$id/a/b"""", """"fa":3""", """"fa":"$id/"""")) {
            val text = MemoText.decode("""{"v":2,"runs":[{"t":"$p",$bad}]}""".toByteArray())
            assertEquals(p, text.string)
            assertTrue(MemoAttachments.attachments(text).isEmpty(), bad)
        }
        val mixed = MemoText.decode("""{"v":2,"runs":[{"t":"가${p}나","fa":"$id/a.pdf"}]}""".toByteArray())
        assertEquals(listOf(p), mixed.runs.filter { it.attributes.attachment != null }.map { mixed.substring(it.range) })
    }

    @Test fun namesNeverLeaveTheAttachmentFolder() = inTemp { root ->
        for (bad in listOf("$id/../x", "$id/..", "$id/.", "../$id/x", "$id//x")) assertNull(Ref.of(bad), bad)
        val store = AttachmentStore(File(root, "Attachments"))
        for (name in listOf("../../etc/passwd", "..", ".hidden", "a:b.txt", "")) {
            val ref = store.add("x".toByteArray(), name)
            val path = store.file(ref).canonicalPath
            assertTrue(path.startsWith(store.root.canonicalPath + "/${ref.id}/"), "$name → $path")
            assertTrue(!ref.name.contains("/") && !ref.name.startsWith(".") && Ref.of(ref.value) == ref, "$name → ${ref.name}")
        }
    }

    @Test fun lettersTypedAgainstAnAttachmentAreStrays() {
        val text = attachment("$id/a.pdf") + AttributedText("글", MemoAttrs(attachment = "$id/a.pdf"))
        assertEquals("글", text[MemoAttachments.strays(text)].string)
        val loose = AttributedText("앞${MemoAttachments.PLACEHOLDER}뒤")
        assertEquals(MemoAttachments.PLACEHOLDER, loose[MemoAttachments.loosePlaceholders(loose)].string)
    }

    @Test fun plainTextNamesTheFileAfterAClip() {
        val text = AttributedText("보기 ") + attachment("$id/견적서_v3.pdf") + AttributedText(" 그리고 ") + AttributedText("x^2", MemoAttrs(math = true))
        assertEquals("보기 📎 견적서_v3.pdf 그리고 \$x^2$", MemoAttachments.plainText(text))
    }

    @Test fun sizesAndBadgesReadAsTheCardShowsThem() {
        assertEquals("512B", MemoAttachments.sizeText(512))
        assertEquals("248KB", MemoAttachments.sizeText(248_000))
        assertEquals("1.4MB", MemoAttachments.sizeText(1_400_000))
        assertEquals("25MB", MemoAttachments.sizeText(25_000_000))
        assertEquals("XLS", MemoAttachments.badge(Ref(id, "예산_2026Q4.xlsx")))
        assertEquals("PDF", MemoAttachments.badge(Ref(id, "견적서_v3.pdf")))
        assertEquals("FILE", MemoAttachments.badge(Ref(id, "README")))
    }

    @Test fun unusedAttachmentsWaitWithinTheRunAndGoAfter() {
        val now = Instant.ofEpochSecond(978_307_200L + 1_000_000)
        var result = MemoAttachments.sweep(setOf(id, other), setOf(other), emptyMap(), "A", now)
        assertTrue(result.remove.isEmpty() && result.pending.keys == setOf(id))
        result = MemoAttachments.sweep(setOf(id, other), setOf(other), result.pending, "A", now.plusSeconds(60))
        assertTrue(result.remove.isEmpty())
        val back = MemoAttachments.sweep(setOf(id, other), setOf(id, other), result.pending, "A", now.plusSeconds(120))
        assertTrue(back.remove.isEmpty() && back.pending.isEmpty())
        assertEquals(setOf(id), MemoAttachments.sweep(setOf(id), emptySet(), result.pending, "A", now.plus(MemoAttachments.GRACE)).remove)
        assertEquals(setOf(id), MemoAttachments.sweep(setOf(id), emptySet(), result.pending, "B", now.plusSeconds(1)).remove)
    }

    @Test fun unreadableMemosKeepEveryAttachment() {
        val good = MemoText.encode(attachment("$id/a.pdf"))
        assertEquals(setOf(id), MemoAttachments.referenced(listOf(good, null)))
        assertNull(MemoAttachments.referenced(listOf(good, """{"v":9,"runs":[]}""".toByteArray())))
    }

    @Test fun theStoreCopiesRefusesTooLargeAndClearsWithAMark() = inTemp { root ->
        val store = AttachmentStore(File(root, "Attachments"))
        val source = File(root, "견적서_v3.pdf").apply { writeBytes(ByteArray(2048) { 1 }) }
        val ref = store.add(source)
        assertTrue(ref.name == "견적서_v3.pdf" && store.exists(ref) && store.size(ref) == 2048L)
        assertEquals(setOf(ref.id), store.ids())
        val big = File(root, "큰파일.bin")
        RandomAccessFile(big, "rw").use { it.setLength(MemoAttachments.LIMIT + 1) }
        val refused = assertFailsWith<AttachmentStore.AttachmentException> { store.add(big) }
        assertEquals(AttachmentStore.Failure.TOO_LARGE, refused.failure)
        val now = Instant.now()
        assertTrue(store.sweep(emptySet(), "A", now).isEmpty())
        assertTrue(store.exists(ref))
        assertEquals(setOf(ref.id), store.sweep(emptySet(), "B", now))
        assertTrue(!store.exists(ref) && store.marks() == setOf(ref.id) && store.ids().isEmpty())
        val kept = store.add("x".toByteArray(), "붙여넣은 이미지.png")
        assertTrue(store.sweep(null, "C", now).isEmpty() && store.exists(kept))
    }

    @Test fun attachmentsGoInOnLinesOfTheirOwnAndOutWithThem() {
        val ref = Ref(id, "a.pdf")
        val second = Ref(other, "b.png")
        val text = AttributedText("메모")
        val made = MemoAttachments.insertion(listOf(ref, second), text, 2)
        text.append(made.piece)
        assertTrue(made.at == 2 && made.caret == 7 && text.string == "메모\n\uFFFC\n\uFFFC\n")
        assertEquals(listOf(ref, second), MemoAttachments.attachments(text).map { it.ref })
        val row = MemoAttrs(table = "t1")
        val table = AttributedText("가\t나", row) + AttributedText("\n") + AttributedText("다\t라", row) + AttributedText("\n끝")
        val under = MemoAttachments.insertion(listOf(ref), table, 1)
        assertTrue(under.at == 7 && under.piece.string == "\n\uFFFC" && under.caret == 10)
        text.remove(MemoAttachments.removal(MemoAttachments.attachments(text)[0].range, text))
        assertEquals("메모\n\uFFFC\n", text.string)
    }

    /** Kotlin only: `.pending.json` keeps Swift's shape (seconds since 2001) and reads back. */
    @Test fun pendingFileKeepsSwiftsDates() = inTemp { root ->
        val store = AttachmentStore(root)
        store.add("x".toByteArray(), "a.pdf")
        val now = Instant.ofEpochSecond(978_307_200L + 800_000_000, 500_000_000)
        store.sweep(emptySet(), "A", now)
        val written = File(root, AttachmentStore.PENDING_NAME).readText()
        assertTrue(written.contains("\"since\":8.000000005E8") && written.contains("\"launch\":\"A\""), written)
        assertTrue(store.sweep(emptySet(), "A", now.plusSeconds(10)).isEmpty())
    }

    // Between devices

    @Test fun aDeletedMemosAttachmentIsSweptAway() = inTemp { root ->
        val diary = MemoryDiaryStore()
        val store = AttachmentStore(root)
        val gone = store.add("x".toByteArray(), "a.pdf")
        val kept = store.add("y".toByteArray(), "b.pdf")
        val period = Period(swiftDate(800_000_000.0), PeriodScope.DAY, PeriodTest.calendar("UTC"))
        val note = Memos.saveFirst(AttributedText("첨부\n").also { it.append(attachment(gone.value)) }, period, diary)!!
        val second = Memos.create(period, diary)
        Memos.save(attachment(kept.value), second.id, diary)
        assertEquals(setOf(gone.id, kept.id), Memos.attachmentsInUse(diary)?.keys)
        Memos.delete(note.id, diary)
        val inUse = Memos.attachmentsInUse(diary)?.keys
        assertEquals(setOf(kept.id), inUse)
        assertTrue(store.sweep(inUse, "A").isEmpty())
        assertEquals(setOf(gone.id), store.sweep(inUse, "B"))
        assertTrue(!store.exists(gone) && store.exists(kept))
    }

    @Test fun usedFilesGoUpAndComeDown() {
        val plan = AttachmentSync.plan(setOf(id, other), setOf(id), emptySet(), setOf(other), emptySet())
        assertTrue(plan.upload == setOf(id) && plan.download == setOf(other))
        assertTrue(plan.removeLocal.isEmpty() && plan.removeRemote.isEmpty() && plan.markLocal.isEmpty() && plan.markRemote.isEmpty())
    }

    @Test fun aMarkClearsTheFileEverywhereNoMemoUsesIt() {
        // Cleared here: the sync store's copy goes and is marked.
        var plan = AttachmentSync.plan(emptySet(), emptySet(), setOf(id), setOf(id), emptySet())
        assertTrue(plan.removeRemote == setOf(id) && plan.markRemote == setOf(id) && plan.download.isEmpty())
        // Cleared on another device: this one's goes too and takes the mark.
        plan = AttachmentSync.plan(emptySet(), setOf(id), emptySet(), emptySet(), setOf(id))
        assertTrue(plan.removeLocal == setOf(id) && plan.markLocal == setOf(id) && plan.upload.isEmpty())
        // Unused and unmarked here (still waiting to be cleared): left alone.
        assertEquals(AttachmentSync.Plan(), AttachmentSync.plan(emptySet(), setOf(id), emptySet(), setOf(id), emptySet()))
    }

    @Test fun aMemoThatStillUsesAMarkedFileKeepsIt() {
        // Another device cleared it, but a memo here uses it: the marks go and the file goes up again.
        val plan = AttachmentSync.plan(setOf(id), setOf(id), emptySet(), emptySet(), setOf(id))
        assertTrue(plan.removeLocal.isEmpty() && plan.unmarkRemote == setOf(id) && plan.upload == setOf(id))
    }

    @Test fun aPassCopiesBothWaysAndCarriesMarks() = inTemp { root ->
        val sync = MemorySyncStore()
        val mac = AttachmentStore(File(root, "mac/Attachments"))
        val pad = AttachmentStore(File(root, "pad/Attachments"))
        val a = mac.add("견적".toByteArray(), "견적서.pdf")

        // This device's memo uses it: it goes up; the other device's memo uses it too: it comes down.
        blocking { AttachmentSync.pass(mac, sync, mapOf(a.id to a)) }
        assertTrue(DriveSyncStore.attachmentName(a) in sync.files)
        val report = blocking { AttachmentSync.pass(pad, sync, mapOf(a.id to a)) }
        assertEquals(setOf(a.id), report.changed)
        assertEquals("견적", pad.file(a).readText())

        // Cleared away here: the next passes take it off the store and the other device.
        val now = Instant.now()
        assertTrue(mac.sweep(emptySet(), "next", now).isEmpty())
        assertEquals(setOf(a.id), mac.sweep(emptySet(), "later", now))
        blocking { AttachmentSync.pass(mac, sync, emptyMap()) }
        assertTrue(DriveSyncStore.attachmentName(a) !in sync.files && DriveSyncStore.markName(a.id) in sync.files)
        blocking { AttachmentSync.pass(pad, sync, emptyMap()) }
        assertTrue(!pad.exists(a) && pad.marks() == setOf(a.id))

        // Before the other devices' memos are read, a pass only sends files up: a mark there does not
        // take this device's copy, and this device's mark does not take theirs.
        val b = mac.add("다시".toByteArray(), "b.pdf")
        pad.mark(b.id)
        val early = blocking { AttachmentSync.pass(pad, sync, emptyMap(), uploadsOnly = true) }
        assertTrue(early == AttachmentSync.Report() && DriveSyncStore.markName(b.id) !in sync.files)
        blocking { AttachmentSync.pass(mac, sync, mapOf(b.id to b), uploadsOnly = true) }
        assertTrue(DriveSyncStore.attachmentName(b) in sync.files)

        // Used but nowhere: neither waiting nor changed (the card says it cannot be found).
        val missing = blocking { AttachmentSync.pass(pad, sync, mapOf(other to Ref(other, "계약서.docx"))) }
        assertTrue(missing.waiting.isEmpty() && missing.changed.isEmpty())
    }
}
