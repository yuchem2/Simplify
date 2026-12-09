package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.calendar.swiftDate
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.sync.SyncMerge
import dev.yoom.simplify.core.sync.SyncNote
import dev.yoom.simplify.core.sync.SyncSnapshot
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * Port of MemoOrderTests.swift, its between-devices parts. Skipped (the SwiftData store, the Android
 * store's): movingGivesPlacesOnceThenOnlyTheMovedMemoChanges, memosWithoutAPlaceComeAfterTheOnesWithOne,
 * versionFourFileOpensAsVersionFive, aPlaceGoesIntoTheStoreAndBackOut.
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
}
