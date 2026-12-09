package dev.yoom.simplify.core

import dev.yoom.simplify.core.store.AttachmentStore
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.MemoAttachments.Ref
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoChips
import dev.yoom.simplify.core.store.MemoText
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
 * Port of AttachmentTests.swift. Skipped: aDeletedMemosAttachmentIsSweptAway (SwiftData store);
 * usedFilesGoUpAndComeDown, aMarkClearsTheFileEverywhereNoMemoUsesIt,
 * aMemoThatStillUsesAMarkedFileKeepsIt, aPassCopiesBothWaysAndCarriesMarks (AttachmentSync, the sync port).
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
}
