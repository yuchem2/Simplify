import SwiftUI
import SimplifyKit

/// How memo formatting looks: 15 pt SF on 26 pt lines, palette colours by name.
enum MemoStyle {
    static let size: CGFloat = TextStyle.memo.size
    static let lineHeight: CGFloat = TextStyle.memo.lineHeight
    /// The memo's least height, when the panel has less left for it.
    static let minHeight: CGFloat = 170
    /// Where the text view draws its first letter inside its own frame; the placeholder and the
    /// snapshot's text sit that much further in, so they line up with typed text.
    static let textViewInset = CGSize(width: 5, height: 4)

    static func font(bold: Bool, italic: Bool, code: Bool, math: Bool, script: MemoScript?, box: Bool = false,
                     paragraph: MemoParagraph? = nil, inlineCode: Bool = false) -> Font {
        // In the line's own face and size, so a chip's line keeps its neighbours' baseline and
        // height; a click on the box is caught by its drawn place, not by where the caret lands.
        if box {
            let size: CGFloat = switch paragraph {
            case .title?: TextStyle.title.size
            case .heading?: TextStyle.heading.size
            default: Self.size
            }
            return .system(size: size)
        }
        // Inline code: fixed-width at the code block's size, or at its title's or heading's.
        if inlineCode && !code {
            let size: CGFloat = switch paragraph {
            case .title?: TextStyle.title.size
            case .heading?: TextStyle.heading.size
            default: 13
            }
            var font: Font = .system(size: size, weight: paragraph == nil ? .regular : .semibold, design: .monospaced)
            if bold { font = font.bold() }
            if italic { font = font.italic() }
            return font
        }
        // The title and heading tokens, and the memo's letters at 600 for a subheading; no new sizes.
        if let paragraph, !code {
            var font: Font = switch paragraph {
            case .title: TextStyle.title.font
            case .heading: TextStyle.heading.font
            case .sub: .system(size: Self.size, weight: bold ? .bold : .semibold)
            }
            if italic || math { font = font.italic() }
            return font
        }
        var size = code ? 13 : math ? 16 : Self.size
        if script != nil { size = (size * 0.7).rounded() }
        var font: Font = code ? .system(size: size, design: .monospaced) : math ? .system(size: size, design: .serif) : .system(size: size)
        if bold { font = font.bold() }
        if italic || math { font = font.italic() }
        return font
    }

    static func baselineOffset(_ script: MemoScript?) -> CGFloat? {
        switch script {
        case .raised: 5
        case .lowered: -3
        case nil: nil
        }
    }

    static func ground(code: Bool, highlight: Palette?, todo: MemoTodo? = nil) -> Color? {
        if code { return Tokens.shadeSoft }
        // A highlighter laid over a chip shows; otherwise the chip's own grey.
        return highlight?.tint ?? (todo != nil ? Tokens.chip : nil)
    }

    /// A chip's letters once its ToDo is done: soft and struck through. Letters struck through by
    /// hand are soft too, unless they have a colour of their own.
    static func ink(_ palette: Palette?, todo: MemoTodo?, struck: Bool = false) -> Color? {
        todo?.isDone == true ? Tokens.inkSoft : palette?.ink ?? (struck ? Tokens.inkSoft : nil)
    }

    /// A done chip's title (the box letter shows its tick unstruck), or letters struck through by hand.
    static func strike(_ todo: MemoTodo?, box: Bool = false, struck: Bool = false) -> Text.LineStyle? {
        (todo?.isDone == true || struck) && !box ? .single : nil
    }

    static func underline(_ on: Bool) -> Text.LineStyle? {
        on ? .single : nil
    }

    /// The memo with SwiftUI's own attributes filled in, for drawing it as plain `Text`.
    static func rendered(_ text: AttributedString) -> AttributedString {
        var text = text
        for run in text.runs {
            let code = run[MemoAttributes.Code.self] == true
            let script = run[MemoAttributes.Script.self]
            let box = run[MemoAttributes.TodoBox.self] == true
            let inline = run[MemoAttributes.InlineCode.self] == true
            text[run.range].font = font(bold: run[MemoAttributes.Bold.self] == true, italic: run[MemoAttributes.Italic.self] == true,
                                        code: code, math: run[MemoAttributes.Math.self] == true, script: script, box: box,
                                        paragraph: run[MemoAttributes.Paragraph.self], inlineCode: inline)
            let todo = run[MemoAttributes.Todo.self]
            let struck = run[MemoAttributes.Strike.self] == true
            text[run.range].foregroundColor = ink(run[MemoAttributes.Ink.self], todo: todo, struck: struck)
            text[run.range].backgroundColor = ground(code: code || inline, highlight: run[MemoAttributes.Highlight.self], todo: todo)
            text[run.range].strikethroughStyle = strike(todo, box: box, struck: struck)
            // A link's line too, as the editor's styler draws it.
            text[run.range].underlineStyle = underline(run[MemoAttributes.Underline.self] == true || run[MemoAttributes.Link.self] != nil)
            text[run.range].baselineOffset = baselineOffset(script)
        }
        return text
    }
}

/// What the memo editor accepts: the memo's own formatting, drawn through SwiftUI's font, colour,
/// baseline and line attributes. Anything else (pasted fonts, links, pasted underlines) is dropped.
struct MemoFormatting: AttributedTextFormattingDefinition {
    struct Scope: AttributeScope {
        let font: AttributeScopes.SwiftUIAttributes.FontAttribute
        let foregroundColor: AttributeScopes.SwiftUIAttributes.ForegroundColorAttribute
        let backgroundColor: AttributeScopes.SwiftUIAttributes.BackgroundColorAttribute
        let baselineOffset: AttributeScopes.SwiftUIAttributes.BaselineOffsetAttribute
        let strikethroughStyle: AttributeScopes.SwiftUIAttributes.StrikethroughStyleAttribute
        let underlineStyle: AttributeScopes.SwiftUIAttributes.UnderlineStyleAttribute
        let memo: AttributeScopes.MemoScope
    }

    var body: some AttributedTextFormattingDefinition<Scope> {
        FontFromFormatting()
        InkFromFormatting()
        GroundFromFormatting()
        BaselineFromFormatting()
        StrikeFromFormatting()
        UnderlineFromFormatting()
    }

    private struct FontFromFormatting: AttributedTextValueConstraint {
        typealias Scope = MemoFormatting.Scope
        typealias AttributeKey = AttributeScopes.SwiftUIAttributes.FontAttribute

        func constrain(_ container: inout Attributes) {
            container[AttributeKey.self] = MemoStyle.font(
                bold: container[MemoAttributes.Bold.self] == true, italic: container[MemoAttributes.Italic.self] == true,
                code: container[MemoAttributes.Code.self] == true, math: container[MemoAttributes.Math.self] == true,
                script: container[MemoAttributes.Script.self], box: container[MemoAttributes.TodoBox.self] == true,
                paragraph: container[MemoAttributes.Paragraph.self], inlineCode: container[MemoAttributes.InlineCode.self] == true)
        }
    }

    private struct InkFromFormatting: AttributedTextValueConstraint {
        typealias Scope = MemoFormatting.Scope
        typealias AttributeKey = AttributeScopes.SwiftUIAttributes.ForegroundColorAttribute

        func constrain(_ container: inout Attributes) {
            container[AttributeKey.self] = MemoStyle.ink(container[MemoAttributes.Ink.self], todo: container[MemoAttributes.Todo.self],
                                                         struck: container[MemoAttributes.Strike.self] == true)
        }
    }

    private struct GroundFromFormatting: AttributedTextValueConstraint {
        typealias Scope = MemoFormatting.Scope
        typealias AttributeKey = AttributeScopes.SwiftUIAttributes.BackgroundColorAttribute

        func constrain(_ container: inout Attributes) {
            container[AttributeKey.self] = MemoStyle.ground(code: container[MemoAttributes.Code.self] == true || container[MemoAttributes.InlineCode.self] == true, highlight: container[MemoAttributes.Highlight.self],
                                                            todo: container[MemoAttributes.Todo.self])
        }
    }

    private struct BaselineFromFormatting: AttributedTextValueConstraint {
        typealias Scope = MemoFormatting.Scope
        typealias AttributeKey = AttributeScopes.SwiftUIAttributes.BaselineOffsetAttribute

        func constrain(_ container: inout Attributes) {
            container[AttributeKey.self] = MemoStyle.baselineOffset(container[MemoAttributes.Script.self])
        }
    }

    private struct StrikeFromFormatting: AttributedTextValueConstraint {
        typealias Scope = MemoFormatting.Scope
        typealias AttributeKey = AttributeScopes.SwiftUIAttributes.StrikethroughStyleAttribute

        func constrain(_ container: inout Attributes) {
            container[AttributeKey.self] = MemoStyle.strike(container[MemoAttributes.Todo.self], box: container[MemoAttributes.TodoBox.self] == true,
                                                            struck: container[MemoAttributes.Strike.self] == true)
        }
    }

    private struct UnderlineFromFormatting: AttributedTextValueConstraint {
        typealias Scope = MemoFormatting.Scope
        typealias AttributeKey = AttributeScopes.SwiftUIAttributes.UnderlineStyleAttribute

        func constrain(_ container: inout Attributes) {
            container[AttributeKey.self] = MemoStyle.underline(container[MemoAttributes.Underline.self] == true)
        }
    }
}

/// A format bar button: ink when switched on, the hover step under the pointer. The bar never takes
/// keyboard focus, so it draws no ring.
struct FormatButtonStyle: ButtonStyle {
    var isOn: Bool

    func makeBody(configuration: Configuration) -> some View {
        FormatButtonBody(configuration: configuration, isOn: isOn)
    }

    private struct FormatButtonBody: View {
        let configuration: Configuration
        var isOn: Bool
        @State private var hovering = false

        var body: some View {
            configuration.label
                .background(isOn ? Color.ink : configuration.isPressed ? Color.rowActive : hovering ? Color.hover : Color.paper)
                .contentShape(Rectangle())
                .onHover { hovering = $0 }
        }
    }
}
