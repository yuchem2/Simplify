import Foundation
import Observation
import SwiftData
import SwiftUI
import UniformTypeIdentifiers
import SimplifyKit

/// The phone's memos: the period's tabs, the open memo (`MemoSession`, which holds the rules that
/// keep words from being lost), saving after a pause, and the format bar's changes. Typing never
/// breaks a formula, an attached file or a table's rows and columns (`MemoLocks`); the 수식 sheet,
/// 첨부 and the 표 menu change them through `MemoSession.put`.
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
    /// A memo is being written (its editor is up): the iPad's calendar leaves it the keys, and its rule thickens.
    var isWriting = false
    @ObservationIgnored private var saveTask: Task<Void, Never>?
    /// Called after this phone changes the store, so other devices can be told (`PhoneSync`).
    @ObservationIgnored var onLocalChange: (() -> Void)? {
        didSet { todos.onChange = onLocalChange }
    }
    @ObservationIgnored private var seenOutsideChange: Date?
    /// Clears away attached files no memo uses; not in sample runs, whose memos are not the stored ones.
    @ObservationIgnored private let sweepsAttachments: Bool
    /// The attached files here: the App Group's `Attachments`, as the Mac's.
    let attachmentStore = AttachmentStore.shared()
        ?? AttachmentStore(root: URL.applicationSupportDirectory.appending(path: AttachmentStore.folderName, directoryHint: .isDirectory))
    /// This run, for `MemoAttachments.sweep`'s grace.
    @ObservationIgnored private let launch = UUID().uuidString

    init(container: ModelContainer, isSaved: Bool, sweepsAttachments: Bool = false) {
        self.container = container
        self.isSaved = isSaved
        self.sweepsAttachments = sweepsAttachments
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

    /// The period a note belongs to, for "10월 23일 메모" under a ToDo made from it.
    func period(ofNote id: UUID, calendar: Calendar) -> Period? {
        guard let note = try? Memos.note(id: id, in: context) else { return nil }
        return Memos.period(of: note, calendar: calendar)
    }

    /// The name a memo goes by beside its period (`11월 4일 · 회의록`); nil for a period's one memo
    /// without a name of its own, as on the Mac.
    func label(ofNote id: UUID, calendar: Calendar) -> String? {
        guard let period = period(ofNote: id, calendar: calendar) else { return nil }
        let tabs = tabs(for: period)
        if tabs.count == 1, tabs[0].name == Self.periodName(period.scope) { return nil }
        return tabs.first { $0.id == id }?.name
    }

    /// Opens `id` among `period`'s memos (a ToDo's 메모 열기); the period's memo page opens on it.
    func choose(_ id: UUID?, in period: Period) {
        open(period, note: id)
    }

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

    // MARK: The tab menu

    /// 이름 바꾸기 (`Memos.rename`, the Mac's rule). Left as it is when the name typed is the one
    /// shown, so a memo going by its period's name (하루) does not take it as its own.
    func rename(_ id: UUID, to typed: String, shown: String) {
        beginChange()
        let wanted = typed.trimmingCharacters(in: .whitespacesAndNewlines)
        guard wanted != shown, (try? Memos.rename(id, to: wanted, in: context)) != nil else { return }
        revision += 1
        refreshKeys()
        onLocalChange?()
    }

    /// 앞으로 옮기기 (-1) and 뒤로 옮기기 (1): the Mac's places (`Memos.move`).
    func move(_ id: UUID, by step: Int) {
        guard (try? Memos.move(id, by: step, in: context)) == true else { return }
        revision += 1
        onLocalChange?()
    }

    func canMove(_ id: UUID) -> Bool { session.canMove(id) }

    static func deleteQuestion(_ name: String) -> String { "‘\(name)’ 메모를 지우면 쓴 글도 함께 지워져요." }

    /// 메모 지우기 asks first, as the Mac's: a memo with words, or one that cannot be read.
    func asksToDelete(_ id: UUID) -> Bool {
        beginChange()
        let words = id == noteID ? (isUnreadable ? nil : text)
            : ((try? Memos.note(id: id, in: context)) ?? nil).flatMap { MemoText.decodeIfReadable($0.body) }
        return words.map { !MemoText.isBlank($0) } ?? true
    }

    /// 메모 지우기: gone here and, by its tombstone, on other devices (`MemoSession.delete`). The
    /// open memo goes with its letters, and the one before it opens.
    func delete(_ id: UUID) {
        beginChange()
        confirmingDelete = nil
        if renaming == id { renaming = nil }
        let wasOpen = id == noteID
        if wasOpen { stopSaveTimer() }
        guard session.delete(id) else {
            notice = "메모를 지우지 못했어요. 잠시 뒤 다시 해 주세요."
            return
        }
        WidgetRefresh.request()
        onLocalChange?()
        sweepAttachments()
        if wasOpen { opened() } else { revision += 1; refreshKeys() }
        if session.waiting != nil { _ = inStep() }
    }

    // MARK: The open memo

    static let saveFailed = "메모를 저장하지 못해서 이 메모에 남아 있어요. 잠시 뒤 다시 저장해요."
    static let diverged = "다른 기기가 이 메모를 이 버전에서 읽을 수 없는 형식으로 바꿨어요. 여기서 쓴 글을 새 메모로 남기거나, 다른 기기 것을 따를 수 있어요."
    static let locked = "수식·첨부와 표의 행·열은 타이핑으로 바꿀 수 없어요. 수식·첨부는 눌러서, 표는 서식 줄의 표 메뉴로 고쳐 주세요."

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

    // MARK: The iPad panel's tabs and headers (the Mac's `MemoTabsRow`, as its `MemoDraft` asks)

    /// The memo whose name is being changed in its tab, and the name as typed.
    var renaming: UUID?
    var renameText = ""
    /// 메모 지우기 being asked in the panel, for a memo with words.
    var confirmingDelete: UUID?
    /// The name the renamed tab showed, so a memo going by its period's name does not take it.
    @ObservationIgnored private var renamedFrom = ""
    /// Takes the keyboard from the editor; the panel's memo moves elsewhere (the layout switch).
    @ObservationIgnored var resignEditor: (() -> Void)?
    /// The Mac's tabs ask the book behind the draft; here they are one.
    var book: PhoneMemos { self }

    /// Opens another memo of the open period.
    func select(_ id: UUID?) {
        guard id != noteID else { return }
        if renaming != nil { commitRename(toBody: false) }
        confirmingDelete = nil
        choose(id)
    }

    /// `+ 새 메모`: a new memo, its name in its tab ready to change.
    func newMemo() {
        if renaming != nil { commitRename(toBody: false) }
        confirmingDelete = nil
        let before = noteID
        create()
        if let id = noteID, id != before { startRenaming(id) }
    }

    /// 메모 지우기: straight away for a memo with no words, otherwise asked in the panel first.
    func askToDelete(_ id: UUID) {
        if asksToDelete(id) { confirmingDelete = id } else { delete(id) }
    }

    /// Starts changing memo `id`'s name in its tab; the empty memo of a period with none (`id`
    /// nil) is made first.
    func startRenaming(_ id: UUID?) {
        guard let period else { return }
        guard let id else {
            flush()
            if let noteID { startRenaming(noteID) } else { newMemo() }
            return
        }
        if id != noteID { choose(id) }
        renamedFrom = tabs(for: period).first { $0.id == id }?.name ?? Memos.defaultName
        renameText = renamedFrom
        renaming = id
    }

    /// Return or the name losing focus: the name as typed (`rename`). The phone's editor takes the
    /// keyboard by its own tap, so `toBody` asks nothing more here.
    func commitRename(toBody: Bool) {
        guard let id = renaming else { return }
        renaming = nil
        rename(id, to: renameText, shown: renamedFrom)
    }

    /// Esc: the name as it was.
    func cancelRename() {
        renaming = nil
    }

    /// Drags memo `id` to `index` among its period's tabs (counted before the move, `Memos.move`).
    func move(_ id: UUID, to index: Int) {
        guard (try? Memos.move(id, to: index, in: context)) == true else { return }
        revision += 1
        onLocalChange?()
    }

    func canMove(_ id: UUID?) -> Bool { id.map(canMove) ?? false }

    /// Another memo's letters as stored, for 모아 보기; nil for one that cannot be read.
    func shownText(note id: UUID?) -> AttributedString? {
        guard let id else { return AttributedString() }
        if id == noteID { return isUnreadable ? nil : text }
        return ((try? Memos.note(id: id, in: context)) ?? nil).flatMap { MemoText.decodeIfReadable($0.body) }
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

    /// The format bar's last change (`apply`): the letters and selection before it, and the version
    /// it made. The editor shows that version as an undo step instead of clearing its undo.
    @ObservationIgnored var undoable: (letters: AttributedString, selection: NSRange, version: Int)?
    /// Set by the editor: its undo manager, for the format bar's 되돌리기 · 다시 하기.
    @ObservationIgnored var undoManager: (() -> UndoManager?)?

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

    /// The selection as the Mac's editor holds it (`MemoFormat`): one range, a caret an empty one.
    private var ranges: MemoFormat.Ranges {
        if let range = Range(selectedRange, in: text) { return [range] }
        return [text.endIndex..<text.endIndex]
    }

    /// The value every picked letter (or the next typed letter) has, nil when they differ.
    func shared<K: AttributedStringKey>(_ key: K.Type) -> K.Value? where K.Value: Hashable & Sendable {
        if let picked { let values = Set(text[picked].runs[key].map(\.0)); return values.count == 1 ? values.first! : nil }
        return typingValues?()[key]
    }

    /// 글자색 and 형광펜 (nil: none) on the picked letters, or the letters typed next.
    func set<K: AttributedStringKey>(_ key: K.Type, _ value: K.Value?) where K.Value: Sendable {
        beginChange()
        guard let picked else {
            typing? { $0[key] = value }
            return
        }
        apply { $0[picked][key] = value }
    }

    /// The style the selection's lines share (`MemoFormat.lineValue`), for the bar's marks.
    var paragraph: MemoParagraph? {
        MemoFormat.lineValue(MemoAttributes.Paragraph.self, ranges, in: text) ?? typingValues?()[MemoAttributes.Paragraph.self]
    }

    var align: MemoAlign? {
        MemoFormat.lineValue(MemoAttributes.Align.self, ranges, in: text) ?? typingValues?()[MemoAttributes.Align.self]
    }

    var isCode: Bool {
        MemoFormat.isCode(ranges, in: text, codeOn: isOn(MemoAttributes.Code.self), inlineOn: isOn(MemoAttributes.InlineCode.self))
    }

    /// 제목, 머리말, 부머리말 (nil: 본문) on the selection's lines, as the Mac's ⌥⌘1–0.
    func setParagraph(_ paragraph: MemoParagraph?) {
        beginChange()
        let ranges = self.ranges
        apply { MemoFormat.setParagraph(paragraph, ranges, in: &$0) }
        // An empty line types in the style it was given.
        if picked == nil { typing? { $0[MemoAttributes.Paragraph.self] = paragraph } }
    }

    /// 왼쪽·가운데·오른쪽 정렬 on the lines that can take it (`MemoFormat.alignLines`).
    func setAlign(_ align: MemoAlign?) {
        beginChange()
        guard let lines = MemoFormat.alignLines(for: align, ranges, in: text) else {
            notice = "목록·표·코드·시각 줄은 왼쪽에 둬요."
            return
        }
        if !lines.isEmpty { apply { $0[lines][MemoAttributes.Align.self] = align } }
        if picked == nil { typing? { $0[MemoAttributes.Align.self] = align } }
    }

    /// `{ }`: inline code for letters picked within a line, else a code block (`MemoFormat.codeChange`).
    func toggleCode() {
        beginChange()
        let ranges = self.ranges
        switch MemoFormat.codeChange(ranges, in: text, codeOn: isOn(MemoAttributes.Code.self), inlineOn: isOn(MemoAttributes.InlineCode.self)) {
        case .stopTypingInline:
            typing? { $0[MemoAttributes.InlineCode.self] = nil }
        case .inline(let pick, let on):
            apply { MemoFormat.setInlineCode(on, pick, in: &$0) }
        case .block(let on):
            apply { MemoFormat.setCodeBlock(on, ranges, in: &$0) }
            if picked == nil { typing? { $0[MemoAttributes.Code.self] = on ? true : nil } }
        }
    }

    /// 서식 지우기: plain letters again, line styles whole lines at a time (`MemoFormat.clear`).
    func clearFormatting() {
        beginChange()
        let ranges = self.ranges, picked = self.picked
        apply { text in
            MemoFormat.clearLines(ranges, in: &text)
            if let picked { MemoFormat.clear(picked, in: &text) }
        }
        typing? { MemoFormat.clear(&$0) }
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

    /// The list kind of the line the selection starts on, in a quote or not (the Mac's `listKind`).
    var listKind: MemoLists.Kind? {
        MemoLists.marker(in: String(text.characters), at: selectedRange.location).flatMap { $0.kind == .quote ? nil : $0.kind }
    }

    /// 글머리·대시·번호 목록, 인용문: the selection's lines become `kind`, or plain lines again
    /// when they all are (`MemoLists.setKind`), made as the Mac's text view makes them.
    func setList(_ kind: MemoLists.Kind) {
        editLines { MemoLists.setKind(kind, in: $0, selection: $1) }
    }

    /// 들여쓰기 (1) and 내어쓰기 (-1): list items a level, other lines by a leading tab (⌘] ⌘[).
    func indentLines(by step: Int) {
        editLines { MemoLists.indent(in: $0, selection: $1, by: step, listsOnly: false) }
    }

    private func editLines(_ make: (String, NSRange) -> MemoLists.Change?) {
        beginChange()
        // A table row's leading tab is a cell, not a level (the Mac refuses too).
        guard !text[MemoFormat.lines(of: ranges, in: text)].runs.contains(where: { $0[MemoAttributes.Table.self] != nil }) else {
            notice = "표 안에서는 목록을 만들 수 없어요."
            return
        }
        guard let change = make(String(text.characters), selectedRange), !change.edits.isEmpty else { return }
        selectedRange = change.selection
        apply { MemoListEditing.apply(change, to: &$0) }
    }

    // MARK: Links

    /// Where ⌘K's address goes: the picked letters (one line, one cell, no file) and the link
    /// already on all of them; with a caret, the link it stands in, or the caret itself, where the
    /// address goes in. Nil where no link can go.
    func linkTarget() -> (range: NSRange, address: String?)? {
        beginChange()
        guard canEdit else { return nil }
        let letters = MemoNSText.make(text)
        let length = letters.length
        let picked = NSRange(location: min(selectedRange.location, length), length: max(0, min(selectedRange.length, length - min(selectedRange.location, length))))
        if picked.length == 0 {
            if let link = MemoLinks.link(in: letters, caret: picked.location) { return (link.range, link.address) }
            return (picked, nil)
        }
        guard MemoLinks.canTake((letters.string as NSString).substring(with: picked)) else { return nil }
        let found = MemoLinks.memoLinks(in: letters, range: picked)
        return (picked, found.count == 1 && found[0].range == picked ? found[0].address : nil)
    }

    /// 넣기 or 고치기: the typed address on the letters, or in at the caret as a link. False for an
    /// address no link may hold.
    func putLink(_ typed: String, on range: NSRange) -> Bool {
        guard let address = MemoLinks.address(typed) else { return false }
        editLink(range, address)
        return true
    }

    /// 링크 지우기: the letters stay, plain.
    func removeLink(on range: NSRange) { editLink(range, nil) }

    /// The Mac's `editLink`: the caret after the letters, so typing goes on past the link.
    private func editLink(_ range: NSRange, _ address: String?) {
        beginChange()
        if let address, range.length == 0 {
            var values = typingValues?() ?? AttributeContainer()
            values[MemoAttributes.Todo.self] = nil
            values[MemoAttributes.TodoBox.self] = nil
            values[MemoAttributes.Link.self] = address
            selectedRange = NSRange(location: range.location + (address as NSString).length, length: 0)
            apply { text in
                guard let at = Range(range, in: text) else { return }
                text.replaceSubrange(at, with: AttributedString(address, attributes: values))
            }
            return
        }
        selectedRange = NSRange(location: NSMaxRange(range), length: 0)
        apply { text in
            guard let at = Range(range, in: text) else { return }
            text[at][MemoAttributes.Link.self] = nil
            guard let address else { return }
            for part in MemoLinks.carried(range, in: String(text.characters) as NSString) {
                if let letters = Range(part, in: text) { text[letters][MemoAttributes.Link.self] = address }
            }
        }
    }

    // MARK: Find

    /// 찾기 is open: the editor draws the places found.
    var isFinding = false
    /// The words looked for (`MemoFind`), and what 바꾸기 puts in.
    var findQuery = "" {
        didSet { if findQuery != oldValue { foundIndex = MemoFind.firstIndex(from: selectedRange.location, in: found) } }
    }
    var findReplacement = ""
    private var foundIndex: Int?

    /// Every place found in the open memo, front to back (UTF-16).
    var found: [NSRange] { MemoFind.matches(of: findQuery, in: text) }

    /// The place shown, and its number among `found`.
    var foundPlace: (index: Int, range: NSRange)? {
        let places = found
        guard !places.isEmpty else { return nil }
        let index = foundIndex.map { min($0, places.count - 1) } ?? 0
        return (index, places[index])
    }

    /// `3/7`, `없음`, or nothing before a word is typed (the Mac's).
    var findCount: String {
        guard !findQuery.isEmpty else { return "" }
        guard let place = foundPlace else { return "없음" }
        return "\(place.index + 1)/\(found.count)"
    }

    /// Bumped to have the editor pick `selectedRange` without the letters shown again (찾기 closing
    /// on the place it showed).
    private(set) var selectionRequest = 0

    func pick(_ range: NSRange) {
        selectedRange = range
        selectionRequest += 1
    }

    /// 다음 (1) and 이전 (-1), going round at either end.
    func stepFound(_ by: Int) {
        foundIndex = MemoFind.step(foundPlace?.index, by: by, count: found.count)
    }

    /// 바꾸기: the shown place becomes the replacement, as typed there (its first letter's
    /// formatting), and the next place is shown.
    func replaceFound() {
        beginChange()
        guard canEdit, let place = foundPlace?.range, let range = Range(place, in: text) else { return }
        let letters = MemoFind.replacement(findReplacement, inTable: text.runs[range.lowerBound][MemoAttributes.Table.self] != nil)
        let before = text
        apply { $0.replaceSubrange(range, with: AttributedString(letters, attributes: $0.runs[range.lowerBound].attributes)) }
        guard text != before else { return }
        foundIndex = MemoFind.firstIndex(from: place.location + (letters as NSString).length, in: found)
    }

    /// 모두 바꾸기: every place in one change, back to front so each is still where it was found.
    func replaceAllFound() {
        beginChange()
        let places = found
        guard canEdit, !places.isEmpty else { return }
        let before = text
        apply { text in
            for place in MemoFind.replaceAllOrder(places) {
                guard let range = Range(place, in: text) else { continue }
                let letters = MemoFind.replacement(findReplacement, inTable: text.runs[range.lowerBound][MemoAttributes.Table.self] != nil)
                text.replaceSubrange(range, with: AttributedString(letters, attributes: text.runs[range.lowerBound].attributes))
            }
        }
        if text != before { notice = "\(places.count)곳을 바꿨어요." }
    }

    /// The caret's line becomes a ToDo of this period and a chip standing for it (⌘⇧T on the Mac).
    /// The memo is saved first and the line read after (`MemoSession.makeTodo`).
    /// `target`: another period than the memo's own for the new ToDo (its week or month, as the
    /// Mac's ⌘⇧T offers).
    func makeTodo(in target: Period? = nil) {
        beginChange()
        guard inStep(), let period = target ?? period else { return }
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

    /// 할 일 가져오기…, as the Mac's `[[`: a ToDo's chip at the caret, then a space.
    func insertChip(_ id: UUID) {
        beginChange()
        guard let item = todos.item(id) else { return }
        var piece = MemoChips.chip(id: item.id, title: item.title, isDone: item.isDone)
        piece.append(AttributedString(" "))
        let location = selectedRange.location
        apply(unlocked: true) { text in
            let offset = Self.characters(before: location, in: text)
            text.insert(piece, at: text.characters.index(text.startIndex, offsetBy: offset))
            let after = text.characters.index(text.startIndex, offsetBy: offset + piece.characters.count)
            selectedRange = NSRange(location: Self.utf16(after, in: text), length: 0)
        }
    }

    /// 시각 넣기, as the Mac's ⌃⌘T: `11.03 14:25 ` at the front of the caret's line, or on a new
    /// line under it when the line has words. A week or month memo names today, or its first day
    /// when today is outside it.
    func insertTime(now: Date = .now) {
        beginChange()
        guard let period else { return }
        let calendar = period.calendar
        let day = MemoTimeline.stampDay(for: period, today: calendar.startOfDay(for: now), chosen: period.start)
        let stamp = MemoTimeline.stamp(day: day, now: now, calendar: calendar)
        let location = selectedRange.location
        apply { text in
            let put = MemoTimeline.insertion(in: String(text.characters), caret: Self.characters(before: location, in: text), stamp: stamp)
            text.insert(AttributedString(put.text), at: text.characters.index(text.startIndex, offsetBy: put.offset))
            let after = text.characters.index(text.startIndex, offsetBy: min(put.caretAfter, text.characters.count))
            selectedRange = NSRange(location: Self.utf16(after, in: text), length: 0)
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

    /// Runs a change of the format bar through the memo's rules, then shows it. `unlocked`: the
    /// app's own change of a formula, a file or a table's shape, kept as made (`MemoSession.put`).
    private func apply(unlocked: Bool = false, _ body: (inout AttributedString) -> Void) {
        beginChange()
        guard canEdit else { return }
        // Before `body`, which may move the selection.
        let before = text, selection = selectedRange
        var new = text
        body(&new)
        // Nothing changed (a caret's empty line): the editor is left alone, its typing style too.
        guard new != text else { return }
        if unlocked {
            handle(session.put(new), typed: new)
        } else {
            text = new
            textChanged()
        }
        pushToEditor()
        // Turned back by the memo's rules: nothing to undo.
        if text != before { undoable = (before, selection, editorVersion) }
    }

    /// A place in the letters (UTF-16) as a count of characters, which the attachment rules count in.
    private static func characters(before location: Int, in text: AttributedString) -> Int {
        guard let place = Range(NSRange(location: location, length: 0), in: text) else { return text.characters.count }
        return text.characters.distance(from: text.startIndex, to: place.lowerBound)
    }

    private static func utf16(_ index: AttributedString.Index, in text: AttributedString) -> Int {
        String(text[text.startIndex..<index].characters).utf16.count
    }

    // MARK: Tables

    /// The 표 menu (`MemoTableEditing.perform`): 표 넣기, rows and columns in and out, 표 지우기, as the Mac's.
    func table(_ action: MemoTableEditing.Action) {
        beginChange()
        let selection = selectedRange
        apply(unlocked: true) { text in
            if let after = MemoTableEditing.perform(action, in: &text, selection: selection) { selectedRange = after }
        }
        caretInTable = isInTableNow
    }

    /// 표를 글로 바꾸기, as the Mac's: the caret's table's rows lose their mark; the letters stay,
    /// lines of tab-split words.
    func tableToText() {
        beginChange()
        guard let caret = Range(NSRange(location: selectedRange.location, length: 0), in: text)?.lowerBound else { return }
        apply(unlocked: true) { text in
            let lines = MemoTodoLines.lines(in: text)
            func id(_ line: Range<AttributedString.Index>) -> String? { line.isEmpty ? nil : text.runs[line.lowerBound][MemoAttributes.Table.self] }
            guard let here = lines.firstIndex(where: { $0.lowerBound <= caret && caret <= $0.upperBound }), let table = id(lines[here]) else { return }
            var first = here, last = here
            while first > 0, id(lines[first - 1]) == table { first -= 1 }
            while last + 1 < lines.count, id(lines[last + 1]) == table { last += 1 }
            text[RangeSet(lines[first...last])][MemoAttributes.Table.self] = nil
        }
        caretInTable = isInTableNow
    }

    // MARK: Tables through the clipboard (the Mac's `MemoTableClipboard`)

    /// The clipboard as this memo's own copy last left it: its words paste back as words, never
    /// read again as a grid (a memo's tab-aligned lines are not a table).
    @ObservationIgnored var ownCopy: Int?

    /// What copy or cut puts on the clipboard with a table's rows picked: tab-split words
    /// (spreadsheets take them as cells), HTML with a `<table>` (the 메모 app, Pages, the web) and
    /// the memo's own letters, which paste back here whole. Nil when no table is picked, for the
    /// text view's own copy.
    func tableClip() -> [String: Any]? {
        guard let range = Range(selectedRange, in: text) else { return nil }
        let piece = AttributedString(text[range])
        guard MemoTablePaste.holdsTable(piece) else { return nil }
        var item: [String: Any] = [UTType.utf8PlainText.identifier: MemoAttachments.plainText(piece)]
        // Marked UTF-8: an HTML reader that is not told reads Latin-1, and Korean breaks.
        if let html = NotesHTML.fragment(piece) { item[UTType.html.identifier] = "<meta charset=\"utf-8\">" + html }
        if let data = MemoTablePaste.clip(piece) { item[MemoTablePaste.pasteboardType] = data }
        return item
    }

    /// Paste with a table on the clipboard, first that fits: the memo's own letters; a table in
    /// HTML (the 메모 app, Excel, Numbers, Google Sheets, web pages); a Markdown table; lines split
    /// by tabs that form a grid. False for anything else, which pastes as the text view always has.
    func pasteTable() -> Bool {
        let board = UIPasteboard.general
        let letters: AttributedString
        if let data = board.data(forPasteboardType: MemoTablePaste.pasteboardType), let own = MemoTablePaste.unclip(data), MemoTablePaste.holdsTable(own) {
            letters = own
        } else if board.changeCount == ownCopy {
            return false
        } else if let pieces = Self.tablePieces(board) {
            letters = MemoTablePaste.memoText(pieces)
        } else {
            return false
        }
        putTable(letters)
        return true
    }

    private static func tablePieces(_ board: UIPasteboard) -> [MemoTablePaste.Piece]? {
        if let html = board.data(forPasteboardType: UTType.html.identifier).map({ String(decoding: $0, as: UTF8.self) }),
           let rows = MemoTablePaste.htmlTable(html) {
            return [.table(rows)]
        }
        guard let words = board.string else { return nil }
        if let pieces = MemoTablePaste.markdownPieces(words) { return pieces }
        return MemoTablePaste.tabGrid(words).map { [.table($0)] }
    }

    /// Table rows going in on lines of their own: at the caret, or under the caret's table when it
    /// is in one (a table never splits another).
    private func putTable(_ letters: AttributedString) {
        beginChange()
        let picked = Self.keepingLocks(selectedRange, in: text)
        apply(unlocked: true) { text in
            guard let range = Range(picked, in: text) else { return }
            let lines = MemoTodoLines.lines(in: text)
            func table(_ line: Range<AttributedString.Index>) -> String? { line.isEmpty ? nil : text.runs[line.lowerBound][MemoAttributes.Table.self] }
            var place = range
            var before = false, after = false
            if let here = lines.firstIndex(where: { $0.lowerBound <= range.lowerBound && range.lowerBound <= $0.upperBound }) {
                if let id = table(lines[here]) {
                    var last = here
                    while last + 1 < lines.count, table(lines[last + 1]) == id { last += 1 }
                    place = lines[last].upperBound..<lines[last].upperBound
                    before = true
                } else {
                    before = range.lowerBound > lines[here].lowerBound
                    let end = lines.last { $0.lowerBound <= range.upperBound && range.upperBound <= $0.upperBound }?.upperBound ?? range.upperBound
                    after = range.upperBound < end
                }
            }
            var added = letters
            if before { added = AttributedString("\n") + added }
            if after { added += AttributedString("\n") }
            let start = Self.utf16(place.lowerBound, in: text)
            text.replaceSubrange(place, with: added)
            selectedRange = NSRange(location: start + String(added.characters).utf16.count - (after ? 1 : 0), length: 0)
        }
    }

    /// Picked letters that typing may not replace (a formula, an attached file, a table's rows):
    /// what goes in goes after them instead of over them, as `MemoLocks` keeps them from typing.
    static func keepingLocks(_ picked: NSRange, in text: AttributedString) -> NSRange {
        guard picked.length > 0, let range = Range(picked, in: text) else { return picked }
        let piece = AttributedString(text[range])
        let locked = piece.runs.contains { $0[MemoAttributes.Math.self] == true || $0[MemoAttributes.Attachment.self] != nil || $0[MemoAttributes.Table.self] != nil }
            || String(piece.characters).split(separator: "\n").contains { MemoMath.displayLaTeX($0) != nil }
        return locked ? NSRange(location: NSMaxRange(picked), length: 0) : picked
    }

    /// The caret's table's columns, for 열 지우기 (two are the least).
    var tableColumns: Int {
        let letters = MemoNSText.make(text)
        guard let table = MemoTableLayout.table(in: letters, at: min(selectedRange.location, letters.length)) else { return 0 }
        return MemoTables.columnCount(of: table.rows, in: letters.string as NSString)
    }

    // MARK: Formulas

    /// The 수식 sheet's formula: a new one at the caret, or one tapped while writing.
    struct FormulaDraft: Identifiable {
        let id = UUID()
        var latex: String
        var isDisplay: Bool
        /// The formula being changed; nil for a new one.
        let editing: MemoMath.StoredFormula?
    }

    /// The 수식 sheet is open on it.
    var formulaDraft: FormulaDraft?

    /// 수식 from the format bar: a new formula at the caret; not in a table, whose cells hold words.
    func askForFormula() {
        beginChange()
        guard canEdit else { return }
        guard !isInTableNow else {
            notice = "표 안에는 수식을 넣을 수 없어요."
            return
        }
        formulaDraft = FormulaDraft(latex: "", isDisplay: false, editing: nil)
    }

    /// A drawn formula tapped while writing: the sheet, to change it or take it away.
    func editFormula(_ formula: MemoMath.StoredFormula) {
        let letters = String(text.characters) as NSString
        guard canEdit, NSMaxRange(formula.latex) <= letters.length else { return }
        formulaDraft = FormulaDraft(latex: letters.substring(with: formula.latex), isDisplay: formula.isDisplay, editing: formula)
    }

    /// The sheet's 넣기 or 고치기; an emptied formula goes (`MemoMath.insert`, `replace`).
    func putFormula(_ draft: FormulaDraft) {
        beginChange()
        let caret = selectedRange.location, typing = typingValues?() ?? AttributeContainer()
        var placed = false
        apply(unlocked: true) { text in
            let after = if let editing = draft.editing { MemoMath.replace(editing, with: draft.latex, in: &text) }
                else { MemoMath.insert(draft.latex, display: draft.isDisplay, in: &text, at: caret, typing: typing) }
            guard let after else { return }
            selectedRange = NSRange(location: after, length: 0)
            placed = true
        }
        if !placed, draft.editing != nil, canEdit { notice = "그사이 수식이 바뀌었어요. 수식을 다시 눌러 주세요." }
    }

    // MARK: Attachments

    /// A card tapped while writing, for its choices (열기, 첨부 지우기).
    struct PickedCard: Identifiable {
        let ref: MemoAttachments.Ref
        /// Its letter, in the memo's letters (UTF-16).
        let location: Int
        var id: Int { location }
    }

    var pickedCard: PickedCard?
    /// Ids another device has and this phone is bringing down (`PhoneSync`).
    private(set) var attachmentsWaiting: Set<String> = []
    /// Bumped when a file arrived, went, or started or stopped waiting: cards are drawn again.
    private(set) var attachmentsRevision = 0

    enum AttachmentState: Equatable {
        case ready(size: Int64)
        case waiting
        case missing
    }

    /// Here, on its way from another device, or nowhere (the Mac's card states).
    func state(_ ref: MemoAttachments.Ref) -> AttachmentState {
        _ = attachmentsRevision
        if let size = attachmentStore.size(ref) { return .ready(size: size) }
        return attachmentsWaiting.contains(ref.id) ? .waiting : .missing
    }

    /// The card's line under the name, as the Mac's.
    func status(_ ref: MemoAttachments.Ref) -> String {
        switch state(ref) {
        case .ready(let size): MemoAttachments.sizeText(size)
        case .waiting: "다른 기기에서 받는 중…"
        case .missing: "파일을 찾을 수 없어요 · 다른 기기에서 다시 맞춰 주세요"
        }
    }

    /// The file to open, or nil with the reason said.
    func file(_ ref: MemoAttachments.Ref) -> URL? {
        switch state(ref) {
        case .ready: return attachmentStore.url(for: ref)
        case .waiting: notice = "다른 기기에서 받는 중이에요. 다 받으면 열 수 있어요."
        case .missing: notice = "파일을 찾을 수 없어요. 다른 기기에서 다시 맞춰 주세요."
        }
        return nil
    }

    /// 첨부 › 파일: each file copied in (`AttachmentStore`), then on lines of their own at the caret.
    func attach(files urls: [URL]) {
        beginChange()
        guard canEdit else { return }
        var refs: [MemoAttachments.Ref] = []
        var tooLarge = false, failed = false
        for url in urls {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            do {
                refs.append(try attachmentStore.add(copying: url))
            } catch AttachmentStore.Failure.tooLarge {
                tooLarge = true
            } catch {
                failed = true
            }
        }
        put(refs, tooLarge: tooLarge, failed: failed)
    }

    /// 첨부 › 사진: each picture's data, named as the Mac names a pasted one.
    func attach(pictures: [(data: Data, fileExtension: String)], failed: Bool) {
        beginChange()
        guard canEdit else { return }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "ko_KR")
        formatter.dateFormat = "yyyy-MM-dd HH.mm.ss"
        let stamp = formatter.string(from: .now)
        var refs: [MemoAttachments.Ref] = []
        var tooLarge = false, failed = failed
        for picture in pictures {
            do {
                refs.append(try attachmentStore.add(data: picture.data, name: "이미지 \(stamp).\(picture.fileExtension)"))
            } catch AttachmentStore.Failure.tooLarge {
                tooLarge = true
            } catch {
                failed = true
            }
        }
        put(refs, tooLarge: tooLarge, failed: failed)
    }

    private func put(_ refs: [MemoAttachments.Ref], tooLarge: Bool, failed: Bool) {
        if !refs.isEmpty {
            let caret = Self.characters(before: selectedRange.location, in: text)
            apply(unlocked: true) { text in
                let made = MemoAttachments.insertion(of: refs, in: text, at: caret)
                text.insert(made.piece, at: text.characters.index(text.startIndex, offsetBy: made.at))
                selectedRange = NSRange(location: Self.utf16(text.characters.index(text.startIndex, offsetBy: min(made.caret, text.characters.count)), in: text),
                                        length: 0)
            }
        }
        if tooLarge { notice = MemoAttachments.limitMessage } else if failed { notice = "붙이지 못한 파일이 있어요." }
    }

    /// 첨부 지우기 on `card`: its letter goes, with its line when nothing else is on it; the file is
    /// cleared away once no memo uses it. Only that file: a memo read again meanwhile may hold
    /// another one where the card was.
    func removeAttachment(_ card: PickedCard) {
        beginChange()
        apply(unlocked: true) { text in
            guard let found = MemoAttachments.attachments(in: text).first(where: {
                $0.ref == card.ref && Self.utf16($0.range.lowerBound, in: text) == card.location
            }) else { return }
            let gone = MemoAttachments.removal(of: found.range, in: text)
            let start = Self.utf16(gone.lowerBound, in: text)
            text.removeSubrange(gone)
            selectedRange = NSRange(location: start, length: 0)
        }
        // Saved first, so the sweep sees the memo without it.
        flush()
        sweepAttachments()
    }

    /// Every attachment the stored memos use (`PhoneSync`).
    func attachmentsInUse() -> [String: MemoAttachments.Ref]? { Memos.attachmentsInUse(in: context) }

    /// Attached files no memo uses are cleared away once their wait is over, as the Mac's: when a
    /// memo or a card goes, at launch, and after another device's memos arrive.
    func sweepAttachments() {
        guard sweepsAttachments, isSaved else { return }
        // The open memo's own files too, in case its last letters are not stored yet.
        let open = MemoAttachments.attachments(in: text).map(\.ref.id)
        if !attachmentStore.sweep(referenced: attachmentsInUse().map { Set($0.keys).union(open) }, launch: launch).isEmpty { attachmentsRevision += 1 }
    }

    /// After a sync pass: which ids are on their way, and which arrived or went.
    func attachmentsSynced(waiting: Set<String>, changed: Set<String>) {
        guard waiting != attachmentsWaiting || !changed.isEmpty else { return }
        attachmentsWaiting = waiting
        attachmentsRevision += 1
    }
}
