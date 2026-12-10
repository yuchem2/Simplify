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
import dev.yoom.simplify.core.store.MemoryDiaryStore
import dev.yoom.simplify.core.store.PeriodRef
import dev.yoom.simplify.core.store.TextRange
import dev.yoom.simplify.core.store.swiftString
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of TodoTests.swift, the store cases over [MemoryDiaryStore]. Skipped: versionOneFileOpensAsVersionTwo
 * (SwiftData migration, Android has no older store).
 */
class TodoTest {
    private val cal = PeriodTest.calendar()
    private val store = MemoryDiaryStore()

    private fun day(d: Int, month: Int = 11) = Period(PeriodTest.date(2026, month, d), PeriodScope.DAY, cal)

    @Test fun oneTickShowsEverywhereItIsLinked() {
        val week = Period(day(2).start, PeriodScope.WEEK, cal)
        val todo = Todos.add("워크숍 숙소 확인", week, store = store)!!
        assertTrue(Todos.link(todo.id, day(2), store))
        assertTrue(!Todos.link(todo.id, day(2), store), "a second link to the same day adds nothing")
        assertTrue(!Todos.link(todo.id, week, store), "its own period is not linked again")

        val linked = Todos.entries(day(2), store).first()
        assertTrue(linked.isLink)
        assertEquals(listOf(PeriodRef(week)), linked.elsewhere)
        Todos.setDone(linked.todoID, true, store)
        assertEquals(true, Todos.entries(week, store).first().isDone)
        assertEquals(listOf(PeriodRef(day(2))), Todos.entries(week, store).first().elsewhere)

        // ⌫ on the link only leaves that day.
        Todos.remove(linked, store)
        assertTrue(Todos.entries(day(2), store).isEmpty())
        assertEquals(1, Todos.entries(week, store).size)

        // ⌫ on its own row deletes it and its links.
        Todos.link(todo.id, day(3), store)
        Todos.remove(Todos.entries(week, store).first(), store)
        assertTrue(Todos.entries(day(3), store).isEmpty())
        assertTrue(store.links().isEmpty())
    }

    @Test fun renameAndLabelChangeTheOneTodo() {
        val todo = Todos.add("분기 리포트", day(2), store = store)!!
        Todos.link(todo.id, day(5), store)
        Todos.rename(todo.id, "  분기 리포트 초안  ", store)
        Todos.rename(todo.id, "   ", store)
        Todos.setLabel(todo.id, Palette.RED, store)
        val row = Todos.entries(day(5), store).first()
        assertEquals("분기 리포트 초안", row.title)
        assertEquals(Palette.RED, row.label)
        assertNull(Todos.add("  ", day(2), store = store))
    }

    // 넘기기

    @Test fun passingMovesTheHomeOrTheLink() {
        val month = Period(day(2).start, PeriodScope.MONTH, cal)
        val todo = Todos.add("견적서 회신", day(2), store = store)!!
        Todos.add("이미 있는 일", day(3), store = store)

        Todos.pass(Todos.entries(day(2), store).first(), day(3), store)
        assertTrue(Todos.entries(day(2), store).isEmpty())
        assertEquals(listOf("이미 있는 일", "견적서 회신"), Todos.entries(day(3), store).map { it.title }, "lands at the end")
        assertEquals(day(3).key, Todos.item(todo.id, store)?.periodKey)

        // A link moves on its own; the home stays.
        Todos.link(todo.id, month, store)
        val link = Todos.entries(month, store).first()
        Todos.pass(link, day(4), store)
        assertTrue(Todos.entries(month, store).isEmpty())
        assertEquals(true, Todos.entries(day(4), store).first().isLink)
        assertEquals(day(3).key, Todos.item(todo.id, store)?.periodKey)

        // Passing the home where a link already is: the link gives way, nothing doubles.
        Todos.pass(Todos.entries(day(3), store).last(), day(4), store)
        val there = Todos.entries(day(4), store)
        assertEquals(1, there.size)
        assertEquals(false, there.first().isLink)
        assertTrue(store.links().isEmpty())

        // A link passed to the period it already sits in stays.
        val week = Period(day(4).start, PeriodScope.WEEK, cal)
        Todos.link(todo.id, week, store)
        Todos.pass(Todos.entries(week, store).first(), week, store)
        assertEquals(true, Todos.entries(week, store).first().isLink)
    }

    // Order

    @Test fun movingARowSlotsItBetweenItsNeighbours() {
        for (title in listOf("가", "나", "다", "라")) Todos.add(title, day(2), store = store)
        var rows = Todos.entries(day(2), store)
        Todos.move(rows[3], 1, day(2), store)
        rows = Todos.entries(day(2), store)
        assertEquals(listOf("가", "라", "나", "다"), rows.map { it.title })
        assertEquals(1.5, rows[1].order)
        Todos.move(rows[0], 4, day(2), store)
        assertEquals(listOf("라", "나", "다", "가"), Todos.entries(day(2), store).map { it.title })
        // Links share the order space with the day's own rows.
        val other = Todos.add("이은 일", day(9), store = store)!!
        Todos.link(other.id, day(2), store)
        rows = Todos.entries(day(2), store)
        Todos.move(rows[4], 0, day(2), store)
        assertEquals("이은 일", Todos.entries(day(2), store).first().title)
        assertEquals(1.0, Todos.order(null, null))
        assertEquals(0.0, Todos.order(null, 1.0))
    }

    // Counts

    @Test fun remainingCountsUnfinishedPerPeriod() {
        val week = Period(day(2).start, PeriodScope.WEEK, cal)
        val a = Todos.add("가", day(2), store = store)!!
        Todos.add("나", day(2), store = store)
        val c = Todos.add("다", week, store = store)!!
        Todos.link(c.id, day(2), store)
        Todos.setDone(a.id, true, store)
        val counts = Todos.remaining(store)
        assertEquals(2, counts[day(2).key])
        assertEquals(1, counts[week.key])
        assertNull(counts[day(3).key])
    }

    @Test fun monthTallyCountsDaysWeeksAndMonthOnce() {
        val november = Period(day(2).start, PeriodScope.MONTH, cal)
        val first = Todos.add("월간", november, store = store)!!
        Todos.link(first.id, day(2), store)
        Todos.add("주간", Period(day(2).start, PeriodScope.WEEK, cal), store = store)
        val done = Todos.add("하루", day(20), store = store)!!
        Todos.setDone(done.id, true, store)
        // 2026-11-29 (Sunday) starts a week named after November; 10-25 starts one named after October.
        Todos.add("10월 주", Period(day(31, month = 10).start, PeriodScope.WEEK, cal), store = store)
        Todos.add("다른 달", day(1, month = 12), store = store)
        assertEquals(1 to 3, Todos.tally(november, store))
    }

    @Test fun importListAndSearch() {
        Todos.add("여기 있는 일", day(2), store = store)
        Todos.add("워크숍 숙소 확인", day(1), store = store)
        val done = Todos.add("워크숍 명단 회신", day(1), store = store)!!
        Todos.setDone(done.id, true, store)
        assertEquals(listOf("워크숍 숙소 확인"), Todos.open(day(2), store).map { it.title })
        assertEquals(listOf("워크숍 숙소 확인", "워크숍 명단 회신"), Todos.search("워크숍", store = store).map { it.title })
        assertTrue(Todos.search("", store = store).first().id != done.id)
        // Kotlin only: case and accents do not matter, and a part of a syllable is no match.
        Todos.add("Café Plan", day(1), store = store)
        assertEquals(listOf("Café Plan"), Todos.search("cafe", store = store).map { it.title })
        assertTrue(Todos.search("쇼", store = store).isEmpty())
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
