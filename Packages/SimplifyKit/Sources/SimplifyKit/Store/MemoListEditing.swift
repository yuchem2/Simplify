import Foundation

/// The list keys as the Mac's `MemoListKeys` makes them, on the memo's own letters: Return goes
/// on with the list (or ends it on an empty item), Delete takes a marker off, Tab and ⇧Tab move
/// list items a level, and Return at the end of a title line starts a body line. The rules are
/// `MemoLists`'; this makes their edits the way the Mac's text view does, so both store the same.
public enum MemoListEditing {
    public enum Key: Sendable {
        case returnKey, deleteBackward, tab, backTab
    }

    /// What `key` does at `selection`, made in `text`: the selection after it, or nil where the key
    /// works as usual (no list change there, or inside a code block or a table).
    public static func press(_ key: Key, in text: inout AttributedString, selection: NSRange) -> NSRange? {
        let letters = MemoNSText.make(text)
        let string = letters.string
        let ns = string as NSString
        guard selection.location <= ns.length, MemoTableLayout.table(in: letters, at: selection.location) == nil,
              !isCode(at: selection.location, in: letters) else { return nil }
        var change: MemoLists.Change?
        switch key {
        case .returnKey:
            guard selection.length == 0 else { return nil }
            change = MemoLists.returnKey(in: string, caret: selection.location)
            if change == nil, endsParagraphLine(selection.location, in: letters) {
                // A body line after a title, heading or subheading, not another of it.
                change = MemoLists.Change(edits: [MemoLists.Edit(range: selection, text: "\n")],
                                          selection: NSRange(location: selection.location + 1, length: 0))
            }
        case .deleteBackward:
            guard selection.length == 0 else { return nil }
            change = MemoLists.deleteBackward(in: string, caret: selection.location)
        case .tab, .backTab:
            change = MemoLists.indent(in: string, selection: selection, by: key == .backTab ? -1 : 1)
        }
        guard let change else { return nil }
        apply(change, to: &text)
        let length = (String(text.characters) as NSString).length
        let location = min(change.selection.location, length)
        return NSRange(location: location, length: min(change.selection.length, length - location))
    }

    /// Makes the edits one after another, each as the Mac's text view does: new letters take the
    /// look of the front of their line (a marker's plain letters, not the bold word before the
    /// caret), never a ToDo chip's, and a line break never carries a title on.
    public static func apply(_ change: MemoLists.Change, to text: inout AttributedString) {
        for edit in change.edits {
            let letters = MemoNSText.make(text)
            let string = letters.string as NSString
            guard NSMaxRange(edit.range) <= string.length, let range = Range(edit.range, in: text) else { continue }
            var values: [NSAttributedString.Key: Any] = [:]
            if edit.range.length > 0 {
                values = letters.attributes(at: edit.range.location, effectiveRange: nil)
            } else {
                let line = string.lineRange(for: NSRange(location: edit.range.location, length: 0))
                if line.location < string.length, line.length > 0, !string.substring(with: line).hasPrefix("\n") {
                    values = letters.attributes(at: line.location, effectiveRange: nil)
                }
            }
            var container = MemoNSText.container(values)
            container[MemoAttributes.Todo.self] = nil
            container[MemoAttributes.TodoBox.self] = nil
            if edit.text.contains("\n") { container[MemoAttributes.Paragraph.self] = nil }
            text.replaceSubrange(range, with: AttributedString(edit.text, attributes: container))
        }
    }

    /// The caret's line is a code block's.
    static func isCode(at location: Int, in letters: NSAttributedString) -> Bool {
        guard letters.length > 0 else { return false }
        let line = (letters.string as NSString).lineRange(for: NSRange(location: min(location, letters.length), length: 0))
        let at = min(line.location, letters.length - 1)
        return letters.attribute(NSAttributedString.Key(MemoAttributes.Code.name), at: at, effectiveRange: nil) != nil
    }

    /// The caret is at the end of a title, heading or subheading line with words on it.
    static func endsParagraphLine(_ caret: Int, in letters: NSAttributedString) -> Bool {
        let string = letters.string as NSString
        guard caret > 0, caret <= string.length else { return false }
        let line = MemoLists.lineContent(of: string.lineRange(for: NSRange(location: caret, length: 0)), in: string)
        guard NSMaxRange(line) == caret, line.length > 0 else { return false }
        return letters.attribute(NSAttributedString.Key(MemoAttributes.Paragraph.name), at: caret - 1, effectiveRange: nil) != nil
    }
}
