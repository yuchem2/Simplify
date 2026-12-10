package dev.yoom.simplify.core.mobile

import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.DiaryStore
import dev.yoom.simplify.core.store.Letters
import dev.yoom.simplify.core.store.MemoChips
import dev.yoom.simplify.core.store.MemoListEditing
import dev.yoom.simplify.core.store.MemoLists
import dev.yoom.simplify.core.store.MemoTableEditing
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.TextRange
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.core.sync.SyncKey
import dev.yoom.simplify.core.sync.SyncMerge
import java.util.UUID

/**
 * The phone's open memo over the diary store (Swift's `MemoSession`): which memo of which period is
 * open, its letters, what was last accepted and last saved. The app's `PhoneMemos` keeps one and adds
 * the screen's parts. Kept here so the paths that can lose words are tested: opening another memo,
 * saving, a refused edit, a chip ticked, a sync arriving.
 *
 * Rules: text the app puts in itself goes through the gate's `load`, never as an edit; a save that
 * fails keeps the letters and blocks switching away from them; letters typed against a chip are kept
 * as words before any chip refresh. Blocking store calls: run it off the main thread.
 */
class MemoSession(store: DiaryStore) {
    var store: DiaryStore = store
        private set
    var period: Period? = null
        private set
    var noteID: UUID? = null
        private set

    /** The letters on screen; the text box writes here, then calls [textChanged]. */
    var text = AttributedText()

    /** Written by a newer version, or damaged: shown empty and never saved over. */
    var isUnreadable = false
        private set

    /** What the store holds for the open memo, as last read or written. */
    var saved = AttributedText()
        private set

    /** The open memo's body exactly as last read or written, to tell whether a sync changed it underneath. */
    private var savedBody: ByteArray? = null
    private val gate = MemoEditGate()

    /** The memo last open in each period this run. */
    private val chosen = mutableMapOf<String, UUID>()

    /** Writes a memo; replaceable so tests can make a save fail. Returns the memo saved into (null while a period's first memo is still blank). */
    var write: (body: AttributedText, note: UUID?, period: Period, store: DiaryStore) -> UUID? = { body, note, period, store ->
        if (note != null && Memos.save(body, note, store)) note else Memos.saveFirst(body, period, store)?.id
    }

    /** Letters not saved yet. */
    val isDirty: Boolean get() = !isUnreadable && period != null && text != saved

    /**
     * Counts the letters' changes other than typing (another memo opened, an edit turned back, chips
     * redrawn, a sync): an editor shows the letters of the version it last took, and what it sends
     * back is an edit only of that version ([typed]).
     */
    var version = 0
        private set

    /** The app changed [text] itself (the format bar): editors show it again. */
    fun bump() { version++ }

    /**
     * An editor's committed letters, made from version [basedOn]. Null, with nothing changed, when a
     * newer version came meanwhile: those letters belong to the memo it showed before.
     */
    fun typed(letters: AttributedText, basedOn: Int): Change? {
        if (basedOn != version) return null
        if (letters == text) return Change.UNCHANGED
        text = letters.copy()
        return textChanged()
    }

    data class Waiting(val period: Period, val note: UUID?)

    /** The period asked for while the open memo's letters could not be saved; until then the memo takes no typing. */
    var waiting: Waiting? = null
        private set

    /** The store holds a body this version cannot read, written since the open memo was read. */
    var isDiverged = false
        private set

    /** The open memo takes typing now. */
    val canEdit: Boolean get() = waiting == null && !isUnreadable && !isDiverged

    private fun title(id: UUID): String? = Todos.item(id, store)?.title

    private fun todo(id: UUID): MemoChips.Current? = Todos.item(id, store)?.let { MemoChips.Current(it.title, it.isDone) }

    /** Each chip's title as last drawn here: letters typed against a chip are told apart by it, not by the ToDo's title now. */
    private var drawn = mutableMapOf<UUID, String>()

    private fun drawnTitle(id: UUID): String? = drawn[id] ?: title(id)

    /** Chips redrawn from their ToDos, letters typed against them kept as words first. True when the text changed. */
    private fun redrawChips(text: AttributedText, keep: (UUID) -> String?): Boolean {
        val tidied = MemoChips.keepWhole(text, keep)
        return MemoChips.refresh(text) { todo(it) } || tidied
    }

    /** The titles [text]'s chips are drawn with, just after a redraw. */
    private fun titles(text: AttributedText): MutableMap<UUID, String> {
        val found = mutableMapOf<UUID, String>()
        for (chip in MemoChips.chips(text)) if (chip.todo.id !in found) title(chip.todo.id)?.let { found[chip.todo.id] = it }
        return found
    }

    private fun notes(period: Period) = runCatching { Memos.notes(period, store) }.getOrDefault(emptyList())

    // Opening

    /** Shows [period]'s memo [note], or the one last open there, or its first. False, with nothing changed, when the open memo's unsaved letters could not be saved first. */
    fun open(period: Period, note: UUID? = null): Boolean {
        val notes = notes(period)
        var id = note ?: chosen[slot(period)]
        if (id != null && notes.none { it.id == id }) id = null
        id = id ?: notes.firstOrNull()?.id
        if (period == this.period && id == noteID) {
            waiting = null
            return true
        }
        if (!leave()) {
            waiting = Waiting(period, note)
            return false
        }
        waiting = null
        this.period = period
        noteID = id
        if (id != null) chosen[slot(period)] = id
        load()
        return true
    }

    /** Another memo of the open period. False when [id] is not one of its memos, or the letters could not be saved first. */
    fun choose(id: UUID?): Boolean {
        val period = period ?: return true
        if (id == noteID) return true
        if (id != null && notes(period).none { it.id == id }) return false
        if (!leave()) return false
        noteID = id
        if (id != null) chosen[slot(period)] = id
        load()
        return true
    }

    /** `+ 새 메모`: a new memo in the open period, opened. False when nothing was made. */
    fun create(): Boolean {
        val period = period ?: return false
        if (!leave()) return false
        val note = runCatching { Memos.create(period, store) }.getOrNull() ?: return false
        noteID = note.id
        chosen[slot(period)] = note.id
        load()
        return true
    }

    /**
     * 메모 지우기 on memo [id] of the open period, with a tombstone. The open memo goes with its unsaved
     * letters (the app asks first), and the one before it opens, or the one after for the first.
     * False, with nothing changed, when the store refused.
     */
    fun delete(id: UUID): Boolean {
        val period = period ?: return false
        val before = notes(period)
        val index = before.indexOfFirst { it.id == id }
        if (index < 0) return false
        if (runCatching { Memos.delete(id, store) }.isFailure) return false
        if (id != noteID) return true
        val rest = before.filter { it.id != id }
        noteID = if (rest.isEmpty()) null else rest[maxOf(0, minOf(index - 1, rest.size - 1))].id
        noteID?.let { chosen[slot(period)] = it } ?: chosen.remove(slot(period))
        load()
        return true
    }

    /** The memo can be put in another place: not one that cannot be read. */
    fun canMove(id: UUID): Boolean {
        if (id == noteID) return !isUnreadable
        val note = runCatching { Memos.note(id, store) }.getOrNull() ?: return false
        return MemoText.decodeIfReadable(note.body) != null
    }

    /** Saves the open memo and lets it go if nobody would miss it. False when its letters could not be saved. */
    private fun leave(): Boolean {
        when (flush()) {
            Save.Failed, Save.Diverged -> return false
            else -> {}
        }
        noteID?.let { id -> runCatching { Memos.discardIfEmpty(id, store) } }
        return true
    }

    /**
     * Reads the open memo. Chips are redrawn from their ToDos, after letters typed against a chip are
     * made words, so no redraw swallows them. A change found here leaves the memo dirty, to be saved.
     */
    private fun load() {
        isDiverged = false
        val id = noteID
        val note = id?.let { runCatching { Memos.note(it, store) }.getOrNull() }
        if (note == null) {
            savedBody = null
            show(AttributedText(), AttributedText(), unreadable = false)
            return
        }
        savedBody = note.body
        val stored = MemoText.decodeIfReadable(note.body)
        if (stored == null) {
            show(AttributedText(), AttributedText(), unreadable = true)
            return
        }
        val fresh = stored.copy()
        // A chip without its ToDo's title in its letters, or whose ToDo changed after the memo was
        // written, was drawn before a rename and is redrawn; letters typed beside one still become words.
        val renamed = MemoChips.chips(fresh).filter { chip ->
            val item = Todos.item(chip.todo.id, store) ?: return@filter false
            val box = if (chip.todo.isDone) MemoChips.DONE_BOX else MemoChips.OPEN_BOX
            !fresh.substring(chip.range).contains("$box ${item.title}") || item.updatedAt > note.updatedAt
        }.map { it.todo.id }.toSet()
        redrawChips(fresh) { if (it in renamed) null else title(it) }
        show(fresh, stored, unreadable = false)
        drawn = titles(fresh)
    }

    private fun show(shown: AttributedText, stored: AttributedText, unreadable: Boolean) {
        isUnreadable = unreadable
        saved = stored
        drawn = mutableMapOf()
        gate.load(shown)
        text = shown
        version++
    }

    // Editing

    enum class Change {
        /** The app's own text, or a reverted edit coming back. */
        UNCHANGED,
        KEPT,
        /** The edit reached a locked line; [text] is back to what was accepted. */
        REFUSED,
        /** The memo takes no typing now ([canEdit]); [text] is back to what was accepted. */
        BLOCKED,
    }

    /** The text box changed [text]. Judged against what was last accepted ([MemoEditGate]). */
    fun textChanged(): Change {
        if (isUnreadable) return Change.UNCHANGED
        if (!canEdit) {
            val accepted = gate.accepted
            if (text == accepted) return Change.UNCHANGED
            text = accepted
            version++
            return Change.BLOCKED
        }
        return when (val outcome = gate.edit(text)) {
            MemoEditGate.Outcome.Unchanged -> Change.UNCHANGED
            MemoEditGate.Outcome.Refused -> {
                text = gate.accepted
                version++
                Change.REFUSED
            }
            is MemoEditGate.Outcome.Accepted -> {
                if (outcome.text != text) {
                    text = outcome.text
                    version++
                }
                Change.KEPT
            }
        }
    }

    /** A change the app makes through its own menu or sheet (a table, a formula, a file): kept as made, past the locks. */
    fun put(changed: AttributedText): Change {
        if (!canEdit) return Change.BLOCKED
        if (changed == text) return Change.UNCHANGED
        gate.load(changed)
        text = changed.copy()
        version++
        return Change.KEPT
    }

    /** The line holds a table row, a formula or an attachment. */
    fun isLocked(line: TextRange): Boolean {
        val piece = text[line]
        return piece.runs.any { MemoLocks.isLocked(it.attributes) } || MemoLocks.isLockedLine(piece)
    }

    /** Undo of a key the session made ([press]): the letters as they were before it. */
    fun restore(letters: AttributedText) {
        if (!canEdit) return
        gate.load(letters)
        text = letters.copy()
        version++
    }

    enum class Key { RETURN, DELETE_BACKWARD, TAB, BACK_TAB }

    /**
     * Return, Delete, Tab or ⇧Tab at [selection], as on the Mac: a table's keys in or under a table,
     * otherwise the list keys. Null where the key works as usual (and where a list change would reach a locked line).
     */
    fun press(key: Key, selection: TextRange): TextRange? {
        if (!canEdit) return null
        var changed = text.copy()
        val tableKey = when (key) {
            Key.RETURN -> MemoTableEditing.Key.RETURN
            Key.DELETE_BACKWARD -> MemoTableEditing.Key.DELETE_BACKWARD
            Key.TAB -> MemoTableEditing.Key.TAB
            Key.BACK_TAB -> MemoTableEditing.Key.BACK_TAB
        }
        var after = MemoTableEditing.press(tableKey, changed, selection)
        if (after == null) {
            // Whatever a table key began and did not finish is let go.
            changed = text.copy()
            val listKey = when (key) {
                Key.RETURN -> MemoListEditing.Key.RETURN
                Key.DELETE_BACKWARD -> MemoListEditing.Key.DELETE_BACKWARD
                Key.TAB -> MemoListEditing.Key.TAB
                Key.BACK_TAB -> MemoListEditing.Key.BACK_TAB
            }
            after = MemoListEditing.press(listKey, changed, selection)
            if (after != null && MemoLocks.lockedLines(text) != MemoLocks.lockedLines(changed)) return null
        }
        if (after == null) return null
        if (changed != text) {
            gate.load(changed)
            text = changed
            version++
        }
        return after
    }

    /** Letters typed against a chip become words on screen too (not while composing). True when the text changed. */
    fun tidyChips(): Boolean {
        val tidied = text.copy()
        if (!MemoChips.keepWhole(tidied) { drawnTitle(it) }) return false
        gate.load(tidied)
        text = tidied
        version++
        return true
    }

    /** After a chip's ToDo was ticked or renamed: chips redrawn, letters typed against them kept as words first. True when the text changed. */
    fun refreshChips(): Boolean {
        val changed = text.copy()
        val redrawn = redrawChips(changed) { drawnTitle(it) }
        drawn = titles(changed)
        if (!redrawn) return false
        gate.load(changed)
        text = changed
        version++
        return true
    }

    // Saving

    sealed interface Save {
        data object Nothing : Save
        /** [madeNote] when the period's first memo was made by this save. */
        data class Saved(val madeNote: Boolean) : Save
        data object Failed : Save
        /** The store holds a body this version cannot read, written since this memo was read: not written over. */
        data object Diverged : Save
    }

    /** Saves letters typed since the last save, letters typed against a chip as words. A failure keeps everything as it is. */
    fun flush(): Save {
        val period = period ?: return Save.Nothing
        if (isUnreadable || text == saved) return Save.Nothing
        var body = text.copy()
        MemoChips.keepWhole(body) { drawnTitle(it) }
        // The period's first memo arrived (a sync) while these letters waited to start it: they join it.
        if (noteID == null) noteID = notes(period).firstOrNull()?.id
        var joined = false
        // Changed underneath since it was read (a sync): never a blind overwrite, the two joined.
        val id = noteID
        val current = id?.let { runCatching { Memos.note(it, store) }.getOrNull() }?.body
        if (id != null && current != null && !current.contentEquals(savedBody)) {
            if (MemoText.decodeIfReadable(current) == null) {
                isDiverged = true
                return Save.Diverged
            }
            val mine = MemoText.encode(body)
            val both = mine?.let { SyncMerge.joined(it, current) }
            if (both == null) {
                // Nothing here to keep: the store's words show.
                load()
                return Save.Nothing
            }
            body = MemoText.decode(both)
            joined = true
        }
        return try {
            // One transaction, so nothing of a failed attempt stays for a later save to carry.
            val savedID = store.transaction { write(body, noteID, period, store) }
            val made = noteID == null && savedID != null
            if (savedID != null) {
                noteID = savedID
                chosen[slot(period)] = savedID
            }
            saved = text.copy()
            savedBody = savedID?.let { runCatching { Memos.note(it, store) }.getOrNull() }?.body
            // A join is shown as stored.
            if (joined) load()
            Save.Saved(made)
        } catch (e: Exception) {
            Save.Failed
        }
    }

    sealed interface TodoLine {
        data class Made(val id: UUID) : TodoLine
        data object EmptyLine : TodoLine
        data object Locked : TodoLine
        /** The memo takes no typing now, or its letters could not be saved first. */
        data object NotNow : TodoLine
    }

    /**
     * The line at [caret] (UTF-16) becomes a ToDo of the open period and a chip standing for it. Saved
     * first, and only then is the line read: a save that joins another device's words changes the
     * letters. [add] makes the ToDo from the line's words, with the memo it is in.
     */
    fun makeTodo(caret: Int, add: (title: String, note: UUID?) -> Pair<UUID, String>?): TodoLine {
        if (!canEdit) return TodoLine.NotNow
        when (flush()) {
            Save.Failed, Save.Diverged -> return TodoLine.NotNow
            else -> {}
        }
        if (!canEdit) return TodoLine.NotNow
        val string = text.string
        val line = MemoLists.lineContent(Letters.lineRange(string, caret.coerceIn(0, string.length)), string)
        val title = text.substring(line).trim { Letters.isWhitespace(it.code) && !Letters.isNewline(it.code) }
        if (title.isEmpty()) return TodoLine.EmptyLine
        if (isLocked(line)) return TodoLine.Locked
        val (id, madeTitle) = add(title, noteID) ?: return TodoLine.NotNow
        text.replace(line, MemoChips.chip(id, madeTitle, isDone = false))
        drawn[id] = madeTitle
        textChanged()
        version++
        return TodoLine.Made(id)
    }

    /** Opens the period asked for while the letters could not be saved, now that they may be. */
    fun reopenWaiting(): Boolean {
        val waiting = waiting ?: return true
        return open(waiting.period, waiting.note)
    }

    enum class Resolution {
        /** The letters here go into a new memo of the period; the other device's stays as it is. */
        SAVE_AS_NEW_MEMO,
        /** The letters here go; the memo shows as the store has it (unreadable here). */
        TAKE_THEIRS,
    }

    /** The way out of [isDiverged]. */
    fun resolveDiverged(resolution: Resolution) {
        val period = period
        if (!isDiverged || period == null) return
        when (resolution) {
            Resolution.SAVE_AS_NEW_MEMO -> {
                val body = text.copy()
                MemoChips.keepWhole(body) { drawnTitle(it) }
                val made = runCatching {
                    store.transaction {
                        val note = Memos.create(period, store)
                        // No empty memo left behind by a half that worked.
                        check(Memos.save(body, note.id, store))
                        note
                    }
                }.getOrNull() ?: return
                isDiverged = false
                noteID = made.id
                chosen[slot(period)] = made.id
                load()
            }
            Resolution.TAKE_THEIRS -> {
                isDiverged = false
                load()
            }
        }
    }

    // Changes from elsewhere

    /**
     * The store changed elsewhere (a widget's tick, another device): read through [fresh] from now on.
     * The open memo is read again only when it is among [notes] (null: any may have changed) and holds
     * no unsaved letters; unsaved letters stay on screen and are saved (joined if need be).
     */
    fun reload(fresh: DiaryStore = store, notes: Set<UUID>? = null): Save {
        store = fresh
        if (isDirty) return flush()
        val period = period
        if (period != null && noteID == null) {
            // The period's first memo may have arrived.
            noteID = notes(period).firstOrNull()?.id
            load()
        } else if (notes == null || noteID == null || noteID in notes) {
            load()
        }
        return Save.Nothing
    }

    companion object {
        fun slot(period: Period): String = SyncKey.note(period.scope, period.key)
    }
}
