package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.swiftDate
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.MemoryDiaryStore
import dev.yoom.simplify.core.store.swiftString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of PeriodMemosTests.swift, the store cases over [MemoryDiaryStore]. Skipped:
 * versionThreeFileOpensAsVersionFour, RealStoreUpgradeTests (SwiftData migration, Android has no older
 * store); notesNamesCarryTheMemosName (NotesHTML, Apple Notes only).
 */
class PeriodMemosTest {
    private val cal = PeriodTest.calendar()
    private val day = Period(PeriodTest.date(2026, 11, 4), PeriodScope.DAY, cal)

    private fun t(s: String) = AttributedText(s)
    @Test fun namesFollowTheNewMemoRule() {
        assertEquals(emptyList(), Memos.names(emptyList()))
        assertEquals(listOf("새 메모"), Memos.names(listOf("")))
        assertEquals(listOf("새 메모(1)", "새 메모"), Memos.names(listOf("", "새 메모")))
        assertEquals(listOf("회의록", "새 메모", "새 메모(1)"), Memos.names(listOf("회의록", "", "새 메모(1)")))
        assertEquals(listOf("회의록", "회의록(1)"), Memos.names(listOf("회의록", "회의록")))
        assertEquals("새 메모(2)", Memos.freeName("새 메모", setOf("새 메모", "새 메모(1)", "새 메모(3)")))
        assertTrue(Memos.isDefaultName("새 메모") && Memos.isDefaultName("새 메모(12)"))
        assertTrue(!Memos.isDefaultName("새 메모 정리") && !Memos.isDefaultName("새 메모()") && !Memos.isDefaultName("새 메모(a)"))
    }

    @Test fun makingRenamingAndLeavingMemos() {
        val store = MemoryDiaryStore()
        val t = swiftDate(800_000_000.0)
        val first = Memos.saveFirst(t("그냥 쓴 메모"), day, store, t)!!
        assertEquals("", first.title)
        assertNull(Memos.saveFirst(t(" \n"), day, store))
        val second = Memos.create(day, store, t.plusSeconds(1))
        val third = Memos.create(day, store, t.plusSeconds(2))
        assertEquals(listOf("새 메모(1)", "새 메모(2)"), listOf(second.title, third.title))
        assertEquals(listOf(first.id, second.id, third.id), Memos.notes(day, store).map { it.id })

        // A typed name another memo shows gets a number; cleared, it takes the 새 메모 rule.
        assertEquals("회의록", Memos.rename(second.id, "  회의록 ", store))
        assertEquals("회의록(1)", Memos.rename(third.id, "회의록", store))
        assertEquals("새 메모(1)", Memos.rename(third.id, "", store))
        // The name a memo from before shows, unchanged, keeps its empty title.
        assertEquals("새 메모", Memos.rename(first.id, "새 메모", store))
        assertEquals("", store.note(first.id)!!.title)
        val renamedAt = store.note(second.id)!!.updatedAt
        assertEquals("회의록", Memos.rename(second.id, "회의록", store))
        assertEquals(renamedAt, store.note(second.id)!!.updatedAt)

        // Blank and still 새 메모(n): it goes when left. Renamed: it stays, empty.
        Memos.save(AttributedText(), second.id, store)
        assertTrue(!Memos.discardIfEmpty(second.id, store))
        assertTrue(Memos.discardIfEmpty(third.id, store))
        assertEquals(listOf(third.id.swiftString), store.tombstones().map { it.key })
        // An empty 회의록 still marks the day; the memo from before, emptied and left, goes.
        Memos.save(t(" "), first.id, store)
        assertTrue(Memos.discardIfEmpty(first.id, store))
        assertEquals(setOf(day.key), Memos.keys(store))
        assertEquals(listOf("회의록"), Memos.notes(day, store).map { it.title })
        // A memo made after the last one went is 새 메모 again.
        Memos.delete(second.id, store)
        assertEquals("새 메모", Memos.create(day, store).title)
        assertTrue(Memos.keys(store).isEmpty())
    }

    @Test fun savingByIdLeavesTheOtherMemosAlone() {
        val store = MemoryDiaryStore()
        val a = Memos.create(day, store)
        val b = Memos.create(day, store)
        Memos.save(t("가"), a.id, store)
        Memos.save(t("나"), b.id, store)
        assertEquals(listOf("가", "나"), Memos.notes(day, store).map { MemoText.decode(it.body).string })
        Memos.delete(a.id, store)
        assertTrue(!Memos.save(t("다"), a.id, store))
        assertEquals("나", Memos.text(day, store).string)
    }

    @Test fun todoLinesNameTheMemoOnlyBesideOthers() {
        val store = MemoryDiaryStore()
        val week = Period(day.start, PeriodScope.WEEK, cal)
        Memos.saveFirst(t("[ ] 주 할 일\n[x] 끝낸 줄"), week, store, PeriodTest.date(2026, 11, 1))
        val a = Memos.create(day, store, PeriodTest.date(2026, 11, 2))
        Memos.rename(a.id, "회의록", store)
        Memos.save(t("메모\nTODO: 공유하기"), a.id, store, PeriodTest.date(2026, 11, 3))
        val lines = Memos.todoLines(cal, store)
        // Newest memo first; a period's one memo without a name has none, one among others has its own.
        assertEquals(listOf("공유하기", "주 할 일"), lines.map { it.line.title })
        assertEquals(listOf(1, 0), lines.map { it.line.line })
        assertEquals(listOf("회의록", null), lines.map { it.name })
        assertEquals(day, lines.first().period)
    }
}
