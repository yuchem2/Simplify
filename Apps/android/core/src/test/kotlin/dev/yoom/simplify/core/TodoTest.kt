package dev.yoom.simplify.core

import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoChips
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.MemoTodo
import dev.yoom.simplify.core.store.MemoTodoLines
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.core.store.TextRange
import dev.yoom.simplify.core.store.swiftString
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of TodoTests.swift, its memo and period cases. Skipped (SwiftData store):
 * versionOneFileOpensAsVersionTwo, oneTickShowsEverywhereItIsLinked, renameAndLabelChangeTheOneTodo,
 * passingMovesTheHomeOrTheLink, remainingCountsUnfinishedPerPeriod, monthTallyCountsDaysWeeksAndMonthOnce,
 * importListAndSearch; movingARowSlotsItBetweenItsNeighbours keeps only its `Todos.order` lines.
 */
class TodoTest {
    private val cal = PeriodTest.calendar()

    @Test fun movingARowSlotsItBetweenItsNeighbours() {
        assertEquals(1.0, Todos.order(null, null))
        assertEquals(0.0, Todos.order(null, 1.0))
        assertEquals(1.5, Todos.order(1.0, 2.0))
    }

    @Test fun todoLinesAreFound() {
        val text = AttributedText("오늘 할 것\n[ ] 필라테스 회원권 연장 문의\n- [ ] 우유\nTODO: 세금계산서 발행\ntodo:  \n[x] 끝난 일\n그냥 메모\n")
        text.append(MemoChips.chip(UUID.randomUUID(), "이미 칩", false))
        val found = MemoTodoLines.find(text)
        assertEquals(listOf("필라테스 회원권 연장 문의", "우유", "세금계산서 발행"), found.map { it.title })
        assertEquals(listOf(1, 2, 3), found.map { it.line })
        assertEquals("피드백 반영안 정리", MemoTodoLines.title("– 피드백 반영안 정리 "))
        assertEquals("보고", MemoTodoLines.title("TODO: 보고"))
    }

    @Test fun lineBecomesAChipThatSurvivesSaving() {
        val id = UUID.randomUUID()
        val text = AttributedText("디자인 리뷰\n  [ ] 피드백 반영안\n끝")
        MemoTodoLines.replaceLine(1, text, MemoChips.chip(id, "피드백 반영안", false))
        assertEquals("디자인 리뷰\n  □ 피드백 반영안\n끝", text.string)
        val back = MemoText.decode(MemoText.encode(text))
        assertEquals(text, back)
        assertEquals(MemoTodo(id, false), MemoChips.chips(back).first().todo)
        val json = MemoText.encode(back)!!.toString(Charsets.UTF_8)
        assertTrue(json.contains("\"td\":\"${id.swiftString}\""))
        assertTrue(json.contains("\"tb\":true"), "the box letter keeps its own mark")
        assertTrue(back.attributesAt(back.string.indexOf("□")).todoBox)
    }

    @Test fun tickingKeepsAChipsFormatting() {
        val id = UUID.randomUUID()
        val text = MemoChips.chip(id, "숙소", false)
        text.update(TextRange(0, text.length)) { it.copy(highlight = Palette.YELLOW) }
        val ticked = assertNotNull(MemoChips.refreshed(text) { MemoChips.Current("숙소", true) })
        assertEquals("☑ 숙소", ticked.string)
        assertTrue(ticked.runs { it.highlight }.all { it.first == Palette.YELLOW })
        assertEquals(listOf(MemoTodo(id, true)), MemoChips.chips(ticked).map { it.todo })
        assertTrue(ticked.attributesAt(0).todoBox)
    }

    @Test fun boxMarkCopiedOverAChipIsAStray() {
        val text = MemoChips.chip(UUID.randomUUID(), "숙소", false)
        text.update(TextRange(0, text.length)) { it.copy(todoBox = true) }
        assertEquals(" 숙소", text[MemoChips.strayBoxMarks(text)].string)
        assertTrue(MemoChips.strayBoxMarks(MemoChips.chip(UUID.randomUUID(), "숙소", false)).isEmpty)
    }

    @Test fun chipsSavedWithoutABoxMarkAreRedrawn() {
        val id = UUID.randomUUID()
        val old = AttributedText("□ 숙소", MemoAttrs(todo = MemoTodo(id, false)))
        val fresh = assertNotNull(MemoChips.refreshed(old) { MemoChips.Current("숙소", false) })
        assertTrue(fresh.attributesAt(0).todoBox)
        val broken = fresh.copy()
        broken.update(TextRange(0, broken.length)) { it.copy(todo = null) }
        assertTrue(!MemoChips.strays(broken) { "숙소" }.isEmpty)
    }

    @Test fun chipsFollowTheirTodo() {
        val kept = UUID.randomUUID()
        val gone = UUID.randomUUID()
        val text = AttributedText("앞 ")
        text.append(MemoChips.chip(kept, "옛 제목", false))
        text.append(AttributedText("\n"))
        text.append(MemoChips.chip(gone, "지운 일", false))
        val fresh = assertNotNull(MemoChips.refreshed(text) { if (it == kept) MemoChips.Current("새 제목", true) else null })
        assertEquals("앞 ☑ 새 제목\n□ 지운 일", fresh.string)
        assertEquals(listOf(MemoTodo(kept, true)), MemoChips.chips(fresh).map { it.todo })
        assertNull(MemoChips.refreshed(fresh) { MemoChips.Current("새 제목", true) })
    }

    @Test fun lettersTypedNextToAChipAreStrays() {
        val id = UUID.randomUUID()
        val chipAttributes = MemoAttrs(todo = MemoTodo(id, false))
        val text = MemoChips.chip(id, "숙소", false) + AttributedText(" 확인", chipAttributes)
        assertEquals(" 확인", text[MemoChips.strays(text) { "숙소" }].string)
        val broken = AttributedText("□ 숙", chipAttributes)
        assertEquals("□ 숙", broken[MemoChips.strays(broken) { "숙소" }].string)
        val chip = MemoChips.chip(id, "숙소", false)
        assertEquals(id, MemoChips.chipWithBoxAt(1, chip)?.todo?.id)
        assertNull(MemoChips.chipWithBoxAt(0, chip))
    }

    @Test fun periodsComeBackFromTheirKeys() {
        for (scope in PeriodScope.entries) {
            for (date in listOf(PeriodTest.date(2026, 1, 1), PeriodTest.date(2026, 11, 2), PeriodTest.date(2026, 12, 31))) {
                val period = Period(date, scope, cal)
                assertEquals(period, Period.of(period.key, scope, cal))
            }
        }
        assertNull(Period.of("2026-13", PeriodScope.MONTH, cal))
        assertNull(Period.of("nonsense", PeriodScope.DAY, cal))
    }

    /** A chip whose letters are decomposed Hangul still matches its ToDo, as Swift's `==` treats them the same. */
    @Test fun decomposedHangulIsTheSameChip() {
        val id = UUID.randomUUID()
        val decomposed = java.text.Normalizer.normalize("□ 숙소", java.text.Normalizer.Form.NFD)
        val chip = AttributedText(decomposed, MemoAttrs(todo = MemoTodo(id, false)))
        assertTrue(MemoChips.strays(chip) { "숙소" }.isEmpty)
    }
}
