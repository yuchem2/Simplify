package dev.yoom.simplify.core.store

import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.sync.SyncKind
import dev.yoom.simplify.core.sync.SyncStamp
import dev.yoom.simplify.core.sync.codePointCompare
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

/** A day, week or month as the store names it, without a calendar. */
data class PeriodRef(val scope: PeriodScope, val key: String) {
    constructor(period: Period) : this(period.scope, period.key)

    fun period(calendar: SimplifyCalendar): Period? = Period.of(key, scope, calendar)
}

/** One row of a period's ToDo list: the ToDo itself, shown where it is filed or through a link. */
data class TodoEntry(
    val todoID: UUID,
    /** Null for the ToDo's own period, the link's id where it shows through "잇기". */
    val linkID: UUID?,
    val title: String,
    val isDone: Boolean,
    val label: Palette?,
    val order: Double,
    /** Where the ToDo is filed; "넘기기" moves this. */
    val home: PeriodRef,
    /** Every other period it shows in, its home included when this row is a link. */
    val elsewhere: List<PeriodRef>,
    val sourceNoteID: UUID?,
) {
    val id: UUID get() = linkID ?: todoID
    val isLink: Boolean get() = linkID != null
}

/**
 * Reading and changing ToDos and the links that show one ToDo in several periods. A ToDo is filed under
 * one period (its home) and may be linked into others; ticking, renaming or labelling changes the one
 * ToDo, so every period shows the change. Rows within a period are ordered by fractional `order` values
 * shared between ToDos and links, so moving a row only rewrites that row.
 */
object Todos {
    // Reading

    fun entries(period: Period, store: DiaryStore): List<TodoEntry> {
        val ref = PeriodRef(period)
        val homes = store.todos(period.key).filter { it.scope == period.scope }
        val links = store.links(period.key).filter { it.scope == period.scope }
        val homeIDs = homes.map { it.id }.toSet()
        val linked = items(links.map { it.todoID }.toSet() - homeIDs, store)
        val allIDs = homeIDs + linked.keys
        val linksByTodo = store.links().filter { it.todoID in allIDs }.groupBy { it.todoID }

        fun others(item: TodoItem): List<PeriodRef> {
            val refs = listOf(PeriodRef(item.scope, item.periodKey)) + linksByTodo[item.id].orEmpty().map { PeriodRef(it.scope, it.periodKey) }
            val seen = mutableSetOf(ref)
            return refs.filter { seen.add(it) }
        }

        val rows = homes.map { entry(it, null, it.order, others(it)) }.toMutableList()
        val shown = homeIDs.toMutableSet()
        for (link in links.sortedBy { it.createdAt }) {
            val item = linked[link.todoID] ?: continue
            if (!shown.add(item.id)) continue
            rows += entry(item, link.id, link.order, others(item))
        }
        return rows.sortedWith { a, b -> if (a.order != b.order) a.order.compareTo(b.order) else codePointCompare(a.title, b.title) }
    }

    fun item(id: UUID, store: DiaryStore): TodoItem? = store.todo(id)

    /** Unfinished ToDos left in each period, by period key, for the counts on the month and week. */
    fun remaining(store: DiaryStore): Map<String, Int> {
        val open = store.todos().filter { !it.isDone }
        val places = mutableMapOf<UUID, MutableSet<String>>()
        for (item in open) places.getOrPut(item.id) { mutableSetOf() } += item.periodKey
        for (link in store.links()) places[link.todoID]?.add(link.periodKey)
        val counts = mutableMapOf<String, Int>()
        for (keys in places.values) for (key in keys) counts[key] = (counts[key] ?: 0) + 1
        return counts
    }

    /**
     * Finished and total ToDos anywhere in a month: its own list, its days, and the weeks named after it
     * (a week belongs to the month of its first day). Each ToDo counts once.
     */
    fun tally(month: Period, store: DiaryStore): Pair<Int, Int> {
        val keys = mutableSetOf(month.key)
        for (day in month.days) {
            keys += Period(day, PeriodScope.DAY, month.calendar).key
            val week = Period(day, PeriodScope.WEEK, month.calendar)
            if (month.contains(week.start)) keys += week.key
        }
        val ids = store.todos().filter { it.periodKey in keys }.map { it.id }.toMutableSet()
        ids += store.links().filter { it.periodKey in keys }.map { it.todoID }
        val items = items(ids, store).values
        return items.count { it.isDone } to items.size
    }

    /** Unfinished ToDos that do not show in [period] yet, newest first, for 가져오기. */
    fun open(notIn: Period, store: DiaryStore): List<TodoItem> {
        val here = entries(notIn, store).map { it.todoID }.toSet()
        return store.todos().filter { !it.isDone && it.id !in here }.sortedByDescending { it.createdAt }
    }

    /** ToDos whose title holds [query] (all of them for an empty query), unfinished first, then newest first, for the memo's `[[` search. */
    fun search(query: String, limit: Int = 30, store: DiaryStore): List<TodoItem> {
        val wanted = fold(query.trim { Letters.isWhitespace(it.code) && !Letters.isNewline(it.code) })
        val all = store.todos().sortedByDescending { it.createdAt }
        val found = if (wanted.isEmpty()) all else all.filter { fold(it.title).contains(wanted) }
        return (found.filter { !it.isDone } + found.filter { it.isDone }).take(limit)
    }

    // shortcut: Foundation's `localizedStandardContains` as case- and accent-blind matching in no
    // particular locale; width and locale-specific folding are left out, add them if search misses.
    private fun fold(s: String): String =
        Normalizer.normalize(Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}"), ""), Normalizer.Form.NFC).lowercase(Locale.ROOT)

    // Changing

    /** A new ToDo at the end of [period]'s list. Blank titles make nothing. */
    fun add(title: String, period: Period, sourceNoteID: UUID? = null, store: DiaryStore): TodoItem? {
        val trimmed = title.trim { Letters.isWhitespace(it.code) }
        if (trimmed.isEmpty()) return null
        val item = TodoItem(title = trimmed, scopeRaw = period.scope.raw, periodKey = period.key, order = endOrder(period, store),
            sourceNoteID = sourceNoteID)
        store.put(item)
        return item
    }

    fun setDone(id: UUID, isDone: Boolean, store: DiaryStore) {
        val item = store.todo(id) ?: return
        if (item.isDone != isDone) store.put(item.copy(isDone = isDone, updatedAt = SyncStamp.after(item.updatedAt)))
    }

    /** A blank title leaves the ToDo as it was. */
    fun rename(id: UUID, title: String, store: DiaryStore) {
        val trimmed = title.trim { Letters.isWhitespace(it.code) }
        if (trimmed.isEmpty()) return
        val item = store.todo(id) ?: return
        if (item.title != trimmed) store.put(item.copy(title = trimmed, updatedAt = SyncStamp.after(item.updatedAt)))
    }

    fun setLabel(id: UUID, label: Palette?, store: DiaryStore) {
        val item = store.todo(id) ?: return
        if (item.colorLabel != label?.raw) store.put(item.copy(colorLabel = label?.raw, updatedAt = SyncStamp.after(item.updatedAt)))
    }

    /** ⌫ on a row: a link only leaves that period; the ToDo's own row deletes it everywhere. */
    fun remove(entry: TodoEntry, store: DiaryStore) {
        val linkID = entry.linkID ?: return delete(entry.todoID, store)
        store.transaction { store.link(linkID)?.let { deleteLink(it, store) } }
    }

    fun delete(id: UUID, store: DiaryStore) = store.transaction {
        store.todo(id)?.let { item ->
            store.deleteTodo(id)
            SyncStamp.bury(SyncKind.TODO, item.id.swiftString, SyncStamp.after(item.updatedAt), store)
        }
        store.links().filter { it.todoID == id }.forEach { deleteLink(it, store) }
    }

    /** "잇기": shows the ToDo in [period] too, at the end of its list. False when it already shows there. */
    fun link(id: UUID, period: Period, store: DiaryStore): Boolean {
        if (store.todo(id) == null || entries(period, store).any { it.todoID == id }) return false
        store.put(TodoLink(todoID = id, scopeRaw = period.scope.raw, periodKey = period.key, order = endOrder(period, store)))
        return true
    }

    /**
     * "넘기기": the row leaves its period and shows in [target] instead, at the end of its list. Passing
     * the ToDo's own row moves its home; passing a link moves the link. Where the ToDo already shows in
     * [target], the row only leaves.
     */
    fun pass(entry: TodoEntry, target: Period, store: DiaryStore) {
        if (entry.home == PeriodRef(target) && !entry.isLink) return
        val alreadyThere = entries(target, store).firstOrNull { it.todoID == entry.todoID }
        // A link passed to the period it is already in stays put.
        if (entry.isLink && alreadyThere?.linkID == entry.linkID) return
        val order = endOrder(target, store)
        store.transaction {
            if (entry.linkID != null) {
                val link = store.link(entry.linkID) ?: return@transaction
                if (alreadyThere != null) {
                    deleteLink(link, store)
                } else {
                    store.put(link.copy(scopeRaw = target.scope.raw, periodKey = target.key, order = order,
                        updatedAt = SyncStamp.after(link.updatedAt)))
                }
            } else {
                val item = store.todo(entry.todoID) ?: return@transaction
                // A link into the target becomes the home itself.
                val existing = alreadyThere?.takeIf { it.isLink }
                existing?.linkID?.let { id -> store.link(id)?.let { deleteLink(it, store) } }
                store.put(item.copy(order = existing?.order ?: order, scopeRaw = target.scope.raw, periodKey = target.key,
                    updatedAt = SyncStamp.after(item.updatedAt)))
            }
        }
    }

    /** Drags a row to [index] among [period]'s rows (counted before the move). Only that row's order changes: it takes a value between its new neighbours. */
    fun move(entry: TodoEntry, index: Int, period: Period, store: DiaryStore) {
        val rows = entries(period, store).toMutableList()
        val from = rows.indexOfFirst { it.id == entry.id }
        if (from < 0) return
        rows.removeAt(from)
        val at = minOf(maxOf(0, if (index > from) index - 1 else index), rows.size)
        setOrder(entry, order(if (at > 0) rows[at - 1].order else null, if (at < rows.size) rows[at].order else null), store)
    }

    /** A row's order between its new neighbours: rows are ordered by fractional values, so moving one rewrites only it. */
    fun order(before: Double?, after: Double?): Double = when {
        before == null && after == null -> 1.0
        after == null -> before!! + 1
        before == null -> after - 1
        else -> (before + after) / 2
    }

    /** The ToDo's row in its own period, for passing a ToDo picked from a list. */
    fun homeEntry(item: TodoItem): TodoEntry = entry(item, null, item.order, emptyList())

    // Helpers

    internal fun endOrder(period: Period, store: DiaryStore): Double = order(entries(period, store).lastOrNull()?.order, null)

    private fun setOrder(entry: TodoEntry, value: Double, store: DiaryStore) {
        if (entry.linkID != null) {
            store.link(entry.linkID)?.let { store.put(it.copy(order = value, updatedAt = SyncStamp.after(it.updatedAt))) }
        } else {
            store.todo(entry.todoID)?.let { store.put(it.copy(order = value, updatedAt = SyncStamp.after(it.updatedAt))) }
        }
    }

    /** Deletes a link and leaves its tombstone. */
    private fun deleteLink(link: TodoLink, store: DiaryStore) {
        store.deleteLink(link.id)
        SyncStamp.bury(SyncKind.LINK, link.id.swiftString, SyncStamp.after(link.updatedAt), store)
    }

    private fun items(ids: Set<UUID>, store: DiaryStore): Map<UUID, TodoItem> = ids.mapNotNull(store::todo).associateBy { it.id }

    private fun entry(item: TodoItem, link: UUID?, order: Double, elsewhere: List<PeriodRef>) =
        TodoEntry(item.id, link, item.title, item.isDone, item.colorLabel?.let(Palette::of), order,
            PeriodRef(item.scope, item.periodKey), elsewhere, item.sourceNoteID)
}
