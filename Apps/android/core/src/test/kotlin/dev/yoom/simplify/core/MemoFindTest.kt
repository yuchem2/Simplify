package dev.yoom.simplify.core

import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoChips
import dev.yoom.simplify.core.store.MemoFind
import dev.yoom.simplify.core.store.TextRange
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of MemoFindTests.swift. */
class MemoFindTest {
    private fun strings(text: AttributedText, ranges: List<TextRange>) = ranges.map(text::substring)

    @Test fun findsEveryPlaceIgnoringCase() {
        val text = AttributedText("Swift 회의, swift 회의실\nSWIFT")
        assertEquals(listOf("Swift", "swift", "SWIFT"), strings(text, MemoFind.matches("swift", text)))
        assertEquals(2, MemoFind.matches("회", text).size)
        assertEquals(listOf(6, 16), MemoFind.matches("회의", text).map { it.start })
        assertTrue(MemoFind.matches("", text).isEmpty())
        assertTrue(MemoFind.matches("없는 말", text).isEmpty())
        assertTrue(MemoFind.matches("a", AttributedText()).isEmpty())
    }

    @Test fun placesDoNotOverlap() {
        assertEquals(listOf(TextRange.of(0, 2), TextRange.of(2, 2)), MemoFind.matches("aa", AttributedText("aaaa")))
    }

    @Test fun chipsAndAttachmentsArePassedOver() {
        val text = AttributedText("주간 회의 ") + MemoChips.chip(UUID.randomUUID(), "회의 자료 보내기", false) + AttributedText(" 오후 회의") +
            AttributedText(MemoAttachments.PLACEHOLDER, MemoAttrs(attachment = "id/회의.pdf"))
        val found = MemoFind.matches("회의", text)
        assertEquals(2, found.size)
        val skipped = MemoFind.skippedRanges(text)
        assertTrue(found.none { range -> skipped.any { it.overlaps(range) } })
        assertTrue(MemoFind.matches("자료 보내기", text).isEmpty())
    }

    @Test fun tablesCodeAndFormulasAreFound() {
        val text = AttributedText("사과\t1,200", MemoAttrs(table = "t1")) + AttributedText("\n") +
            AttributedText("fruit = \"사과\"", MemoAttrs(code = true)) + AttributedText("\n내일 사과")
        assertEquals(3, MemoFind.matches("사과", text).size)
    }

    @Test fun theFirstPlaceIsAfterTheCaretAndStepsGoRound() {
        val ranges = listOf(TextRange.of(2, 2), TextRange.of(10, 2), TextRange.of(20, 2))
        assertEquals(0, MemoFind.firstIndex(0, ranges))
        assertEquals(1, MemoFind.firstIndex(5, ranges))
        assertEquals(0, MemoFind.firstIndex(30, ranges))
        assertNull(MemoFind.firstIndex(0, emptyList()))
        assertEquals(0, MemoFind.step(2, 1, 3))
        assertEquals(2, MemoFind.step(0, -1, 3))
        assertEquals(2, MemoFind.step(null, -1, 3))
        assertEquals(0, MemoFind.step(null, 1, 3))
        assertNull(MemoFind.step(1, 1, 0))
    }

    @Test fun aReplacementKeepsTableCellsAndLines() {
        assertEquals("abc", MemoFind.replacement("a\tb\nc", inTable = true))
        assertEquals("a\tbc", MemoFind.replacement("a\tb\nc", inTable = false))
        assertEquals("미팅", MemoFind.replacement("미팅", inTable = true))
    }

    @Test fun replacingAllGoesBackToFront() {
        val text = AttributedText("주간 회의 준비\n") + AttributedText("회의\t시간", MemoAttrs(table = "t1")) + AttributedText("\n오후 회의")
        val found = MemoFind.matches("회의", text)
        assertEquals(3, found.size)
        assertEquals(found.map { it.start }.reversed(), MemoFind.replaceAllOrder(found).map { it.start })
    }
}
