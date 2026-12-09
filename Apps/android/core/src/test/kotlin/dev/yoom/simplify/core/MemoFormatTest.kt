package dev.yoom.simplify.core

import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAlign
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoFormat
import dev.yoom.simplify.core.store.MemoLinks
import dev.yoom.simplify.core.store.MemoParagraph
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Port of MemoFormatTests.swift. Skipped: deletingTheOpenMemoOpensTheOneBeforeAndLeavesATombstone
 * and movingOnePlaceOverFollowsTheMacsOrder (MemoSession and the SwiftData store).
 */
class MemoFormatTest {
    companion object {
        fun pick(location: Int, length: Int = 0) = listOf(TextRange.of(location, length))

        /** Swift's `debugDescription` of a string, as the Swift tests print runs. */
        fun quoted(s: String) = "\"" + s.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t") + "\""

        fun <T> values(text: AttributedText, key: (MemoAttrs) -> T?): List<String> =
            text.runs { key(it) }.map { (v, r) -> "${quoted(text.substring(r))}=${v ?: "nil"}" }
    }

    private val paragraph = { a: MemoAttrs -> a.paragraph?.raw }

    @Test fun aParagraphStyleTakesWholeLinesAndComesOffWithTheirLineBreaks() {
        val text = AttributedText("첫 줄\n둘째 줄\n셋째")
        MemoFormat.setParagraph(MemoParagraph.HEADING, pick(6), text)
        assertEquals(listOf(""""첫 줄\n"=nil""", """"둘째 줄"=heading""", """"\n셋째"=nil"""), values(text, paragraph))
        assertEquals<MemoFormat.Shared<MemoParagraph>?>(MemoFormat.Shared(MemoParagraph.HEADING), MemoFormat.lineValue(pick(5, 2), text) { it.paragraph })
        assertEquals<MemoFormat.Shared<MemoParagraph>?>(MemoFormat.Shared(null), MemoFormat.lineValue(pick(2, 4), text) { it.paragraph })
        text.update(TextRange(3, 4)) { it.copy(paragraph = MemoParagraph.HEADING) }
        MemoFormat.setParagraph(null, pick(6), text)
        assertTrue(text.runs { it.paragraph }.all { it.first == null })
        val empty = AttributedText("가\n\n나")
        assertNull(MemoFormat.lineValue(pick(2), empty) { it.paragraph })
    }

    @Test fun aSelectionEndingAfterALineBreakStaysOnItsLine() {
        val text = AttributedText("하나\n둘\n")
        assertEquals(listOf("하나"), MemoFormat.lines(pick(0, 3), text).ranges.map(text::substring))
    }

    @Test fun alignmentSkipsListsTablesAndCodeAndTakesAnEmptyLinesBreak() {
        val text = AttributedText("글\n• 목록\n\n코드")
        text.update(TextRange(text.length - 2, text.length)) { it.copy(code = true) }
        val all = pick(0, text.length)
        val lines = assertNotNull(MemoFormat.alignLines(MemoAlign.CENTER, all, text))
        text.update(lines) { it.copy(align = MemoAlign.CENTER) }
        val align = { a: MemoAttrs -> a.align?.raw }
        assertEquals(listOf(""""글"=center""", """"\n• 목록\n"=nil""", """"\n"=center""", """"코드"=nil"""), values(text, align))
        assertFalse(MemoFormat.canAlign(pick(3), text))
        assertTrue(MemoFormat.canAlign(pick(0), text))
        assertNull(MemoFormat.alignLines(MemoAlign.RIGHT, pick(3), text))
        val left = assertNotNull(MemoFormat.alignLines(null, pick(0), text))
        text.update(left) { it.copy(align = null) }
        assertEquals(""""글\n• 목록\n"=nil""", values(text, align).first())
    }

    @Test fun codeIsInlineWithinALineAndABlockOtherwise() {
        val text = AttributedText("설치는 install.sh 로\n둘째", MemoAttrs(highlight = Palette.YELLOW))
        val word = pick(4, 10)
        val change = MemoFormat.codeChange(word, text, codeOn = false, inlineOn = false)
        if (change !is MemoFormat.CodeChange.Inline || !change.on) fail("a pick within a line is not inline code")
        val range = change.range
        MemoFormat.setInlineCode(true, range, text)
        assertEquals("install.sh", text.substring(range))
        assertTrue(text.runs(range).all { it.attributes.inlineCode && it.attributes.highlight == null })
        assertTrue(MemoFormat.isCode(word, text, codeOn = false, inlineOn = false))
        assertEquals(MemoFormat.CodeChange.Inline(range, false), MemoFormat.codeChange(word, text, codeOn = false, inlineOn = false))
        assertEquals(MemoFormat.CodeChange.StopTypingInline, MemoFormat.codeChange(pick(2), text, codeOn = false, inlineOn = true))
        assertEquals(MemoFormat.CodeChange.Block(true), MemoFormat.codeChange(pick(2), text, codeOn = false, inlineOn = false))
        MemoFormat.setCodeBlock(true, pick(2), text)
        assertEquals(listOf(""""설치는 install.sh 로"=true""", """"\n둘째"=nil"""), values(text) { it.code.takeIf { c -> c } })
        assertTrue(text.runs.none { it.attributes.inlineCode })
        assertEquals(MemoFormat.CodeChange.Block(false), MemoFormat.codeChange(pick(4, 3), text, codeOn = true, inlineOn = false))
        MemoFormat.setCodeBlock(false, pick(4, 3), text)
        assertTrue(text.runs.none { it.attributes.code })
    }

    @Test fun clearingTakesTheFormattingButNotLinksOrChips() {
        val text = AttributedText("굵은 링크", MemoAttrs(bold = true, ink = Palette.RED, paragraph = MemoParagraph.TITLE))
        val link = TextRange(text.length - 2, text.length)
        text.update(link) { it.copy(link = "https://example.com") }
        val all = pick(0, 5)
        MemoFormat.clearLines(all, text)
        MemoFormat.clear(all[0], text)
        assertTrue(text.runs.all { !it.attributes.bold && it.attributes.ink == null && it.attributes.paragraph == null })
        assertEquals("링크", text.substring(link))
        assertTrue(text.runs(link).all { it.attributes.link == "https://example.com" })
        val saved = MemoText.encode(text)!!.toString(Charsets.UTF_8)
        assertTrue(!saved.contains("\"b\"") && !saved.contains("\"c\"") && saved.contains("example.com"))
    }

    @Test fun linksGoOnLettersOfOneLineAndCell() {
        assertTrue(MemoLinks.canTake("회의록"))
        assertTrue(!MemoLinks.canTake("두\n줄") && !MemoLinks.canTake("칸\t칸") && !MemoLinks.canTake(""))
        val string = "ab\ncd\te"
        assertEquals(listOf(TextRange.of(0, 2), TextRange.of(3, 2), TextRange.of(6, 1)), MemoLinks.carried(TextRange(0, string.length), string))
        val text = AttributedText("앞 링크 뒤")
        text.update(TextRange(2, 4)) { it.copy(link = "https://a.example", bold = true) }
        assertEquals(TextRange.of(2, 2), MemoLinks.linkAtCaret(text, 4)?.range)
        assertNull(MemoLinks.linkAtCaret(text, 0))
        assertEquals(listOf("https://a.example"), MemoLinks.memoLinks(text, TextRange.of(0, 6)).map { it.address })
    }
}
