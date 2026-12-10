package dev.yoom.simplify.core

import dev.yoom.simplify.core.mobile.TodoNames
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoChips
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.MemoryDiaryStore
import dev.yoom.simplify.core.store.TodoImport
import dev.yoom.simplify.core.store.Todos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TodoNames (MemoFormatCheck's place-name checks) and 가져오기's memo lines ([TodoImport.bring]). */
class TodoNamesTest {
    private val cal = PeriodTest.calendar()
    private val now = PeriodTest.date(2026, 12, 7)

    @Test fun namesSayTodayThisWeekThisMonth() {
        val today = Period(now, PeriodScope.DAY, cal)
        val week = Period(now, PeriodScope.WEEK, cal)
        val month = Period(now, PeriodScope.MONTH, cal)
        assertEquals("12월 7일 · 오늘", TodoNames.long(today, now))
        assertEquals("12/7 오늘", TodoNames.short(today, now))
        assertEquals(week.title + " · 이번 주", TodoNames.long(week, now))
        assertEquals("2026년 12월 · 이번 달", TodoNames.long(month, now))
        val lastYear = Period(PeriodTest.date(2025, 12, 7), PeriodScope.DAY, cal)
        assertEquals("12월 7일", TodoNames.long(lastYear, now))
        assertEquals("12/7", TodoNames.short(lastYear, now))
        assertEquals("12월", TodoNames.short(month, now))
        assertEquals("12.7", TodoNames.menuDetail(today))
    }

    @Test fun passTargetsLeaveOutTheRowsOwnPeriod() {
        val day = Period(now, PeriodScope.DAY, cal)
        val names = TodoNames.passTargets(day).map { group -> group.map { it.name } }
        assertEquals(listOf(listOf("내일", "다음 주", "다음 달"), listOf("이번 주로", "이번 달로")), names)
        val targets = TodoNames.passTargets(day).flatten().map { it.period.key }
        assertEquals(listOf("2026-12-08", "2026-W51", "2027-01", "2026-W50", "2026-12"), targets)
        assertEquals(listOf(listOf("다음 주", "다음 달"), listOf("이번 달로")),
            TodoNames.passTargets(Period(now, PeriodScope.WEEK, cal)).map { g -> g.map { it.name } })
        assertEquals(listOf("2027-01"), TodoNames.passTargets(Period(now, PeriodScope.MONTH, cal)).flatten().map { it.period.key })
    }

    @Test fun groupTitlesNameTheCurrentPeriods() {
        assertEquals("오늘", TodoNames.groupTitle(now, PeriodScope.DAY, now, cal))
        assertEquals("이번 주 · 12.6 – 12.12", TodoNames.groupTitle(now, PeriodScope.WEEK, now, cal))
        assertEquals("이번 달 · 12월", TodoNames.groupTitle(now, PeriodScope.MONTH, now, cal))
        val later = PeriodTest.date(2027, 1, 20)
        assertEquals("1월 20일", TodoNames.groupTitle(later, PeriodScope.DAY, now, cal))
        assertEquals("1월", TodoNames.groupTitle(later, PeriodScope.MONTH, now, cal))
    }

    @Test fun aLineChangedSinceListingIsLeftAlone() {
        val store = MemoryDiaryStore()
        val memo = Period(now, PeriodScope.DAY, cal)
        val note = Memos.saveFirst(AttributedText("[ ] 우유\n[ ] 빵"), memo, store)!!
        val lines = Memos.todoLines(cal, store)
        // Another device wrote a line above them before 잇기.
        Memos.save(AttributedText("새 줄\n[ ] 우유\n[ ] 빵"), note.id, store)
        assertEquals(emptySet(), TodoImport.bring(lines.take(1), Period(now, PeriodScope.WEEK, cal), store))
        assertEquals("새 줄\n[ ] 우유\n[ ] 빵", MemoText.decode(store.note(note.id)!!.body).string)
        assertTrue(Todos.entries(Period(now, PeriodScope.WEEK, cal), store).isEmpty())
    }

    @Test fun broughtLinesBecomeToDosAndChips() {
        val store = MemoryDiaryStore()
        val memo = Period(now, PeriodScope.DAY, cal)
        val note = Memos.saveFirst(AttributedText("장보기\n[ ] 우유\n  - [ ] 빵\nTODO: 세탁"), memo, store)!!
        val lines = Memos.todoLines(cal, store)
        assertEquals(listOf("우유", "빵", "세탁"), lines.map { it.line.title })
        val week = Period(now, PeriodScope.WEEK, cal)
        assertEquals(setOf(note.id), TodoImport.bring(lines.take(2), week, store))
        val made = Todos.entries(week, store)
        assertEquals(listOf("우유", "빵"), made.map { it.title })
        assertTrue(made.all { it.sourceNoteID == note.id })
        val text = MemoText.decode(store.note(note.id)!!.body)
        assertEquals(made.map { it.todoID }, MemoChips.chips(text).map { it.todo.id })
        assertEquals("장보기\n${MemoChips.OPEN_BOX} 우유\n  ${MemoChips.OPEN_BOX} 빵\nTODO: 세탁", text.string)
        assertEquals(listOf("세탁"), Memos.todoLines(cal, store).map { it.line.title }, "chipped lines are no longer candidates")
    }
}
