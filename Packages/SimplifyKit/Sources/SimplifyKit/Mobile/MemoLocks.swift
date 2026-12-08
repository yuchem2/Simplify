import Foundation

/// What typing in the phone's memo editor does not change: a formula's letters, a `$$ ` formula
/// line and a line holding an attached file stay as they are, letters and formatting (letters may
/// be typed beside a formula); a table's cells take typing as on the Mac, but its rows and columns
/// stay as they are unless a table key changes them (`MemoTableEditing`). An edit that would break
/// any is turned back, and what it would have broken is saved exactly as stored. The 수식 sheet,
/// the 표 menu and 첨부 change them through `MemoSession.put` (docs/MOBILE_SCREENS.md, 메모).
public enum MemoLocks {
    /// The marks a 할 일 line cannot be made from (`MemoSession.isLocked`).
    static func isLocked(_ run: AttributedString.Runs.Run) -> Bool {
        run[MemoAttributes.Table.self] != nil || run[MemoAttributes.Attachment.self] != nil || run[MemoAttributes.Math.self] == true
    }

    /// A line locked whole: a `$$ ` formula line, or an attached file.
    static func isLockedLine(_ line: AttributedSubstring) -> Bool {
        if line.runs.contains(where: { $0[MemoAttributes.Attachment.self] != nil }) { return true }
        // A `$$ ` line in a code block is code, not a formula (`MemoMath.formulas`).
        guard let first = line.runs.first, first[MemoAttributes.Code.self] != true else { return false }
        return MemoMath.displayLaTeX(String(line.characters)) != nil
    }

    /// What must not change, line by line: each formula's letters and a locked line as the store
    /// would write them (`MemoText.encode`), so a change to any of their letters or memo formatting
    /// shows; a table row as its table and its number of cells, so its cells' words may change but
    /// not its shape.
    static func lockedLines(_ text: AttributedString) -> [Data?] {
        var lines: [Data?] = []
        // A table's rows stay one under another: a line put between two rows of one table splits it.
        var tables: [String] = []
        var start = text.startIndex
        while start < text.endIndex {
            var end = start
            while end < text.endIndex, !text.characters[end].isNewline { end = text.characters.index(after: end) }
            let line = text[start..<end]
            start = end < text.endIndex ? text.characters.index(after: end) : end
            for (math, range) in line.runs[MemoAttributes.Math.self] where math == true {
                lines.append(MemoText.encode(AttributedString(line[range])))
            }
            if !isLockedLine(line), let table = line.runs.lazy.compactMap({ $0[MemoAttributes.Table.self] }).first {
                let cells = String(line.characters).components(separatedBy: MemoTables.separator).count
                lines.append(Data("table \(table) \(cells)".utf8))
                if tables.last != table {
                    // Seen before, then left: the table is in two parts now.
                    if tables.contains(table) { lines.append(Data("split \(table)".utf8)) }
                    tables.append(table)
                }
                continue
            }
            if isLockedLine(line) { lines.append(MemoText.encode(AttributedString(line))) }
            // Any other line ends the run of the table above it.
            if let last = tables.last, !last.isEmpty { tables.append("") }
        }
        return lines
    }

    /// The edit from `accepted` to `edited` as it may be kept: letters just typed lose the table,
    /// attachment and formula marks they took from their neighbours (typing on after a table or a
    /// file is ordinary words). Nil when the edit changes a locked line.
    public static func accept(_ edited: AttributedString, after accepted: AttributedString) -> AttributedString? {
        var edited = edited
        if let typed = typedRange(old: accepted, new: edited) {
            let mathScript = edited[typed].runs.filter { $0[MemoAttributes.Math.self] == true }.map(\.range)
            for range in mathScript { edited[range][MemoAttributes.Script.self] = nil }
            edited[typed][MemoAttributes.Table.self] = nil
            edited[typed][MemoAttributes.Attachment.self] = nil
            edited[typed][MemoAttributes.Math.self] = nil
        }
        // Letters typed in a cell (they lost the mark above) or at a row's front are the row's again.
        MemoTableEditing.keepRowsWhole(&edited)
        return lockedLines(accepted) == lockedLines(edited) ? edited : nil
    }

    /// The letters of `new` that are not in `old`: what is left between their common start and end.
    /// A letter is compared with whether it is a formula's, so `x` typed before the formula `xy`
    /// is the new one, not the formula's first letter.
    static func typedRange(old: AttributedString, new: AttributedString) -> Range<AttributedString.Index>? {
        func letters(_ text: AttributedString) -> [Letter] {
            text.runs.flatMap { run in text[run.range].characters.map { Letter(character: $0, isMath: run[MemoAttributes.Math.self] == true) } }
        }
        let a = letters(old), b = letters(new)
        var prefix = 0
        while prefix < a.count, prefix < b.count, a[prefix] == b[prefix] { prefix += 1 }
        var suffix = 0
        while suffix < a.count - prefix, suffix < b.count - prefix, a[a.count - 1 - suffix] == b[b.count - 1 - suffix] { suffix += 1 }
        guard b.count - suffix > prefix else { return nil }
        let start = new.characters.index(new.startIndex, offsetBy: prefix)
        return start..<new.characters.index(new.startIndex, offsetBy: b.count - suffix)
    }

    private struct Letter: Equatable {
        let character: Character
        let isMath: Bool
    }
}

/// The phone memo editor's gate: what was last accepted, and what an edit does to it. Text the app
/// puts in itself (opening another memo, a sync) goes through `load`, never `edit`, so it is never
/// judged against the memo it replaces.
public struct MemoEditGate: Sendable {
    public enum Outcome: Equatable, Sendable {
        /// The text is what was accepted: the app's own change, or a reverted edit coming back.
        case unchanged
        /// The edit is kept, as given here (typed letters may have lost inherited marks).
        case accepted(AttributedString)
        /// The edit reached a locked line; the accepted text stays.
        case refused
    }

    public private(set) var accepted = AttributedString()

    public init() {}

    /// The app shows `text` now (a memo opened, read afresh, a chip ticked).
    public mutating func load(_ text: AttributedString) {
        accepted = text
    }

    public mutating func edit(_ text: AttributedString) -> Outcome {
        guard text != accepted else { return .unchanged }
        guard let kept = MemoLocks.accept(text, after: accepted) else { return .refused }
        accepted = kept
        return .accepted(kept)
    }
}
