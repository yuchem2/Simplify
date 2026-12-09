package dev.yoom.simplify.core

import dev.yoom.simplify.core.store.MemoLists
import dev.yoom.simplify.core.store.MemoLists.Kind
import dev.yoom.simplify.core.store.MemoLists.Marker
import dev.yoom.simplify.core.store.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of MemoListsTests.swift. */
class MemoListsTest {
    private fun applied(change: MemoLists.Change?, text: String): String? {
        if (change == null) return null
        val s = StringBuilder(text)
        for (e in change.edits) s.replace(e.range.start, e.range.end, e.text)
        return s.toString()
    }

    private fun renumbered(text: String, range: TextRange): String =
        applied(MemoLists.Change(MemoLists.renumber(text, range), TextRange(0, 0)), text)!!

    private fun caret(at: Int) = TextRange(at, at)

    @Test fun markersAreRead() {
        assertEquals(Kind.BULLET, MemoLists.marker("• 하나")?.kind)
        assertEquals(Kind.DASH, MemoLists.marker("- 하나")?.kind)
        assertEquals(Kind.QUOTE, MemoLists.marker("> 인용")?.kind)
        assertEquals(Marker(Kind.NUMBER, 0, "12.", 4, 12), MemoLists.marker("12. 열두째"))
        assertEquals(Marker(Kind.NUMBER, 1, "b.", 4, 2), MemoLists.marker("\tb. 둘째"))
        assertEquals(4, MemoLists.marker("\t\tiv. 넷째")?.number)
        assertEquals(2, MemoLists.marker("\t\t• 셋째 단계")?.level)
        assertEquals(3, MemoLists.marker("\t\t\t• 넷째 단계")?.level)
        assertNull(MemoLists.marker("-하나"))
        assertNull(MemoLists.marker("a. 아니요"))
        assertNull(MemoLists.marker("\t\tiiii. 아니요"))
        assertNull(MemoLists.marker("----"))
        assertNull(MemoLists.marker("\t> 인용"))
        assertNull(MemoLists.marker("1.5배"))
        assertNull(MemoLists.marker("2026. 11. 4 회의"))
        assertNull(MemoLists.marker("11. 4. 회의"))
        assertNotNull(MemoLists.marker("11. 4명"))
        assertNotNull(MemoLists.marker("1. 3.5% 상승"))
    }

    @Test fun labelsByLevel() {
        assertEquals("3.", MemoLists.label(3, 0))
        assertEquals("a.", MemoLists.label(1, 1))
        assertEquals("aa.", MemoLists.label(27, 1))
        assertEquals("iv.", MemoLists.label(4, 2))
        assertEquals("●", MemoLists.shownLabel(MemoLists.marker("• x")!!))
        assertEquals("○", MemoLists.shownLabel(MemoLists.marker("\t• x")!!))
        assertEquals("■", MemoLists.shownLabel(MemoLists.marker("\t\t• x")!!))
        assertEquals("–", MemoLists.shownLabel(MemoLists.marker("- x")!!))
    }

    @Test fun aStarAndASpaceMakeABullet() {
        val text = "할 일\n* "
        assertEquals("할 일\n• ", applied(MemoLists.autoBullet(text, text.length), text))
        assertEquals("\t• ", applied(MemoLists.autoBullet("\t* ", 3), "\t* "))
        assertNull(MemoLists.autoBullet("a * ", 4))
        assertNull(MemoLists.autoBullet("** ", 3))
    }

    @Test fun returnMakesTheNextItem() {
        val text = "1. 견적서\n2. 리뷰"
        val change = MemoLists.returnKey(text, "1. 견적서".length)
        assertEquals("1. 견적서\n2. \n3. 리뷰", applied(change, text))
        assertEquals(caret("1. 견적서\n2. ".length), change?.selection)
        assertEquals("• 하나\n• ", applied(MemoLists.returnKey("• 하나", 4), "• 하나"))
        assertEquals("\t- 하나\n\t- ", applied(MemoLists.returnKey("\t- 하나", 5), "\t- 하나"))
        assertEquals("> 말\n> ", applied(MemoLists.returnKey("> 말", 3), "> 말"))
    }

    @Test fun returnInTheMiddleSplitsTheItem() {
        val change = MemoLists.returnKey("• 견적서보내기", 5)
        assertEquals("• 견적서\n• 보내기", applied(change, "• 견적서보내기"))
        assertEquals(8, change?.selection?.start)
    }

    @Test fun returnOnAnEmptyItemStepsOut() {
        assertEquals("• 하나\n", applied(MemoLists.returnKey("• 하나\n• ", 7), "• 하나\n• "))
        assertEquals("1. 하나\n2. ", applied(MemoLists.returnKey("1. 하나\n\ta. ", 10), "1. 하나\n\ta. "))
        assertEquals("", applied(MemoLists.returnKey("> ", 2), "> "))
    }

    @Test fun returnElsewhereIsALineBreak() {
        assertNull(MemoLists.returnKey("그냥 줄", 2))
        assertNull(MemoLists.returnKey("• 하나", 0))
        assertNull(MemoLists.returnKey("12. 하나", 2))
    }

    @Test fun deleteAtTheItemsStartTakesTheMarker() {
        val text = "1. 하나\n2. 둘\n3. 셋"
        val change = MemoLists.deleteBackward(text, "1. 하나\n2. ".length)
        assertEquals("1. 하나\n둘\n3. 셋", applied(change, text))
        assertEquals("1. 하나\n".length, change?.selection?.start)
        assertEquals("둘", applied(MemoLists.deleteBackward("\t• 둘", 3), "\t• 둘"))
        assertNull(MemoLists.deleteBackward("• 하나", 3))
    }

    @Test fun tabMovesItemsAndNumbersFollow() {
        val text = "1. 하나\n2. 둘\n3. 셋"
        val at = "1. 하나\n2. 둘".length
        val change = MemoLists.indent(text, caret(at), 1)
        assertEquals("1. 하나\n\ta. 둘\n2. 셋", applied(change, text))
        assertEquals(at + 1, change?.selection?.start)
        val back = applied(change, text)!!
        assertEquals(text, applied(MemoLists.indent(back, caret("1. 하나\n\ta".length), -1), back))
        assertEquals("\t\t\t• 셋", applied(MemoLists.indent("\t\t• 셋", caret(5), 1), "\t\t• 셋"))
        assertNull(MemoLists.indent("그냥", caret(1), 1))
        assertNull(MemoLists.indent("• 하나", caret(3), -1))
    }

    @Test fun bracketKeysMovePlainLinesToo() {
        assertEquals("\t그냥", applied(MemoLists.indent("그냥", caret(1), 1, listsOnly = false), "그냥"))
        assertEquals("그냥", applied(MemoLists.indent("\t그냥", caret(2), -1, listsOnly = false), "\t그냥"))
    }

    @Test fun tabOnSeveralLines() {
        val text = "• 하나\n• 둘\n• 셋"
        val selection = TextRange.of("• 하나\n".length, "• 둘\n• 셋".length)
        assertEquals("• 하나\n\t• 둘\n\t• 셋", applied(MemoLists.indent(text, selection, 1), text))
    }

    @Test fun menuItemsSetAndClearKinds() {
        val text = "견적서\n리뷰"
        val numbered = applied(MemoLists.setKind(Kind.NUMBER, text, TextRange(0, text.length)), text)!!
        assertEquals("1. 견적서\n2. 리뷰", numbered)
        assertEquals(text, applied(MemoLists.setKind(Kind.NUMBER, numbered, TextRange(0, numbered.length)), numbered))
        assertEquals("- 견적서\n- 리뷰", applied(MemoLists.setKind(Kind.DASH, numbered, TextRange(0, numbered.length)), numbered))
        assertEquals("> \t• 말", applied(MemoLists.setKind(Kind.QUOTE, "\t• 말", caret(4)), "\t• 말"))
        val empty = MemoLists.setKind(Kind.BULLET, "", caret(0))
        assertEquals("• ", applied(empty, ""))
        assertEquals(2, empty.selection.start)
        assertEquals("• 가\n\n• 나", applied(MemoLists.setKind(Kind.BULLET, "가\n\n나", TextRange(0, 4)), "가\n\n나"))
    }

    @Test fun listsInsideQuotes() {
        assertEquals(Marker(Kind.BULLET, 0, "•", 4, null, quoted = true), MemoLists.marker("> • 하나"))
        assertEquals(3, MemoLists.marker("> \tb. 둘")?.labelOffset)
        assertEquals(2, MemoLists.marker("> \tb. 둘")?.number)
        assertEquals(Kind.QUOTE, MemoLists.marker("> 그냥 인용")?.kind)
        assertEquals(true, MemoLists.marker("> 그냥 인용")?.isQuoted)
        assertEquals("> 1. 하나\n> 2. ", applied(MemoLists.returnKey("> 1. 하나", 7), "> 1. 하나"))
        val dash = "> - 하나\n> - "
        assertEquals("> - 하나\n> ", applied(MemoLists.returnKey(dash, dash.length), dash))
        val deep = "> \t• 둘\n> \t• "
        assertEquals("> \t• 둘\n> • ", applied(MemoLists.returnKey(deep, deep.length), deep))
        assertEquals("> • 하나\n> \t• 둘", applied(MemoLists.indent("> • 하나\n> • 둘", caret(11), 1), "> • 하나\n> • 둘"))
        assertEquals("> 하나", applied(MemoLists.deleteBackward("> • 하나", 4), "> • 하나"))
        assertEquals("> • ", applied(MemoLists.autoBullet("> * ", 4), "> * "))
    }

    @Test fun quoteAndListMenuItemsWorkTogether() {
        fun all(text: String) = TextRange(0, text.length)
        val quoted = applied(MemoLists.setKind(Kind.QUOTE, "1. 하나\n2. 둘", all("1. 하나\n2. 둘")), "1. 하나\n2. 둘")!!
        assertEquals("> 1. 하나\n> 2. 둘", quoted)
        assertEquals("1. 하나\n2. 둘", applied(MemoLists.setKind(Kind.QUOTE, quoted, all(quoted)), quoted))
        val listed = applied(MemoLists.setKind(Kind.BULLET, "> 말\n> 글", all("> 말\n> 글")), "> 말\n> 글")!!
        assertEquals("> • 말\n> • 글", listed)
        assertEquals("> 말\n> 글", applied(MemoLists.setKind(Kind.BULLET, listed, all(listed)), listed))
        assertEquals("> 1. 말\n> 2. 글", applied(MemoLists.setKind(Kind.NUMBER, listed, all(listed)), listed))
        assertEquals(true, MemoLists.markerAt("가\n> • 나", 3)?.isQuoted)
    }

    @Test fun listsInAndOutOfAQuoteCountApart() {
        assertEquals("1. 가\n> 1. 나\n> 2. 다\n2. 라", renumbered("1. 가\n> 1. 나\n> 5. 다\n2. 라", TextRange(0, 0)))
    }

    @Test fun numberingRestartsUnderEachParentAndAfterBreaks() {
        assertEquals("1. 가\n\ta. 나\n\tb. 다\n2. 라\n\ta. 마\n• 바\n1. 사",
            renumbered("1. 가\n\tc. 나\n\tf. 다\n9. 라\n\ta. 마\n• 바\n7. 사", TextRange(0, 0)))
    }

    @Test fun numberingKeepsTheFirstItemsPlace() {
        assertEquals("3. 셋\n4. 넷", renumbered("3. 셋\n3. 넷", TextRange(0, 0)))
    }

    @Test fun aListUnderAQuoteKeepsItsFirstPlace() {
        val text = "> 말\n3. 셋\n3. 넷"
        assertEquals("> 말\n3. 셋\n4. 넷", renumbered(text, TextRange(5, 5)))
        assertEquals("> 말\n3. 셋\n4. 넷", renumbered(text, TextRange(0, text.length)))
    }

    @Test fun tenthItemWidensItsLabel() {
        val text = (1..9).joinToString("\n") { "$it. 줄" }
        val change = MemoLists.returnKey(text, text.length)
        assertTrue(applied(change, text)!!.endsWith("9. 줄\n10. "))
        assertEquals(text.length + "\n10. ".length, change?.selection?.start)
    }

    @Test fun listsGoAsDeepAsTheTabs() {
        assertEquals(listOf("2.", "b.", "ii.", "2.", "b.", "ii.", "2."), (0 until 7).map { MemoLists.label(2, it) })
        val bullets = (0 until 7).map { MemoLists.shownLabel(Marker(Kind.BULLET, it, "•", it + 2, null)) }
        assertEquals(listOf("●", "○", "■", "●", "○", "■", "●"), bullets)
        assertEquals(2, MemoLists.marker("\t\t\t\tb. 다섯째")?.number)
        assertEquals(3, MemoLists.marker("\t\t\t\t\tiii. 여섯째")?.number)
        assertEquals(9, MemoLists.marker("\t\t\t\t\t\t\t\t\t• 열째")?.level)
        assertNull(MemoLists.marker("\t\t\ta. 아니요"))
        val text = "1. 하나\n\ta. 둘\n\t\ti. 셋\n\t\tii. 넷"
        val at = "1. 하나\n\ta. 둘\n\t\ti. 셋\n\t\ti".length
        assertEquals("1. 하나\n\ta. 둘\n\t\ti. 셋\n\t\t\t1. 넷", applied(MemoLists.indent(text, caret(at), 1), text))
        val deep = "\t\t\t\t• 다섯"
        assertEquals(deep + "\n\t\t\t\t• ", applied(MemoLists.returnKey(deep, deep.length), deep))
        val empty = "\t\t\t\t• "
        assertEquals("\t\t\t• ", applied(MemoLists.returnKey(empty, empty.length), empty))
        assertNotNull(MemoLists.autoBullet("\t\t\t\t* ", 6))
        val counted = "1. 가\n\ta. 나\n\t\ti. 다\n\t\t\t1. 라\n\t\t\t1. 마\n\t\t\t\t1. 바\n\t\t\t1. 사"
        assertEquals("1. 가\n\ta. 나\n\t\ti. 다\n\t\t\t1. 라\n\t\t\t2. 마\n\t\t\t\ta. 바\n\t\t\t3. 사", renumbered(counted, TextRange(0, counted.length)))
    }
}
