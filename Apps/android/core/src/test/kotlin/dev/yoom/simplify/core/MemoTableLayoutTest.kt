package dev.yoom.simplify.core

import dev.yoom.simplify.core.mobile.MemoEditGate
import dev.yoom.simplify.core.mobile.MemoLocks
import dev.yoom.simplify.core.mobile.MemoTyping
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoChips
import dev.yoom.simplify.core.store.MemoListEditing
import dev.yoom.simplify.core.store.MemoMath
import dev.yoom.simplify.core.store.MemoParagraph
import dev.yoom.simplify.core.store.MemoScript
import dev.yoom.simplify.core.store.MemoTableEditing
import dev.yoom.simplify.core.store.MemoTableLayout
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.TextRange
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of MemoTableLayoutTests.swift. Skipped: aSessionTakesListKeysButNotIntoALockedLine (MemoSession and the SwiftData store). */
class MemoTableLayoutTest {
    /** `메모\n가\t나나\n다다다\t라\n끝` with the two middle lines table `t1`. */
    private fun memo(): AttributedText {
        val text = AttributedText("메모\n가\t나나\n다다다\t라\n끝")
        text.update(TextRange.of(3, 4)) { it.copy(table = "t1") }
        text.update(TextRange.of(8, 5)) { it.copy(table = "t1") }
        return text
    }

    private fun caret(at: Int) = TextRange(at, at)

    @Test fun findsATablesRowsFromAnyOfThem() {
        val text = memo()
        val table = assertNotNull(MemoTableLayout.table(text, 9))
        assertEquals("t1", table.id)
        assertEquals(listOf(TextRange.of(3, 4), TextRange.of(8, 5)), table.rows)
        assertNull(MemoTableLayout.table(text, 0))
        assertEquals(listOf(TextRange.of(3, 10)), MemoTableLayout.spans(text))
    }

    @Test fun columnsAreTheirWidestCellPaddedAndNeverBelowTheLeast() {
        val text = memo()
        val rows = assertNotNull(MemoTableLayout.table(text, 3)).rows
        assertEquals(listOf(0.0, 64.0, 128.0), MemoTableLayout.edges(rows, text.string, null) { _, cell -> cell.length * 10.0 })
        assertEquals(listOf(0.0, 140.0, 240.0), MemoTableLayout.edges(rows, text.string, null) { _, cell -> cell.length * 40.0 })
        assertEquals(listOf(0.0, 75.0, 150.0), MemoTableLayout.edges(rows, text.string, 150.0) { _, cell -> cell.length * 40.0 })
    }

    @Test fun sharedWidthsKeepNarrowColumnsAndSplitTheRest() {
        assertEquals(listOf(50.0, 150.0, 150.0), MemoTableLayout.shared(listOf(50.0, 300.0, 300.0), 350.0))
        assertEquals(listOf(100.0, 100.0, 100.0), MemoTableLayout.shared(listOf(200.0, 200.0, 200.0), 301.0))
    }

    @Test fun aLongCellIsCutFromTheFrontOrAroundTheCaret() {
        val places = (0..10).toList()
        val width = { from: Int, to: Int -> (to - from) * 10.0 }
        assertNull(MemoTableLayout.cut(places, 120.0, 10.0, null, width))
        assertEquals(MemoTableLayout.Cut(0, 5), MemoTableLayout.cut(places, 60.0, 10.0, null, width))
        assertEquals(MemoTableLayout.Cut(5, 9), MemoTableLayout.cut(places, 60.0, 10.0, 9, width))
    }

    @Test fun formulasAreFoundInAParagraphsLetters() {
        val text = AttributedText("넓이 \\pi r^2 끝\n$$ \\frac{a}{b}\n")
        text.update(TextRange.of(3, 7)) { it.copy(math = true) }
        assertEquals(listOf(MemoMath.StoredFormula(TextRange.of(3, 7), TextRange.of(3, 7), false)), MemoMath.formulas(text, TextRange.of(0, 13)))
        assertEquals(listOf(MemoMath.StoredFormula(TextRange.of(13, 14), TextRange.of(16, 11), true)), MemoMath.formulas(text, TextRange.of(13, 15)))
    }

    /** `머리\n가\t나\n다\t라` with the two rows table `t1`. */
    private fun editable() = AttributedText("머리\n") + AttributedText("가\t나", MemoAttrs(table = "t1")) + AttributedText("\n") +
        AttributedText("다\t라", MemoAttrs(table = "t1"))

    @Test fun tableKeysMoveBetweenCellsAndLeaveTheTableAsTheMacDoes() {
        val text = editable()
        assertEquals(caret(6), MemoTableEditing.press(MemoTableEditing.Key.TAB, text, caret(4)))
        val out = MemoTableEditing.press(MemoTableEditing.Key.RETURN, text, caret(8))
        assertTrue(text.string == "머리\n가\t나\n다\t라\n" && out == caret(11))
        val runs = Json.parseToJsonElement(MemoText.encode(text)!!.toString(Charsets.UTF_8)).jsonObject["runs"]!!.jsonArray
        assertEquals("\n", runs.last().jsonObject["t"]!!.jsonPrimitive.content)
        assertNull(runs.last().jsonObject["tl"])
        val grow = editable()
        val next = MemoTableEditing.press(MemoTableEditing.Key.TAB, grow, caret(10))
        assertTrue(grow.string == "머리\n가\t나\n다\t라\n\t" && next == caret(11))
        assertEquals("t1", grow.attributesAt(grow.length - 1).table)
        val stay = editable()
        assertEquals(caret(5), MemoTableEditing.press(MemoTableEditing.Key.DELETE_BACKWARD, stay, caret(5)))
        assertNull(MemoTableEditing.press(MemoTableEditing.Key.DELETE_BACKWARD, stay, caret(6)))
        assertNull(MemoTableEditing.press(MemoTableEditing.Key.RETURN, editable(), caret(1)))
    }

    @Test fun aLinePartlyInATableBecomesARowThroughout() {
        val text = editable()
        text.insert(3, AttributedText("새"))
        assertTrue(MemoTableEditing.keepRowsWhole(text))
        assertEquals("t1", text.attributesAt(3).table)
        assertFalse(MemoTableEditing.keepRowsWhole(text))
    }

    @Test fun listKeysGoOnWithTheListAndEndItOnAnEmptyItem() {
        val text = AttributedText("• 하나")
        val next = MemoListEditing.press(MemoListEditing.Key.RETURN, text, caret(4))
        assertTrue(text.string == "• 하나\n• " && next == caret(7))
        val ended = MemoListEditing.press(MemoListEditing.Key.RETURN, text, caret(7))
        assertTrue(!text.string.endsWith("• ") && ended != null)
        assertNull(MemoListEditing.press(MemoListEditing.Key.RETURN, AttributedText("그냥"), caret(2)))
        val heading = AttributedText("제목", MemoAttrs(paragraph = MemoParagraph.HEADING))
        assertEquals(caret(3), MemoListEditing.press(MemoListEditing.Key.RETURN, heading, caret(2)))
        assertNull(heading.attributesAt(heading.length - 1).paragraph)
    }

    @Test fun aTableSplitInTwoIsRefused() {
        val old = editable() + AttributedText("\n아래")
        val gate = MemoEditGate()
        gate.load(old)
        val split = old.copy().also { it.insert(6, AttributedText("\n끼움")) }
        assertEquals(MemoEditGate.Outcome.Refused, gate.edit(split))
        val under = old.copy().also { it.append(AttributedText("\n더")) }
        assertNotEquals(MemoEditGate.Outcome.Refused, gate.edit(under))
    }

    @Test fun aFormulaLineInACodeBlockIsCode() {
        assertFalse(MemoLocks.isLockedLine(AttributedText("$$ x^2", MemoAttrs(code = true))))
        assertTrue(MemoLocks.isLockedLine(AttributedText("$$ x^2")))
    }

    @Test fun typedLettersTakeTheirLinesLookAndNothingOfAChipOrFormula() {
        var text = AttributedText("앞줄\n")
        text += AttributedText("제목", MemoAttrs(paragraph = MemoParagraph.HEADING)) + AttributedText("\n")
        text += MemoChips.chip(UUID.randomUUID(), "칩", false)
        text += AttributedText("\nx") + AttributedText("2", MemoAttrs(script = MemoScript.RAISED))
        assertEquals(MemoParagraph.HEADING, MemoTyping.values(text, 3).paragraph)
        val chipEnd = text.string.indexOf("□ 칩") + "□ 칩".length
        assertNull(MemoTyping.values(text, chipEnd).todo)
        assertEquals(MemoScript.RAISED, MemoTyping.values(text, text.length).script)
        assertEquals("t1", MemoTyping.values(editable(), 3).table)
    }
}
