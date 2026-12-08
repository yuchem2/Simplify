import Foundation

/// A memo's formatting carried in a platform text view's letters (`NSAttributedString`), under the
/// memo attributes' own names, and read back. The phone's editor keeps the memo this way and lays
/// its display (fonts, colours) over it; reading takes the memo attributes alone, so what is
/// stored is exactly `MemoText`'s. Values: flags as `true`, names and ids as strings, a chip's
/// ToDo as `<UUID>|1` (done) or `<UUID>|0`.
public enum MemoNSText {
    static let bold = key(MemoAttributes.Bold.name), italic = key(MemoAttributes.Italic.name)
    static let underline = key(MemoAttributes.Underline.name), strike = key(MemoAttributes.Strike.name)
    static let paragraph = key(MemoAttributes.Paragraph.name), code = key(MemoAttributes.Code.name)
    static let inlineCode = key(MemoAttributes.InlineCode.name), align = key(MemoAttributes.Align.name)
    static let table = key(MemoAttributes.Table.name), attachment = key(MemoAttributes.Attachment.name)
    static let math = key(MemoAttributes.Math.name), script = key(MemoAttributes.Script.name)
    static let ink = key(MemoAttributes.Ink.name), highlight = key(MemoAttributes.Highlight.name)
    static let todo = key(MemoAttributes.Todo.name), todoBox = key(MemoAttributes.TodoBox.name)
    static let link = key(MemoAttributes.Link.name)

    /// Every memo attribute's key, for telling them from display attributes.
    public static let keys: Set<NSAttributedString.Key> = [bold, italic, underline, strike, paragraph, code, inlineCode, align, table,
                                                           attachment, math, script, ink, highlight, todo, todoBox, link]

    private static func key(_ name: String) -> NSAttributedString.Key { NSAttributedString.Key(name) }

    /// The memo's letters with its formatting under the memo attributes' names.
    public static func make(_ text: AttributedString) -> NSMutableAttributedString {
        let result = NSMutableAttributedString()
        for run in text.runs {
            result.append(NSAttributedString(string: String(text[run.range].characters), attributes: attributes(of: run)))
        }
        return result
    }

    /// A run's memo formatting as text view attributes.
    public static func attributes(of run: AttributedString.Runs.Run) -> [NSAttributedString.Key: Any] {
        var found: [NSAttributedString.Key: Any] = [:]
        func flag(_ on: Bool?, _ key: NSAttributedString.Key) { if on == true { found[key] = true } }
        flag(run[MemoAttributes.Bold.self], bold)
        flag(run[MemoAttributes.Italic.self], italic)
        flag(run[MemoAttributes.Underline.self], underline)
        flag(run[MemoAttributes.Strike.self], strike)
        flag(run[MemoAttributes.Code.self], code)
        flag(run[MemoAttributes.InlineCode.self], inlineCode)
        flag(run[MemoAttributes.Math.self], math)
        flag(run[MemoAttributes.TodoBox.self], todoBox)
        found[paragraph] = run[MemoAttributes.Paragraph.self]?.rawValue
        found[align] = run[MemoAttributes.Align.self]?.rawValue
        found[table] = run[MemoAttributes.Table.self]
        found[attachment] = run[MemoAttributes.Attachment.self]
        found[script] = run[MemoAttributes.Script.self]?.rawValue
        found[ink] = run[MemoAttributes.Ink.self]?.rawValue
        found[highlight] = run[MemoAttributes.Highlight.self]?.rawValue
        found[todo] = run[MemoAttributes.Todo.self].map { "\($0.id.uuidString)|\($0.isDone ? 1 : 0)" }
        found[link] = run[MemoAttributes.Link.self]
        return found
    }

    /// The memo's letters and formatting read back from a text view's; display attributes are left.
    public static func read(_ text: NSAttributedString) -> AttributedString {
        var result = AttributedString()
        text.enumerateAttributes(in: NSRange(location: 0, length: text.length)) { values, range, _ in
            result.append(AttributedString((text.string as NSString).substring(with: range), attributes: container(values)))
        }
        return result
    }

    /// Text view attributes as memo formatting.
    public static func container(_ values: [NSAttributedString.Key: Any]) -> AttributeContainer {
        var container = AttributeContainer()
        func flag(_ key: NSAttributedString.Key) -> Bool? { (values[key] as? Bool) == true ? true : nil }
        func name(_ key: NSAttributedString.Key) -> String? { values[key] as? String }
        container[MemoAttributes.Bold.self] = flag(bold)
        container[MemoAttributes.Italic.self] = flag(italic)
        container[MemoAttributes.Underline.self] = flag(underline)
        container[MemoAttributes.Strike.self] = flag(strike)
        container[MemoAttributes.Code.self] = flag(code)
        container[MemoAttributes.InlineCode.self] = flag(inlineCode)
        container[MemoAttributes.Math.self] = flag(math)
        container[MemoAttributes.TodoBox.self] = flag(todoBox)
        container[MemoAttributes.Paragraph.self] = name(paragraph).flatMap(MemoParagraph.init(rawValue:))
        container[MemoAttributes.Align.self] = name(align).flatMap(MemoAlign.init(rawValue:))
        container[MemoAttributes.Table.self] = name(table)
        container[MemoAttributes.Attachment.self] = name(attachment)
        container[MemoAttributes.Script.self] = name(script).flatMap(MemoScript.init(rawValue:))
        container[MemoAttributes.Ink.self] = name(ink).flatMap(Palette.init(rawValue:))
        container[MemoAttributes.Highlight.self] = name(highlight).flatMap(Palette.init(rawValue:))
        container[MemoAttributes.Todo.self] = name(todo).flatMap { value -> MemoTodo? in
            let parts = value.split(separator: "|")
            guard parts.count == 2, let id = UUID(uuidString: String(parts[0])) else { return nil }
            return MemoTodo(id: id, isDone: parts[1] == "1")
        }
        container[MemoAttributes.Link.self] = name(link)
        return container
    }
}
