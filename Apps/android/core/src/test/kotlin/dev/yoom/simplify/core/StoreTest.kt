package dev.yoom.simplify.core

import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.DiaryNote
import dev.yoom.simplify.core.store.MemoryDiaryStore
import dev.yoom.simplify.core.store.TodoItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of StoreTests.swift, over [MemoryDiaryStore] (SwiftData's fetch descriptors become the store's lookups by period). */
class StoreTest {
    private val cal = PeriodTest.calendar()

    @Test fun todosAreFiledByPeriodInOrder() {
        val store = MemoryDiaryStore()
        val monday = Period(PeriodTest.date(2026, 10, 26), PeriodScope.DAY, cal)
        val week = Period(monday.start, PeriodScope.WEEK, cal)
        fun todo(title: String, period: Period, order: Double) = TodoItem(title = title, scopeRaw = period.scope.raw, periodKey = period.key, order = order)

        store.put(todo("피드백 반영안 정리", monday, 2.0))
        store.put(todo("회의록 정리", monday, 1.0))
        store.put(todo("워크숍 숙소 확인", week, 1.0))

        assertEquals(listOf("회의록 정리", "피드백 반영안 정리"), store.todos(monday.key).sortedBy { it.order }.map { it.title })
        assertEquals(listOf(PeriodScope.WEEK), store.todos(week.key).map { it.scope })
    }

    @Test fun noteIsFoundByItsPeriod() {
        val store = MemoryDiaryStore()
        val month = Period(PeriodTest.date(2026, 10, 15), PeriodScope.MONTH, cal)
        store.put(DiaryNote.of(month))

        assertEquals(PeriodScope.MONTH, store.notes(month.key).first().scope)
        assertTrue(store.notes(month.advanced(1).key).isEmpty())
    }

    /** Kotlin only: a change that fails part way leaves the store as it was. */
    @Test fun aFailedTransactionLeavesNothing() {
        val store = MemoryDiaryStore()
        val month = Period(PeriodTest.date(2026, 10, 15), PeriodScope.MONTH, cal)
        val note = DiaryNote.of(month)
        assertFailsWith<IllegalStateException> {
            store.transaction {
                store.put(note)
                error("disk full")
            }
        }
        assertNull(store.note(note.id))
    }
}
