package dev.yoom.simplify.phone.memo

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.yoom.simplify.core.mobile.DayFollow
import dev.yoom.simplify.core.mobile.EditHistory
import dev.yoom.simplify.core.mobile.MemoLocks
import dev.yoom.simplify.core.mobile.MemoSession
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.AttachmentStore
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.Letters
import dev.yoom.simplify.core.store.MemoAlign
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoChips
import dev.yoom.simplify.core.store.MemoFind
import dev.yoom.simplify.core.store.MemoFormat
import dev.yoom.simplify.core.store.MemoLinks
import dev.yoom.simplify.core.store.MemoListEditing
import dev.yoom.simplify.core.store.MemoLists
import dev.yoom.simplify.core.store.MemoMath
import dev.yoom.simplify.core.store.MemoParagraph
import dev.yoom.simplify.core.store.MemoTableEditing
import dev.yoom.simplify.core.store.MemoTableLayout
import dev.yoom.simplify.core.store.MemoTablePaste
import dev.yoom.simplify.core.store.MemoTables
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.MemoTimeline
import dev.yoom.simplify.core.store.MemoTodoLines
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.RangeSet
import dev.yoom.simplify.core.store.TextRange
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.phone.PhoneApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * The phone's memos (Swift's `PhoneMemos`): the period's tabs, the open memo ([MemoSession], which holds
 * the rules that keep words from being lost), saving after a pause, and the format bar's changes. Typing
 * never breaks a formula, an attached file or a table's rows and columns ([MemoLocks]); the 수식 sheet,
 * 첨부 and the 표 menu change them through [MemoSession.put]. Compose state, on the main thread.
 */
class PhoneMemos(private val app: PhoneApp) {
    data class Tab(
        /** Null for the empty memo of a period with none yet, saved on its first letter. */
        val id: UUID?,
        val name: String,
    )

    private val store get() = app.services.diary
    val attachmentStore: AttachmentStore get() = app.services.attachments
    private val session by lazy { MemoSession(app.services.diary) }

    /** This run, for [AttachmentStore.sweep]'s grace. */
    private val launch = UUID.randomUUID().toString().uppercase()

    // What the page shows, copied from the session after each change ([publish]).

    var text by mutableStateOf(AttributedText())
        private set

    /** The letters' version ([MemoSession.version]): the editor shows them again when it moves. */
    var editorVersion by mutableIntStateOf(0)
        private set
    var period by mutableStateOf<Period?>(null)
        private set
    var noteID by mutableStateOf<UUID?>(null)
        private set
    var isUnreadable by mutableStateOf(false)
        private set

    /** The open memo takes typing now: not while another period waits for its letters, nor while diverged. */
    var canEdit by mutableStateOf(true)
        private set
    var isDiverged by mutableStateOf(false)
        private set

    /** The period the page asked for, while the open memo's letters wait to be saved. */
    var waitingPeriod by mutableStateOf<Period?>(null)
        private set
    var tabs by mutableStateOf(emptyList<Tab>())
        private set

    /** A short word under the memo (an edit that was turned back, a save that failed). */
    var notice by mutableStateOf<String?>(null)

    /** The editor's selection, in its letters (UTF-16). */
    var selection by mutableStateOf(TextRange(0, 0))

    /** What the next typed letters take ([dev.yoom.simplify.core.mobile.MemoTyping]); the format bar changes it with nothing picked. */
    var typingAttrs by mutableStateOf(MemoAttrs.NONE)

    /** Bumped to have the editor pick [selection] without the letters shown again. */
    var selectionRequest by mutableIntStateOf(0)
        private set

    /** Bumped to have the editor show its caret (찾기: the place shown) again, nothing picked: the wide panel's view got shorter. */
    var revealRequest by mutableIntStateOf(0)

    /** The caret is in a table's cell: the format bar's table key moves to the next cell. */
    var caretInTable by mutableStateOf(false)
        private set

    /** Set by the editor: puts a syllable still being composed into the memo now. */
    var commitEditor: (() -> Unit)? = null

    /** Set by the editor: a syllable is being composed. */
    var isComposing: (() -> Boolean)? = null

    private var saveJob: Job? = null
    private var readWaits = false
    private var chipsWait = false

    private fun <T> io(block: () -> T): T = runBlocking(Dispatchers.IO) { block() }

    /** Called after this phone changes the store: pages read again, other devices are told. */
    private fun localChanged() {
        app.model.diaryChanged()
        app.sync.localChanged()
    }

    /**
     * How the letters changed since the last publish: by hand ([Step.TYPING], [Step.WORD] for a typed space,
     * [Step.SINGLE] for the format bar, keys and sheets) and kept for 되돌리기; [Step.RESTORE] is 되돌리기 itself;
     * null is everything else (another device's words, a chip redrawn), after which the steps kept no longer fit.
     */
    private enum class Step { TYPING, WORD, SINGLE, RESTORE }

    private fun publish(step: Step? = null) {
        val before = text
        text = session.text.copy()
        editorVersion = session.version
        period = session.period
        noteID = session.noteID
        isUnreadable = session.isUnreadable
        canEdit = session.canEdit
        isDiverged = session.isDiverged
        waitingPeriod = session.waiting?.period
        if (text != before) when (step) {
            null -> history.clear()
            Step.RESTORE -> {}
            else -> history.record(Snapshot(before, startSelection ?: selection), typing = step != Step.SINGLE,
                now = System.currentTimeMillis(), endsWord = step == Step.WORD)
        }
        startSelection = null
        canUndo = history.canUndo
        canRedo = history.canRedo
    }

    // 되돌리기 · 다시 하기

    private data class Snapshot(val text: AttributedText, val selection: TextRange)

    private val history = EditHistory<Snapshot>()

    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    /** The selection as the change under way began: kept from its first [beginChange] (or typing) until it is published. */
    private var startSelection: TextRange? = null

    fun undo() = restore { history.undo(it) }

    fun redo() = restore { history.redo(it) }

    private fun restore(take: (Snapshot) -> Snapshot?) {
        // A syllable being composed goes in first (as its own typing), so 되돌리기 takes it out whole.
        beginChange()
        if (!session.canEdit) return
        val state = take(Snapshot(session.text.copy(), clamped(selection))) ?: return
        handle(session.put(state.text.copy()), state.text)
        selection = state.selection
        session.bump()
        publish(Step.RESTORE)
        caretInTable = isInTableNow
    }

    private fun refreshTabs() {
        tabs = period?.let(::tabs) ?: emptyList()
    }

    // App lifecycle (PhoneApp)

    fun resumed() {
        if (period != null) refreshChips()
    }

    fun paused() {
        tidyChips()
        flush()
    }

    // Tabs

    fun tabs(period: Period): List<Tab> {
        val notes = io { runCatching { Memos.notes(period, store) }.getOrDefault(emptyList()) }
        // One memo without a name of its own goes by the period: 하루, 한 주, 한 달.
        if (notes.isEmpty() || (notes.size == 1 && notes[0].title.isEmpty())) return listOf(Tab(notes.firstOrNull()?.id, periodName(period.scope)))
        return notes.zip(Memos.names(notes.map { it.title })).map { (note, name) -> Tab(note.id, if (note.title.isEmpty()) periodName(period.scope) else name) }
    }

    /** 이름 바꾸기 (`Memos.rename`, the Mac's rule); left as it is when the name typed is the one shown. */
    fun rename(id: UUID, typed: String, shown: String) {
        beginChange()
        val wanted = typed.trim()
        if (wanted == shown || io { Memos.rename(id, wanted, store) } == null) return
        refreshTabs()
        localChanged()
    }

    /** 앞으로 옮기기 (-1) and 뒤로 옮기기 (1): the Mac's places (`Memos.moveBy`). */
    fun move(id: UUID, step: Int) {
        if (!io { Memos.moveBy(id, step, store) }) return
        refreshTabs()
        localChanged()
    }

    /** A tab or header dragged to [index] among its period's memos (the wide screen's panel; `Memos.move`). */
    fun moveTo(id: UUID, index: Int) {
        if (!io { Memos.move(id, index, store) }) return
        refreshTabs()
        localChanged()
    }

    fun canMove(id: UUID): Boolean = io { session.canMove(id) }

    /** 메모 지우기 asks first, as the Mac's: a memo with words, or one that cannot be read. */
    fun asksToDelete(id: UUID): Boolean {
        beginChange()
        val words = if (id == noteID) (if (isUnreadable) null else session.text)
        else io { Memos.note(id, store) }?.let { MemoText.decodeIfReadable(it.body) }
        return words?.let { !MemoText.isBlank(it) } ?: true
    }

    /** 메모 지우기: gone here and, by its tombstone, on other devices; the open memo goes with its letters. */
    fun delete(id: UUID) {
        beginChange()
        val wasOpen = id == noteID
        if (wasOpen) stopSaveTimer()
        if (!io { session.delete(id) }) {
            notice = "메모를 지우지 못했어요. 잠시 뒤 다시 해 주세요."
            return
        }
        localChanged()
        sweepAttachments()
        if (wasOpen) opened() else refreshTabs()
        if (session.waiting != null) inStep()
    }

    // The open memo

    /** Shows [period]'s memo [note], or the one last open there, or its first; unsaved letters that cannot be saved stay. */
    fun open(period: Period, note: UUID? = null) = opening { it.open(period, note) }

    private fun reopenWaiting() = opening { it.reopenWaiting() }

    private fun opening(open: (MemoSession) -> Boolean) {
        beginChange()
        flush()
        if (!io { open(session) }) {
            if (session.isDiverged) notice = DIVERGED else saveFailedHere()
            session.bump()
            publish()
            return
        }
        opened()
    }

    /** The page and the open memo are on the same period: a period still waiting is opened first. */
    private fun inStep(): Boolean {
        if (session.waiting == null) return true
        reopenWaiting()
        return session.waiting == null
    }

    fun choose(id: UUID?) {
        beginChange()
        if (!inStep()) return
        flush()
        if (!io { session.choose(id) }) {
            if (session.isDirty) saveFailedHere()
            return
        }
        opened()
    }

    /** `+ 새 메모`: a new memo in the open period, opened. */
    fun create() {
        beginChange()
        if (!inStep()) return
        flush()
        if (!io { session.create() }) {
            if (session.isDirty) saveFailedHere()
            return
        }
        localChanged()
        opened()
    }

    /** After another memo opened: a fresh caret, and a chip redrawn on opening saved soon. */
    private fun opened() {
        notice = null
        selection = TextRange(0, 0)
        history.clear()
        session.bump()
        publish()
        refreshTabs()
        if (session.isDirty) scheduleSave()
    }

    private fun saveFailedHere() {
        notice = SAVE_FAILED
        scheduleSave()
    }

    // The editor

    /** The editor's committed letters (never mid-syllable), made from the version it last showed. */
    fun editorTyped(typed: AttributedText, selection: TextRange, basedOn: Int) {
        if (startSelection == null) startSelection = this.selection
        this.selection = selection
        val change = session.typed(typed, basedOn) ?: return
        handle(change, typed)
        val word = typed.length > text.length && typed.string.getOrNull(selection.start - 1)?.isWhitespace() == true
        publish(if (word) Step.WORD else Step.TYPING)
    }

    private fun handle(change: MemoSession.Change, typed: AttributedText) {
        when (change) {
            MemoSession.Change.UNCHANGED -> {}
            MemoSession.Change.REFUSED, MemoSession.Change.BLOCKED -> {
                if (change == MemoSession.Change.REFUSED) notice = LOCKED
                // Where the turned-back edit began: the letters both texts start with.
                val before = session.text.string
                val after = typed.string
                var common = 0
                while (common < before.length && common < after.length && before[common] == after[common]) common++
                selection = TextRange(common, common)
            }
            MemoSession.Change.KEPT -> scheduleSave()
        }
    }

    /**
     * Where every change or reading of the letters by the app starts: a syllable still being composed
     * goes into the open memo first, so what follows reads and changes the letters as they are.
     */
    private fun beginChange() {
        commitEditor?.invoke()
        if (startSelection == null) startSelection = selection
        if (readWaits) readAfresh()
        if (chipsWait) refreshChips()
    }

    /** Writing ended (or the page went): letters typed against a chip become words on screen too. */
    fun tidyChips() {
        beginChange()
        if (!io { session.tidyChips() }) return
        publish()
        saved(io { session.flush() })
    }

    /** The way out of a memo changed to a newer version's format elsewhere. */
    fun resolveDiverged(resolution: MemoSession.Resolution) {
        io { session.resolveDiverged(resolution) }
        if (session.isDiverged) {
            notice = "새 메모로 남기지 못했어요. 잠시 뒤 다시 해 주세요."
        } else {
            notice = null
            session.bump()
            publish()
            refreshTabs()
            localChanged()
            if (session.waiting != null) inStep()
        }
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = app.scope.launch {
            delay(1000)
            // Never in the middle of a syllable (committing it would break it up): a moment later.
            if (isComposing?.invoke() == true) return@launch scheduleSave()
            flush()
        }
    }

    private fun stopSaveTimer() {
        saveJob?.cancel()
        saveJob = null
    }

    /** Writes the open memo's typing to the store now (before a sync pass, leaving the tab, going behind). */
    /**
     * Before a sync pass: saves the typing unless a letter is being composed, which a save would cut short
     * (iOS puts the pass off then too). False means the pass should wait.
     */
    fun flushUnlessComposing(): Boolean {
        if (isComposing?.invoke() == true) {
            scheduleSave()
            return false
        }
        flush()
        return true
    }

    fun flush() {
        beginChange()
        stopSaveTimer()
        val before = session.text.copy()
        saved(io { session.flush() })
        // Only a join with another device's words changes the letters; a plain save leaves the editor alone.
        if (session.text != before) session.bump()
        publish()
    }

    private fun saved(result: MemoSession.Save) {
        when (result) {
            MemoSession.Save.Nothing -> {}
            is MemoSession.Save.Saved -> {
                if (result.madeNote) refreshTabs()
                if (notice == SAVE_FAILED) notice = null
                localChanged()
                // The page moved on while the letters waited: open what it shows now.
                if (session.waiting != null) reopenWaiting()
            }
            MemoSession.Save.Failed -> saveFailedHere()
            MemoSession.Save.Diverged -> {
                notice = DIVERGED
                stopSaveTimer()
            }
        }
        publish()
    }

    /** A chip's box in the read view: ticks its ToDo, and the chip with it. */
    fun toggleChip(id: UUID, isDone: Boolean) {
        beginChange()
        flush()
        io { Todos.setDone(id, !isDone, store) }
        io { session.refreshChips() }
        session.bump()
        publish()
        saved(io { session.flush() })
    }

    /** A ToDo changed (here or on another device): the open memo's chips show it, saved soon. Not while composing. */
    fun refreshChips() {
        if (isComposing?.invoke() == true) {
            chipsWait = true
            scheduleSave()
            return
        }
        chipsWait = false
        if (!io { session.refreshChips() }) return
        publish()
        scheduleSave()
    }

    /** A sync pass changed the store: the open memo and tabs read it again, unsaved letters kept on screen. */
    fun readAfresh() = readAfresh(null)

    fun readAfresh(notes: Set<UUID>?) {
        if (isComposing?.invoke() == true) {
            readWaits = true
            scheduleSave()
            return
        }
        readWaits = false
        stopSaveTimer()
        val before = session.text.copy()
        val result = io { session.reload(notes = notes) }
        if (session.text != before) {
            // Kept where it was when the letters around it stay (a sync rarely touches the memo being written).
            selection = TextRange(minOf(selection.start, session.text.length), minOf(selection.end, session.text.length))
        }
        publish()
        refreshTabs()
        saved(result)
    }

    // The format bar

    /** The picked letters, or null for a caret. */
    private val picked: TextRange?
        get() {
            val s = clamped(selection)
            return if (s.isEmpty) null else s
        }

    private fun clamped(range: TextRange): TextRange {
        val length = text.length
        val start = range.start.coerceIn(0, length)
        return TextRange(start, range.end.coerceIn(start, length))
    }

    /** The selection as the Mac's editor holds it (`MemoFormat`): one range, a caret an empty one. */
    private val ranges: List<TextRange> get() = listOf(clamped(selection))

    fun isOn(key: (MemoAttrs) -> Boolean): Boolean {
        val picked = picked ?: return key(typingAttrs)
        return text.runs(picked).all { key(it.attributes) }
    }

    fun toggle(key: (MemoAttrs) -> Boolean, set: (MemoAttrs, Boolean) -> MemoAttrs) {
        beginChange()
        val on = !isOn(key)
        val picked = picked
        if (picked == null) {
            typingAttrs = set(typingAttrs, on)
            return
        }
        edit { it.update(picked) { a -> set(a, on) } }
    }

    /** The value every picked letter (or the next typed letter) has, null when they differ. */
    fun <T> shared(key: (MemoAttrs) -> T): T? {
        val picked = picked ?: return key(typingAttrs)
        return text.runs(picked, key).map { it.first }.toSet().singleOrNull()
    }

    /** 글자색 and 형광펜 (null: none) on the picked letters, or the letters typed next. */
    fun set(change: (MemoAttrs) -> MemoAttrs) {
        beginChange()
        val picked = picked
        if (picked == null) {
            typingAttrs = change(typingAttrs)
            return
        }
        edit { it.update(picked, change) }
    }

    val paragraph: MemoParagraph?
        get() = MemoFormat.lineValue(ranges, text) { it.paragraph }?.value ?: typingAttrs.paragraph

    val align: MemoAlign?
        get() = MemoFormat.lineValue(ranges, text) { it.align }?.value ?: typingAttrs.align

    val isCode: Boolean get() = MemoFormat.isCode(ranges, text, isOn { it.code }, isOn { it.inlineCode })

    /** 제목, 머리말, 부머리말 (null: 본문) on the selection's lines. */
    fun setParagraph(paragraph: MemoParagraph?) {
        beginChange()
        val ranges = ranges
        edit { MemoFormat.setParagraph(paragraph, ranges, it) }
        if (picked == null) typingAttrs = typingAttrs.copy(paragraph = paragraph)
    }

    /** 왼쪽·가운데·오른쪽 정렬 on the lines that can take it. */
    fun setAlign(align: MemoAlign?) {
        beginChange()
        val lines = MemoFormat.alignLines(align, ranges, text)
        if (lines == null) {
            notice = "목록·표·코드·시각 줄은 왼쪽에 둬요."
            return
        }
        if (!lines.isEmpty) edit { it.update(lines) { a -> a.copy(align = align) } }
        if (picked == null) typingAttrs = typingAttrs.copy(align = align)
    }

    /** `{ }`: inline code for letters picked within a line, else a code block. */
    fun toggleCode() {
        beginChange()
        val ranges = ranges
        when (val change = MemoFormat.codeChange(ranges, text, isOn { it.code }, isOn { it.inlineCode })) {
            MemoFormat.CodeChange.StopTypingInline -> typingAttrs = typingAttrs.copy(inlineCode = false)
            is MemoFormat.CodeChange.Inline -> edit { MemoFormat.setInlineCode(change.on, change.range, it) }
            is MemoFormat.CodeChange.Block -> {
                edit { MemoFormat.setCodeBlock(change.on, ranges, it) }
                if (picked == null) typingAttrs = typingAttrs.copy(code = change.on)
            }
        }
    }

    /** 서식 지우기: plain letters again, line styles whole lines at a time. */
    fun clearFormatting() {
        beginChange()
        val ranges = ranges
        val picked = picked
        edit {
            MemoFormat.clearLines(ranges, it)
            if (picked != null) MemoFormat.clear(picked, it)
        }
        typingAttrs = MemoFormat.clear(typingAttrs)
    }

    /** Return, Delete or Tab where it is a table's or a list's key, as on the Mac. False where the key works as usual. */
    fun press(key: MemoSession.Key): Boolean {
        beginChange()
        val after = session.press(key, clamped(selection)) ?: return false
        selection = after
        // A key that only moves the caret (Tab to the next cell) changes no letter: shown all the same.
        session.bump()
        publish(Step.SINGLE)
        caretInTable = isInTableNow
        scheduleSave()
        return true
    }

    private val isInTableNow: Boolean get() = MemoTableLayout.table(text, minOf(selection.start, text.length)) != null

    /** The editor's caret moved (no syllable being composed). */
    fun caretMoved(range: TextRange) {
        selection = range
        startSelection = null
        caretInTable = isInTableNow
    }

    /** The list kind of the line the selection starts on, in a quote or not. */
    val listKind: MemoLists.Kind?
        get() = MemoLists.markerAt(text.string, minOf(selection.start, text.length))?.kind?.takeIf { it != MemoLists.Kind.QUOTE }

    /** 글머리·대시·번호 목록, 인용문: the selection's lines become [kind], or plain lines again. */
    fun setList(kind: MemoLists.Kind) = editLines { string, s -> MemoLists.setKind(kind, string, s) }

    /** 들여쓰기 (1) and 내어쓰기 (-1). */
    fun indentLines(step: Int) = editLines { string, s -> MemoLists.indent(string, s, step, listsOnly = false) }

    private fun editLines(make: (String, TextRange) -> MemoLists.Change?) {
        beginChange()
        // A table row's leading tab is a cell, not a level (the Mac refuses too).
        val lines = MemoFormat.lines(ranges, text)
        if (lines.ranges.any { r -> text.runs(r).any { it.attributes.table != null } }) {
            notice = "표 안에서는 목록을 만들 수 없어요."
            return
        }
        val change = make(text.string, clamped(selection)) ?: return
        if (change.edits.isEmpty()) return
        selection = change.selection
        edit { MemoListEditing.apply(change, it) }
    }

    // Links

    data class LinkTarget(val range: TextRange, val address: String?)

    /** Where 링크's address goes: the picked letters, the link the caret stands in, or the caret; null where no link can go. */
    fun linkTarget(): LinkTarget? {
        beginChange()
        if (!canEdit) return null
        val picked = clamped(selection)
        if (picked.isEmpty) {
            MemoLinks.link(text, picked.start)?.let { return LinkTarget(it.range, it.address) }
            return LinkTarget(picked, null)
        }
        if (!MemoLinks.canTake(text.substring(picked))) return null
        val found = MemoLinks.memoLinks(text, picked)
        return LinkTarget(picked, if (found.size == 1 && found[0].range == picked) found[0].address else null)
    }

    /** 넣기 or 고치기; false for an address no link may hold. */
    fun putLink(typed: String, range: TextRange): Boolean {
        val address = MemoLinks.address(typed) ?: return false
        editLink(range, address)
        return true
    }

    fun removeLink(range: TextRange) = editLink(range, null)

    private fun editLink(range: TextRange, address: String?) {
        beginChange()
        if (address != null && range.isEmpty) {
            val values = typingAttrs.copy(todo = null, todoBox = false, link = address)
            selection = TextRange(range.start + address.length, range.start + address.length)
            edit { if (range.end <= it.length) it.replace(range, AttributedText(address, values)) }
            return
        }
        selection = TextRange(range.end, range.end)
        edit { text ->
            if (range.end > text.length) return@edit
            text.update(range) { it.copy(link = null) }
            if (address == null) return@edit
            for (part in MemoLinks.carried(range, text.string)) text.update(part) { it.copy(link = address) }
        }
    }

    // Find

    /** 찾기 is open: the editor draws the places found. */
    var isFinding by mutableStateOf(false)
    private var query by mutableStateOf("")
    var findQuery: String
        get() = query
        set(value) {
            if (value == query) return
            query = value
            foundIndex = MemoFind.firstIndex(selection.start, found)
        }
    var findReplacement by mutableStateOf("")
    private var foundIndex by mutableStateOf<Int?>(null)

    val found: List<TextRange> get() = MemoFind.matches(query, text)

    /** The place shown, and its number among [found]. */
    val foundPlace: Pair<Int, TextRange>?
        get() {
            val places = found
            if (places.isEmpty()) return null
            val index = foundIndex?.let { minOf(it, places.size - 1) } ?: 0
            return index to places[index]
        }

    /** `3/7`, `없음`, or nothing before a word is typed. */
    val findCount: String
        get() {
            if (query.isEmpty()) return ""
            val place = foundPlace ?: return "없음"
            return "${place.first + 1}/${found.size}"
        }

    fun pick(range: TextRange) {
        selection = range
        startSelection = null
        selectionRequest++
    }

    /** 다음 (1) and 이전 (-1), going round at either end. */
    fun stepFound(by: Int) {
        foundIndex = MemoFind.step(foundPlace?.first, by, found.size)
    }

    /** 바꾸기: the shown place becomes the replacement, as typed there; the next place is shown. */
    fun replaceFound() {
        beginChange()
        val place = foundPlace?.second ?: return
        if (!canEdit || place.end > text.length) return
        val letters = MemoFind.replacement(findReplacement, text.attributesAt(place.start).table != null)
        val before = text
        edit { it.replace(place, AttributedText(letters, it.attributesAt(place.start))) }
        if (text == before) return
        foundIndex = MemoFind.firstIndex(place.start + letters.length, found)
    }

    /** 모두 바꾸기: every place in one change, back to front. */
    fun replaceAllFound() {
        beginChange()
        val places = found
        if (!canEdit || places.isEmpty()) return
        val before = text
        edit { text ->
            for (place in MemoFind.replaceAllOrder(places)) {
                if (place.end > text.length) continue
                val letters = MemoFind.replacement(findReplacement, text.attributesAt(place.start).table != null)
                text.replace(place, AttributedText(letters, text.attributesAt(place.start)))
            }
        }
        if (text != before) notice = "${places.size}곳을 바꿨어요."
    }

    // What goes in

    /** The caret's line becomes a ToDo of [target] (the memo's own period by default) and a chip standing for it. */
    fun makeTodo(target: Period? = null) {
        beginChange()
        if (!inStep()) return
        val period = target ?: period ?: return
        stopSaveTimer()
        val result = io {
            session.makeTodo(selection.start) { title, note -> Todos.add(title, period, note, store)?.let { it.id to it.title } }
        }
        publish()
        when (result) {
            is MemoSession.TodoLine.Made -> {
                localChanged()
                scheduleSave()
            }
            MemoSession.TodoLine.EmptyLine -> notice = "할 일로 만들 줄에 먼저 적어 주세요."
            MemoSession.TodoLine.Locked -> notice = "표·수식·첨부가 있는 줄은 할 일로 만들 수 없어요."
            MemoSession.TodoLine.NotNow -> if (session.isDirty) saveFailedHere()
        }
    }

    /** 할 일 가져오기…, as the Mac's `[[`: a ToDo's chip at the caret, then a space. */
    fun insertChip(id: UUID) {
        beginChange()
        val item = io { Todos.item(id, store) } ?: return
        val piece = MemoChips.chip(item.id, item.title, item.isDone) + AttributedText(" ")
        val at = minOf(selection.start, text.length)
        edit(unlocked = true) {
            it.insert(at, piece)
            selection = TextRange(at + piece.length, at + piece.length)
        }
    }

    fun searchTodos(query: String) = io { Todos.search(query, store = store) }

    /** A new ToDo of the open period, made from 할 일 가져오기's typed words. */
    fun addTodo(title: String): UUID? {
        flush()
        val period = period ?: return null
        return io { Todos.add(title, period, noteID, store) }?.id?.also { localChanged() }
    }

    /** 시각 넣기: `11.03 14:25 ` at the front of the caret's line, or on a new line under it. */
    fun insertTime(now: Instant = Instant.now()) {
        beginChange()
        val period = period ?: return
        val calendar = period.calendar
        val day = MemoTimeline.stampDay(period, calendar.startOfDay(now), period.start)
        val stamp = MemoTimeline.stamp(day, now, calendar)
        val location = selection.start
        edit { text ->
            val string = text.string
            val put = MemoTimeline.insertion(string, Letters.letterCount(string, minOf(location, string.length)), stamp)
            val at = Letters.offset(string, put.offset)
            text.insert(at, AttributedText(put.text))
            val after = Letters.offset(text.string, put.caretAfter)
            selection = TextRange(after, after)
        }
    }

    /** 할 일 › 가져오기's memo lines, read after the open memo is saved so lines just typed count. */
    fun todoLines(calendar: SimplifyCalendar): List<Memos.FoundLine> {
        flush()
        return io { runCatching { Memos.todoLines(calendar, store) }.getOrDefault(emptyList()) }
    }

    /** Changes a stored memo (가져오기's chips): the open one through its rules and save timer, another straight in the store. */
    fun rewrite(note: UUID, change: (AttributedText) -> Unit) {
        if (note == noteID) {
            edit(body = change)
            return
        }
        val saved = io {
            val stored = Memos.note(note, store) ?: return@io false
            val text = MemoText.decodeIfReadable(stored.body) ?: return@io false
            change(text)
            runCatching { Memos.save(text, note, store) }.getOrDefault(false)
        }
        if (saved) localChanged()
    }

    /** Runs a change of the format bar through the memo's rules, then shows it. [unlocked]: the app's own change, kept as made. */
    private fun edit(unlocked: Boolean = false, body: (AttributedText) -> Unit) {
        beginChange()
        if (!session.canEdit) return
        val new = session.text.copy()
        body(new)
        // Nothing changed (a caret's empty line): the editor is left alone, its typing style too.
        if (new == session.text) return
        if (unlocked) {
            handle(session.put(new), new)
        } else {
            session.text = new
            handle(session.textChanged(), new)
        }
        session.bump()
        publish(Step.SINGLE)
    }

    // Tables

    /** The 표 menu: 표 넣기, rows and columns in and out, 표 지우기, as the Mac's. */
    fun table(action: MemoTableEditing.Action) {
        beginChange()
        val selection = clamped(selection)
        edit(unlocked = true) { MemoTableEditing.perform(action, it, selection)?.let { after -> this.selection = after } }
        caretInTable = isInTableNow
    }

    /** 표를 글로 바꾸기: the caret's table's rows lose their mark; the letters stay. */
    fun tableToText() {
        beginChange()
        val caret = minOf(selection.start, text.length)
        edit(unlocked = true) { text ->
            val table = MemoTableLayout.table(text, caret) ?: return@edit
            text.update(RangeSet(table.rows)) { it.copy(table = null) }
        }
        caretInTable = isInTableNow
    }

    /** The caret's table's columns, for 열 지우기 (two are the least). */
    val tableColumns: Int
        get() {
            val table = MemoTableLayout.table(text, minOf(selection.start, text.length)) ?: return 0
            return MemoTables.columnCount(table.rows, text.string)
        }

    /** Paste with a table on the clipboard: HTML, then a Markdown table, then tab-split lines forming a grid. False for anything else. */
    fun pasteTable(html: String?, words: String?): Boolean {
        val pieces = html?.let(MemoTablePaste::htmlTable)?.let { listOf(MemoTablePaste.Piece.Table(it)) }
            ?: words?.let { MemoTablePaste.markdownPieces(it) ?: MemoTablePaste.tabGrid(it)?.let { rows -> listOf(MemoTablePaste.Piece.Table(rows)) } }
            ?: return false
        putTable(MemoTablePaste.memoText(pieces))
        return true
    }

    /** Table rows going in on lines of their own: at the caret, or under the caret's table when it is in one. */
    private fun putTable(letters: AttributedText) {
        beginChange()
        val picked = keepingLocks(clamped(selection), text)
        edit(unlocked = true) { text ->
            val lines = MemoTodoLines.lines(text)
            fun table(line: TextRange) = if (line.isEmpty) null else text.attributesAt(line.start).table
            var place = picked
            var before = false
            var after = false
            val here = lines.indexOfFirst { it.start <= picked.start && picked.start <= it.end }
            if (here >= 0) {
                val id = table(lines[here])
                if (id != null) {
                    var last = here
                    while (last + 1 < lines.size && table(lines[last + 1]) == id) last++
                    place = TextRange(lines[last].end, lines[last].end)
                    before = true
                } else {
                    before = picked.start > lines[here].start
                    val end = lines.lastOrNull { it.start <= picked.end && picked.end <= it.end }?.end ?: picked.end
                    after = picked.end < end
                }
            }
            var added = letters
            if (before) added = AttributedText("\n") + added
            if (after) added = added + AttributedText("\n")
            text.replace(place, added)
            val caret = place.start + added.length - if (after) 1 else 0
            selection = TextRange(caret, caret)
        }
    }

    /** Picked letters that typing may not replace (a formula, a file, a table's rows): what goes in goes after them instead. */
    private fun keepingLocks(picked: TextRange, text: AttributedText): TextRange {
        if (picked.isEmpty) return picked
        val piece = text[picked]
        val locked = piece.runs.any { it.attributes.math || it.attributes.attachment != null || it.attributes.table != null } ||
            piece.string.split("\n").any { MemoMath.displayLaTeX(it) != null }
        return if (locked) TextRange(picked.end, picked.end) else picked
    }

    // Formulas

    /** The 수식 sheet's formula: a new one at the caret, or one tapped while writing. */
    data class FormulaDraft(val latex: String, val isDisplay: Boolean, val editing: MemoMath.StoredFormula?)

    var formulaDraft by mutableStateOf<FormulaDraft?>(null)

    /** 수식 from the format bar: a new formula at the caret; not in a table, whose cells hold words. */
    fun askForFormula() {
        beginChange()
        if (!canEdit) return
        if (isInTableNow) {
            notice = "표 안에는 수식을 넣을 수 없어요."
            return
        }
        formulaDraft = FormulaDraft("", false, null)
    }

    /** A drawn formula tapped while writing: the sheet, to change it or take it away. */
    fun editFormula(formula: MemoMath.StoredFormula) {
        if (!canEdit || formula.latex.end > text.length) return
        formulaDraft = FormulaDraft(text.substring(formula.latex), formula.isDisplay, formula)
    }

    /** The sheet's 넣기 or 고치기; an emptied formula goes. */
    fun putFormula(draft: FormulaDraft) {
        beginChange()
        val caret = selection.start
        val typing = typingAttrs
        var placed = false
        edit(unlocked = true) { text ->
            val after = if (draft.editing != null) MemoMath.replace(draft.editing, draft.latex, text)
            else MemoMath.insert(draft.latex, draft.isDisplay, text, caret, typing)
            if (after != null) {
                selection = TextRange(after, after)
                placed = true
            }
        }
        if (!placed && draft.editing != null && canEdit) notice = "그사이 수식이 바뀌었어요. 수식을 다시 눌러 주세요."
    }

    // Attachments

    /** A card tapped while writing, for its choices (열기, 첨부 지우기); [location] its letter (UTF-16). */
    data class PickedCard(val ref: MemoAttachments.Ref, val location: Int)

    var pickedCard by mutableStateOf<PickedCard?>(null)

    /** Ids another device has and this phone is bringing down (`PhoneSync`). */
    private var attachmentsWaiting = emptySet<String>()

    /** Bumped when a file arrived, went, or started or stopped waiting: cards are drawn again. */
    var attachmentsRevision by mutableIntStateOf(0)
        private set

    sealed interface AttachmentState {
        data class Ready(val size: Long) : AttachmentState
        data object Waiting : AttachmentState
        data object Missing : AttachmentState
    }

    fun state(ref: MemoAttachments.Ref): AttachmentState {
        attachmentStore.size(ref)?.let { return AttachmentState.Ready(it) }
        return if (ref.id in attachmentsWaiting) AttachmentState.Waiting else AttachmentState.Missing
    }

    /** The card's line under the name, as the Mac's. */
    fun status(ref: MemoAttachments.Ref): String = when (val state = state(ref)) {
        is AttachmentState.Ready -> MemoAttachments.sizeText(state.size)
        AttachmentState.Waiting -> "다른 기기에서 받는 중…"
        AttachmentState.Missing -> "파일을 찾을 수 없어요 · 다른 기기에서 다시 맞춰 주세요"
    }

    /** The file to open, or null with the reason said. */
    fun file(ref: MemoAttachments.Ref): File? {
        when (state(ref)) {
            is AttachmentState.Ready -> return attachmentStore.file(ref)
            AttachmentState.Waiting -> notice = "다른 기기에서 받는 중이에요. 다 받으면 열 수 있어요."
            AttachmentState.Missing -> notice = "파일을 찾을 수 없어요. 다른 기기에서 다시 맞춰 주세요."
        }
        return null
    }

    /** 첨부 › 파일 or 사진: each picked document copied in ([AttachmentStore]), then on lines of their own at the caret. */
    fun attach(context: Context, uris: List<Uri>, pictures: Boolean) {
        beginChange()
        if (!canEdit || uris.isEmpty()) return
        val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss", Locale.KOREA).format(Instant.now().atZone(ZoneId.systemDefault()))
        var tooLarge = false
        var failed = false
        val note = noteID
        // Off the main thread: a document in the cloud downloads as it is read.
        app.scope.launch {
            val refs = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    try {
                        val resolver = context.contentResolver
                        val size = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else null }
                        if (size != null && size > MemoAttachments.LIMIT) throw AttachmentStore.AttachmentException(AttachmentStore.Failure.TOO_LARGE)
                        val name = if (pictures) {
                            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(resolver.getType(uri)) ?: "jpg"
                            "이미지 $stamp.$ext"
                        } else {
                            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                                ?: uri.lastPathSegment ?: "file"
                        }
                        // Read no further than the limit: a size the provider would not tell may be a long video.
                        val data = resolver.openInputStream(uri)?.use { it.readNBytes(MemoAttachments.LIMIT.toInt() + 1) }
                            ?: throw AttachmentStore.AttachmentException(AttachmentStore.Failure.UNREADABLE)
                        if (data.size > MemoAttachments.LIMIT) throw AttachmentStore.AttachmentException(AttachmentStore.Failure.TOO_LARGE)
                        attachmentStore.add(data, name)
                    } catch (e: AttachmentStore.AttachmentException) {
                        if (e.failure == AttachmentStore.Failure.TOO_LARGE) tooLarge = true else failed = true
                        null
                    } catch (e: Exception) {
                        failed = true
                        null
                    }
                }
            }
            // Another memo opened meanwhile: the files stay unused and the sweep clears them.
            if (refs.isNotEmpty() && noteID == note && canEdit) {
                beginChange()
                val caret = Letters.letterCount(text.string, minOf(selection.start, text.length))
                edit(unlocked = true) { text ->
                    val made = MemoAttachments.insertion(refs, text, caret)
                    text.insert(Letters.offset(text.string, made.at), made.piece)
                    val after = Letters.offset(text.string, made.caret)
                    selection = TextRange(after, after)
                }
            }
            if (tooLarge) notice = MemoAttachments.LIMIT_MESSAGE else if (failed) notice = "붙이지 못한 파일이 있어요."
        }
    }

    /** 첨부 지우기 on [card]: its letter goes, with its line when nothing else is on it; the file once no memo uses it. */
    fun removeAttachment(card: PickedCard) {
        beginChange()
        edit(unlocked = true) { text ->
            val found = MemoAttachments.attachments(text).firstOrNull { it.ref == card.ref && it.range.start == card.location } ?: return@edit
            val gone = MemoAttachments.removal(found.range, text)
            text.remove(gone)
            selection = TextRange(gone.start, gone.start)
        }
        // Saved first, so the sweep sees the memo without it.
        flush()
        sweepAttachments()
    }

    /** Every attachment the stored memos use (`PhoneSync`). */
    fun attachmentsInUse(): Map<String, MemoAttachments.Ref>? = io { Memos.attachmentsInUse(store) }

    /** Attached files no memo uses are cleared away once their wait is over, as the Mac's. */
    fun sweepAttachments() {
        // The open memo's own files too, in case its last letters are not stored yet.
        val open = MemoAttachments.attachments(text).map { it.ref.id }
        val removed = io { attachmentStore.sweep(Memos.attachmentsInUse(store)?.let { it.keys + open }, launch) }
        if (removed.isNotEmpty()) attachmentsRevision++
    }

    /** After a sync pass: which ids are on their way, and which arrived or went. */
    fun attachmentsSynced(waiting: Set<String>, changed: Set<String>) {
        if (waiting == attachmentsWaiting && changed.isEmpty()) return
        attachmentsWaiting = waiting
        attachmentsRevision++
    }

    companion object {
        const val SAVE_FAILED = "메모를 저장하지 못해서 이 메모에 남아 있어요. 잠시 뒤 다시 저장해요."
        const val DIVERGED = "다른 기기가 이 메모를 이 버전에서 읽을 수 없는 형식으로 바꿨어요. 여기서 쓴 글을 새 메모로 남기거나, 다른 기기 것을 따를 수 있어요."
        const val LOCKED = "수식·첨부와 표의 행·열은 타이핑으로 바꿀 수 없어요. 수식·첨부는 눌러서, 표는 서식 줄의 표 메뉴로 고쳐 주세요."

        fun periodName(scope: PeriodScope) = when (scope) {
            PeriodScope.DAY -> "하루"
            PeriodScope.WEEK -> "한 주"
            PeriodScope.MONTH -> "한 달"
        }

        fun deleteQuestion(name: String) = "‘$name’ 메모를 지우면 쓴 글도 함께 지워져요."

        /** `12월 7일`, `12월 2주차`, `12월`, for the waiting notice. */
        fun name(period: Period) = DayFollow.title(period.start, period.scope, period.calendar).first
    }
}
