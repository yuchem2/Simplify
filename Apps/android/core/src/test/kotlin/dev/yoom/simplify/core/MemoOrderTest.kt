package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.calendar.swiftDate
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.MemoryDiaryStore
import dev.yoom.simplify.core.store.DiaryNote
import dev.yoom.simplify.core.store.DiaryStore
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.sync.SyncRecords
import dev.yoom.simplify.core.widget.MemoryDefaults
import dev.yoom.simplify.core.sync.SyncMerge
import dev.yoom.simplify.core.sync.SyncNote
import dev.yoom.simplify.core.sync.SyncSnapshot
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of MemoOrderTests.swift, the store cases over [MemoryDiaryStore]. Skipped:
 * versionFourFileOpensAsVersionFive (SwiftData migration, Android has no older store).
 */
class MemoOrderTest {
    private val t = swiftDate(800_000_000.0)

    private fun note(id: UUID, at: Long, order: Double?, title: String = "") =
        SyncNote(id, "day", "2026-11-04", MemoText.encode(AttributedText("글"))!!, t.plusSeconds(at), title = title, order = order)

    @Test fun aPlaceTravelsAndAnOlderFileWithoutOneStillReads() {
        val id = UUID.randomUUID()
        val encoded = SwiftJson.encodeToString(SyncNote.serializer(), note(id, 0, 2.5))
        assertEquals(2.5, SwiftJson.decodeFromString(SyncNote.serializer(), encoded).order)
        // Before a memo is dragged, the key is left out.
        val plain = SwiftJson.encodeToString(SyncNote.serializer(), note(id, 0, null))
        assertFalse(plain.contains("order"))
        assertNull(SwiftJson.decodeFromString(SyncNote.serializer(), plain).order)
    }

    @Test fun theNewerPlaceWinsAndNoPlaceTakesNothingAway() {
        val id = UUID.randomUUID()
        fun merged(mine: SyncNote, theirs: SyncNote): Double? =
            SyncMerge.merge(SyncSnapshot(notes = listOf(mine)), "A", SyncSnapshot(notes = listOf(theirs)), "B", emptyMap(), t).notes.first().order
        assertEquals(3.0, merged(note(id, 10, 1.0), note(id, 20, 3.0)))
        assertEquals(1.0, merged(note(id, 30, 1.0), note(id, 20, 3.0)))
        // A build that did not know about places wrote the newer side: the place stays.
        assertEquals(1.0, merged(note(id, 10, 1.0), note(id, 20, null)))
        assertEquals(4.0, merged(note(id, 30, null), note(id, 20, 4.0)))
        assertNull(merged(note(id, 30, null), note(id, 20, null)))
    }

    private val cal = PeriodTest.calendar()
    private val day = Period(PeriodTest.date(2026, 11, 4), PeriodScope.DAY, cal)

    private fun three(store: DiaryStore): List<DiaryNote> = (0 until 3).map { Memos.create(day, store, t.plusSeconds(it.toLong())) }

    @Test fun movingGivesPlacesOnceThenOnlyTheMovedMemoChanges() {
        val store = MemoryDiaryStore()
        val memos = three(store)
        val (a, b, c) = memos.map { it.id }
        fun order(id: UUID) = store.note(id)!!.order
        fun time(id: UUID) = store.note(id)!!.updatedAt
        fun ids() = Memos.notes(day, store).map { it.id }
        assertTrue(memos.all { it.order == null })
        // C to the front: every memo gets its place first, then C goes before A.
        val before = time(c)
        assertTrue(Memos.move(c, 0, store, t.plusSeconds(10)))
        assertEquals(listOf(c, a, b), ids())
        assertEquals(listOf(0.0, 1.0, -1.0), listOf(order(a), order(b), order(c)))
        assertTrue(time(c) > before)
        val (aTime, bTime) = time(a) to time(b)
        // A to the end (index counted before the move): only A changes.
        assertTrue(Memos.move(a, 3, store, t.plusSeconds(20)))
        assertEquals(listOf(c, b, a), ids())
        assertEquals(listOf(2.0, 1.0, -1.0), listOf(order(a), order(b), order(c)))
        assertTrue(time(b) == bTime && time(a) > aTime)
        // Between two others: the middle value.
        assertTrue(Memos.move(a, 1, store, t.plusSeconds(30)))
        assertEquals(0.0, order(a))
        assertEquals(listOf(c, a, b), ids())
        // Onto its own place: nothing moves.
        assertTrue(!Memos.move(a, 1, store))
        assertTrue(!Memos.move(a, 2, store))
        // A memo made afterwards comes last.
        val d = Memos.create(day, store, t.plusSeconds(40)).id
        assertEquals(listOf(c, a, b, d), ids())
        // Dragged next, only it is given a place after the others: places already given stay, so another device that has them agrees.
        val (bTime2, cTime) = time(b) to time(c)
        assertTrue(Memos.move(d, 1, store, t.plusSeconds(50)))
        assertEquals(listOf(c, d, a, b), ids())
        assertTrue(listOf(order(a), order(b), order(c)) == listOf(0.0, 1.0, -1.0) && order(d) == -0.5)
        assertTrue(time(b) == bTime2 && time(c) == cTime)
    }

    @Test fun memosWithoutAPlaceComeAfterTheOnesWithOne() {
        val memos = three(MemoryDiaryStore()).toMutableList()
        // Another device's build gave only C a place.
        memos[2] = memos[2].copy(order = 5.0)
        assertEquals(listOf(memos[2].id, memos[0].id, memos[1].id), Memos.ordered(memos).map { it.id })
        memos[2] = memos[2].copy(order = null)
        assertEquals(memos.map { it.id }, Memos.ordered(memos.reversed()).map { it.id })
    }

    @Test fun aPlaceGoesIntoTheStoreAndBackOut() {
        val store = MemoryDiaryStore()
        val defaults = MemoryDefaults()
        val memos = three(store)
        val read = SyncRecords.read(store, defaults)
        assertTrue(read.notes.all { it.order == null })
        val snapshot = read.copy(notes = read.notes.map { if (it.id == memos[2].id) it.copy(order = -1.0, updatedAt = t.plusSeconds(50)) else it })
        val applied = SyncRecords.apply(snapshot, store, defaults)
        assertEquals(setOf(memos[2].id), applied.notes)
        assertEquals(setOf("day|${day.key}"), applied.periods)
        assertEquals(listOf(memos[2].id, memos[0].id, memos[1].id), Memos.notes(day, store).map { it.id })
        assertEquals(snapshot.sorted, SyncRecords.read(store, defaults))
        assertTrue(SyncRecords.apply(snapshot, store, defaults).isEmpty)
    }
}
