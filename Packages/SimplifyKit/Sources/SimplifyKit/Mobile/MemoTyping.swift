import Foundation

/// The memo formatting the next typed letters take at a caret in a text view's letters
/// (`MemoNSText`), set before a syllable starts so composing never needs a fix afterwards.
public enum MemoTyping {
    /// The letter before the caret's formatting goes on, but nothing of a chip, an attachment, a
    /// formula or a link; raised or lowered letters go on unless they were a formula's (the Mac
    /// continues them). At a line's front only the line's own look (title, alignment, code) goes
    /// on, from its first letter. A table's mark only inside its rows.
    public static func values(in letters: NSAttributedString, at caret: Int) -> [NSAttributedString.Key: Any] {
        let string = letters.string as NSString
        let caret = min(max(0, caret), string.length)
        let memo = { (values: [NSAttributedString.Key: Any]) in values.filter { MemoNSText.keys.contains($0.key) } }
        var values: [NSAttributedString.Key: Any] = caret > 0 ? memo(letters.attributes(at: caret - 1, effectiveRange: nil)) : [:]
        let lineLook: Set<String> = [MemoAttributes.Paragraph.name, MemoAttributes.Align.name, MemoAttributes.Code.name]
        if caret == 0 || string.character(at: caret - 1) == 0x0A {
            // The caret's own line: its first letter (or, on an empty line, its line break).
            let own = caret < string.length ? memo(letters.attributes(at: caret, effectiveRange: nil)) : [:]
            values = own.filter { lineLook.contains($0.key.rawValue) }
        }
        let wasFormula = values[NSAttributedString.Key(MemoAttributes.Math.name)] as? Bool == true
        for name in [MemoAttributes.Todo.name, MemoAttributes.TodoBox.name, MemoAttributes.Attachment.name, MemoAttributes.Math.name,
                     MemoAttributes.Link.name, MemoAttributes.Table.name] {
            values[NSAttributedString.Key(name)] = nil
        }
        if wasFormula { values[NSAttributedString.Key(MemoAttributes.Script.name)] = nil }
        if let table = MemoTableLayout.table(in: letters, at: caret) { values[MemoTableLayout.key] = table.id }
        return values
    }
}
