import Foundation
import Observation
import SwiftData
import SwiftUI
import SimplifyKit

/// The phone's memos: the period's tabs, the open memo (`MemoSession`, which holds the rules that
/// keep words from being lost), saving after a pause, and the format bar's changes. Formulas and
/// attachments are shown but not changed in this version; a table's cells take typing, its rows and
/// columns stay (`MemoLocks`).
@MainActor
@Observable
final class PhoneMemos {
    struct Tab: Identifiable, Equatable {
        /// Nil for the empty memo of a period with none yet, saved on its first letter.
        var id: UUID?
        var name: String
    }

    let container: ModelContainer
    /// False when the diary store would not open; memos live in memory this run and never sync.
    let isSaved: Bool
    let todos: TodoBook
    private var session: MemoSession
    /// Periods with a memo, for the summary row and the marks.
    private(set) var keys: Set<String> = []
    /// Bumped when a period's memos come, go or are renamed.
    private(set) var revision = 0
    /// A short word under the memo (an edit that was turned back, a save that failed).
    var notice: String?
    @ObservationIgnored private var saveTask: Task<Void, Never>?
    /// Called after this phone changes the store, so other devices can be told (`PhoneSync`).
    @ObservationIgnored var onLocalChange: (() -> Void)? {
        didSet { todos.onChange = onLocalChange }
    }
    @ObservationIgnored private var seenOutsideChange: Date?

    init(container: ModelContainer, isSaved: Bool) {
        self.container = container
        self.isSaved = isSaved
        session = MemoSession(context: container.mainContext)
        todos = TodoBook(context: container.mainContext)
        keys = (try? Memos.keys(in: container.mainContext)) ?? []
        seenOutsideChange = SharedSettings.diaryChangedAt(in: SharedSettings.defaults)
    }

    var period: Period? { session.period }
    var noteID: UUID? { session.noteID }
    var isUnreadable: Bool { session.isUnreadable }
    var text: AttributedString {
        get { session.text }
        set { session.text = newValue }
    }
    private var context: ModelContext { session.context }

    func has(_ period: Period) -> Bool { keys.contains(period.key) }

    /// Memos in `period`, for 메모 n개.
    func count(in period: Period) -> Int {
        _ = revision
        return ((try? Memos.notes(for: period, in: context)) ?? []).count
    }

    // MARK: Tabs

    func tabs(for period: Period) -> [Tab] {
        _ = revision
        let notes = (try? Memos.notes(for: period, in: context)) ?? []
        // One memo without a name of its own goes by the period: 하루, 한 주, 한 달.
        if notes.isEmpty || (notes.count == 1 && notes[0].title.isEmpty) {
            return [Tab(id: notes.first?.id, name: Self.periodName(period.scope))]
        }
        // A memo without a name keeps the period's name beside named ones too, as the mockup's 하루 · 회의록.
        return zip(notes, Memos.names(notes.map(\.title))).map { Tab(id: $0.id, name: $0.title.isEmpty ? Self.periodName(period.scope) : $1) }
    }

    static func periodName(_ scope: PeriodScope) -> String {
        switch scope {
        case .day: WidgetMemo.dayName
        case .week: "한 주"
        case .month: "한 달"
        }
    }

    // MARK: The open memo

    static let saveFailed = "메모를 저장하지 못해서 이 메모에 남아 있어요. 잠시 뒤 다시 저장해요."
    static let diverged = "다른 기기가 이 메모를 이 버전에서 읽을 수 없는 형식으로 바꿨어요. 여기서 쓴 글을 새 메모로 남기거나, 다른 기기 것을 따를 수 있어요."
    static let locked = "표·수식·첨부가 있는 줄은 이 버전에서 보기만 해요. 줄을 바꿔서 쓰거나 Mac에서 고쳐 주세요."

    /// The open memo takes typing now: not while another period waits for its letters to be saved,
    /// nor while the store holds a newer version's body (`MemoSession.canEdit`).
    var canEdit: Bool { session.canEdit }
    var isDiverged: Bool { session.isDiverged }
    /// The period the page asked for, while the open memo's letters wait to be saved.
    var waitingPeriod: Period? { session.waiting?.period }

    /// Shows `period`'s memo `note`, or the one last open there, or its first. When the letters
    /// on screen cannot be saved first, they stay, and the memo takes no typing until they are.
    func open(_ period: Period, note: UUID? = nil) {
        opening { $0.open(period, note: note) }
    }

    /// The period asked for while the letters could not be saved, now that they may be.
    private func reopenWaiting() {
        opening { $0.reopenWaiting() }
    }

    private func opening(_ open: (inout MemoSession) -> Bool) {
        beginChange()
        flush()
        guard open(&session) else {
            if session.isDiverged { notice = Self.diverged } else { saveFailedHere() }
            pushToEditor()
            return
        }
        opened()
    }

    /// The page and the open memo are on the same period: a period still waiting is opened first.
    private func inStep() -> Bool {
        guard session.waiting != nil else { return true }
        reopenWaiting()
        return session.waiting == nil
    }

    func choose(_ id: UUID?) {
        beginChange()
        guard inStep() else { return }
        flush()
        guard session.choose(id) else {
            if session.isDirty { saveFailedHere() }
            return
        }
        opened()
    }

    /// `+ 새 메모`: a new memo in the open period, opened.
    func create() {
        beginChange()
        guard inStep() else { return }
        flush()
        let before = session.noteID
        guard session.create() else {
            if session.isDirty { saveFailedHere() }
            return
        }
        if session.noteID != before { revision += 1 }
        onLocalChange?()
        opened()
    }

    /// After another memo opened: a fresh caret, and a chip redrawn on opening saved soon.
    private func opened() {
        notice = nil
        // A memo left blank and unnamed may have gone (`MemoSession.leave`).
        revision += 1
        selectedRange = NSRange(location: 0, length: 0)
        refreshKeys()
        pushToEditor()
        if session.isDirty { scheduleSave() }
    }

    private func saveFailedHere() {
        notice = Self.saveFailed
        scheduleSave()
    }

    // MARK: The editor

    /// The letters' version (`MemoSession.version`): bumped whenever they change other than by
    /// typing, so the editor shows them (once no syllable is being composed).
    var editorVersion: Int { session.version }
    /// The editor's selection, in its letters (UTF-16).
    @ObservationIgnored var selectedRange = NSRange(location: 0, length: 0)
    /// Set by the editor: changes what the next typed letters take (the format bar with no pick).
    @ObservationIgnored var typing: ((_ change: (inout AttributeContainer) -> Void) -> Void)?
    /// Set by the editor: what the next typed letters take.
    @ObservationIgnored var typingValues: (() -> AttributeContainer)?

    private func pushToEditor() { session.bump() }

    /// The editor's committed letters (never mid-syllable), made from the version it last showed.
    /// Letters from an older version (another memo opened meanwhile) are not an edit of this one;
    /// the editor shows the new version instead.
    func editorTyped(_ typed: AttributedString, selection: NSRange, basedOn version: Int) {
        selectedRange = selection
        guard let change = session.typed(typed, basedOn: version) else { return }
        handle(change, typed: typed)
    }

    /// The letters changed by the format bar: kept and saved soon, or turned back.
    func textChanged() {
        let typed = session.text
        handle(session.textChanged(), typed: typed)
    }

    private func handle(_ change: MemoSession.Change, typed: AttributedString) {
        switch change {
        case .unchanged:
            return
        case .refused, .blocked:
            if change == .refused { notice = Self.locked }
            // Where the turned-back edit began: the letters both texts start with.
            let before = Array(String(session.text.characters).utf16), after = Array(String(typed.characters).utf16)
            var common = 0
            while common < before.count, common < after.count, before[common] == after[common] { common += 1 }
            selectedRange = NSRange(location: common, length: 0)
        case .kept:
            scheduleSave()
        }
    }

    /// Set by the editor: puts a syllable still being composed into the memo now, before the app
    /// opens another memo or changes this one, so it is not taken for an edit of the next.
    @ObservationIgnored var commitEditor: (() -> Void)?
    /// Set by the editor: a syllable is being composed.
    @ObservationIgnored var isComposing: (() -> Bool)?

    /// Where every change or reading of the letters by the app starts (the format bar, making a
    /// ToDo, a chip, another memo or period, a sync, 완료): a syllable still being composed goes
    /// into the open memo first, so what follows reads and changes the letters as they are.
    private func beginChange() {
        commitEditor?()
        // A read put off while the syllable was being composed comes first, then chips put off.
        if readWaits { readAfresh() }
        if chipsWait { refreshChips() }
    }

    /// Writing ended (or the page went): letters typed against a chip become words on screen too.
    func tidyChips() {
        beginChange()
        guard session.tidyChips() else { return }
        pushToEditor()
        saved(session.flush())
    }

    static let savedAsNewFailed = "새 메모로 남기지 못했어요. 잠시 뒤 다시 해 주세요."

    /// The way out of a memo changed to a newer version's format elsewhere.
    func resolveDiverged(_ resolution: MemoSession.Resolution) {
        session.resolveDiverged(resolution)
        if session.isDiverged {
            notice = Self.savedAsNewFailed
        } else {
            notice = nil
            revision += 1
            pushToEditor()
            onLocalChange?()
            // The page may have moved on meanwhile.
            if session.waiting != nil { _ = inStep() }
        }
    }

    private func scheduleSave() {
        saveTask?.cancel()
        saveTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(1))
            guard !Task.isCancelled, let self else { return }
            // Never in the middle of a syllable (committing it would break it up): a moment later.
            if self.isComposing?() == true { return self.scheduleSave() }
            self.flush()
        }
    }

    private func stopSaveTimer() {
        saveTask?.cancel()
        saveTask = nil
    }

    /// Saves letters typed since the last save, now; a syllable still being composed goes in first.
    func flush() {
        beginChange()
        stopSaveTimer()
        let before = session.text
        saved(session.flush())
        // Only a join with another device's words changes the letters; a plain save leaves the
        // editor alone, so nothing resets it between keys.
        if session.text != before { pushToEditor() }
    }

    private func saved(_ result: MemoSession.Save) {
        switch result {
        case .nothing:
            break
        case .saved(let made):
            if made { revision += 1 }
            if notice == Self.saveFailed { notice = nil }
            refreshKeys()
            WidgetRefresh.request()
            onLocalChange?()
            // The page moved on while the letters waited: open what it shows now.
            if session.waiting != nil { reopenWaiting() }
        case .failed:
            saveFailedHere()
        case .diverged:
            // Said once, with its way out; no retries until it is resolved.
            if notice != Self.diverged { notice = Self.diverged }
            stopSaveTimer()
        }
    }

    /// A chip's box in the read view: ticks its ToDo, and the chip with it. Letters typed against
    /// the chip are kept as words first (read view only, so no syllable is being composed).
    func toggleChip(_ todo: MemoTodo) {
        beginChange()
        flush()
        todos.setDone(todo.id, !todo.isDone)
        session.refreshChips()
        pushToEditor()
        saved(session.flush())
    }

    private func refreshKeys() {
        let fresh = (try? Memos.keys(in: context)) ?? keys
        if fresh != keys { keys = fresh }
    }

    /// A redraw of the chips put off while a syllable was being composed (`refreshChips`).
    @ObservationIgnored private var chipsWait = false

    /// A ToDo changed (here or on another device): the open memo's chips show it, saved soon. Not
    /// while a syllable is being composed: redrawn once it is written (`beginChange`), or by the
    /// save timer a moment later.
    func refreshChips() {
        if isComposing?() == true {
            chipsWait = true
            scheduleSave()
            return
        }
        chipsWait = false
        guard session.refreshChips() else { return }
        pushToEditor()
        scheduleSave()
    }

    /// A read of the store put off while a syllable was being composed (`readAfresh`).
    @ObservationIgnored private var readWaits = false

    /// The store changed elsewhere (a widget's tick, another device): read it afresh. The open
    /// memo is read again only when it is among `notes` (nil: any) and has no unsaved letters.
    func readAfresh(notes: Set<UUID>? = nil) {
        // Never in the middle of a syllable (committing it would break it up): read once it is
        // written (`beginChange`), or by the save timer a moment later. Unsaved letters wait too,
        // so nothing is saved through the old context meanwhile.
        if isComposing?() == true {
            readWaits = true
            scheduleSave()
            return
        }
        readWaits = false
        // No save through the old context: the session saves after switching, against what the
        // store holds now.
        stopSaveTimer()
        let fresh = ModelContext(container)
        let before = session.text
        let result = session.reload(fresh, notes: notes)
        todos.use(fresh)
        revision += 1
        refreshKeys()
        if session.text != before { pushToEditor() }
        saved(result)
    }

    /// Coming to the front: a widget may have ticked a ToDo meanwhile.
    func reloadIfChangedElsewhere() {
        let changed = SharedSettings.diaryChangedAt(in: SharedSettings.defaults)
        guard changed != seenOutsideChange else { return }
        seenOutsideChange = changed
        readAfresh()
        onLocalChange?()
    }

    #if DEBUG && targetEnvironment(simulator)
    func storedBodies(_ ids: [UUID]) -> [Data?] {
        ids.map { (try? Memos.note(id: $0, in: context))??.body }
    }
    #endif

    // MARK: The format bar

    /// The picked letters, or nil for a caret.
    private var picked: Range<AttributedString.Index>? {
        guard selectedRange.length > 0, let range = Range(selectedRange, in: text), !range.isEmpty else { return nil }
        return range
    }

    func isOn<K: AttributedStringKey>(_ key: K.Type) -> Bool where K.Value == Bool {
        if let picked { return text[picked].runs[key].allSatisfy { $0.0 == true } }
        return typingValues?()[key] == true
    }

    func toggle<K: AttributedStringKey>(_ key: K.Type) where K.Value == Bool {
        beginChange()
        let on = !isOn(key)
        guard let picked else {
            typing? { $0[key] = on ? true : nil }
            return
        }
        apply { $0[picked][key] = on ? true : nil }
    }

    /// The selection's lines become headings, or plain lines again when they all are.
    func toggleHeading() {
        beginChange()
        let lines = lineRanges()
        let on = !text[lines].runs[MemoAttributes.Paragraph.self].allSatisfy { $0.0 == .heading }
        apply { $0[lines][MemoAttributes.Paragraph.self] = on ? .heading : nil }
    }

    /// Return, Delete or Tab where it is a table's or a list's key, as on the Mac
    /// (`MemoSession.press`). False where the key works as usual.
    func press(_ key: MemoSession.Key) -> Bool {
        beginChange()
        guard let after = session.press(key, selection: selectedRange) else { return false }
        selectedRange = after
        // A key that only moves the caret (Tab to the next cell) changes no letter: shown all the same.
        pushToEditor()
        caretInTable = isInTableNow
        scheduleSave()
        return true
    }

    /// The caret is in a table's cell: the format bar's table key moves to the next cell.
    private(set) var caretInTable = false

    private var isInTableNow: Bool {
        MemoTableLayout.table(in: MemoNSText.make(text), at: min(selectedRange.location, (String(text.characters) as NSString).length)) != nil
    }

    /// The editor's caret moved (no syllable being composed): kept, and whether it is in a table.
    func caretMoved(_ range: NSRange) {
        selectedRange = range
        let inTable = isInTableNow
        if inTable != caretInTable { caretInTable = inTable }
    }

    /// Undo of a table or list key: the letters and the caret as they were.
    func restore(_ letters: AttributedString, selection: NSRange) {
        session.restore(letters)
        selectedRange = selection
        scheduleSave()
    }

    /// The selection's lines become a bulleted list, or plain lines again (`MemoLists.setKind`).
    func toggleList() {
        beginChange()
        // A table row's leading tab is a cell, not a level (the Mac refuses too).
        guard !text[lineRanges()].runs.contains(where: { $0[MemoAttributes.Table.self] != nil }) else {
            notice = "표 안에서는 목록을 만들 수 없어요."
            return
        }
        let change = MemoLists.setKind(.bullet, in: String(text.characters), selection: selectedRange)
        guard !change.edits.isEmpty else { return }
        apply { text in
            for edit in change.edits {
                guard let range = Range(edit.range, in: text) else { return }
                text.replaceSubrange(range, with: AttributedString(edit.text))
            }
        }
        selectedRange = change.selection
    }

    /// The caret's line becomes a ToDo of this period and a chip standing for it (⌘⇧T on the Mac).
    /// The memo is saved first and the line read after (`MemoSession.makeTodo`).
    func makeTodo() {
        beginChange()
        guard inStep(), let period else { return }
        stopSaveTimer()
        // The memo it is in, known after the save (a period's first memo is made by it).
        let result = session.makeTodo(caret: selectedRange.location) { [todos] title, noteID in
            todos.add(title, to: period, sourceNoteID: noteID).map { ($0.id, $0.title) }
        }
        switch result {
        case .made:
            refreshKeys()
            scheduleSave()
        case .emptyLine: notice = "할 일로 만들 줄에 먼저 적어 주세요."
        case .locked: notice = "표·수식·첨부가 있는 줄은 할 일로 만들 수 없어요."
        case .notNow: if session.isDirty { saveFailedHere() }
        }
    }

    /// 할 일 › 가져오기's memo lines, read after the open memo is saved so lines just typed count.
    func todoLines(calendar: Calendar) -> [Memos.FoundLine] {
        flush()
        return (try? Memos.todoLines(calendar: calendar, in: context)) ?? []
    }

    /// Changes a stored memo (가져오기's chips): the open one through its rules and save timer, so
    /// its letters are kept; another straight in the store.
    func rewrite(note id: UUID, _ change: (inout AttributedString) -> Void) {
        if id == noteID {
            apply(change)
            return
        }
        guard let note = (try? Memos.note(id: id, in: context)) ?? nil, var text = MemoText.decodeIfReadable(note.body) else { return }
        change(&text)
        guard (try? Memos.save(text, note: id, in: context)) == true else { context.rollback(); return }
        WidgetRefresh.request()
        onLocalChange?()
    }

    /// Runs a change of the format bar through the memo's rules, then shows it.
    private func apply(_ body: (inout AttributedString) -> Void) {
        beginChange()
        guard canEdit else { return }
        var new = text
        body(&new)
        text = new
        textChanged()
        pushToEditor()
    }

    /// The whole lines the selection touches, without their line breaks.
    private func lineRanges() -> RangeSet<AttributedString.Index> {
        let string = String(text.characters) as NSString
        let lines = string.lineRange(for: NSRange(location: min(selectedRange.location, string.length), length: min(selectedRange.length, string.length - min(selectedRange.location, string.length))))
        var result = RangeSet<AttributedString.Index>()
        string.enumerateSubstrings(in: lines, options: [.byLines, .substringNotRequired]) { _, line, _, _ in
            if let range = Range(line, in: self.text) { result.insert(contentsOf: range) }
        }
        if result.isEmpty, let range = Range(NSRange(location: lines.location, length: 0), in: text) { result.insert(contentsOf: range) }
        return result
    }
}
