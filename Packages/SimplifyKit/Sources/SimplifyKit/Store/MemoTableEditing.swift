import Foundation

/// Editing a memo's tables as the Mac does, on the memo's own letters: the keys that move between
/// cells or would take a table apart (`MemoTables`' rules), the 표 menu's items, and a line partly
/// in a table made a row throughout. The Mac's text view and the phone's editor both make their table edits this way,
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
        return apply(change, id: id, to: &text)
    }

    /// The 표 menu's items (the Mac's 서식 menu and right-click menu).
    public enum Action: Sendable {
        case insert
        case rowAbove, rowBelow, columnLeft, columnRight
        case deleteRow, deleteColumn
        /// 표를 글로 바꾸기: the rows lose their mark, no letter changes; the app makes it itself.
        case toText
        case deleteTable
    }

    /// What `action` does at `caret` in `letters`, and the table its new letters are rows of (a new
    /// id for 표 넣기). Nil where it makes none: 표 넣기 in a table, an item outside one, a column
    /// taken from two, or 표를 글로 바꾸기. The Mac's text view and the phone's editor both ask here.
    public static func change(_ action: Action, in letters: NSAttributedString, caret: Int) -> (change: MemoLists.Change, id: String)? {
        let string = letters.string
        if action == .insert {
            guard MemoTableLayout.table(in: letters, at: caret) == nil else { return nil }
            return (MemoTables.newTable(in: string, caret: caret), String(UUID().uuidString.prefix(8)).lowercased())
        }
        guard let table = MemoTableLayout.table(in: letters, at: caret),
              let here = MemoTables.cell(at: caret, rows: table.rows, in: string as NSString) else { return nil }
        let change: MemoLists.Change? = switch action {
        case .insert, .toText: nil
        case .rowAbove: MemoTables.insertRow(rows: table.rows, at: here.row, below: false, in: string)
        case .rowBelow: MemoTables.insertRow(rows: table.rows, at: here.row, below: true, in: string)
        case .columnLeft: MemoTables.insertColumn(rows: table.rows, at: here.column, right: false, caretRow: here.row, in: string)
        case .columnRight: MemoTables.insertColumn(rows: table.rows, at: here.column, right: true, caretRow: here.row, in: string)
        case .deleteRow: MemoTables.deleteRow(rows: table.rows, at: here.row, in: string)
        case .deleteColumn: MemoTables.deleteColumn(rows: table.rows, at: here.column, caretRow: here.row, in: string)
        case .deleteTable: MemoTables.deleteTable(rows: table.rows, in: string)
        }
        return change.map { ($0, table.id) }
    }

    /// The 표 menu's `action` made in `text` as the Mac makes it: the selection after it, or nil
    /// where it makes none.
    public static func perform(_ action: Action, in text: inout AttributedString, selection: NSRange) -> NSRange? {
        guard let made = change(action, in: MemoNSText.make(text), caret: selection.location) else { return nil }
        return apply(made.change, id: made.id, to: &text)
    }

    /// The edits made one after another: new letters plain letters of table `id`, line breaks of
    /// none, as the Mac's `MemoTableKeys` makes them. Returns the selection the change gives.
    private static func apply(_ change: MemoLists.Change, id: String?, to text: inout AttributedString) -> NSRange? {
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
