package dev.yoom.simplify.core

import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.MemoLists
import dev.yoom.simplify.core.store.MemoLists.Kind
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.MemoTodoLines
import dev.yoom.simplify.core.store.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of MemoPlainMarkTests.swift. copiesAndTheNotesCopyLeaveTheMarkOut drops only its NotesHTML lines (Apple Notes). */
class MemoPlainMarkTest {
    private val mark = MemoLists.PLAIN_MARK

    private fun applied(change: MemoLists.Change?, text: String): String {
        if (change == null) return text
        val s = StringBuilder(text)
        for (e in change.edits) s.replace(e.range.start, e.range.end, e.text)
        return s.toString()
    }

    @Test fun aMarkedLineIsNoListNorQuote() {
        assertNull(MemoLists.marker("${mark}1. 회의 준비"))
        assertNull(MemoLists.marker("$mark- 장보기"))
        assertNull(MemoLists.marker("$mark> 인용"))
        assertNull(MemoLists.marker("$mark\t1. 깊은 줄"))
        assertEquals(Kind.QUOTE, MemoLists.marker("> ${mark}1. 회의")?.kind)
        assertEquals(2, MemoLists.marker("> ${mark}1. 회의")?.length)
    }

    @Test fun aSpaceThatMakesAListIsFound() {
        assertEquals(0, MemoLists.autoFormat("1.", 2))
        assertEquals(2, MemoLists.autoFormat("가\n-", 3))
        assertEquals(0, MemoLists.autoFormat(">", 1))
        assertEquals(1, MemoLists.autoFormat("\t1.", 3))
        assertEquals(16, MemoLists.autoFormat("11.03 14:25 회의\n\t-", 17))
        assertNull(MemoLists.marker("\t$mark- 하위"))
        assertEquals(TextRange.of(1, 1), MemoLists.plainMarkRange(TextRange.of(0, 5), "\t$mark- 하"))
        assertEquals(0, MemoLists.autoFormat("1.회의", 2))
        assertEquals(2, MemoLists.autoFormat("> 1.", 4))
        assertNull(MemoLists.autoFormat("a -", 3))
        assertNull(MemoLists.autoFormat("1. 회의", 5))
        assertNull(MemoLists.autoFormat("- -", 3))
        assertNull(MemoLists.autoFormat("11.4.", 5))
        assertNull(MemoLists.autoFormat("", 0))
        assertNull(MemoLists.autoFormat("${mark}1.", 3))
    }

    @Test fun returnAndNumberingPassAMarkedLineBy() {
        assertNull(MemoLists.returnKey("${mark}1. 회의 준비", 9))
        val text = "1. 가\n${mark}7. 나\n5. 다"
        assertTrue(MemoLists.renumber(text, TextRange(0, text.length)).isEmpty())
        assertNull(MemoLists.deleteBackward("${mark}1. 가", 4))
    }

    @Test fun makingItAListByTheMenuTakesTheMarkOut() {
        val plain = "${mark}1. 회의 준비"
        assertEquals("1. 회의 준비", applied(MemoLists.setKind(Kind.NUMBER, plain, TextRange(4, 4)), plain))
        assertEquals("• 회의 준비", applied(MemoLists.setKind(Kind.BULLET, plain, TextRange(4, 4)), plain))
        val quoted = "> ${mark}1. 회의"
        assertEquals("> 1. 회의", applied(MemoLists.setKind(Kind.NUMBER, quoted, TextRange(5, 5)), quoted))
        assertEquals("${mark}1. 회의", applied(MemoLists.setKind(Kind.QUOTE, quoted, TextRange(5, 5)), quoted))
        val nested = "\t$mark- 하위"
        assertEquals("\t- 하위", applied(MemoLists.setKind(Kind.DASH, nested, TextRange(3, 3)), nested))
        val unquoted = "$mark> 인용"
        assertEquals("> 인용", applied(MemoLists.setKind(Kind.QUOTE, unquoted, TextRange(3, 3)), unquoted))
    }

    @Test fun copiesAndTheNotesCopyLeaveTheMarkOut() {
        val text = AttributedText("${mark}1. 회의 준비\n$mark- 장보기")
        assertEquals("1. 회의 준비\n- 장보기", MemoAttachments.plainText(text))
        assertEquals(text, MemoText.decode(MemoText.encode(text)))
        assertEquals("회의", MemoTodoLines.title("$mark- 회의"))
    }
}
