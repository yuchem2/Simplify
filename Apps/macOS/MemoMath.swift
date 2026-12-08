import AppKit
import SwiftUI
import SwiftMath
import SimplifyKit

// Formulas: a memo's `m` letters and `$$ ` lines read as LaTeX and drawn by SwiftMath (CoreText,
// in the app). `MemoLineStyler` puts the drawing in place of the letters while the caret is
// elsewhere; the letters themselves are never changed.

/// A formula in the memo's text view: stands for its first letter while its LaTeX is hidden. It
/// is drawn in the text view's appearance each time, so a theme change recolours it.
final class FormulaAttachment: NSTextAttachment {
    let latex: String
    let size: CGFloat
    let isDisplay: Bool
    let shape: FormulaPicture.Shape
    /// Its letters' colour, by palette name; nil for ink.
    let ink: Palette?

    init(latex: String, size: CGFloat, isDisplay: Bool, shape: FormulaPicture.Shape, ink: Palette?) {
        self.latex = latex
        self.size = size
        self.isDisplay = isDisplay
        self.shape = shape
        self.ink = ink
        super.init(data: nil, ofType: nil)
    }

    required init?(coder: NSCoder) { nil }

    override func attachmentBounds(for attributes: [NSAttributedString.Key: Any], location: any NSTextLocation, textContainer: NSTextContainer?,
                                   proposedLineFragment: CGRect, position: CGPoint) -> CGRect {
        CGRect(x: 0, y: -shape.descent, width: shape.width, height: shape.height)
    }

    // TextKit 2 lays an attachment out only when it offers a view; it then draws `image(for:)`.
    override func viewProvider(for parentView: NSView?, location: any NSTextLocation, textContainer: NSTextContainer?) -> NSTextAttachmentViewProvider? {
        FormulaViewProvider(textAttachment: self, parentView: parentView, textLayoutManager: textContainer?.textLayoutManager, location: location)
    }

    override func image(for bounds: CGRect, attributes: [NSAttributedString.Key: Any], location: any NSTextLocation,
                        textContainer: NSTextContainer?) -> NSImage? {
        // TextKit keeps the image; the memo's paragraphs are made again when the appearance changes.
        // Drawn for the text view only; never off the main thread (where SwiftMath's views cannot be).
        guard Thread.isMainThread else { return nil }
        let view = textContainer?.textView
        let latex = latex, size = size, display = isDisplay, ink = ink
        return MainActor.assumeIsolated {
            var color = NSColor.labelColor
            // The window's: the text view's own can lag behind a theme change.
            (view?.window?.effectiveAppearance ?? NSApp.effectiveAppearance).performAsCurrentDrawingAppearance {
                color = (ink.map { NSColor($0.ink) } ?? NSColor(Color.ink)).usingColorSpace(.sRGB) ?? .labelColor
            }
            return FormulaPicture.image(latex, size: size, display: display, color: color)
        }
    }
}

/// The view TextKit asks a `FormulaAttachment` for.
final class FormulaViewProvider: NSTextAttachmentViewProvider {
    override func loadView() {
        guard let attachment = textAttachment as? FormulaAttachment else { return }
        nonisolated(unsafe) let formula = attachment
        nonisolated(unsafe) let provider = self
        MainActor.assumeIsolated {
            provider.view = FormulaView(attachment: formula)
        }
    }

    override func attachmentBounds(for attributes: [NSAttributedString.Key: Any], location: any NSTextLocation, textContainer: NSTextContainer?,
                                   proposedLineFragment: CGRect, position: CGPoint) -> CGRect {
        guard let attachment = textAttachment as? FormulaAttachment else { return .zero }
        return CGRect(x: 0, y: -attachment.shape.descent, width: attachment.shape.width, height: attachment.shape.height)
    }
}

/// A drawn formula in its letters' colour, as its own appearance has it. Clicks go to the text.
final class FormulaView: NSView {
    let attachment: FormulaAttachment

    init(attachment: FormulaAttachment) {
        self.attachment = attachment
        super.init(frame: CGRect(x: 0, y: 0, width: attachment.shape.width, height: attachment.shape.height))
    }

    required init?(coder: NSCoder) { nil }

    override func hitTest(_ point: NSPoint) -> NSView? { nil }

    override func draw(_ dirtyRect: NSRect) {
        var color = NSColor.labelColor
        effectiveAppearance.performAsCurrentDrawingAppearance {
            color = (attachment.ink.map { NSColor($0.ink) } ?? NSColor(Color.ink)).usingColorSpace(.sRGB) ?? .labelColor
        }
        FormulaPicture.image(attachment.latex, size: attachment.size, display: attachment.isDisplay, color: color)?.draw(in: bounds)
    }
}

/// A hover tip's words.
final class FormulaTip: NSObject, NSViewToolTipOwner {
    let text: String

    init(text: String) {
        self.text = text
    }

    func view(_ view: NSView, stringForToolTip tag: NSView.ToolTipTag, point: NSPoint, userData data: UnsafeMutableRawPointer?) -> String {
        text
    }
}

/// Under the formula being written: the formula as it will be drawn, why it cannot be, or a hint
/// while it is empty. It only shows; clicks go through to the text.
final class FormulaPeekView: NSHostingView<FormulaPeek> {
    convenience init() {
        self.init(rootView: FormulaPeek(latex: "", isDisplay: false, ink: nil))
    }

    func show(latex: String, isDisplay: Bool, ink: Palette?) {
        rootView = FormulaPeek(latex: latex, isDisplay: isDisplay, ink: ink)
    }

    override func hitTest(_ point: NSPoint) -> NSView? { nil }
}

struct FormulaPeek: View {
    let latex: String
    let isDisplay: Bool
    let ink: Palette?

    var body: some View {
        Group {
            if latex.trimmingCharacters(in: .whitespaces).isEmpty {
                Text("LaTeX로 수식을 써요 · Esc로 끝내요")
                    .textStyle(.small)
                    .foregroundStyle(.inkSoft)
            } else {
                switch FormulaPicture.shape(latex, size: isDisplay ? 19 : 16, display: isDisplay) {
                case .success:
                    // Drawn black and tinted here, so the theme's ink applies.
                    if let image = FormulaPicture.image(latex, size: isDisplay ? 19 : 16, display: isDisplay, color: .black) {
                        Image(nsImage: image)
                            .renderingMode(.template)
                            .foregroundStyle(ink?.ink ?? Tokens.ink)
                    }
                case .failure(let unreadable):
                    VStack(alignment: .leading, spacing: Metrics.spaceXxs) {
                        Text("수식을 읽을 수 없어요").textStyle(.small).foregroundStyle(.ink)
                        Text(unreadable.reason).textStyle(.small).foregroundStyle(.inkSoft)
                    }
                }
            }
        }
        .padding(.horizontal, Metrics.spaceM)
        .padding(.vertical, Metrics.spaceS)
        .floatingFrame()
        .accessibilityHidden(true)
    }
}

extension MemoDraft {
    /// ⌥⌘E and the format bar's fx. Picked letters become a formula, or plain letters again when
    /// they all are one. With only a caret: the formula being written turns back into its letters;
    /// right after a drawn one, that one opens; anywhere else an empty formula starts and what is
    /// typed next is its LaTeX.
    func toggleFormula() {
        guard !isUnreadable else { return }
        if hasSelectedText {
            toggle(MemoAttributes.Math.self)
            return
        }
        guard case .insertionPoint(let caret) = selection.indices(in: text) else { return }
        if let open = openFormula?(), let range = Range(open, in: text), !range.isEmpty {
            // A formula line is its `$$ `, which is taken off by hand.
            if String(text[range].characters).hasPrefix(MemoMath.displayMark) {
                NSSound.beep()
                return
            }
            text.transform(updating: &selection) { $0[range][MemoAttributes.Math.self] = nil }
            dropFormulaTyping()
            return
        }
        change { $0[MemoAttributes.Math.self] = true }
        startFormula?(String(text[text.startIndex..<caret].characters).utf16.count)
        focusRequest += 1
    }

    /// The caret types plain letters, not more of the formula before it.
    func dropFormulaTyping() {
        guard case .insertionPoint(let caret) = selection.indices(in: text) else { return }
        var typing = selection.typingAttributes(in: text)
        guard typing[MemoAttributes.Math.self] == true else { return }
        typing[MemoAttributes.Math.self] = nil
        selection = AttributedTextSelection(insertionPoint: caret, typingAttributes: typing)
    }
}
