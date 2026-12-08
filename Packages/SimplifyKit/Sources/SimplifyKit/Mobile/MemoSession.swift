import Foundation
import SwiftData

/// The phone's open memo over the diary store: which memo of which period is open, its letters,
/// what was last accepted and last saved. The app's `PhoneMemos` keeps one and adds the screen's
/// parts (the selection, the save timer, notices). Kept here so the paths that can lose words are
/// tested: opening another memo, saving, a refused edit, a chip ticked, a sync arriving.
///
/// Rules: text the app puts in itself goes through the gate's `load`, never as an edit; a save
/// that fails keeps the letters and blocks switching away from them; letters typed against a chip
/// are kept as words before any chip refresh.
public struct MemoSession {
    public private(set) var context: ModelContext
    public private(set) var period: Period?
    public private(set) var noteID: UUID?
    /// The letters on screen; the text box writes here, then calls `textChanged`.
    public var text = AttributedString()
    /// Written by a newer version, or damaged: shown empty and never saved over.
    public private(set) var isUnreadable = false
    /// What the store holds for the open memo, as last read or written.
    public private(set) var saved = AttributedString()
    /// The open memo's body exactly as last read or written, to tell whether the store changed
    /// underneath (a sync) before writing over it.
    private var savedBody: Data?
    private var gate = MemoEditGate()
    /// The memo last open in each period this run.
    private var chosen: [String: UUID] = [:]
    /// Writes a memo; replaceable so tests can make a save fail. Returns the memo saved into
    /// (nil while a period's first memo is still blank).
    public var write: (_ body: AttributedString, _ note: UUID?, _ period: Period, _ context: ModelContext) throws -> UUID? = { body, note, period, context in
        if let note, try Memos.save(body, note: note, in: context) { return note }
        return try Memos.saveFirst(body, for: period, in: context)?.id
    }

    public init(context: ModelContext) {
        self.context = context
    }

    /// Letters not saved yet.
    public var isDirty: Bool { !isUnreadable && period != nil && text != saved }

    /// Counts the letters' changes other than typing (another memo opened, an edit turned back,
    /// chips redrawn, a sync): an editor shows the letters of the version it last took, and what it
    /// sends back is an edit only of that version (`typed`).
    public private(set) var version = 0

    /// The app changed `text` itself (the format bar): editors show it again.
    public mutating func bump() { version += 1 }

    /// An editor's committed letters, made from version `basedOn`. Nil, with nothing changed, when
    /// a newer version came meanwhile (another memo opened while a syllable was composed): those
    /// letters belong to the memo it showed before, not to this one.
    public mutating func typed(_ letters: AttributedString, basedOn: Int) -> Change? {
        guard basedOn == version else { return nil }
        guard letters != text else { return .unchanged }
        text = letters
        return textChanged()
    }

    /// The period (and memo) asked for while the open memo's letters could not be saved: opened by
    /// `reopenWaiting` once they are. Until then the open memo takes no typing, so nothing goes
    /// unnoticed into the old period.
    public private(set) var waiting: (period: Period, note: UUID?)?
    /// The store holds a body this version cannot read, written since the open memo was read; the
    /// letters here wait for `resolveDiverged`.
    public private(set) var isDiverged = false

    /// The open memo takes typing now.
    public var canEdit: Bool { waiting == nil && !isUnreadable && !isDiverged }

    private func title(_ id: UUID) -> String? { (try? Todos.item(id, in: context))?.title }

    private func todo(_ id: UUID) -> (title: String, isDone: Bool)? {
        (try? Todos.item(id, in: context)).flatMap { $0.map { ($0.title, $0.isDone) } }
    }

    /// Each chip's title as last drawn here. Letters typed against a chip are told apart by it, not
    /// by the ToDo's title now: a ToDo renamed elsewhere meanwhile is redrawn, not made words.
    private var drawn: [UUID: String] = [:]

    private func drawnTitle(_ id: UUID) -> String? { drawn[id] ?? title(id) }

    /// Chips redrawn from their ToDos, letters typed against them kept as words first (`keep` gives
    /// the title each chip was drawn with). True when the text changed.
    private func redrawChips(_ text: inout AttributedString, keep: (UUID) -> String?) -> Bool {
        let tidied = MemoChips.keepWhole(&text, title: keep)
        return MemoChips.refresh(&text) { todo($0) } || tidied
    }

    /// The titles `text`'s chips are drawn with, just after a redraw.
    private func titles(in text: AttributedString) -> [UUID: String] {
        Dictionary(MemoChips.chips(in: text).compactMap { chip in title(chip.todo.id).map { (chip.todo.id, $0) } },
                   uniquingKeysWith: { first, _ in first })
    }

    // MARK: Opening

    /// Shows `period`'s memo `note`, or the one last open there, or its first. False, with
    /// nothing changed, when the open memo's unsaved letters could not be saved first.
    @discardableResult
    public mutating func open(_ period: Period, note: UUID? = nil) -> Bool {
        let notes = (try? Memos.notes(for: period, in: context)) ?? []
        var id = note ?? chosen[Self.slot(period)]
        if let wanted = id, !notes.contains(where: { $0.id == wanted }) { id = nil }
        id = id ?? notes.first?.id
        guard period != self.period || id != noteID else {
            waiting = nil
            return true
        }
        guard leave() else {
            waiting = (period, note)
            return false
        }
        waiting = nil
        self.period = period
        noteID = id
        if let id { chosen[Self.slot(period)] = id }
        load()
        return true
    }

    /// Another memo of the open period. False when `id` is not one of its memos, or the letters
    /// could not be saved first.
    @discardableResult
    public mutating func choose(_ id: UUID?) -> Bool {
        guard let period, id != noteID else { return true }
        if let id, !((try? Memos.notes(for: period, in: context)) ?? []).contains(where: { $0.id == id }) { return false }
        guard leave() else { return false }
        noteID = id
        if let id { chosen[Self.slot(period)] = id }
        load()
        return true
    }

    /// `+ 새 메모`: a new memo in the open period, opened. False when nothing was made.
    @discardableResult
    public mutating func create() -> Bool {
        guard let period, leave(), let note = try? Memos.create(in: period, in: context) else { return false }
        noteID = note.id
        chosen[Self.slot(period)] = note.id
        load()
        return true
    }

    /// 메모 지우기 on memo `id` of the open period, with a tombstone so other devices lose it too
    /// (`Memos.delete`), as the Mac's. The open memo goes with its unsaved letters (the app asks
    /// first), and the one before it opens, or the one after for the first; another memo goes
    /// while the open one stays as it is. False, with nothing changed, when the store refused.
    @discardableResult
    public mutating func delete(_ id: UUID) -> Bool {
        guard let period else { return false }
        let before = (try? Memos.notes(for: period, in: context)) ?? []
        guard let index = before.firstIndex(where: { $0.id == id }) else { return false }
        do {
            try Memos.delete(id, in: context)
        } catch {
            context.rollback()
            return false
        }
        guard id == noteID else { return true }
        let rest = before.filter { $0.id != id }
        noteID = rest.isEmpty ? nil : rest[max(0, min(index - 1, rest.count - 1))].id
        chosen[Self.slot(period)] = noteID
        load()
        return true
    }

    /// The memo can be put in another place: not one that cannot be read (a newer version's, or
    /// damaged), as the Mac leaves it where it is.
    public func canMove(_ id: UUID) -> Bool {
        if id == noteID { return !isUnreadable }
        guard let note = (try? Memos.note(id: id, in: context)) ?? nil else { return false }
        return MemoText.decodeIfReadable(note.body) != nil
    }

    /// Saves the open memo and lets it go if nobody would miss it (blank, still `새 메모(n)`), as
    /// the Mac's editor does. False when its letters could not be saved.
    private mutating func leave() -> Bool {
        switch flush() {
        case .failed, .diverged: return false
        case .nothing, .saved: break
        }
        if let noteID { _ = try? Memos.discardIfEmpty(noteID, in: context) }
        return true
    }

    /// Reads the open memo. Chips are redrawn from their ToDos, after letters typed against a chip
    /// (by a Mac mid-syllable, say) are made words, so no redraw swallows them. A change found here
    /// leaves the memo dirty, to be saved.
    private mutating func load() {
        isDiverged = false
        guard let noteID, let note = try? Memos.note(id: noteID, in: context) else {
            savedBody = nil
            show(AttributedString(), stored: AttributedString(), unreadable: false)
            return
        }
        savedBody = note.body
        guard let stored = MemoText.decodeIfReadable(note.body) else {
            show(AttributedString(), stored: AttributedString(), unreadable: true)
            return
        }
        var fresh = stored
        // Drawn with titles unknown here: a chip without its ToDo's title in its letters, or whose
        // ToDo changed after the memo was written (a title cut short still fits in the old one),
        // was drawn before a rename, and is redrawn; letters typed beside one still become words.
        let renamed = Set(MemoChips.chips(in: fresh).filter { chip in
            guard let item = try? Todos.item(chip.todo.id, in: context) else { return false }
            let box = chip.todo.isDone ? MemoChips.doneBox : MemoChips.openBox
            return !String(fresh[chip.range].characters).contains("\(box) \(item.title)") || item.updatedAt > note.updatedAt
        }.map(\.todo.id))
        _ = redrawChips(&fresh) { renamed.contains($0) ? nil : title($0) }
        show(fresh, stored: stored, unreadable: false)
        drawn = titles(in: fresh)
    }

    private mutating func show(_ shown: AttributedString, stored: AttributedString, unreadable: Bool) {
        isUnreadable = unreadable
        saved = stored
        // Filled again by `load` for a memo with chips.
        drawn = [:]
        // Before `text`: the text box's change notice for it then finds nothing to judge.
        gate.load(shown)
        text = shown
        version += 1
    }

    // MARK: Editing

    public enum Change: Equatable {
        /// The app's own text, or a reverted edit coming back.
        case unchanged
        case kept
        /// The edit reached a locked line; `text` is back to what was accepted.
        case refused
        /// The memo takes no typing now (`canEdit`); `text` is back to what was accepted.
        case blocked
    }

    /// The text box changed `text`. Judged against what was last accepted (`MemoEditGate`).
    public mutating func textChanged() -> Change {
        guard !isUnreadable else { return .unchanged }
        guard canEdit else {
            guard text != gate.accepted else { return .unchanged }
            text = gate.accepted
            version += 1
            return .blocked
        }
        switch gate.edit(text) {
        case .unchanged:
            return .unchanged
        case .refused:
            text = gate.accepted
            version += 1
            return .refused
        case .accepted(let kept):
            if kept != text {
                text = kept
                version += 1
            }
            return .kept
        }
    }

    /// A change the app makes through its own menu or sheet (a table's rows and columns, a
    /// formula, an attached file): kept as made, past the locks, which only keep typing from
    /// breaking those (`MemoLocks`).
    public mutating func put(_ changed: AttributedString) -> Change {
        guard canEdit else { return .blocked }
        guard changed != text else { return .unchanged }
        gate.load(changed)
        text = changed
        version += 1
        return .kept
    }

    /// The line holds a table row, a formula or an attachment.
    public func isLocked(_ line: Range<AttributedString.Index>) -> Bool {
        text[line].runs.contains(where: MemoLocks.isLocked) || MemoLocks.isLockedLine(text[line])
    }

    /// Undo of a key the session made (`press`): the letters as they were before it.
    public mutating func restore(_ letters: AttributedString) {
        guard canEdit else { return }
        gate.load(letters)
        text = letters
        version += 1
    }

    public enum Key: Sendable {
        case returnKey, deleteBackward, tab, backTab
    }

    /// Return, Delete, Tab or ⇧Tab at `selection`, as on the Mac: a table's keys in or under a table
    /// (`MemoTableEditing`), otherwise the list keys (`MemoListEditing`). Made in the letters, which
    /// the editor then shows with the selection it gives. Nil where the key works as usual (and
    /// where a list change would reach a locked line).
    public mutating func press(_ key: Key, selection: NSRange) -> NSRange? {
        guard canEdit else { return nil }
        var changed = text
        let tableKey: MemoTableEditing.Key = switch key {
        case .returnKey: .returnKey
        case .deleteBackward: .deleteBackward
        case .tab: .tab
        case .backTab: .backTab
        }
        let listKey: MemoListEditing.Key = switch key {
        case .returnKey: .returnKey
        case .deleteBackward: .deleteBackward
        case .tab: .tab
        case .backTab: .backTab
        }
        var after = MemoTableEditing.press(tableKey, in: &changed, selection: selection)
        if after == nil {
            // Whatever a table key began and did not finish is let go.
            changed = text
            after = MemoListEditing.press(listKey, in: &changed, selection: selection)
            if after != nil, MemoLocks.lockedLines(text) != MemoLocks.lockedLines(changed) { return nil }
        }
        guard let after else { return nil }
        if changed != text {
            gate.load(changed)
            text = changed
            version += 1
        }
        return after
    }

    /// Letters typed against a chip become words on screen too. Not while writing, which would
    /// break up a syllable being composed. True when the text changed; `flush` saves it.
    @discardableResult
    public mutating func tidyChips() -> Bool {
        var tidied = text
        guard MemoChips.keepWhole(&tidied, title: { drawnTitle($0) }) else { return false }
        gate.load(tidied)
        text = tidied
        version += 1
        return true
    }

    /// After a chip's ToDo was ticked or renamed: chips redrawn, letters typed against them kept as
    /// words first; `flush` saves it. True when the text changed.
    @discardableResult
    public mutating func refreshChips() -> Bool {
        var changed = text
        let redrawn = redrawChips(&changed) { drawnTitle($0) }
        drawn = titles(in: changed)
        guard redrawn else { return false }
        gate.load(changed)
        text = changed
        version += 1
        return true
    }

    // MARK: Saving

    public enum Save: Equatable {
        case nothing
        /// `madeNote` when the period's first memo was made by this save.
        case saved(madeNote: Bool)
        case failed
        /// The store holds a body this version cannot read, written since this memo was read: it is
        /// not written over, and the letters stay on screen.
        case diverged
    }

    /// Saves letters typed since the last save. Letters typed against a chip are saved as words.
    /// A failure keeps everything as it is, to be tried again.
    @discardableResult
    public mutating func flush() -> Save {
        guard let period, !isUnreadable, text != saved else { return .nothing }
        var body = text
        MemoChips.keepWhole(&body) { drawnTitle($0) }
        // The period's first memo arrived (a sync) while these letters waited to start it: they
        // join it below rather than make a second one.
        if noteID == nil { noteID = (try? Memos.notes(for: period, in: context))?.first?.id }
        var joined = false
        // Changed underneath since it was read (a sync): never a blind overwrite. The letters here
        // go on top of the store's, joined as two devices' words are (`SyncMerge.joined`).
        if let noteID, let current = (try? Memos.note(id: noteID, in: context))??.body, current != savedBody {
            guard MemoText.decodeIfReadable(current) != nil else {
                isDiverged = true
                return .diverged
            }
            if let mine = MemoText.encode(body), let both = SyncMerge.joined(mine, under: current) {
                body = MemoText.decode(both)
                joined = true
            } else {
                // Nothing here to keep: the store's words show.
                load()
                return .nothing
            }
        }
        do {
            let id = try write(body, noteID, period, context)
            let made = noteID == nil && id != nil
            if let id {
                noteID = id
                chosen[Self.slot(period)] = id
            }
            saved = text
            savedBody = id.flatMap { (try? Memos.note(id: $0, in: context))??.body }
            // A join is shown as stored.
            if joined { load() }
            return .saved(madeNote: made)
        } catch {
            // Nothing of the failed attempt stays in the context for a later save to carry.
            context.rollback()
            return .failed
        }
    }

    public enum TodoLine: Equatable {
        case made(UUID)
        case emptyLine
        case locked
        /// The memo takes no typing now, or its letters could not be saved first.
        case notNow
    }

    /// The line at `caret` (UTF-16) becomes a ToDo of the open period and a chip standing for it
    /// (⌘⇧T on the Mac). Saved first, and only then is the line read: a save that joins another
    /// device's words changes the letters, so a line found before it could be the wrong one.
    /// `add` makes the ToDo from the line's words, with the memo it is in (known after the save).
    public mutating func makeTodo(caret: Int, add: (_ title: String, _ note: UUID?) -> (id: UUID, title: String)?) -> TodoLine {
        guard canEdit else { return .notNow }
        switch flush() {
        case .failed, .diverged: return .notNow
        case .nothing, .saved: break
        }
        guard canEdit else { return .notNow }
        let string = String(text.characters) as NSString
        let lineRange = MemoLists.lineContent(of: string.lineRange(for: NSRange(location: min(max(0, caret), string.length), length: 0)), in: string)
        guard let line = Range(lineRange, in: text) else { return .notNow }
        let title = String(text[line].characters).trimmingCharacters(in: .whitespaces)
        guard !title.isEmpty else { return .emptyLine }
        guard !isLocked(line) else { return .locked }
        guard let made = add(title, noteID) else { return .notNow }
        text.replaceSubrange(line, with: MemoChips.chip(id: made.id, title: made.title, isDone: false))
        drawn[made.id] = made.title
        _ = textChanged()
        version += 1
        return .made(made.id)
    }

    /// Opens the period asked for while the letters could not be saved, now that they may be.
    @discardableResult
    public mutating func reopenWaiting() -> Bool {
        guard let waiting else { return true }
        return open(waiting.period, note: waiting.note)
    }

    public enum Resolution: Sendable {
        /// The letters here go into a new memo of the period; the other device's stays as it is.
        case saveAsNewMemo
        /// The letters here go; the memo shows as the store has it (unreadable here).
        case takeTheirs
    }

    /// The way out of `isDiverged`.
    public mutating func resolveDiverged(_ resolution: Resolution) {
        guard isDiverged, let period else { return }
        switch resolution {
        case .saveAsNewMemo:
            var body = text
            MemoChips.keepWhole(&body) { drawnTitle($0) }
            guard let note = try? Memos.create(in: period, in: context) else {
                context.rollback()
                return
            }
            guard (try? Memos.save(body, note: note.id, in: context)) == true else {
                // No empty memo left behind by the half that worked.
                try? Memos.delete(note.id, in: context)
                context.rollback()
                return
            }
            isDiverged = false
            noteID = note.id
            chosen[Self.slot(period)] = note.id
            load()
        case .takeTheirs:
            isDiverged = false
            load()
        }
    }

    // MARK: Changes from elsewhere

    /// The store changed elsewhere (a widget's tick, another device): read through `fresh` from
    /// now on. The open memo is read again only when it is among `notes` (nil: any may have
    /// changed) and holds no unsaved letters; unsaved letters stay on screen and are saved later.
    /// Returns what saving the unsaved letters did.
    @discardableResult
    public mutating func reload(_ fresh: ModelContext, notes: Set<UUID>? = nil) -> Save {
        // The fresh context first, so a save below sees what the store holds now.
        context = fresh
        // Unsaved letters stay on screen: saved (joined if the memo changed meanwhile) or kept.
        if isDirty { return flush() }
        if let period, noteID == nil {
            // The period's first memo may have arrived.
            noteID = (try? Memos.notes(for: period, in: context))?.first?.id
            load()
        } else if notes.map({ noteID.map($0.contains) ?? true }) ?? true {
            load()
        }
        return .nothing
    }

    static func slot(_ period: Period) -> String { SyncKey.note(scope: period.scope, periodKey: period.key) }
}
