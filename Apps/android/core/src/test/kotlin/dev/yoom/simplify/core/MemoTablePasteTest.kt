package dev.yoom.simplify.core

import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoTablePaste
import dev.yoom.simplify.core.store.MemoTablePaste.Cell
import dev.yoom.simplify.core.store.MemoTablePaste.Piece
import dev.yoom.simplify.core.store.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of MemoTablePasteTests.swift. Skipped: theClipboardHTMLHasTheTableAndNoName (NotesHTML, Apple Notes only). */
class MemoTablePasteTest {
    private fun texts(rows: List<List<Cell>>) = rows.map { row -> row.map { it.text } }
    private fun tableOf(piece: Piece?) = (piece as? Piece.Table)?.rows ?: error("no table")

    @Test fun aMarkdownTableBecomesATable() {
        val pieces = assertNotNull(MemoTablePaste.markdownPieces("위 글\n| 항목 | 값 |\n|:---|---:|\n| 사과 | 1,200 |\n| 배 \\| 감 | 800 |\n아래 글"))
        assertEquals(3, pieces.size)
        assertEquals(Piece.Lines("위 글"), pieces[0])
        assertEquals(listOf(listOf("항목", "값"), listOf("사과", "1,200"), listOf("배 | 감", "800")), texts(tableOf(pieces[1])))
        assertEquals(Piece.Lines("아래 글"), pieces[2])
    }

    @Test fun anHTMLTableIsReadByRowAndCell() {
        val html = "<html><head><style>td { color: red; }</style></head><body><meta charset=\"utf-8\"><table><tr><th>항목</th><th>값</th></tr>\n" +
            "<tr><td><b>사과</b> &amp; 배</td><td>1,200<br>원</td></tr><tr><td>감</td></tr></table>&nbsp;</body></html>"
        val rows = assertNotNull(MemoTablePaste.htmlTable(html))
        assertEquals(listOf(listOf("항목", "값"), listOf("사과 & 배", "1,200 원"), listOf("감", "")), texts(rows))
        assertNull(MemoTablePaste.htmlTable("<p>표 없음</p>"))
        assertNull(MemoTablePaste.htmlTable("<p>위 글</p><table><tr><td>a</td><td>b</td></tr></table>"))
        assertNull(MemoTablePaste.htmlTable("<table><tr><td>한 칸</td></tr></table>"))
    }

    @Test fun markdownWithoutOuterPipesAndRaggedRows() {
        val pieces = assertNotNull(MemoTablePaste.markdownPieces("a | b | c\n--- | --- | ---\n1 | 2\n**굵게** | *기울임* | ~~줄~~"))
        val rows = tableOf(pieces.first())
        assertEquals(listOf(listOf("a", "b", "c"), listOf("1", "2", ""), listOf("굵게", "기울임", "줄")), texts(rows))
        assertTrue(rows[2][0].bold && rows[2][1].italic && rows[2][2].strike)
    }

    @Test fun pipesWithoutADividerAreWords() {
        assertNull(MemoTablePaste.markdownPieces("a | b\nc | d"))
        assertNull(MemoTablePaste.markdownPieces("그냥 글"))
    }

    @Test fun notesTableTextIsAGrid() {
        val copied = """
            측정	결과
            단일 케이스 12개 × 3회 (14:1x)	화면 요청은 모두 1번이었습니다. 하지만 50초를 넘은 실행이 4/36회였고, "나이키 에어포스1"은 판매 페이지를 3회 모두 못 찾았습니다.
            상품명 10개 × 3회 × 3구조	평균 S4 14.9초, S2 17.0초, S1 21.5초. 50초 초과는 S1 1회입니다.
            URL·요청서 4개 × 3회 × 3구조	이번에는 50초 초과가 없었고 평균은 23~27초입니다.
            지금 코드와 main 시간 분석	시간의 80~95%가 XGEN입니다.
        """.trimIndent()
        val rows = assertNotNull(MemoTablePaste.tabGrid(copied))
        assertTrue(rows.size == 5 && rows.all { it.size == 2 })
        assertEquals(listOf("측정", "결과"), rows[0].map { it.text })
        assertTrue(rows[1][1].text.contains("\"나이키 에어포스1\""))
    }

    @Test fun memoLinesWithTabsAreNotAGrid() {
        assertNull(MemoTablePaste.tabGrid("• 하나\t둘\n• 셋\t넷"))
        assertNull(MemoTablePaste.tabGrid("11.02 08:30 회의\t메모\n11.02 09:00 점심\t식당"))
        assertNull(MemoTablePaste.tabGrid("\t안건\t하나\n\t결론\t둘"))
        assertNull(MemoTablePaste.tabGrid("a\tb\nc\td\te"))
        assertNull(MemoTablePaste.tabGrid("a\tb"))
        assertNull(MemoTablePaste.tabGrid("a\nb"))
    }

    @Test fun tidyingDropsEmptyEdgesAndJoinsLines() {
        fun cell(s: String) = Cell(s)
        val rows = assertNotNull(MemoTablePaste.tidy(listOf(
            listOf(cell(""), cell(""), cell(""), cell("")),
            listOf(cell(""), cell("이름"), cell(""), cell("")),
            listOf(cell(""), cell("둘째\n줄"), cell(""), cell("값")),
            listOf(cell(""), cell(""), cell(""), cell("")),
        )))
        assertEquals(listOf(listOf("이름", "", ""), listOf("둘째 줄", "", "값")), texts(rows))
        assertNull(MemoTablePaste.tidy(listOf(listOf(cell("하나")), listOf(cell("둘")))))
    }

    @Test fun memoTextMarksEachTableUnderItsOwnID() {
        val ids = listOf("t1", "t2").iterator()
        val text = MemoTablePaste.memoText(listOf(
            Piece.Lines("위"), Piece.Table(listOf(listOf(Cell("a"), Cell("b")), listOf(Cell("c"), Cell("d", bold = true)))),
            Piece.Table(listOf(listOf(Cell("x"), Cell("y")))),
        )) { ids.next() }
        assertEquals("위\na\tb\nc\td\nx\ty", text.string)
        assertTrue(text.runs.any { text.substring(it.range) == "\n" && it.attributes.table == null })
        assertTrue(text.runs.any { it.attributes.bold && text.substring(it.range) == "d" })
        assertEquals(setOf("t1", "t2"), text.runs.mapNotNull { it.attributes.table }.toSet())
    }

    @Test fun aMemoPieceComesBackUnderNewTableIDs() {
        val original = MemoTablePaste.table(listOf(listOf(Cell("a"), Cell("b", bold = true))), "old") + AttributedText("\n뒤")
        val data = assertNotNull(MemoTablePaste.clip(original))
        val back = assertNotNull(MemoTablePaste.unclip(data) { "new" })
        assertEquals("a\tb\n뒤", back.string)
        assertEquals(setOf("new"), back.runs.mapNotNull { it.attributes.table }.toSet())
        assertTrue(back.runs.any { it.attributes.bold })
    }

    @Test fun onlyRowsAreATableNotWordsInACell() {
        val row = MemoTablePaste.table(listOf(listOf(Cell("사과"), Cell("3"))), "t")
        assertTrue(MemoTablePaste.holdsTable(row))
        assertTrue(!MemoTablePaste.holdsTable(row[TextRange(0, 2)]))
        assertTrue(!MemoTablePaste.holdsTable(AttributedText("a\tb")))
    }

    @Test fun marksInsideACellStayLetters() {
        val pieces = assertNotNull(MemoTablePaste.markdownPieces("| a | b |\n|---|---|\n| **x** 와 **y** | `c` |"))
        val rows = tableOf(pieces.first())
        assertTrue(rows[1][0].text == "**x** 와 **y**" && !rows[1][0].bold)
    }

    @Test fun renewingGivesEachTableItsOwnNewID() {
        val text = MemoTablePaste.table(listOf(listOf(Cell("a"), Cell("b"))), "one") + AttributedText("\n") +
            MemoTablePaste.table(listOf(listOf(Cell("c"), Cell("d"))), "two")
        val made = listOf("n1", "n2").iterator()
        val renewed = MemoTablePaste.renewingTables(text) { made.next() }
        assertEquals(setOf("n1", "n2"), renewed.runs.mapNotNull { it.attributes.table }.toSet())
        assertEquals(text.string, renewed.string)
    }

    @Test fun largeTablesAreNoticed() {
        val row = (0 until 21).map { Cell("$it") }
        assertTrue(MemoTablePaste.isLarge(listOf(Piece.Table(listOf(row)))))
        assertTrue(!MemoTablePaste.isLarge(listOf(Piece.Table(listOf(row.take(3))))))
    }
}
