package dev.yoom.simplify.core.sync

import dev.yoom.simplify.core.period.PeriodScope
import java.time.Instant

/** How records are matched across devices: by id. Before a period could have several memos (format 1), memos went by period. */
object SyncKey {
    /** `day|2026-11-03`: a memo's period. Tombstones and histories from format 1 still name memos this way. */
    fun note(scope: PeriodScope, periodKey: String): String = "${scope.raw}|$periodKey"
}

/** The times the store's changing functions leave for syncing. Burying (a tombstone row) is the store's own. */
object SyncStamp {
    /**
     * Now, or just after [previous] when this device's clock is behind it, so a change always reads as
     * newer than what it changed (docs/SYNC_FORMAT.md §6). Use for every `updatedAt` and `deletedAt`.
     */
    fun after(previous: Instant, now: Instant = Instant.now()): Instant = maxOf(now, previous.plusMillis(1))
}
