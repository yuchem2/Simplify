package dev.yoom.simplify.core.store

import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.sync.SyncKey
import dev.yoom.simplify.core.sync.SyncKind
import dev.yoom.simplify.core.sync.SyncStamp
import dev.yoom.simplify.core.sync.codePointCompare
import java.time.Instant
import java.util.UUID

/**
 * Reading and writing the memos of a day, week or month. A period has any number of memos, each its own
 * [DiaryNote] found by id, in the order they were made until one is dragged elsewhere ([ordered], [move]).
 *
 * Names: a memo made with `+ 새 메모` is `새 메모`, or `새 메모(1)`, `새 메모(2)` … when the period has that
 * name already; a typed name the period has already gets `(1)` and up the same way, and a name cleared
 * away is given the `새 메모` one again. A memo from before a period could have several has no stored name
 * and shows as `새 메모` by the same rule.
 */
object Memos {
    /** The name every new memo starts from. */
    const val DEFAULT_NAME = "새 메모"

    // Reading

    /** The period's memos in their order ([ordered]). */
    fun notes(period: Period, store: DiaryStore): List<DiaryNote> = notes(period.scope, period.key, store)

    fun note(id: UUID, store: DiaryStore): DiaryNote? = store.note(id)

    /** The period's first memo, for the places that think of a period as having one memo. */
    fun note(period: Period, store: DiaryStore): DiaryNote? = notes(period, store).firstOrNull()

    fun text(period: Period, store: DiaryStore): AttributedText = MemoText.decode(note(period, store)?.body)

    /**
     * One period's memos in the order their tabs show. Oldest first until one has a place of its own
     * ([DiaryNote.order], from a drag); then by place, and any without one after them, oldest first.
     */
    fun ordered(notes: List<DiaryNote>): List<DiaryNote> {
        if (notes.none { it.order != null }) return notes.sortedWith(older)
        return notes.sortedWith { a, b ->
            val x = a.order
            val y = b.order
            when {
                x != null && y != null -> if (x != y) x.compareTo(y) else older.compare(a, b)
                x != null -> -1
                y != null -> 1
                else -> older.compare(a, b)
            }
        }
    }

    /** Made earlier: by `createdAt`, then id, so every device tells two memos apart the same way. */
    private val older = Comparator<DiaryNote> { a, b ->
        if (a.createdAt != b.createdAt) a.createdAt.compareTo(b.createdAt) else codePointCompare(a.id.swiftString, b.id.swiftString)
    }

    private fun notes(scope: PeriodScope, key: String, store: DiaryStore): List<DiaryNote> =
        ordered(store.notes(key).filter { it.scope == scope })

    /** The memos of [note]'s period, itself included. */
    private fun mates(note: DiaryNote, store: DiaryStore) = notes(note.scope, note.periodKey, store)

    // Names

    /**
     * The names the memos show, in their order: each stored name, `(1)` and up added to one an
     * earlier memo already shows, and the `새 메모` rule for one without a name. Stored names are
     * taken first, so a memo without one never takes a name another memo has.
     */
    fun names(titles: List<String>): List<String> {
        val taken = mutableSetOf<String>()
        val shown = titles.map { title ->
            if (title.isEmpty()) null else freeName(title, taken).also { taken += it }
        }.toMutableList()
        for (index in shown.indices) {
            if (shown[index] != null) continue
            val name = freeName(DEFAULT_NAME, taken + titles)
            taken += name
            shown[index] = name
        }
        return shown.map { it!! }
    }

    /** [name], or `name(1)`, `name(2)` … the first one not in [taken]. */
    fun freeName(name: String, taken: Set<String>): String {
        if (name !in taken) return name
        var number = 1
        while ("$name($number)" in taken) number++
        return "$name($number)"
    }

    /** `새 메모`, `새 메모(3)`: a name nobody typed. */
    fun isDefaultName(name: String): Boolean {
        if (!name.startsWith(DEFAULT_NAME)) return false
        val rest = name.substring(DEFAULT_NAME.length)
        if (rest.isEmpty()) return true
        if (!rest.startsWith("(") || !rest.endsWith(")") || rest.length < 2) return false
        val number = rest.substring(1, rest.length - 1)
        return number.isNotEmpty() && number.all { it in '0'..'9' }
    }

    /** A memo nobody would miss: no words and no name of its own. It goes when it is left. */
    fun isDisposable(note: DiaryNote): Boolean {
        if (note.title.isNotEmpty() && !isDefaultName(note.title)) return false
        val body = note.body ?: return true
        // Unreadable letters are someone's writing.
        return MemoText.decodeIfReadable(body)?.let(MemoText::isBlank) ?: false
    }

    // Writing

    /** A new memo in [period], named `새 메모` or the first free `새 메모(n)`. Saved with no words. */
    fun create(period: Period, store: DiaryStore, now: Instant = Instant.now()): DiaryNote {
        val shown = names(notes(period, store).map { it.title })
        val note = DiaryNote.of(period, freeName(DEFAULT_NAME, shown.toSet()), now, afterLegacyDeletion(period, store, now))
        store.put(note)
        return note
    }

    /**
     * Writes [text] into the memo [note]. An unchanged body is left alone so `updatedAt` stays put; a
     * blank one is stored as no body and the memo stays (it goes once left, [discardIfEmpty]). False
     * when there is no such memo (deleted elsewhere meanwhile).
     */
    fun save(text: AttributedText, note: UUID, store: DiaryStore, now: Instant = Instant.now()): Boolean {
        val stored = store.note(note) ?: return false
        val body = MemoText.encode(text)
        if (!stored.body.contentEquals(body)) store.put(stored.copy(body = body, updatedAt = SyncStamp.after(stored.updatedAt, now)))
        return true
    }

    /** The first letters of a period that had no memo: a memo without a name. Null for blank text. */
    fun saveFirst(text: AttributedText, period: Period, store: DiaryStore, now: Instant = Instant.now()): DiaryNote? {
        val body = MemoText.encode(text) ?: return null
        val note = DiaryNote.of(period, createdAt = now, updatedAt = afterLegacyDeletion(period, store, now)).copy(body = body)
        store.put(note)
        return note
    }

    /**
     * Writes [text] as the period's first memo, made on the first letter and deleted once the text is
     * blank, as when a period had one memo. Returns whether the period has a memo afterwards.
     */
    fun save(text: AttributedText, period: Period, store: DiaryStore, now: Instant = Instant.now()): Boolean {
        val first = note(period, store) ?: return saveFirst(text, period, store, now) != null
        if (MemoText.encode(text) == null) {
            delete(first.id, store, now)
            return notes(period, store).isNotEmpty()
        }
        return save(text, first.id, store, now)
    }

    /**
     * Names the memo after [typed]: trimmed, `(1)` and up when another memo of the period shows that
     * name, the `새 메모` rule when nothing is left. The name it shows now, unchanged, keeps what is
     * stored. Returns the name it shows afterwards, or null when there is no such memo.
     */
    fun rename(id: UUID, typed: String, store: DiaryStore, now: Instant = Instant.now()): String? {
        val note = store.note(id) ?: return null
        val all = mates(note, store)
        val shown = names(all.map { it.title })
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return null
        val wanted = typed.trim { Letters.isWhitespace(it.code) }
        if (wanted == shown[index]) return shown[index]
        val others = shown.filterIndexed { i, _ -> i != index }.toSet()
        val name = freeName(wanted.ifEmpty { DEFAULT_NAME }, others)
        if (note.title != name) store.put(note.copy(title = name, updatedAt = SyncStamp.after(note.updatedAt, now)))
        return name
    }

    /**
     * Drags the memo [id] to [index] among its period's memos (counted before the move). Memos without a
     * place get one first, after the places already given; a place once given is never renumbered, so
     * another device that still has it agrees. Then only the moved memo changes, taking a value between
     * its new neighbours, and its `updatedAt` goes forward so the new place wins elsewhere. Returns
     * whether anything moved.
     */
    fun move(id: UUID, index: Int, store: DiaryStore, now: Instant = Instant.now()): Boolean {
        val note = store.note(id) ?: return false
        val all = mates(note, store).toMutableList()
        val from = all.indexOfFirst { it.id == id }
        if (from < 0) return false
        val at = minOf(maxOf(0, if (index > from) index - 1 else index), all.size - 1)
        if (at == from) return false
        store.transaction {
            // Memos without a place show after the ones with one, so numbering on from the last place keeps the order on screen.
            var next = (all.mapNotNull { it.order }.maxOrNull() ?: -1.0) + 1
            for (i in all.indices) {
                if (all[i].order != null) continue
                all[i] = all[i].copy(order = next)
                next += 1
                store.put(all[i])
            }
            val moved = all.removeAt(from)
            val order = Todos.order(if (at > 0) all[at - 1].order else null, if (at < all.size) all[at].order else null)
            store.put(moved.copy(order = order, updatedAt = SyncStamp.after(moved.updatedAt, now)))
        }
        return true
    }

    /** 앞으로 옮기기 (-1) and 뒤로 옮기기 (1): one place over among its period's memos ([move]). */
    fun moveBy(id: UUID, step: Int, store: DiaryStore, now: Instant = Instant.now()): Boolean {
        val note = store.note(id) ?: return false
        val index = mates(note, store).indexOfFirst { it.id == id }
        if (index < 0) return false
        return move(id, if (step < 0) index - 1 else index + 2, store, now)
    }

    /** Deletes the memo, leaving a tombstone so another device's copy goes too. */
    fun delete(id: UUID, store: DiaryStore, now: Instant = Instant.now()) {
        val note = store.note(id) ?: return
        store.transaction {
            store.deleteNote(id)
            SyncStamp.bury(SyncKind.NOTE, id.swiftString, SyncStamp.after(note.updatedAt, now), store)
        }
    }

    /** Deletes the memo if nobody would miss it ([isDisposable]). Returns whether it went. */
    fun discardIfEmpty(id: UUID, store: DiaryStore, now: Instant = Instant.now()): Boolean {
        val note = store.note(id) ?: return false
        if (!isDisposable(note)) return false
        delete(id, store, now)
        return true
    }

    /** Every attachment the stored memos use, by id; null when a memo cannot be read (it may use any) or the store cannot be read. */
    fun attachmentsInUse(store: DiaryStore): Map<String, MemoAttachments.Ref>? {
        val notes = runCatching { store.notes() }.getOrNull() ?: return null
        val found = mutableMapOf<String, MemoAttachments.Ref>()
        for (note in notes) {
            val text = MemoText.decodeIfReadable(note.body) ?: return null
            for (item in MemoAttachments.attachments(text)) found[item.ref.id] = item.ref
        }
        return found
    }

    /** The keys of every period with a memo worth marking: a memo with words, or one given a name of its own. */
    fun keys(store: DiaryStore): Set<String> = store.notes().filter { !isDisposable(it) }.map { it.periodKey }.toSet()

    /** Whether [period] has a memo worth marking ([keys]), for one period after a change to it. */
    fun isMarked(period: Period, store: DiaryStore): Boolean = notes(period, store).any { !isDisposable(it) }

    fun period(note: DiaryNote, calendar: SimplifyCalendar): Period? = Period.of(note.periodKey, note.scope, calendar)

    /** A line found in a memo for 가져오기: the memo's period and id, and its name where the period has more than its one memo without a name. */
    data class FoundLine(val period: Period, val note: UUID, val name: String?, val line: MemoTodoLine)

    /** Every memo's unticked ToDo lines, newest memo first, for 가져오기. Save the open memo first so lines typed a moment ago count. */
    fun todoLines(calendar: SimplifyCalendar, store: DiaryStore): List<FoundLine> {
        val labels = mutableMapOf<String, Map<UUID, String>>()
        return store.notes().sortedByDescending { it.updatedAt }.flatMap { note ->
            val period = period(note, calendar) ?: return@flatMap emptyList()
            val text = MemoText.decodeIfReadable(note.body) ?: return@flatMap emptyList()
            val slot = SyncKey.note(period.scope, period.key)
            val label = labels.getOrPut(slot) {
                val mates = notes(period, store)
                // A period's one memo without a name goes by the period alone.
                if (mates.size == 1 && mates[0].title.isEmpty()) emptyMap() else mates.map { it.id }.zip(names(mates.map { it.title })).toMap()
            }
            MemoTodoLines.find(text).map { FoundLine(period, note.id, label[note.id], it) }
        }
    }

    /**
     * After the period's last deletion from before several memos per period (a tombstone named by
     * period), even one stamped ahead by a faster clock elsewhere, so the new memo is not taken for the deleted one.
     */
    private fun afterLegacyDeletion(period: Period, store: DiaryStore, now: Instant): Instant {
        val key = SyncKey.note(period.scope, period.key)
        return store.tombstones().filter { it.kindRaw == SyncKind.NOTE.raw && it.key == key }
            .maxOfOrNull { it.deletedAt }?.let { SyncStamp.after(it, now) } ?: now
    }
}
