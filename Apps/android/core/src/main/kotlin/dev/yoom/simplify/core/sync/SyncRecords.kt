package dev.yoom.simplify.core.sync

import java.util.UUID

// Swift's `SyncRecords` reads and applies a snapshot through SwiftData; the Android store does that
// against Room. What it reports is shared.
object SyncRecords {
    /** What taking a merged snapshot in changed on this device. */
    data class Applied(
        /** Every memo whose text or name arrived, changed or went, by id. */
        val notes: Set<UUID> = emptySet(),
        /** The periods ([SyncKey.note]) those memos belong to, before and after. */
        val periods: Set<String> = emptySet(),
        /** Any ToDo or link changed. */
        val todosChanged: Boolean = false,
        /** [SyncedSettings] keys whose value changed. */
        val settings: Set<String> = emptySet(),
    ) {
        val isEmpty: Boolean get() = notes.isEmpty() && !todosChanged && settings.isEmpty()
    }
}
