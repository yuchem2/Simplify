package dev.yoom.simplify.core.sync

import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.DiaryStore
import dev.yoom.simplify.core.store.SyncTombstone
import java.time.Instant

/** How records are matched across devices: by id. Before a period could have several memos (format 1), memos went by period. */
object SyncKey {
    /** `day|2026-11-03`: a memo's period. Tombstones and histories from format 1 still name memos this way. */
    fun note(scope: PeriodScope, periodKey: String): String = "${scope.raw}|$periodKey"
}

/** The times and tombstones the store's changing functions leave for syncing. */
object SyncStamp {
    /**
     * Now, or just after [previous] when this device's clock is behind it, so a change always reads as
     * newer than what it changed (docs/SYNC_FORMAT.md §6). Use for every `updatedAt` and `deletedAt`.
     */
    fun after(previous: Instant, now: Instant = Instant.now()): Instant = maxOf(now, previous.plusMillis(1))

    /** Notes that [key] was deleted, so another device's copy goes too. One tombstone per record: the latest. */
    fun bury(kind: SyncKind, key: String, at: Instant, store: DiaryStore) {
        val buried = store.tombstones().firstOrNull { it.kindRaw == kind.raw && it.key == key }
        if (buried == null || buried.deletedAt < at) store.put(SyncTombstone(kind.raw, key, at))
    }
}
