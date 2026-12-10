package dev.yoom.simplify.core.sync

import dev.yoom.simplify.core.store.DiaryNote
import dev.yoom.simplify.core.store.DiaryStore
import dev.yoom.simplify.core.store.SyncTombstone
import dev.yoom.simplify.core.store.TodoItem
import dev.yoom.simplify.core.store.TodoLink
import dev.yoom.simplify.core.widget.Defaults
import java.util.UUID

/** Moves records between the diary store (and the shared settings) and a [SyncSnapshot]. */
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

    /** Everything this device shares, as stored now. */
    fun read(store: DiaryStore, defaults: Defaults): SyncSnapshot = SyncSnapshot(
        // Every memo, with or without words (one may be kept for its name).
        notes = store.notes().map {
            SyncNote(it.id, it.scopeRaw, it.periodKey, it.body ?: ByteArray(0), it.updatedAt, title = it.title, createdAt = it.createdAt, order = it.order)
        },
        todos = store.todos().map {
            SyncTodo(it.id, it.title, it.isDone, it.scopeRaw, it.periodKey, it.order, it.colorLabel, it.sourceNoteID, it.createdAt, it.updatedAt)
        },
        links = store.links().map { SyncLink(it.id, it.todoID, it.scopeRaw, it.periodKey, it.order, it.createdAt, it.updatedAt) },
        deletions = store.tombstones().mapNotNull { t -> t.kind?.let { SyncDeletion(it, t.key, t.deletedAt) } },
        settings = SyncedSettings.snapshot(defaults),
    ).sorted

    /** Makes the store and settings hold [snapshot], touching only what differs. */
    fun apply(snapshot: SyncSnapshot, store: DiaryStore, defaults: Defaults): Applied {
        val notes = mutableSetOf<UUID>()
        val periods = mutableSetOf<String>()
        var todosChanged = false
        store.transaction {
            // Memos, by id.
            val stored = store.notes().associateBy { it.id }.toMutableMap()
            for (record in snapshot.notes.distinctBy { it.id }) {
                val note = stored.remove(record.id)
                val wanted = DiaryNote(record.id, record.scope, record.periodKey, record.body.takeIf { it.isNotEmpty() }, record.updatedAt,
                    record.title, record.createdAt, record.order)
                // A new creation time or place moves the memo among its period's tabs; a new time alone changes nothing on screen.
                if (note == null || note.copy(updatedAt = wanted.updatedAt) != wanted) {
                    notes += record.id
                    note?.let { periods += "${it.scopeRaw}|${it.periodKey}" }
                    periods += record.periodSlot
                }
                if (note != wanted) store.put(wanted)
            }
            for ((id, note) in stored) {
                store.deleteNote(id)
                notes += id
                periods += "${note.scopeRaw}|${note.periodKey}"
            }

            // ToDos and links, by id.
            val items = store.todos().associateBy { it.id }.toMutableMap()
            for (record in snapshot.todos) {
                val wanted = TodoItem(record.id, record.title, record.isDone, record.scope, record.periodKey, record.order, record.colorLabel,
                    record.sourceNoteID, record.createdAt, record.updatedAt)
                if (items.remove(record.id) != wanted) {
                    store.put(wanted)
                    todosChanged = true
                }
            }
            for (id in items.keys) {
                store.deleteTodo(id)
                todosChanged = true
            }
            val links = store.links().associateBy { it.id }.toMutableMap()
            for (record in snapshot.links) {
                val wanted = TodoLink(record.id, record.todoID, record.scope, record.periodKey, record.order, record.createdAt, record.updatedAt)
                if (links.remove(record.id) != wanted) {
                    store.put(wanted)
                    todosChanged = true
                }
            }
            for (id in links.keys) {
                store.deleteLink(id)
                todosChanged = true
            }

            // Tombstones: one per record, the latest. Any not in the snapshot are of kinds this version does not know; they stay.
            val tombstones = store.tombstones().associateBy { "${it.kindRaw}|${it.key}" }
            for (deletion in snapshot.deletions) {
                if (tombstones[deletion.id]?.deletedAt != deletion.deletedAt) store.put(SyncTombstone(deletion.kind.raw, deletion.key, deletion.deletedAt))
            }
        }
        return Applied(notes, periods, todosChanged, SyncedSettings.apply(snapshot.settings, defaults))
    }
}
