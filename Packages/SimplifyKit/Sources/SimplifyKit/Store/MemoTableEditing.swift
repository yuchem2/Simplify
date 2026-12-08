import Foundation

/// Editing a memo's tables as the Mac does, on the memo's own letters: the keys that move between
/// cells or would take a table apart (`MemoTables`' rules), and a line partly in a table made a row
/// throughout. The Mac's text view and the phone's editor both make their table edits this way,
/// so the same key stores the same letters.
public enum MemoTableEditing {
    public enum Key: Sendable {
        /// Tab: the next cell (a new row after the last).
        case tab
        /// ⇧Tab: the previous cell.
        case backTab
        /// Return: the same column of the next row, or out of the table under its last row.
        case returnKey
        /// Delete with a caret: nothing at a cell's front; from the line under a table, to its last cell.
        case deleteBackward
    }

    /// What `key` does at `selection`, made in `text`: the selection after it, or nil where the key
    /// works as usual (outside a table, or Delete inside a cell's letters). New letters are plain
    /// letters of the caret's table, line breaks of none, as the Mac's `MemoTableKeys` makes them.
    public static func press(_ key: Key, in text: inout AttributedString, selection: NSRange) -> NSRange? {
        let letters = MemoNSText.make(text)
        let string = letters.string
        let caret = selection.location
        let change: MemoLists.Change?
        var id: String?
        switch key {
        case .deleteBackward:
            guard selection.length == 0 else { return nil }
            let rows = MemoTableLayout.table(in: letters, at: caret)?.rows
            let lineStart = (string as NSString).lineRange(for: NSRange(location: caret, length: 0)).location
            let above = rows == nil && caret > 0 && caret == lineStart ? MemoTableLayout.table(in: letters, at: caret - 1)?.rows : nil
            change = MemoTables.deleteBackward(in: string, rows: rows, above: above, caret: caret)
        case .tab, .backTab, .returnKey:
            guard let table = MemoTableLayout.table(in: letters, at: caret) else { return nil }
            id = table.id
            change = key == .returnKey
                ? MemoTables.returnKey(in: string, rows: table.rows, caret: caret)
                : MemoTables.tab(in: string, rows: table.rows, caret: caret, backward: key == .backTab)
            // In a table these keys are always the table's, even where they change nothing.
            if change == nil { return selection }
        }
        guard let change else { return nil }
        for edit in change.edits {
            guard let range = Range(edit.range, in: text) else { return nil }
            var added = AttributedString(edit.text)
            if let id {
                for index in added.characters.indices where !added.characters[index].isNewline {
                    added[index..<added.characters.index(after: index)][MemoAttributes.Table.self] = id
                }
            }
            text.replaceSubrange(range, with: added)
        }
        let length = (String(text.characters) as NSString).length
        let location = min(change.selection.location, length)
        return NSRange(location: location, length: min(change.selection.length, length - location))
    }

    /// A line partly in a table (letters typed at a row's front, or a line joined to a row) is a
    /// row throughout, of the first table in it. Returns whether anything changed.
    @discardableResult
    public static func keepRowsWhole(_ text: inout AttributedString) -> Bool {
        let fixes = rowFixes(in: text)
        for fix in fixes { text[fix.line][MemoAttributes.Table.self] = fix.id }
        return !fixes.isEmpty
    }

    /// The lines `keepRowsWhole` marks, and the table each joins.
    public static func rowFixes(in text: AttributedString) -> [(line: Range<AttributedString.Index>, id: String)] {
        var fixes: [(line: Range<AttributedString.Index>, id: String)] = []
        for line in MemoTodoLines.lines(in: text) where !line.isEmpty {
            let values = text[line].runs[MemoAttributes.Table.self].map(\.0)
            guard let first = values.compactMap({ $0 }).first, values.contains(where: { $0 != first }) else { continue }
            fixes.append((line, first))
        }
        return fixes
    }
}
