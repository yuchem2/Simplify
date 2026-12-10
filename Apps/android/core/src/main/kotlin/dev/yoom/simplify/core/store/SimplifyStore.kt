package dev.yoom.simplify.core.store

import java.util.UUID

/**
 * The diary store (memos, ToDos and the tombstones syncing leaves), as [Memos], [Todos] and
 * [dev.yoom.simplify.core.sync.SyncRecords] use it: Swift's SwiftData container. Room in the app,
 * [MemoryDiaryStore] in tests. Memos, ToDos and links are found by id and a tombstone by kind and key:
 * `put` adds a row or replaces the one already there. Blocking, so callers run it off the main thread.
 */
interface DiaryStore {
    /** Every memo, or those filed under [periodKey] (day, week and month keys never collide). */
    fun notes(periodKey: String? = null): List<DiaryNote>
    fun note(id: UUID): DiaryNote?
    fun put(note: DiaryNote)
    fun deleteNote(id: UUID)

    /** Every ToDo, or those filed under [periodKey]. */
    fun todos(periodKey: String? = null): List<TodoItem>
    fun todo(id: UUID): TodoItem?
    fun put(todo: TodoItem)
    fun deleteTodo(id: UUID)

    /** Every link, or those into [periodKey]. */
    fun links(periodKey: String? = null): List<TodoLink>
    fun link(id: UUID): TodoLink?
    fun put(link: TodoLink)
    fun deleteLink(id: UUID)

    fun tombstones(): List<SyncTombstone>
    /** Adds the tombstone, or replaces the one of its [SyncTombstone.kindRaw] and [SyncTombstone.key]. */
    fun put(tombstone: SyncTombstone)

    /** Runs [block] as one change: kept whole, or not at all when it throws. */
    fun <T> transaction(block: () -> T): T
}

/** A [DiaryStore] in memory, in the order rows were first put. */
class MemoryDiaryStore : DiaryStore {
    private var notes = LinkedHashMap<UUID, DiaryNote>()
    private var todos = LinkedHashMap<UUID, TodoItem>()
    private var links = LinkedHashMap<UUID, TodoLink>()
    private var tombstones = LinkedHashMap<Pair<String, String>, SyncTombstone>()

    override fun notes(periodKey: String?) = synchronized(this) { notes.values.filter { periodKey == null || it.periodKey == periodKey } }
    override fun note(id: UUID) = synchronized(this) { notes[id] }
    override fun put(note: DiaryNote) = synchronized(this) { notes[note.id] = note }
    override fun deleteNote(id: UUID) = synchronized(this) { notes.remove(id); Unit }

    override fun todos(periodKey: String?) = synchronized(this) { todos.values.filter { periodKey == null || it.periodKey == periodKey } }
    override fun todo(id: UUID) = synchronized(this) { todos[id] }
    override fun put(todo: TodoItem) = synchronized(this) { todos[todo.id] = todo }
    override fun deleteTodo(id: UUID) = synchronized(this) { todos.remove(id); Unit }

    override fun links(periodKey: String?) = synchronized(this) { links.values.filter { periodKey == null || it.periodKey == periodKey } }
    override fun link(id: UUID) = synchronized(this) { links[id] }
    override fun put(link: TodoLink) = synchronized(this) { links[link.id] = link }
    override fun deleteLink(id: UUID) = synchronized(this) { links.remove(id); Unit }

    override fun tombstones() = synchronized(this) { tombstones.values.toList() }
    override fun put(tombstone: SyncTombstone) = synchronized(this) { tombstones[tombstone.kindRaw to tombstone.key] = tombstone }

    override fun <T> transaction(block: () -> T): T = synchronized(this) {
        val n = LinkedHashMap(notes)
        val t = LinkedHashMap(todos)
        val l = LinkedHashMap(links)
        val s = LinkedHashMap(tombstones)
        try {
            block()
        } catch (e: Throwable) {
            notes = n; todos = t; links = l; tombstones = s
            throw e
        }
    }
}
