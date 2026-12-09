import AppKit
import SwiftUI
import SimplifyKit

// The Mac's 모아 보기 read-only memos and the tab's name field, in AppKit; the iPad's are in
// Apps/iOS (MemoBox's reader, `InlineNameField`).

/// A memo of 모아 보기 that is not being written: drawn read-only as the editor draws it (the same
/// formatting and `MemoLineStyler`), as tall as its text. A click moves the writing to it; a
/// ⌘-click on a link opens the link.
struct MemoReadOnly: View {
    let text: AttributedString
    let label: String
    /// Nothing open over the panel (a pop, a modal), so a click on the memo is for it.
    let canPick: () -> Bool
    let pick: () -> Void
    @State private var height: CGFloat = MemoStyle.lineHeight + 2 * MemoStyle.textViewInset.height
    @State private var place = MemoReadPlace()
    @Environment(\.isRenderingSnapshot) private var isRenderingSnapshot

    var body: some View {
        let tapped: some View = content.contentShape(Rectangle()).onTapGesture { pick() }
        let words = String(text.characters)
        return tapped
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(label))
            .accessibilityValue(Text(words))
            .accessibilityAddTraits(.isButton)
            .accessibilityHint(Text("눌러서 이 메모를 써요"))
            .accessibilityAction { pick() }
    }

    @ViewBuilder
    private var content: some View {
        if isRenderingSnapshot {
            MemoPrint(text: text)
                .padding(.vertical, MemoStyle.textViewInset.height)
                .frame(maxWidth: .infinity, alignment: .topLeading)
        } else {
            drawn
                .frame(maxWidth: .infinity, minHeight: height, maxHeight: height, alignment: .topLeading)
                .background { MemoReadHost(place: place, text: text, pick: pick, canPick: canPick) { height = $0 } }
                .onGeometryChange(for: CGRect.self) { proxy in proxy.frame(in: .global) } action: { place.frame = $0 }
        }
    }

    private var drawn: some View {
        let letters: Binding<AttributedString> = .constant(text)
        let selection: Binding<AttributedTextSelection> = .constant(AttributedTextSelection())
        return TextEditor(text: letters, selection: selection)
            .attributedTextFormattingDefinition(MemoFormatting())
            .textStyle(.memo)
            .lineHeight(.exact(points: TextStyle.memo.lineHeight))
            .foregroundStyle(.ink)
            .scrollContentBackground(.hidden)
            .disabled(true)
            .allowsHitTesting(false)
            .padding(.leading, -MemoStyle.textViewInset.width)
    }
}

/// Where a read-only memo sits in the window (top-left origin), as SwiftUI lays it out.
final class MemoReadPlace {
    var frame: CGRect = .null {
        didSet { if frame != oldValue { moved?() } }
    }
    /// The host looks for its text view again: it may have looked before the memo had a place.
    var moved: (() -> Void)?
}

/// Finds the read-only memo's text view by its place, has a `MemoLineStyler` draw it, and reports
/// how tall its text is.
private struct MemoReadHost: NSViewRepresentable {
    let place: MemoReadPlace
    let text: AttributedString
    let pick: () -> Void
    let canPick: () -> Bool
    let measured: (CGFloat) -> Void

    func makeNSView(context: Context) -> HostView {
        let view = HostView()
        view.place = place
        view.measured = measured
        view.pick = pick
        view.canPick = canPick
        // Moved only (scrolled): found again if need be, not drawn again.
        place.moved = { [weak view] in Task { @MainActor in view?.redraw(force: false) } }
        return view
    }

    static func dismantleNSView(_ view: HostView, coordinator: ()) {
        view.release()
    }

    func updateNSView(_ view: HostView, context: Context) {
        view.measured = measured
        view.pick = pick
        view.canPick = canPick
        // Drawn again in full only for new letters: the panel is laid out again on every key
        // typed in the memo being written, and this memo has not changed.
        let changed = view.text != text
        view.text = text
        // After the text view has taken the letters.
        Task { @MainActor in view.redraw(force: changed) }
    }

    final class HostView: NSView {
        var place: MemoReadPlace?
        var measured: ((CGFloat) -> Void)?
        var pick: (() -> Void)?
        var canPick: (() -> Bool)?
        /// The letters last drawn.
        var text: AttributedString?
        private let styler = MemoLineStyler()
        private var last: CGFloat?
        private var monitor: Any?

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            stop()
            guard window != nil else { return }
            Task { @MainActor [weak self] in self?.redraw() }
            // The text view under the click is AppKit's and takes the click before SwiftUI could:
            // a click that lands on it is caught here and moves the writing to this memo.
            monitor = NSEvent.addLocalMonitorForEvents(matching: [.leftMouseDown]) { [weak self] event in
                let handled = MainActor.assumeIsolated { () -> Bool in
                    guard let self, let window = self.window, event.window === window, let textView = self.styler.textView,
                          self.canPick?() == true else { return false }
                    let outer = textView.enclosingScrollView ?? textView
                    guard outer.convert(outer.visibleRect, to: nil).contains(event.locationInWindow) else { return false }
                    // ⌘-click on a link opens it; any other click moves the writing here.
                    if event.modifierFlags.intersection(.deviceIndependentFlagsMask).contains(.command),
                       let address = self.styler.link(at: textView.convert(event.locationInWindow, from: nil)) {
                        MemoLinkEdit.open(address)
                        return true
                    }
                    self.pick?()
                    return true
                }
                return handled ? nil : event
            }
        }

        func stop() {
            if let monitor { NSEvent.removeMonitor(monitor) }
            monitor = nil
        }

        /// The memo went: its text view and paragraphs are let go.
        func release() {
            stop()
            if let textView = styler.textView { MemoTextViews.readOnly.remove(textView) }
            styler.detach()
        }

        override func viewDidChangeEffectiveAppearance() {
            super.viewDidChangeEffectiveAppearance()
            Task { @MainActor [weak self] in
                guard let self, self.styler.isAttached else { return }
                self.styler.update(force: true)
            }
        }

        override func hitTest(_ point: NSPoint) -> NSView? { nil }

        /// `force` false: only found again if it moved, and measured; its paragraphs stay as made.
        @MainActor
        func redraw(force: Bool = true) {
            guard let window, let content = window.contentView, let here = place?.frame, !here.isNull else { return }
            // While the memos are laid out again a text view may first be taken for another memo's:
            // one that is no longer where this memo is goes back.
            // Looser than finding it: SwiftUI's place and AppKit's can be a frame apart while scrolling.
            if styler.isAttached, let textView = styler.textView, !MemoTextViews.isAt(textView, here, slack: 12) {
                MemoTextViews.readOnly.remove(textView)
                styler.detach()
                last = nil
            }
            var force = force
            if !styler.isAttached {
                guard let textView = MemoTextViews.find(in: content, at: here) else { return }
                styler.attach(to: textView)
                // Passed over by the editor looking for its own text view.
                if styler.textView === textView { MemoTextViews.readOnly.add(textView) }
                force = true
            }
            styler.update(force: force)
            guard let textView = styler.textView, let height = MemoTextViews.contentHeight(of: textView), height != last else { return }
            last = height
            measured?(height)
        }
    }
}

enum MemoTextViews {
    /// The text views drawing 모아 보기's read-only memos.
    @MainActor static let readOnly = NSHashTable<NSTextView>.weakObjects()

    /// The read-only text view whose top-left corner is at `box`'s (SwiftUI's global frame of the
    /// memo): not the memo being written (drawn by its own styler, and editable).
    @MainActor
    static func find(in view: NSView, at box: CGRect) -> NSTextView? {
        if let textView = view as? NSTextView, !textView.isFieldEditor,
           readOnly.contains(textView) || (textView.textContentStorage?.delegate == nil && textView.window?.firstResponder !== textView) {
            return isAt(textView, box) ? textView : nil
        }
        for subview in view.subviews {
            if let found = find(in: subview, at: box) { return found }
        }
        return nil
    }

    /// The text view (its scroll view) starts where `box` starts, within `slack` points. SwiftUI's
    /// global frame was seen measured from the window's top edge, title bar included; where the
    /// content fills the window that is the content's top too, so either is taken.
    @MainActor
    static func isAt(_ textView: NSTextView, _ box: CGRect, slack: CGFloat = 2) -> Bool {
        guard let window = textView.window, let content = window.contentView else { return false }
        let outer = textView.enclosingScrollView ?? textView
        let frame = outer.convert(outer.bounds, to: nil)
        let fromWindowTop = window.frame.height - frame.maxY
        let inContent = content.convert(outer.bounds, from: outer)
        let fromContentTop = content.isFlipped ? inContent.minY : content.bounds.height - inContent.maxY
        let top = abs(fromWindowTop - box.minY) < abs(fromContentTop - box.minY) ? fromWindowTop : fromContentTop
        return abs(top - box.minY) < slack && abs(frame.minX - box.minX) < 8
    }

    /// How tall the text view's letters are laid out, with its insets: a memo of 모아 보기 is that tall.
    @MainActor
    static func contentHeight(of textView: NSTextView) -> CGFloat? {
        guard let manager = textView.textLayoutManager else { return nil }
        manager.ensureLayout(for: manager.documentRange)
        let used = manager.usageBoundsForTextContainer.height
        let lines = max(used, MemoStyle.lineHeight)
        return (lines + 2 * MemoStyle.textViewInset.height).rounded(.up)
    }
}

/// A field for a memo's name inside its tab: the name's own width, no border, no focus ring, the
/// caret put at the end of the name with nothing picked (an AppKit field, so the name is never
/// shown picked, not even for a moment). Return and Tab keep the name and go on to the memo, Esc
/// puts it back; losing focus keeps it.
struct InlineNameField: NSViewRepresentable {
    @Binding var text: String
    let font: NSFont
    let commit: (_ toBody: Bool) -> Void
    let cancel: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeNSView(context: Context) -> NameField {
        let field = NameField()
        field.isBordered = false
        field.isBezeled = false
        field.drawsBackground = false
        field.focusRingType = .none
        field.font = font
        field.textColor = NSColor(Color.ink)
        field.stringValue = text
        field.lineBreakMode = .byClipping
        field.cell?.isScrollable = true
        field.cell?.wraps = false
        field.delegate = context.coordinator
        // Once it is in the window, and after the memo has let its focus go (`blurRequest`).
        func focus(_ tries: Int) {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) {
                if let window = field.window { window.makeFirstResponder(field) } else if tries > 0 { focus(tries - 1) }
            }
        }
        focus(4)
        return field
    }

    func updateNSView(_ field: NameField, context: Context) {
        context.coordinator.parent = self
        if field.stringValue != text {
            field.stringValue = text
            field.invalidateIntrinsicContentSize()
        }
    }

    static func dismantleNSView(_ field: NameField, coordinator: Coordinator) {
        coordinator.isDone = true
        if field.currentEditor() != nil { field.abortEditing() }
    }

    @MainActor
    final class Coordinator: NSObject, NSTextFieldDelegate {
        var parent: InlineNameField
        /// Committed or put back already: the end of editing that follows does nothing more.
        var isDone = false

        init(_ parent: InlineNameField) {
            self.parent = parent
        }

        func controlTextDidChange(_ notification: Notification) {
            guard let field = notification.object as? NSTextField else { return }
            parent.text = field.stringValue
            field.invalidateIntrinsicContentSize()
        }

        func control(_ control: NSControl, textView: NSTextView, doCommandBy selector: Selector) -> Bool {
            switch selector {
            case #selector(NSResponder.insertNewline(_:)), #selector(NSResponder.insertTab(_:)):
                finish(control) { parent.commit(true) }
                return true
            case #selector(NSResponder.cancelOperation(_:)):
                finish(control) { parent.cancel() }
                return true
            default:
                return false
            }
        }

        func controlTextDidEndEditing(_ notification: Notification) {
            finish { parent.commit(false) }
        }

        /// `control` given: its editing ends here first, before the field goes away.
        private func finish(_ control: NSControl? = nil, _ action: () -> Void) {
            guard !isDone else { return }
            isDone = true
            if let control, control.currentEditor() != nil { control.window?.makeFirstResponder(nil) }
            action()
        }
    }

    final class NameField: NSTextField {
        override var intrinsicContentSize: NSSize {
            let width = (stringValue as NSString).size(withAttributes: [.font: font ?? NSFont.systemFont(ofSize: 13)]).width
            return NSSize(width: ceil(width) + 3, height: super.intrinsicContentSize.height)
        }

        /// The caret at the end of the name, in ink, with nothing picked (a field picks all of
        /// itself on focus).
        override func becomeFirstResponder() -> Bool {
            let became = super.becomeFirstResponder()
            if became, let editor = currentEditor() as? NSTextView {
                editor.selectedRange = NSRange(location: (stringValue as NSString).length, length: 0)
                editor.insertionPointColor = NSColor(Color.ink)
                editor.selectedTextAttributes = [.backgroundColor: NSColor(Color.rowActive)]
            }
            return became
        }
    }
}
