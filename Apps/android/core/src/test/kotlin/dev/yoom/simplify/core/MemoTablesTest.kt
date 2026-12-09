package dev.yoom.simplify.core

import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.Letters
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoLists
import dev.yoom.simplify.core.store.MemoTableEditing
import dev.yoom.simplify.core.store.MemoTableEditing.Action
import dev.yoom.simplify.core.store.MemoTableLayout
import dev.yoom.simplify.core.store.MemoTables
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.MemoTodoLines
import dev.yoom.simplify.core.store.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of MemoTablesTests.swift. */
class MemoTablesTest {
    companion object {
        fun applied(change: MemoLists.Change?, text: String): String? {
            if (change == null) return null
            val s = StringBuilder(text)
            for (e in change.edits) s.replace(e.range.start, e.range.end, e.text)
            return s.toString()
        }

        /** Every line of [text] from line [lines].first to last as rows, without their breaks. */
        fun rows(text: String, lines: IntRange): List<TextRange> {
            val found = mutableListOf<TextRange>()
            var location = 0
            var index = 0
            while (location <= text.length) {
                val line = Letters.lineRange(text, location)
                if (index in lines) found += MemoLists.lineContent(line, text)
                index++
                if (line.end == location || line.end >= text.length) break
                location = line.end
            }
            return found
        }
    }

    private fun offset(of: String, text: String) = text.indexOf(of)

    private val cost = "비용\n항목\t금액\t메모\n디자인\t1,200,000\t시안 2종\n개발\t3,400,000\t4주\n끝"

    @Test fun cellsAreSplitByTabs() {
        assertEquals(listOf("항목", "금액", "메모"), MemoTables.cells("항목\t금액\t메모"))
        assertEquals(listOf("", ""), MemoTables.cells("\t"))
        val string = "가\t\t나"
        assertEquals(listOf(TextRange.of(0, 1), TextRange.of(2, 0), TextRange.of(3, 1)), MemoTables.cellRanges(TextRange(0, string.length), string))
    }

    @Test fun numbersStandRight() {
        for (cell in listOf("1,200,000", "3.5", "-12", "12%", "₩4,600", " 7 ")) assertTrue(MemoTables.isNumber(cell), cell)
        for (cell in listOf("", "4주", "시안 2종", "1.2.", "v2", "--")) assertTrue(!MemoTables.isNumber(cell), cell)
    }

    @Test fun caretCell() {
        val table = rows(cost, 1..3)
        assertEquals(3, MemoTables.columnCount(table, cost))
        assertEquals(MemoTables.Cell(1, 1), MemoTables.cell(offset("1,200", cost) + 2, table, cost))
        assertEquals(MemoTables.Cell(0, 0), MemoTables.cell(offset("항목", cost), table, cost))
        assertNull(MemoTables.cell(offset("끝", cost), table, cost))
    }

    @Test fun tabGoesToTheNextCellAndMakesARowAtTheEnd() {
        val table = rows(cost, 1..3)
        val next = assertNotNull(MemoTables.tab(cost, table, offset("디자인", cost), backward = false))
        assertTrue(next.edits.isEmpty())
        assertEquals(offset("\t시안", cost), next.selection.start)
        val wrap = assertNotNull(MemoTables.tab(cost, table, offset("\n디자인", cost), backward = false))
        assertEquals(offset("\t1,200", cost), wrap.selection.start)
        val last = assertNotNull(MemoTables.tab(cost, table, offset("\n끝", cost), backward = false))
        val made = assertNotNull(applied(last, cost))
        assertEquals("비용\n항목\t금액\t메모\n디자인\t1,200,000\t시안 2종\n개발\t3,400,000\t4주\n\t\t\n끝", made)
        assertEquals(offset("\t\t\n끝", made), last.selection.start)
    }

    @Test fun shiftTabGoesBackAndStaysAtTheFirstCell() {
        val table = rows(cost, 1..3)
        val back = assertNotNull(MemoTables.tab(cost, table, offset("디자인", cost), backward = true))
        assertEquals(offset("\n디자인", cost), back.selection.start)
        val first = assertNotNull(MemoTables.tab(cost, table, offset("항목", cost) + 1, backward = true))
        assertTrue(first.edits.isEmpty() && first.selection.start == offset("항목", cost) + 1)
    }

    @Test fun shortRowsAreFilledOut() {
        val text = "가\t나\t다\n라"
        val change = assertNotNull(MemoTables.tab(text, rows(text, 0..1), text.length, backward = false))
        assertEquals("가\t나\t다\n라\t", applied(change, text))
        assertEquals(text.length + 1, change.selection.start)
    }

    @Test fun returnGoesDownAndLeavesAtTheLastRow() {
        val table = rows(cost, 1..3)
        val down = assertNotNull(MemoTables.returnKey(cost, table, offset("\t금액", cost) + 3))
        assertTrue(down.edits.isEmpty() && down.selection.start == offset("\t시안", cost))
        val out = assertNotNull(MemoTables.returnKey(cost, table, offset("4주", cost)))
        val made = assertNotNull(applied(out, cost))
        assertTrue(made.endsWith("4주\n\n끝"))
        assertEquals(offset("\n\n끝", made) + 1, out.selection.start)
        val spaced = "가\t나\n\n끝"
        val onto = assertNotNull(MemoTables.returnKey(spaced, rows(spaced, 0..0), 1))
        assertTrue(onto.edits.isEmpty() && onto.selection.start == 4)
    }

    @Test fun deleteNeverTakesTheTableApart() {
        val table = rows(cost, 1..3)
        val cellFront = offset("금액", cost)
        val stay = assertNotNull(MemoTables.deleteBackward(cost, table, null, cellFront))
        assertTrue(stay.edits.isEmpty() && stay.selection.start == cellFront)
        assertEquals(true, MemoTables.deleteBackward(cost, table, null, offset("디자인", cost))?.edits?.isEmpty())
        assertNull(MemoTables.deleteBackward(cost, table, null, cellFront + 1))
        val under = assertNotNull(MemoTables.deleteBackward(cost, null, table, offset("끝", cost)))
        assertTrue(under.edits.isEmpty() && under.selection.start == offset("\n끝", cost))
        val spaced = "가\t나\n\n끝"
        assertNull(MemoTables.deleteBackward(spaced, null, rows(spaced, 0..0), 4))
    }

    @Test fun forwardDeleteNeverJoinsCells() {
        val table = rows(cost, 1..3)
        assertEquals(true, MemoTables.deleteForward(cost, table, offset("\t금액", cost))?.edits?.isEmpty())
        assertEquals(true, MemoTables.deleteForward(cost, table, offset("\n디자인", cost))?.edits?.isEmpty())
        assertNull(MemoTables.deleteForward(cost, table, offset("금액", cost)))
    }

    @Test fun rowsGoInAboveAndBelow() {
        val table = rows(cost, 1..3)
        val below = assertNotNull(MemoTables.insertRow(table, 1, below = true, text = cost))
        val madeBelow = assertNotNull(applied(below, cost))
        assertEquals("비용\n항목\t금액\t메모\n디자인\t1,200,000\t시안 2종\n\t\t\n개발\t3,400,000\t4주\n끝", madeBelow)
        assertEquals(offset("\t\t\n개발", madeBelow), below.selection.start)
        val above = assertNotNull(MemoTables.insertRow(table, 0, below = false, text = cost))
        assertEquals("비용\n\t\t\n항목\t금액\t메모\n디자인\t1,200,000\t시안 2종\n개발\t3,400,000\t4주\n끝", applied(above, cost))
        assertEquals(3, above.selection.start)
    }

    @Test fun columnsGoInLeftAndRight() {
        val table = rows(cost, 1..3)
        val right = assertNotNull(MemoTables.insertColumn(table, 1, right = true, caretRow = 2, text = cost))
        val madeRight = assertNotNull(applied(right, cost))
        assertEquals("비용\n항목\t금액\t\t메모\n디자인\t1,200,000\t\t시안 2종\n개발\t3,400,000\t\t4주\n끝", madeRight)
        assertEquals(offset("3,400,000\t", madeRight) + 10, right.selection.start)
        val left = assertNotNull(MemoTables.insertColumn(table, 0, right = false, caretRow = 1, text = cost))
        val madeLeft = assertNotNull(applied(left, cost))
        assertEquals("비용\n\t항목\t금액\t메모\n\t디자인\t1,200,000\t시안 2종\n\t개발\t3,400,000\t4주\n끝", madeLeft)
        assertEquals(offset("\t디자인", madeLeft), left.selection.start)
        val short = "가\t나\t다\n라"
        val filled = assertNotNull(MemoTables.insertColumn(rows(short, 0..1), 2, right = false, caretRow = 1, text = short))
        assertEquals("가\t나\t\t다\n라\t\t\t", applied(filled, short))
    }

    @Test fun rowsAndColumnsComeOut() {
        val table = rows(cost, 1..3)
        assertEquals("비용\n항목\t금액\t메모\n개발\t3,400,000\t4주\n끝", applied(MemoTables.deleteRow(table, 1, cost), cost))
        assertEquals("비용\n항목\t금액\t메모\n디자인\t1,200,000\t시안 2종\n끝", applied(MemoTables.deleteRow(table, 2, cost), cost))
        val column = assertNotNull(MemoTables.deleteColumn(table, 1, 2, cost))
        val made = assertNotNull(applied(column, cost))
        assertEquals("비용\n항목\t메모\n디자인\t시안 2종\n개발\t4주\n끝", made)
        assertEquals(offset("\t4주", made), column.selection.start)
        assertEquals("비용\n금액\t메모\n1,200,000\t시안 2종\n3,400,000\t4주\n끝", applied(MemoTables.deleteColumn(table, 0, 0, cost), cost))
        val thin = "가\t나\t다\n\t"
        assertEquals("나\t다\n\t", applied(MemoTables.deleteColumn(rows(thin, 0..1), 0, 1, thin), thin))
        val two = "가\t나\n다\t라"
        assertNull(MemoTables.deleteColumn(rows(two, 0..1), 0, 0, two))
        val one = "위\n가\t나\n아래"
        assertEquals("위\n아래", applied(MemoTables.deleteRow(rows(one, 1..1), 0, one), one))
    }

    @Test fun wholeTablesComeOut() {
        assertEquals("비용\n끝", applied(MemoTables.deleteTable(rows(cost, 1..3), cost), cost))
        val atEnd = "위\n가\t나\n다\t라"
        assertEquals("위", applied(MemoTables.deleteTable(rows(atEnd, 1..2), atEnd), atEnd))
    }

    @Test fun newTablesAreTwoByTwo() {
        val empty = MemoTables.newTable("위\n\n아래", 2)
        assertEquals("위\n\t\n\t\n아래", applied(empty, "위\n\n아래"))
        assertEquals(2, empty.selection.start)
        val after = MemoTables.newTable("위에 글", 2)
        assertEquals("위에 글\n\t\n\t", applied(after, "위에 글"))
        assertEquals(5, after.selection.start)
    }

    @Test fun theTableMenuMakesTheSameLettersInTheMemo() {
        val row = MemoAttrs(table = "t1")
        fun memo() = AttributedText("비용\n") + AttributedText("항목\t금액\t메모", row) + AttributedText("\n") +
            AttributedText("디자인\t1,200,000\t시안 2종", row) + AttributedText("\n") + AttributedText("개발\t3,400,000\t4주", row) + AttributedText("\n끝")
        val caret = offset("1,200,000", cost)
        val table = rows(cost, 1..3)
        val cases = listOf(
            Action.ROW_ABOVE to MemoTables.insertRow(table, 1, below = false, text = cost),
            Action.ROW_BELOW to MemoTables.insertRow(table, 1, below = true, text = cost),
            Action.COLUMN_LEFT to MemoTables.insertColumn(table, 1, right = false, caretRow = 1, text = cost),
            Action.COLUMN_RIGHT to MemoTables.insertColumn(table, 1, right = true, caretRow = 1, text = cost),
            Action.DELETE_ROW to MemoTables.deleteRow(table, 1, cost),
            Action.DELETE_COLUMN to MemoTables.deleteColumn(table, 1, 1, cost),
            Action.DELETE_TABLE to MemoTables.deleteTable(table, cost),
        )
        for ((action, expected) in cases) {
            val text = memo()
            val change = assertNotNull(expected)
            val after = MemoTableEditing.perform(action, text, TextRange(caret, caret))
            assertEquals(applied(change, cost), text.string, "$action")
            assertEquals(change.selection, after, "$action")
            for (line in MemoTodoLines.lines(text)) {
                if (line.isEmpty) continue
                val words = text.substring(line)
                val marks = text.runs(line) { it.table }.map { it.first }.toSet()
                assertEquals(if (words == "비용" || words == "끝") setOf<String?>(null) else setOf<String?>("t1"), marks, "$action $words")
            }
            assertTrue(text.string.indices.none { Letters.isNewline(text.string[it].code) && text.attributesAt(it).table != null })
        }
        val plain = AttributedText("위에 글")
        val made = MemoTableEditing.perform(Action.INSERT, plain, TextRange(2, 2))
        assertTrue(plain.string == "위에 글\n\t\n\t" && made?.start == 5)
        assertEquals(2, MemoTableLayout.table(plain, 5)?.rows?.size)
        val inTable = memo()
        assertTrue(MemoTableEditing.perform(Action.INSERT, inTable, TextRange(caret, caret)) == null && inTable == memo())
        assertNull(MemoTableEditing.perform(Action.ROW_BELOW, plain, TextRange(1, 1)))
    }

    @Test fun tableRowsAreStoredUnderTl() {
        val row = MemoAttrs(table = "a1b2")
        val text = AttributedText("비용\n") + AttributedText("항목\t금액", row) + AttributedText("\n") +
            AttributedText("개발\t3,400,000", row) + AttributedText("\n끝")
        val data = MemoText.encode(text)!!
        val json = data.toString(Charsets.UTF_8)
        assertTrue(json.contains(""""tl":"a1b2""""))
        assertTrue(json.contains(""""v":2"""))
        assertTrue(!json.contains("\"tb\""))
        assertEquals(text, MemoText.decode(data))
        assertEquals(text, MemoText.decodeIfReadable(data))
    }

    @Test fun aTableMarkStaysOffLineBreaks() {
        val text = MemoText.decode("""{"v":2,"runs":[{"t":"가\t나\n다\t라","tl":"t"},{"t":"\n끝"}]}""".toByteArray())
        val breaks = text.string.indices.filter { text.string[it] == '\n' }
        assertEquals(2, breaks.size)
        for (index in breaks) assertNull(text.attributesAt(index).table)
        assertEquals("t", text.runs.first().attributes.table)
        val bad = MemoText.decode("""{"v":2,"runs":[{"t":"가\t나","tl":3}]}""".toByteArray())
        assertTrue(bad.string == "가\t나" && bad.runs.first().attributes.table == null)
    }
}
