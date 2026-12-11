import SwiftUI
import UIKit
import SimplifyKit

/// The phone's memo editor: a TextKit 2 text view of its own (SwiftUI's `TextEditor` gives no word
/// of a syllable being composed, and no hold on how paragraphs are drawn).
///
/// - Letters: the memo's formatting rides in the text view under the memo attributes' names
///   (`MemoNSText`), with fonts and colours laid over it (`MemoDisplay`, the `MemoStyle` rules).
/// - Composing (Korean): nothing is read or written while a syllable is being composed; the memo
///   takes the letters once they are committed, and only then are its rules run (`PhoneMemos`).
/// - Drawing: as the Mac's `MemoLineStyler`, the content storage hands out a table row with its
///   cells on its table's column edges (`MemoTableLayout`) and a formula drawn in place of its
///   letters (`FormulaPicture`); the grid is drawn over the rows. The letters stay as stored.
struct MemoTextEditor: UIViewRepresentable {
    let memos: PhoneMemos
    @Binding var isFocused: Bool
    /// From the box's sides to the letters: the page's margin, or none beside the iPad's panel tabs.
    var inset = Metrics.spaceXl
    /// As tall as its letters and never shorter than `minHeight`, scrolling not at all: the iPad's
    /// panel scrolls as one, since a touch drags only the scroll it starts in.
    var fitsText = false
    var minHeight: CGFloat = 0

    func makeCoordinator() -> Coordinator { Coordinator(memos: memos) }

    func makeUIView(context: Context) -> MemoUITextView {
        let view = MemoUITextView(usingTextLayoutManager: true)
        view.backgroundColor = .clear
        // The line's own padding (5 pt) is part of the margin.
        let padding = min(5, inset)
        view.textContainer.lineFragmentPadding = padding
        view.textContainerInset = UIEdgeInsets(top: Metrics.spaceS, left: inset - padding, bottom: Metrics.spaceXxl, right: inset - padding)
        view.tintColor = UIColor(Color.ink)
        view.autocorrectionType = .default
        view.keyboardDismissMode = .interactive
        view.alwaysBounceVertical = true
        view.isScrollEnabled = !fitsText
        view.delegate = context.coordinator
        view.book = memos
        // A drawn formula or a file's card: the tap places the caret as usual, and asks about it too.
        let tap = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.tapped(_:)))
        tap.cancelsTouchesInView = false
        tap.delegate = context.coordinator
        view.addGestureRecognizer(tap)
        context.coordinator.attach(view)
        #if DEBUG && targetEnvironment(simulator)
        context.coordinator.typeForCheck()
        #endif
        return view
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: MemoUITextView, context: Context) -> CGSize? {
        guard fitsText, let width = proposal.width else { return nil }
        let height = uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude)).height
        return CGSize(width: width, height: max(height, minHeight))
    }

    /// Writing ended with a syllable still being composed: it goes into the memo it was typed in.
    static func dismantleUIView(_ view: MemoUITextView, coordinator: Coordinator) {
        coordinator.commitComposing()
    }

    func updateUIView(_ view: MemoUITextView, context: Context) {
        let coordinator = context.coordinator
        coordinator.memos = memos
        view.isEditable = memos.canEdit
        coordinator.show(version: memos.editorVersion)
        coordinator.paintFound()
        coordinator.redrawCards(memos.attachmentsRevision)
        coordinator.pick(memos.selectionRequest)
        view.wantsFocus = isFocused
        if isFocused, !view.isFirstResponder, view.window != nil {
            DispatchQueue.main.async { view.becomeFirstResponder() }
        } else if !isFocused, view.isFirstResponder {
            view.resignFirstResponder()
        }
        coordinator.onFocus = { focused in if isFocused != focused { isFocused = focused } }
    }

    @MainActor
    final class Coordinator: NSObject, UITextViewDelegate, NSTextContentStorageDelegate, UIGestureRecognizerDelegate {
        var memos: PhoneMemos
        var onFocus: ((Bool) -> Void)?
        private weak var textView: MemoUITextView?
        /// The memo's version last put in the text view; a newer one waits while a syllable is composed.
        private var shown = -1
        private var measured: [String: (letters: NSAttributedString, width: CGFloat?, edges: [CGFloat])] = [:]
        private var fittedWidth: CGFloat?

        init(memos: PhoneMemos) {
            self.memos = memos
        }

        /// A place to show once the view has grown to its letters (`fitsText`).
        private var revealing: NSRange?

        /// The keyboard came up over the panel or moved: the caret is brought out from under it.
        @objc private func keyboardMoved() {
            guard let textView, textView.isFirstResponder, !textView.isScrollEnabled else { return }
            reveal(NSRange(location: NSMaxRange(textView.selectedRange), length: 0))
        }

        /// Shows `range` (the caret, a found place) with a line to spare: in the view's own scroll,
        /// or, when it grows with its letters (`fitsText`), in the scroll it sits in, clear of the
        /// keyboard and the pinned bar (the panel's inset). Waits for the view to have grown to its
        /// letters (a later layout), or at most one try more.
        func reveal(_ range: NSRange) {
            guard let textView else { return }
            guard !textView.isScrollEnabled else { return textView.scrollRangeToVisible(range) }
            revealing = range
            revealTries = 0
            textView.setNeedsLayout()
            // No layout comes when nothing grew.
            DispatchQueue.main.async { [weak self] in self?.revealWaiting() }
        }

        private var revealTries = 0

        private func revealWaiting() {
            guard let range = revealing, let textView, let outer = textView.enclosingScrollView else { return }
            // Not grown yet: the letters run past its foot, and the line would come up short.
            if textView.bounds.height < textView.contentSize.height - 0.5, revealTries == 0 {
                revealTries += 1
                return
            }
            revealing = nil
            let length = textView.textStorage.length
            guard let start = textView.position(from: textView.beginningOfDocument, offset: min(range.location, length)),
                  let end = textView.position(from: start, offset: min(range.length, length - min(range.location, length))),
                  let letters = textView.textRange(from: start, to: end) else { return }
            let place = range.length == 0 ? textView.caretRect(for: start) : textView.firstRect(for: letters)
            guard !place.isNull, !place.isInfinite else { return }
            let target = textView.convert(place, to: outer).insetBy(dx: 0, dy: -MemoStyle.lineHeight)
            let inset = outer.adjustedContentInset
            let top = outer.contentOffset.y + inset.top, bottom = outer.contentOffset.y + outer.bounds.height - inset.bottom
            var offset = outer.contentOffset.y
            if target.minY < top { offset -= top - target.minY } else if target.maxY > bottom { offset += target.maxY - bottom }
            offset = min(max(offset, -inset.top), max(-inset.top, outer.contentSize.height + inset.bottom - outer.bounds.height))
            if offset != outer.contentOffset.y { outer.setContentOffset(CGPoint(x: outer.contentOffset.x, y: offset), animated: false) }
        }

        func attach(_ view: MemoUITextView) {
            textView = view
            // The layout manager's delegate is UIKit's own; the grid is drawn over the rows (`TableGrid`).
            (view.textLayoutManager?.textContentManager as? NSTextContentStorage)?.delegate = self
            view.onLayout = { [weak self] in
                self?.refit()
                self?.revealWaiting()
            }
            NotificationCenter.default.addObserver(self, selector: #selector(keyboardMoved), name: UIResponder.keyboardDidChangeFrameNotification, object: nil)
            view.onAppearanceChange = { [weak self] in self?.restyle() }
            memos.commitEditor = { [weak self] in self?.commitComposing() }
            memos.isComposing = { [weak self] in self?.isComposing ?? false }
            memos.typing = { [weak self] change in self?.changeTyping(change) }
            memos.undoManager = { [weak self] in self?.textView?.undoManager }
            memos.typingValues = { [weak self] in self.map { MemoNSText.container($0.textView?.typingAttributes ?? [:]) } ?? AttributeContainer() }
        }

        #if DEBUG && targetEnvironment(simulator)
        /// `SIMPLIFY_SHOT=typing`: types as the Korean keyboard does (marked syllables, then Return)
        /// through the text view's own input methods, and logs what the view and the memo hold.
        func typeForCheck() {
            if PhoneSample.shot == "undo-typing" { undoTypingCheck() }
            guard PhoneSample.shot == "typing" else { return }
            Task { @MainActor [weak self] in
                try? await Task.sleep(for: .seconds(3))
                guard let view = self?.textView, let memos = self?.memos else { return }
                @MainActor func log(_ step: String) {
                    let shown = String(view.textStorage.string.suffix(24)), memo = String(String(memos.text.characters).suffix(24))
                    NSLog("TYPING %@ view=%@ memo=%@", step, shown.debugDescription, memo.debugDescription)
                }
                view.selectedRange = NSRange(location: view.textStorage.length, length: 0)
                view.insertText("\n")
                log("return")
                for word in ["한글", "잘된다"] {
                    for syllable in word {
                        view.setMarkedText(String(syllable), selectedRange: NSRange(location: 1, length: 0))
                        try? await Task.sleep(for: .milliseconds(150))
                        view.unmarkText()
                        try? await Task.sleep(for: .milliseconds(150))
                    }
                    log("word \(word)")
                    view.insertText("\n")
                    try? await Task.sleep(for: .milliseconds(1500))
                    log("return after \(word)")
                }
                // A pause on a syllable still being composed (a save comes meanwhile), then Return:
                // the keyboard commits the syllable and puts the line break after it.
                view.setMarkedText("끝", selectedRange: NSRange(location: 1, length: 0))
                try? await Task.sleep(for: .milliseconds(1800))
                view.unmarkText()
                view.insertText("\n")
                try? await Task.sleep(for: .milliseconds(300))
                log("return after a pause while composing")
                view.insertText("다음")
                try? await Task.sleep(for: .milliseconds(1500))
                log("next line")
                // After a chip: letters typed there are plain words.
                func place(after word: String) -> Bool {
                    let found = (view.textStorage.string as NSString).range(of: word)
                    guard found.location != NSNotFound else { return false }
                    view.selectedRange = NSRange(location: NSMaxRange(found), length: 0)
                    return true
                }
                if place(after: "견적서 보내기") {
                    view.setMarkedText("오", selectedRange: NSRange(location: 1, length: 0))
                    view.unmarkText()
                    try? await Task.sleep(for: .milliseconds(300))
                    let chips = MemoChips.chips(in: memos.text).map { String(memos.text[$0.range].characters) }
                    NSLog("TYPING chip chips=%@ line=%@", chips.description, String(String(memos.text.characters).split(separator: "\n")[1]).debugDescription)
                }
                // In a `$$ ` formula: the caret goes to its edge, and Return stays out of its letters.
                if place(after: "$$ \\sum_{k=1}") {
                    NSLog("TYPING formula caret=%d", view.selectedRange.location)
                    view.insertText("\n")
                    try? await Task.sleep(for: .milliseconds(300))
                    let lines = String(memos.text.characters).split(separator: "\n", omittingEmptySubsequences: false).filter { $0.contains("sum") || $0.contains("frac") }
                    NSLog("TYPING formula lines=%@", lines.description)
                }
                // In a table cell: typing goes in; Tab goes to the next cell.
                if place(after: "디자인\t") {
                    view.selectedRange = NSRange(location: view.selectedRange.location - 1, length: 0)
                    // As the keyboard does: the delegate is asked first (programmatic insertText skips it).
                    for key in ["팀", "\t", "9"] where self?.textView(view, shouldChangeTextIn: view.selectedRange, replacementText: key) ?? false {
                        view.insertText(key)
                    }
                    try? await Task.sleep(for: .milliseconds(300))
                    let rows = String(memos.text.characters).split(separator: "\n").filter { $0.contains("\t") }
                    let marked = MemoTableLayout.spans(in: MemoNSText.make(memos.text)).count
                    NSLog("TYPING table rows=%@ caret=%d tables=%d", rows.description, view.selectedRange.location, marked)
                }
                // Return with a syllable still marked, in a cell: the syllable stays, and Return is the table's.
                if place(after: "개발") {
                    view.setMarkedText("중", selectedRange: NSRange(location: 1, length: 0))
                    if let marked = view.markedTextRange {
                        let start = view.offset(from: view.beginningOfDocument, to: marked.start)
                        let length = view.offset(from: marked.start, to: marked.end)
                        if self?.textView(view, shouldChangeTextIn: NSRange(location: start, length: length), replacementText: "\n") ?? false {
                            view.insertText("\n")
                        }
                    }
                    try? await Task.sleep(for: .milliseconds(300))
                    let rows = String(memos.text.characters).split(separator: "\n").filter { $0.contains("\t") && !$0.hasPrefix("\t") }
                    NSLog("TYPING marked return rows=%@ caret=%d", rows.description, view.selectedRange.location)
                }
                // Another memo opened while a syllable is being composed: the syllable stays in this
                // memo, and the next one is not written over.
                guard let period = memos.period else { return }
                let tabs = memos.tabs(for: period).compactMap(\.id)
                guard let here = memos.noteID, let other = tabs.first(where: { $0 != here }) else { return }
                view.setMarkedText("중", selectedRange: NSRange(location: 1, length: 0))
                memos.choose(other)
                try? await Task.sleep(for: .milliseconds(2500))
                memos.flush()
                let bodies = memos.storedBodies([here, other]).map { MemoText.decode($0) }
                NSLog("TYPING switch here=%@ other=%@", String(String(bodies[0].characters).suffix(12)).debugDescription,
                      String(bodies[1].characters).debugDescription)
            }
        }

        /// `SIMPLIFY_SHOT=undo-typing`: typed words, a format bar change and a table key go back in
        /// order through the view's undo, and come again.
        private func undoTypingCheck() {
            Task { @MainActor [weak self] in
                try? await Task.sleep(for: .seconds(4))
                guard let view = self?.textView, let memos = self?.memos, let undo = view.undoManager else { return }
                @MainActor func step(_ name: String, _ change: () -> Void) async {
                    change()
                    try? await Task.sleep(for: .milliseconds(500))
                    NSLog("UNDO-TYPING %@ view=%@ memo=%@ bold=%@", name, view.textStorage.string.debugDescription,
                          String(memos.text.characters).debugDescription, "\(memos.text.runs.contains { $0[MemoAttributes.Bold.self] == true })")
                }
                view.selectedRange = NSRange(location: view.textStorage.length, length: 0)
                await step("type") { view.insertText("가나다") }
                await step("bold") { memos.selectedRange = NSRange(location: 0, length: 2); memos.toggle(MemoAttributes.Bold.self) }
                await step("type more") { view.selectedRange = NSRange(location: view.textStorage.length, length: 0); view.insertText(" 라마") }
                await step("return") { view.insertText("\n") }
                for name in ["undo return", "undo more", "undo bold", "undo type"] { await step(name) { undo.undo() } }
                for name in ["redo type", "redo bold", "redo more", "redo return"] { await step(name) { undo.redo() } }
            }
        }
        #endif

        private var isComposing: Bool { textView?.markedTextRange != nil }

        /// Puts the memo's letters in the text view when they changed outside it, never while a
        /// syllable is being composed (it would break up).
        func show(version: Int, force: Bool = false, clearsUndo: Bool = true) {
            guard let textView, force || version != shown, !isComposing else { return }
            shown = version
            // Read before the letters go in: putting them in reports a selection change of its own.
            let selection = memos.selectedRange
            let styled = MemoDisplay.styled(memos.text)
            // Before the letters go in: their paragraphs are made with it.
            hasRange = Self.hasRange(in: styled.string)
            // Undo steps were made on the letters just replaced (maybe another memo's); an undo of
            // the editor's own key keeps the rest, and the format bar's change is a step of its own.
            let made = memos.undoable.flatMap { $0.version == version ? $0 : nil }
            memos.undoable = nil
            if made == nil, clearsUndo {
                textView.attributedText = styled
                textView.undoManager?.removeAllActions()
                lastTyping = nil
            } else {
                // Not `attributedText`: setting it throws away the text view's whole undo history.
                textView.textStorage.setAttributedString(styled)
            }
            if let made { registerUndo(of: made.letters, selection: made.selection, in: textView) }
            textView.selectedRange = NSRange(location: min(selection.location, styled.length),
                                             length: max(0, min(selection.length, styled.length - min(selection.location, styled.length))))
            if styled.length == 0 { textView.typingAttributes = MemoDisplay.attributes(for: [:]) }
            measured = [:]
            textView.hasTables = Self.hasDecorations(styled)
            settleFirstParagraph()
            textView.setNeedsLayout()
        }

        private var picked = 0

        /// The memo asked for its selection to be picked (`PhoneMemos.pick`); not mid-syllable.
        func pick(_ request: Int) {
            guard let textView, request != picked, !isComposing else { return }
            picked = request
            let length = textView.textStorage.length, wanted = memos.selectedRange
            let location = min(wanted.location, length)
            textView.selectedRange = NSRange(location: location, length: min(wanted.length, length - location))
            reveal(textView.selectedRange)
        }

        /// What was last drawn for 찾기: the places, the shown one, and the letters' version.
        private var painted: (places: [NSRange], current: NSRange?, version: Int) = ([], nil, -1)

        /// 찾기's places drawn over the letters as TextKit 2 rendering attributes, so the memo's own
        /// letters never change: each on a grey ground, the shown one underlined in ink and scrolled
        /// to. Not while a syllable is being composed (the letters on screen are not the memo's).
        func paintFound() {
            guard let textView, !isComposing, let manager = textView.textLayoutManager, let content = manager.textContentManager else { return }
            let places = memos.isFinding ? memos.found : []
            let current = memos.isFinding ? memos.foundPlace?.range : nil
            guard places != painted.places || current != painted.current || shown != painted.version else { return }
            let moved = current != painted.current
            painted = (places, current, shown)
            manager.removeRenderingAttribute(.backgroundColor, for: manager.documentRange)
            manager.removeRenderingAttribute(.underlineStyle, for: manager.documentRange)
            manager.removeRenderingAttribute(.underlineColor, for: manager.documentRange)
            let length = textView.textStorage.length
            func range(_ place: NSRange) -> NSTextRange? {
                guard NSMaxRange(place) <= length, let start = content.location(content.documentRange.location, offsetBy: place.location),
                      let end = content.location(start, offsetBy: place.length) else { return nil }
                return NSTextRange(location: start, end: end)
            }
            for place in places {
                if let found = range(place) { manager.addRenderingAttribute(.backgroundColor, value: UIColor(Color.shade), for: found) }
            }
            if let current, let found = range(current) {
                manager.addRenderingAttribute(.underlineStyle, value: NSUnderlineStyle.thick.rawValue, for: found)
                manager.addRenderingAttribute(.underlineColor, value: UIColor(Color.ink), for: found)
                if moved { reveal(current) }
            }
        }

        /// A syllable still being composed is committed and given to the memo now, as an edit of the
        /// version the text view shows, before the app changes what is open.
        func commitComposing() {
            guard let textView, isComposing else { return }
            textView.unmarkText()
            let before = memos.text, caret = memos.selectedRange
            memos.editorTyped(MemoNSText.read(textView.textStorage), selection: textView.selectedRange, basedOn: shown)
            if memos.text != before { typed(from: before, selection: caret, in: textView) }
        }

        private var cardsDrawn = 0

        /// A file arrived, went, or started or stopped waiting: the cards are drawn again.
        func redrawCards(_ revision: Int) {
            guard revision != cardsDrawn, !isComposing else { return }
            cardsDrawn = revision
            restyle()
        }

        /// A tap on a drawn formula or a file's card: the 수식 sheet, or the card's choices.
        @objc func tapped(_ gesture: UITapGestureRecognizer) {
            guard gesture.state == .ended, let textView, !isComposing,
                  let manager = textView.textLayoutManager, let content = manager.textContentManager else { return }
            let inset = textView.textContainerInset, at = gesture.location(in: textView)
            let point = CGPoint(x: at.x - inset.left, y: at.y - inset.top)
            guard let fragment = manager.textLayoutFragment(for: point) else { return }
            let storage = textView.textStorage
            let start = content.offset(from: content.documentRange.location, to: fragment.rangeInElement.location)
            guard start <= storage.length else { return }
            let paragraph = (storage.string as NSString).paragraphRange(for: NSRange(location: start, length: 0))
            // Where the letters are drawn: a formula's hidden letters take no room, its picture does.
            func hit(_ range: NSRange) -> Bool {
                guard let from = content.location(content.documentRange.location, offsetBy: range.location),
                      let to = content.location(from, offsetBy: range.length), let letters = NSTextRange(location: from, end: to) else { return false }
                var frame = CGRect.null
                manager.enumerateTextSegments(in: letters, type: .standard, options: []) { _, segment, _, _ in
                    frame = frame.union(segment)
                    return true
                }
                return frame.insetBy(dx: -4, dy: -4).contains(point)
            }
            if let formula = MemoMath.formulas(in: storage, paragraph: paragraph).first(where: { hit($0.letters) }) {
                memos.editFormula(formula)
                return
            }
            storage.enumerateAttribute(NSAttributedString.Key(MemoAttributes.Attachment.name), in: paragraph) { value, part, stop in
                guard part.length == 1, let ref = (value as? String).flatMap(MemoAttachments.Ref.init(value:)), hit(part) else { return }
                memos.pickedCard = PhoneMemos.PickedCard(ref: ref, location: part.location)
                stop.pointee = true
            }
        }

        nonisolated func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                                           shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }

        /// Dark or light: formulas and cards are drawn again in the new colours.
        private func restyle() {
            guard let textView, let storage = textView.textLayoutManager?.textContentManager as? NSTextContentStorage,
                  let text = storage.textStorage, text.length > 0 else { return }
            let whole = NSRange(location: 0, length: text.length)
            storage.processEditing(for: text, edited: .editedAttributes, range: whole, changeInLength: 0, invalidatedRange: whole)
            textView.textLayoutManager?.textViewportLayoutController.layoutViewport()
            textView.setNeedsLayout()
        }

        // MARK: UITextViewDelegate

        func textViewDidChange(_ textView: UITextView) {
            // A syllable being composed: the memo waits for the letter to be committed.
            guard !isComposing else { return }
            // An edit of the version shown; letters from an older one (another memo opened while a
            // syllable was composed) are not taken (`MemoSession.typed`).
            let before = memos.text, caret = memos.selectedRange
            memos.editorTyped(MemoNSText.read(textView.textStorage), selection: textView.selectedRange, basedOn: shown)
            if memos.text != before { typed(from: before, selection: caret, in: textView) }
            // The memo changed them (a refused edit, marks taken off typed letters), or a newer version
            // waited for the composing to end: shown once UIKit has finished with this key (replacing
            // the letters inside its own input handling can upset the key it is handling).
            DispatchQueue.main.async { [weak self] in
                guard let self, !self.isComposing, self.memos.editorVersion != self.shown else { return }
                self.show(version: self.memos.editorVersion, force: true)
            }
            settleFirstParagraph()
            (textView as? MemoUITextView)?.hasTables = Self.hasDecorations(textView.textStorage)
            textView.setNeedsLayout()
        }

        func textViewDidChangeSelection(_ textView: UITextView) {
            guard !isComposing else { return }
            if snapOutOfFormula(textView) { return }
            lastCaret = textView.selectedRange.length == 0 ? textView.selectedRange.location : nil
            memos.caretMoved(textView.selectedRange)
            plainTyping(textView)
            followCaretCell(textView)
            followRules(textView)
            // Typing, a line break, a paste: the caret stays in sight (a scrolling view keeps it itself).
            // Only the caret's end: a handle dragged down a selection is followed, not its first line.
            if !textView.isScrollEnabled, textView.isFirstResponder { reveal(NSRange(location: NSMaxRange(textView.selectedRange), length: 0)) }
            // A composition cancelled without a change: a newer version that waited for it shows now.
            if memos.editorVersion != shown {
                DispatchQueue.main.async { [weak self] in
                    guard let self, !self.isComposing, self.memos.editorVersion != self.shown else { return }
                    self.show(version: self.memos.editorVersion, force: true)
                }
            }
        }

        /// Return, Tab and Delete in or under a table and in lists do what they do on the Mac
        /// (`MemoSession.press`); never while a syllable is being composed, whose keys are the input method's.
        func textView(_ textView: UITextView, shouldChangeTextIn range: NSRange, replacementText text: String) -> Bool {
            if isComposing {
                // Return or Tab with a syllable still marked: the syllable is finished first, as the
                // Mac's `finishComposing` does, and the key then goes where it always goes. Left to
                // UIKit, the line break would take the syllable's place.
                guard text == "\n" || text == "\t" else { return true }
                commitComposing()
                textView.insertText(text)
                return false
            }
            let caret = textView.selectedRange
            let key: MemoSession.Key? = switch text {
            // With a selection too: in a table it moves on as the Mac's does (the session decides).
            case "\n": .returnKey
            case "\t": range.length == 0 ? .tab : nil
            // Delete with a caret: the letter before it (a forward delete has the letter after).
            case "": range.length == 1 && caret.length == 0 && range.location == caret.location - 1 ? .deleteBackward : nil
            default: nil
            }
            guard let key else { return true }
            let before = memos.text, selectionBefore = caret
            memos.selectedRange = caret
            guard memos.press(key) else { return true }
            // Shown now, as the Mac makes the edit in the key itself: a letter typed right after goes
            // where the key put the caret. Undo takes the key back.
            show(version: memos.editorVersion, force: true)
            registerUndo(of: before, selection: selectionBefore, in: textView)
            return false
        }

        /// When typing last made an undo step; nil once another step (or a cleared history) came after.
        private var lastTyping: Date?

        /// Typing as undo steps: one a burst, a pause of a second or another step between starting the next.
        private func typed(from letters: AttributedString, selection: NSRange, in textView: UITextView) {
            if let last = lastTyping, Date.now.timeIntervalSince(last) < 1 {
                lastTyping = .now
                return
            }
            registerUndo(of: letters, selection: selection, in: textView)
            lastTyping = .now
        }

        /// A key's, the format bar's or typing's edit as one undo step: the letters as they were, and
        /// the caret. Registered again the other way while undoing, so 다시 하기 makes it once more.
        private func registerUndo(of letters: AttributedString, selection: NSRange, in textView: UITextView) {
            lastTyping = nil
            textView.undoManager?.registerUndo(withTarget: self) { coordinator in
                guard let view = coordinator.textView else { return }
                let now = coordinator.memos.text, caret = view.selectedRange
                coordinator.memos.restore(letters, selection: selection)
                coordinator.show(version: coordinator.memos.editorVersion, force: true, clearsUndo: false)
                coordinator.registerUndo(of: now, selection: caret, in: view)
            }
        }

        func textViewDidBeginEditing(_ textView: UITextView) { onFocus?(true) }
        // A view leaving its window (모아 보기's next memo, the layout switch) gives up the keyboard
        // to the editor taking its place; writing goes on there.
        func textViewDidEndEditing(_ textView: UITextView) {
            if (textView as? MemoUITextView)?.isLeavingWindow == true { return }
            onFocus?(false)
        }

        /// The format bar with nothing picked: the letters typed next take the change.
        private func changeTyping(_ change: (inout AttributeContainer) -> Void) {
            guard let textView else { return }
            var values = MemoNSText.container(textView.typingAttributes)
            change(&values)
            guard let run = AttributedString("x", attributes: values).runs.first else { return }
            var typing = MemoNSText.attributes(of: run)
            typing.merge(MemoDisplay.attributes(for: typing)) { _, display in display }
            textView.typingAttributes = typing
        }

        /// The letters typed next are plain words: nothing of a chip, a formula, an attachment or a
        /// link carries on from the letter before the caret (or onto the next line), and a table's
        /// mark only inside its rows. Set before a syllable starts, so composing never needs a fix.
        private func plainTyping(_ textView: UITextView) {
            let values = MemoTyping.values(in: textView.textStorage, at: textView.selectedRange.location)
            var typing = values
            typing.merge(MemoDisplay.attributes(for: values)) { _, display in display }
            textView.typingAttributes = typing
        }

        /// Where the caret was before its last move, for the way it was going.
        private var lastCaret: Int?

        /// A caret inside a drawn formula's hidden letters goes to its nearer edge, so a line break
        /// or a letter typed at its end lands after it. True when it moved the caret.
        private func snapOutOfFormula(_ textView: UITextView) -> Bool {
            let selection = textView.selectedRange
            guard selection.length == 0 else { return false }
            let storage = textView.textStorage
            let string = storage.string as NSString
            guard selection.location <= string.length else { return false }
            let paragraph = string.paragraphRange(for: selection)
            for formula in MemoMath.formulas(in: storage, paragraph: paragraph) where formula.latex.length > 0 {
                let letters = formula.letters
                guard selection.location > letters.location, selection.location < NSMaxRange(letters) else { continue }
                // The way the caret was going (an arrow key): on past the formula; a tap, the nearer edge.
                let toEnd: Bool = if let previous = lastCaret, previous <= letters.location { true }
                    else if let previous = lastCaret, previous >= NSMaxRange(letters) { false }
                    else { NSMaxRange(letters) - selection.location <= selection.location - letters.location }
                textView.selectedRange = NSRange(location: toEnd ? NSMaxRange(letters) : letters.location, length: 0)
                return true
            }
            return false
        }

        /// The table cell the caret is in: its row is drawn again with the cell boxed and cut around
        /// the caret, as the Mac's.
        private var caretCell: (row: NSRange, column: Int, location: Int)?

        /// The rule paragraph the caret is on, shown as letters.
        private var openRule: NSRange?

        /// A rule under the caret shows its letters; the one it left is drawn again as a line. A
        /// change in whether some time line has a range redraws every line.
        private func followRules(_ textView: UITextView) {
            let storage = textView.textStorage
            let string = storage.string as NSString
            guard let content = textView.textLayoutManager?.textContentManager as? NSTextContentStorage else { return }
            let widened = Self.hasRange(in: storage.string)
            if widened != hasRange {
                hasRange = widened
                let whole = NSRange(location: 0, length: storage.length)
                if whole.length > 0 { content.processEditing(for: storage, edited: .editedAttributes, range: whole, changeInLength: 0, invalidatedRange: whole) }
            }
            let caret = textView.selectedRange
            var rule: NSRange?
            if textView.isFirstResponder, caret.location <= string.length {
                let paragraph = string.paragraphRange(for: NSRange(location: caret.location, length: 0))
                if paragraph.length > 0, MemoTimeline.isRule(Self.line(storage.string, paragraph)) { rule = paragraph }
            }
            guard rule != openRule else { return }
            let old = openRule
            openRule = rule
            for range in [old, rule].compactMap({ $0 }) where NSMaxRange(range) <= string.length {
                let paragraph = string.paragraphRange(for: NSRange(location: range.location, length: 0))
                content.processEditing(for: storage, edited: .editedAttributes, range: paragraph, changeInLength: 0, invalidatedRange: paragraph)
            }
            textView.setNeedsLayout()
        }

        /// Something the grid view draws: a table, a rule or a quote.
        private static func hasDecorations(_ text: NSAttributedString) -> Bool {
            if !MemoTableLayout.spans(in: text).isEmpty { return true }
            return text.string.split(separator: "\n").contains { MemoTimeline.isRule($0) || MemoLists.marker($0)?.isQuoted == true }
        }

        private static func hasRange(in string: String) -> Bool {
            string.split(separator: "\n", omittingEmptySubsequences: true).contains { MemoTimeline.stampLength($0) == 17 }
        }

        private func followCaretCell(_ textView: UITextView) {
            let storage = textView.textStorage
            let caret = textView.selectedRange.location
            var cell: (row: NSRange, column: Int, location: Int)?
            if textView.isFirstResponder, textView.selectedRange.length == 0, let table = MemoTableLayout.table(in: storage, at: min(caret, storage.length)),
               let here = MemoTables.cell(at: caret, rows: table.rows, in: storage.string as NSString) {
                cell = (table.rows[here.row], here.column, caret)
            }
            let old = caretCell
            guard old?.row != cell?.row || old?.column != cell?.column || old?.location != cell?.location else { return }
            caretCell = cell
            guard let content = textView.textLayoutManager?.textContentManager as? NSTextContentStorage else { return }
            let string = storage.string as NSString
            for row in [old?.row, cell?.row].compactMap({ $0 }) where NSMaxRange(row) <= string.length {
                let range = string.paragraphRange(for: row)
                content.processEditing(for: storage, edited: .editedAttributes, range: range, changeInLength: 0, invalidatedRange: range)
            }
            textView.setNeedsLayout()
        }

        /// SwiftUI's TextEditor laid the first paragraph one line too low after a syllable was
        /// committed (the Mac's af47341); kept here too: when TextKit has put it lower, laid out again.
        private func settleFirstParagraph() {
            Task { @MainActor [weak self] in
                guard let manager = self?.textView?.textLayoutManager else { return }
                var top: CGFloat?
                var range: NSTextRange?
                manager.enumerateTextLayoutFragments(from: manager.documentRange.location, options: []) { fragment in
                    top = fragment.layoutFragmentFrame.minY
                    range = fragment.rangeInElement
                    return false
                }
                guard let top, top != 0, let range else { return }
                manager.invalidateLayout(for: range)
                manager.ensureLayout(for: range)
                manager.textViewportLayoutController.layoutViewport()
            }
        }

        /// The memo's width changed: every table is fitted again.
        private func refit() {
            guard let textView, let storage = textView.textLayoutManager?.textContentManager as? NSTextContentStorage, let text = storage.textStorage else { return }
            let width = tableWidth
            guard width != fittedWidth else { return }
            fittedWidth = width
            measured = [:]
            // Tables and attachment cards are fitted to the width again.
            guard text.length > 0 else { return }
            let whole = NSRange(location: 0, length: text.length)
            storage.processEditing(for: text, edited: .editedAttributes, range: whole, changeInLength: 0, invalidatedRange: whole)
            textView.textLayoutManager?.textViewportLayoutController.layoutViewport()
        }

        private var tableWidth: CGFloat? {
            guard let container = textView?.textContainer, container.size.width > 0, container.size.width < 100_000 else { return nil }
            return container.size.width - container.lineFragmentPadding * 2
        }

        // MARK: NSTextContentStorageDelegate

        nonisolated func textContentStorage(_ textContentStorage: NSTextContentStorage, textParagraphWith range: NSRange) -> NSTextParagraph? {
            nonisolated(unsafe) let storage = textContentStorage
            nonisolated(unsafe) var made: NSTextParagraph?
            MainActor.assumeIsolated { made = paragraph(storage, range) }
            return made
        }

        private func paragraph(_ storage: NSTextContentStorage, _ range: NSRange) -> NSTextParagraph? {
            guard let text = storage.textStorage, NSMaxRange(range) <= text.length, range.length > 0 else { return nil }
            if let row = tableParagraph(text, range) { return NSTextParagraph(attributedString: row) }
            let line = Self.line(text.string, range)
            // A code block keeps its own face.
            let isCode = text.attribute(NSAttributedString.Key(MemoAttributes.Code.name), at: range.location, effectiveRange: nil) as? Bool == true
            // A rule shows its letters while the caret is on it, so it can be edited like any line.
            if !isCode, MemoTimeline.isRule(line), openRule != range {
                let shown = text.copiedPart(range)
                shown.addAttributes([.foregroundColor: UIColor.clear, .font: UIFont.systemFont(ofSize: 1), .backgroundColor: UIColor.clear],
                                    range: NSRange(location: 0, length: (line as NSString).length))
                shown.addAttribute(.phoneRule, value: true, range: NSRange(location: 0, length: shown.length))
                return NSTextParagraph(attributedString: shown)
            }
            var shown: NSMutableAttributedString? = isCode ? nil
                : MemoTimeline.stampLength(line).map { stampParagraph(text, range, line, $0) } ?? blockParagraph(text, range, line)
            shown = formulaParagraph(shown, text, range)
            shown = attachmentParagraph(shown, text, range)
            return shown.map(NSTextParagraph.init(attributedString:))
        }

        /// The paragraph's letters without its line break.
        private static func line(_ string: String, _ range: NSRange) -> String {
            var line = (string as NSString).substring(with: range)
            while line.last?.isNewline == true { line.removeLast() }
            return line
        }

        private static func width(of letters: String, font: UIFont) -> CGFloat {
            (letters as NSString).size(withAttributes: [.font: font]).width
        }

        /// Some timeline line has a range (`08:30-09:15`), which widens the time column.
        private var hasRange = false

        /// A timeline line: the time in figures and soft ink, the words from a column after it (the Mac's).
        private func stampParagraph(_ text: NSAttributedString, _ range: NSRange, _ line: String, _ length: Int) -> NSMutableAttributedString {
            let shown = text.copiedPart(range)
            let stamp = NSRange(location: 0, length: (String(line.prefix(length)) as NSString).length)
            let size = (text.attribute(.font, at: range.location, effectiveRange: nil) as? UIFont)?.pointSize ?? MemoStyle.size
            let figures = UIFont.monospacedDigitSystemFont(ofSize: size, weight: .regular)
            shown.addAttributes([.font: figures, .foregroundColor: UIColor(Color.inkSoft)], range: stamp)
            let width = Self.width(of: String(line.prefix(length)), font: figures)
            let column = stampColumn(size: size)
            // The space after the time stretches to the column, so every line's words start together.
            if stamp.length < (line as NSString).length {
                let space = Self.width(of: " ", font: figures)
                shown.addAttribute(.kern, value: max(0, column - width - space), range: NSRange(location: stamp.length, length: 1))
            }
            let style = ((shown.attribute(.paragraphStyle, at: 0, effectiveRange: nil) as? NSParagraphStyle)?.mutableCopy() as? NSMutableParagraphStyle) ?? NSMutableParagraphStyle()
            style.headIndent = column
            shown.addAttribute(.paragraphStyle, value: style, range: NSRange(location: 0, length: shown.length))
            return shown
        }

        private func stampColumn(size: CGFloat) -> CGFloat {
            Self.width(of: hasRange ? "00.00 00:00-00:00 " : "00.00 00:00 ", font: .monospacedDigitSystemFont(ofSize: size, weight: .regular))
        }

        /// A list item, a quote, a timeline line's child, or a title line as drawn; nil for any
        /// other. The Mac's `blockParagraph` in UIKit's fonts.
        private func blockParagraph(_ text: NSAttributedString, _ range: NSRange, _ line: String) -> NSMutableAttributedString? {
            let string = text.string as NSString
            let letters = NSRange(location: range.location, length: (line as NSString).length)
            let isChild = MemoTimeline.isChild(letters, in: string)
            let marker = MemoLists.marker(line, offset: isChild ? 1 : 0)
            let paragraph = (text.attribute(NSAttributedString.Key(MemoAttributes.Paragraph.name), at: range.location, effectiveRange: nil) as? String)
                .flatMap(MemoParagraph.init(rawValue:))
            guard marker != nil || paragraph != nil || isChild else { return nil }
            let shown = text.copiedPart(range)
            let whole = NSRange(location: 0, length: shown.length)
            let style = ((shown.attribute(.paragraphStyle, at: 0, effectiveRange: nil) as? NSParagraphStyle)?.mutableCopy() as? NSMutableParagraphStyle) ?? NSMutableParagraphStyle()
            switch paragraph {
            case .title?: style.paragraphSpacingBefore = Metrics.spaceXs
            case .heading?: style.paragraphSpacingBefore = Metrics.spaceM
            case .sub?: style.paragraphSpacingBefore = Metrics.spaceS
            case nil: break
            }
            let ink = NSAttributedString.Key(MemoAttributes.Ink.name)
            // A quote's `> ` hidden; what follows starts past the ink line, wrapped lines too.
            let quoteIndent = marker?.isQuoted == true ? Metrics.lineSpine + Metrics.spaceL : 0
            if let marker, marker.isQuoted, shown.length >= 2 {
                let font = MemoDisplay.bodyFont
                shown.addAttribute(.font, value: font, range: NSRange(location: 0, length: 2))
                shown.addAttribute(.foregroundColor, value: UIColor.clear, range: NSRange(location: 0, length: 1))
                let inset = marker.quoted && marker.kind != .quote ? Self.listInset : 0
                shown.addAttribute(.kern, value: max(0, quoteIndent + inset - Self.width(of: "> ", font: font)), range: NSRange(location: 1, length: 1))
                if shown.length > 2 {
                    shown.enumerateAttribute(ink, in: NSRange(location: 2, length: shown.length - 2)) { value, part, _ in
                        if value == nil { shown.addAttribute(.foregroundColor, value: UIColor(Color.inkSoft), range: part) }
                    }
                }
                style.headIndent = quoteIndent
                shown.addAttribute(.phoneQuote, value: true, range: whole)
            }
            // A timeline line's child: its first tab reaches the time's words, the rest a level each.
            let childIndent = isChild ? stampColumn(size: MemoStyle.size) : 0
            if isChild, marker == nil {
                let tabs = max(1, line.prefix { $0 == "\t" }.count)
                style.tabStops = (1...tabs).map { NSTextTab(textAlignment: .left, location: childIndent + CGFloat($0 - 1) * MemoLists.levelIndent) }
                style.defaultTabInterval = MemoLists.levelIndent
                style.headIndent = childIndent + CGFloat(tabs - 1) * MemoLists.levelIndent
            }
            if let marker, marker.kind != .quote {
                // A tab a level; the marker, then the words from a column after it, wrapped lines too.
                let base = quoteIndent + childIndent + Self.listInset
                if !marker.quoted { style.firstLineHeadIndent = Self.listInset }
                style.tabStops = (1...max(1, marker.level)).map { NSTextTab(textAlignment: .left, location: base + CGFloat($0 - marker.offset) * MemoLists.levelIndent) }
                style.defaultTabInterval = MemoLists.levelIndent
                let label = NSRange(location: marker.labelOffset, length: (marker.label as NSString).length)
                guard NSMaxRange(label) < shown.length else { return shown }
                let drawn = MemoLists.shownLabel(marker)
                if drawn != marker.label, (drawn as NSString).length == label.length { shown.replaceCharacters(in: label, with: drawn) }
                let size = (shown.attribute(.font, at: label.location, effectiveRange: nil) as? UIFont)?.pointSize ?? MemoStyle.size
                let font: UIFont = switch marker.kind {
                case .number: .monospacedDigitSystemFont(ofSize: size, weight: .regular)
                // A geometric dot about half the letters' size, raised to their middle.
                case .bullet: .systemFont(ofSize: (size * 0.5).rounded())
                default: .systemFont(ofSize: size)
                }
                shown.addAttributes([.font: font, .foregroundColor: marker.quoted ? UIColor(Color.inkSoft) : UIColor(Color.ink)], range: label)
                if marker.kind == .bullet { shown.addAttribute(.baselineOffset, value: (size * 0.15).rounded(), range: label) }
                let space = NSRange(location: NSMaxRange(label), length: 1)
                shown.addAttribute(.font, value: font, range: space)
                let width = Self.width(of: drawn, font: font) + Self.width(of: " ", font: font)
                let column: CGFloat = marker.kind == .number ? 26 : MemoLists.levelIndent
                shown.addAttribute(.kern, value: max(0, column - width), range: space)
                style.headIndent = base + CGFloat(marker.labelLevel) * MemoLists.levelIndent + max(column, width)
            }
            shown.addAttribute(.paragraphStyle, value: style, range: whole)
            return shown
        }

        /// How far in a list's first level starts (the Mac's `listInset`).
        private static let listInset: CGFloat = Metrics.spaceL

        /// An attached file's letter drawn as the reader's card: its kind and name in a hairline box.
        private func attachmentParagraph(_ base: NSMutableAttributedString?, _ text: NSAttributedString, _ range: NSRange) -> NSMutableAttributedString? {
            let key = NSAttributedString.Key(MemoAttributes.Attachment.name)
            var cards: [(NSRange, MemoAttachments.Ref)] = []
            text.enumerateAttribute(key, in: range) { value, part, _ in
                if let ref = (value as? String).flatMap(MemoAttachments.Ref.init(value:)) { cards.append((part, ref)) }
            }
            guard !cards.isEmpty, let width = tableWidth else { return base }
            let shown = base ?? text.copiedPart(range)
            guard shown.length == range.length else { return shown }
            let traits = textView?.traitCollection ?? .current
            for (part, ref) in cards where part.length == 1 {
                let attachment = NSTextAttachment(image: Self.card(ref, state: memos.state(ref), status: memos.status(ref), width: width, traits: traits))
                attachment.bounds = CGRect(x: 0, y: -6, width: width, height: 44)
                shown.addAttribute(.attachment, value: attachment, range: NSRange(location: part.location - range.location, length: 1))
            }
            return shown
        }

        /// The card as the Mac's: dashed while the file is on its way, `?` when it is nowhere.
        private static func card(_ ref: MemoAttachments.Ref, state: PhoneMemos.AttachmentState, status: String, width: CGFloat,
                                 traits: UITraitCollection) -> UIImage {
            let size = CGSize(width: width, height: 44)
            let waiting = state == .waiting, missing = state == .missing
            return UIGraphicsImageRenderer(size: size).image { _ in
                let shade = UIColor(Color.shade).resolvedColor(with: traits), raised = UIColor(Color.raised).resolvedColor(with: traits)
                let ink = UIColor(Color.ink).resolvedColor(with: traits), soft = UIColor(Color.inkSoft).resolvedColor(with: traits)
                shade.setStroke()
                let edge = UIBezierPath(rect: CGRect(origin: .zero, size: size).insetBy(dx: 0.5, dy: 0.5))
                if waiting { edge.setLineDash([4, 3], count: 2, phase: 0) }
                edge.stroke()
                let badge = CGRect(x: 10, y: 5, width: 28, height: 34)
                raised.setFill()
                UIRectFill(badge)
                UIBezierPath(rect: badge.insetBy(dx: 0.5, dy: 0.5)).stroke()
                let kind = (missing ? "?" : String(ref.fileExtension.uppercased().prefix(4))) as NSString
                let small = [NSAttributedString.Key.font: UIFont.systemFont(ofSize: 11), .foregroundColor: soft]
                let kindSize = kind.size(withAttributes: small)
                kind.draw(at: CGPoint(x: badge.midX - kindSize.width / 2, y: badge.midY - kindSize.height / 2), withAttributes: small)
                let line = NSMutableParagraphStyle()
                line.lineBreakMode = .byTruncatingTail
                (ref.name as NSString).draw(in: CGRect(x: 48, y: 5, width: width - 56, height: 18),
                                            withAttributes: [.font: UIFont.systemFont(ofSize: 13), .foregroundColor: waiting ? soft : ink, .paragraphStyle: line])
                (status as NSString).draw(in: CGRect(x: 48, y: 24, width: width - 56, height: 15),
                                          withAttributes: [.font: UIFont.monospacedDigitSystemFont(ofSize: 11, weight: .regular), .foregroundColor: soft, .paragraphStyle: line])
            }
        }

        private func edges(of table: (id: String, rows: [NSRange]), in text: NSAttributedString) -> [CGFloat] {
            let letters = text.copiedPart(MemoTables.span(of: table.rows))
            let width = tableWidth
            if let known = measured[table.id], known.width == width, known.letters.isEqual(to: letters) { return known.edges }
            let edges = MemoTableLayout.edges(rows: table.rows, in: text.string as NSString, width: width) { index, cell in
                let letters = text.copiedPart(cell)
                if index == 0 { MemoDisplay.embolden(letters) }
                return letters.size().width
            }
            measured[table.id] = (letters, width, edges)
            return edges
        }

        /// A table row as drawn: cells on the column edges (a number against its cell's right
        /// edge), never wrapped; the first row in bold; a cell too long for its column cut with `…`.
        private func tableParagraph(_ text: NSAttributedString, _ range: NSRange) -> NSMutableAttributedString? {
            guard let table = MemoTableLayout.table(in: text, at: range.location) else { return nil }
            let string = text.string as NSString
            let row = MemoLists.lineContent(of: range, in: string)
            guard let index = table.rows.firstIndex(of: row) else { return nil }
            let edges = edges(of: table, in: text)
            let shown = text.copiedPart(range)
            let whole = NSRange(location: 0, length: shown.length)
            if index == 0 { MemoDisplay.embolden(shown) }
            let style = ((shown.attribute(.paragraphStyle, at: 0, effectiveRange: nil) as? NSParagraphStyle)?.mutableCopy() as? NSMutableParagraphStyle) ?? NSMutableParagraphStyle()
            let padding = MemoTableLayout.cellPadding
            style.firstLineHeadIndent = padding
            style.headIndent = padding
            style.lineBreakMode = .byClipping
            let font = (shown.length > 0 ? shown.attribute(.font, at: 0, effectiveRange: nil) as? UIFont : nil) ?? MemoDisplay.bodyFont
            let ellipsisWidth = ceil((MemoTableLayout.ellipsis as NSString).size(withAttributes: [.font: font]).width)
            var stops: [NSTextTab] = []
            var ellipses: [CGFloat] = []
            let here = caretCell?.row == row ? caretCell : nil
            for (column, cell) in MemoTables.cellRanges(of: row, in: string).enumerated() {
                let left = column < edges.count - 1 ? edges[column] : edges[edges.count - 1]
                let right = column + 1 < edges.count ? edges[column + 1] : left
                let local = NSRange(location: cell.location - range.location, length: cell.length)
                let caret = here?.column == column ? here.map { $0.location - range.location } : nil
                let cut = Self.cut(shown, local, room: max(0, right - left - 2 * padding), ellipsis: ellipsisWidth, caret: caret)
                if let lead = cut.lead { ellipses.append(left + padding + lead) }
                if let tail = cut.tail { ellipses.append(left + padding + tail) }
                guard column > 0 else { continue }
                if cut.lead == nil, cut.tail == nil, column + 1 < edges.count, MemoTables.isNumber(string.substring(with: cell)) {
                    stops.append(NSTextTab(textAlignment: .right, location: right - padding))
                } else {
                    stops.append(NSTextTab(textAlignment: .left, location: left + padding))
                }
            }
            style.tabStops = stops
            style.defaultTabInterval = MemoTableLayout.leastCellWidth
            shown.addAttribute(.paragraphStyle, value: style, range: whole)
            shown.addAttribute(.phoneTableRow, value: PhoneTableRow(edges: edges, isFirst: index == 0, ellipses: ellipses, font: font,
                                                                    caretColumn: here?.column), range: whole)
            return shown
        }

        /// A cell's letters cut to `room` (`MemoTableLayout.cut`): those that do not fit take no
        /// room and do not show; kept from the front, or around the caret in its cell, as the Mac's.
        /// Where a `…` goes before and after the shown letters, from the cell's text start.
        private static func cut(_ shown: NSMutableAttributedString, _ cell: NSRange, room: CGFloat, ellipsis: CGFloat,
                                caret: Int?) -> (lead: CGFloat?, tail: CGFloat?) {
            func width(_ from: Int, _ to: Int) -> CGFloat {
                to > from ? shown.attributedSubstring(from: NSRange(location: from, length: to - from)).size().width : 0
            }
            guard cell.length > 0, width(cell.location, NSMaxRange(cell)) > room + 0.5 else { return (nil, nil) }
            var places = [cell.location]
            let letters = shown.string as NSString
            while let last = places.last, last < NSMaxRange(cell) {
                places.append(NSMaxRange(letters.rangeOfComposedCharacterSequence(at: last)))
            }
            guard let part = MemoTableLayout.cut(places: places, room: room, ellipsis: ellipsis, caret: caret, width: width) else { return (nil, nil) }
            let gone: [NSAttributedString.Key: Any] = [.font: MemoDisplay.hiddenFont, .foregroundColor: UIColor.clear,
                                                        .backgroundColor: UIColor.clear, .underlineStyle: 0, .strikethroughStyle: 0]
            if part.start > cell.location {
                shown.addAttributes(gone, range: NSRange(location: cell.location, length: part.start - cell.location))
                // The shown letters start after the `…`.
                shown.addAttribute(.kern, value: ellipsis, range: letters.rangeOfComposedCharacterSequence(at: part.start - 1))
            }
            if part.end < NSMaxRange(cell) { shown.addAttributes(gone, range: NSRange(location: part.end, length: NSMaxRange(cell) - part.end)) }
            let lead: CGFloat? = part.start > cell.location ? 0 : nil
            let tail: CGFloat? = part.end < NSMaxRange(cell) ? (lead == nil ? 0 : ellipsis) + width(part.start, part.end) : nil
            return (lead, tail)
        }

        /// The paragraph with each readable formula drawn in place of its letters; nil when it has
        /// none. An unreadable one stays as its letters.
        private func formulaParagraph(_ base: NSMutableAttributedString?, _ text: NSAttributedString, _ range: NSRange) -> NSMutableAttributedString? {
            let formulas = MemoMath.formulas(in: text, paragraph: range)
            guard !formulas.isEmpty else { return base }
            let shown = base ?? text.copiedPart(range)
            // Every change below keeps the letters' count, so the caret's places stay the text's.
            guard shown.length == range.length else { return shown }
            let style = ((shown.attribute(.paragraphStyle, at: 0, effectiveRange: nil) as? NSParagraphStyle)?.mutableCopy() as? NSMutableParagraphStyle) ?? NSMutableParagraphStyle()
            let traits = textView?.traitCollection ?? .current
            var grows = false
            for formula in formulas {
                let letters = NSRange(location: formula.letters.location - range.location, length: formula.letters.length)
                let latexRange = NSRange(location: formula.latex.location - range.location, length: formula.latex.length)
                let latex = (text.string as NSString).substring(with: formula.latex)
                guard latexRange.length > 0, !latex.trimmingCharacters(in: .whitespaces).isEmpty else { continue }
                let size: CGFloat = formula.isDisplay ? 19 : 16
                let ink = (text.attribute(NSAttributedString.Key(MemoAttributes.Ink.name), at: formula.latex.location, effectiveRange: nil) as? String)
                    .flatMap(Palette.init(rawValue:))
                let color = UIColor(ink?.ink ?? Color.ink).resolvedColor(with: traits)
                guard case .success(let shape) = FormulaPicture.shape(latex, size: size, display: formula.isDisplay),
                      let image = FormulaPicture.image(latex, size: size, display: formula.isDisplay, color: color) else { continue }
                if formula.isDisplay || shape.height > TextStyle.memo.lineHeight - 4 { grows = true }
                let attachment = NSTextAttachment(image: image)
                attachment.bounds = CGRect(x: 0, y: -shape.descent, width: shape.width, height: shape.height)
                // The letters (and a formula line's `$$ `) take no room; the first stands for the drawing.
                shown.addAttributes([.font: MemoDisplay.hiddenFont, .foregroundColor: UIColor.clear, .backgroundColor: UIColor.clear], range: letters)
                let first = (shown.string as NSString).rangeOfComposedCharacterSequence(at: latexRange.location)
                var kept = shown.attributes(at: first.location, effectiveRange: nil)
                kept[.font] = nil
                kept[.foregroundColor] = nil
                kept[.attachment] = attachment
                shown.replaceCharacters(in: first, with: NSAttributedString(string: "\u{FFFC}" + String(repeating: "\u{200B}", count: first.length - 1), attributes: kept))
                if formula.isDisplay { style.alignment = .center }
            }
            if grows {
                style.minimumLineHeight = TextStyle.memo.lineHeight
                style.maximumLineHeight = 0
            }
            shown.addAttribute(.paragraphStyle, value: style, range: NSRange(location: 0, length: shown.length))
            return shown
        }
    }
}

/// The text view; tells the editor when its width or appearance changed, and keeps the table
/// grid over what is on screen.
final class MemoUITextView: UITextView {
    /// The scroll it sits in (the iPad's panel), when it does not scroll itself.
    var enclosingScrollView: UIScrollView? {
        var view = superview
        while let next = view, !(next is UIScrollView) { view = next.superview }
        return view as? UIScrollView
    }
    /// The memo behind the view, for tables through the clipboard (`PhoneMemos.tableClip`).
    weak var book: PhoneMemos?
    /// On its way out of the window, where ending its editing is not the writer's doing.
    private(set) var isLeavingWindow = false

    /// The memo's own undo history, every step registered by the editor (`Coordinator.registerUndo`,
    /// typing too): UIKit's text undo manager drops all its steps whenever the letters are put in
    /// from outside (the format bar, a table key, undo itself). Lazy: the view is made by an
    /// Objective-C initializer that skips Swift's stored defaults.
    private lazy var history = UndoManager()
    override var undoManager: UndoManager? { history }

    override func willMove(toWindow newWindow: UIWindow?) {
        isLeavingWindow = newWindow == nil
        super.willMove(toWindow: newWindow)
    }
    var onLayout: (() -> Void)?
    var onAppearanceChange: (() -> Void)?
    /// Takes the keyboard once it is in a window (asked for before it was).
    var wantsFocus = false

    // A table's rows copy and paste as a table, as on the Mac; anything else as the view always has.
    override func copy(_ sender: Any?) {
        if let item = book?.tableClip() { UIPasteboard.general.items = [item] } else { super.copy(sender) }
        book?.ownCopy = UIPasteboard.general.changeCount
    }

    override func cut(_ sender: Any?) {
        // The rows go through the view's own edit; the clipboard then takes the table's three forms.
        let item = book?.tableClip()
        super.cut(sender)
        if let item { UIPasteboard.general.items = [item] }
        book?.ownCopy = UIPasteboard.general.changeCount
    }

    override func paste(_ sender: Any?) {
        if book?.pasteTable() != true { super.paste(sender) }
    }

    /// The system's 붙여넣기 및 스타일 일치, the Mac's 일반 텍스트로 붙여넣기: the copied words alone,
    /// typed in at the caret in the line's own style, through the same checks as typing. The
    /// system's own menu item reads the clipboard without asking.
    override func pasteAndMatchStyle(_ sender: Any?) {
        guard let words = UIPasteboard.general.string else { return }
        insertText(words)
    }

    override func canPerformAction(_ action: Selector, withSender sender: Any?) -> Bool {
        if action == #selector(pasteAndMatchStyle(_:)) { return isEditable && UIPasteboard.general.hasStrings }
        return super.canPerformAction(action, withSender: sender)
    }
    /// The letters hold a table: without one no grid is drawn at all.
    var hasTables = false {
        didSet { if hasTables != oldValue { setNeedsLayout() } }
    }

    private lazy var grid: TableGrid = {
        let grid = TableGrid(frame: .zero)
        grid.textView = self
        addSubview(grid)
        return grid
    }()

    override func didMoveToWindow() {
        super.didMoveToWindow()
        // Only the grid moves with the panel's scroll: laying the whole memo out again would be slow.
        outerScroll = isScrollEnabled || window == nil ? nil : enclosingScrollView?.observe(\.contentOffset) { [weak self] _, _ in
            MainActor.assumeIsolated { self?.placeGrid() }
        }
        if wantsFocus, window != nil, !isFirstResponder { DispatchQueue.main.async { self.becomeFirstResponder() } }
    }

    override func traitCollectionDidChange(_ previous: UITraitCollection?) {
        super.traitCollectionDidChange(previous)
        if traitCollection.hasDifferentColorAppearance(comparedTo: previous) { onAppearanceChange?() }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        onLayout?()
        placeGrid()
    }

    /// The panel's scroll, followed by the grid when the view grows with its letters instead of scrolling.
    private var outerScroll: NSKeyValueObservation?

    /// The grid over the visible part only, drawn again as it scrolls, never the whole memo at once:
    /// the view's own bounds, or, when it does not scroll itself (the iPad's panel), the part of it
    /// the panel shows.
    private func placeGrid() {
        grid.isHidden = !hasTables
        guard hasTables else { return }
        var visible = bounds
        if !isScrollEnabled, let outer = enclosingScrollView { visible = visible.intersection(convert(outer.bounds, from: outer)) }
        if visible.isNull { visible = .zero }
        if grid.frame != visible { grid.frame = visible }
        grid.setNeedsDisplay()
    }
}

/// How a memo's formatting looks in the phone's text view: the `MemoStyle` rules in UIKit's fonts.
@MainActor
enum MemoDisplay {
    static let bodyFont = UIFont.systemFont(ofSize: MemoStyle.size)
    /// Letters that take no room and show nothing.
    static let hiddenFont = UIFont.systemFont(ofSize: 0.01)

    /// The memo with its look laid over its formatting.
    static func styled(_ text: AttributedString) -> NSMutableAttributedString {
        let shown = MemoNSText.make(text)
        shown.enumerateAttributes(in: NSRange(location: 0, length: shown.length)) { values, range, _ in
            shown.addAttributes(attributes(for: values), range: range)
        }
        return shown
    }

    /// The display attributes for one run's memo formatting.
    static func attributes(for values: [NSAttributedString.Key: Any]) -> [NSAttributedString.Key: Any] {
        let memo = MemoNSText.container(values)
        let code = memo[MemoAttributes.Code.self] == true, inline = memo[MemoAttributes.InlineCode.self] == true
        let todo = memo[MemoAttributes.Todo.self], struck = memo[MemoAttributes.Strike.self] == true
        let box = memo[MemoAttributes.TodoBox.self] == true
        let paragraph = memo[MemoAttributes.Paragraph.self]
        var result: [NSAttributedString.Key: Any] = [:]
        result[.font] = font(bold: memo[MemoAttributes.Bold.self] == true, italic: memo[MemoAttributes.Italic.self] == true, code: code,
                             math: memo[MemoAttributes.Math.self] == true, script: memo[MemoAttributes.Script.self], box: box,
                             paragraph: paragraph, inlineCode: inline)
        result[.foregroundColor] = UIColor(MemoStyle.ink(memo[MemoAttributes.Ink.self], todo: todo, struck: struck) ?? Color.ink)
        if let ground = MemoStyle.ground(code: code || inline, highlight: memo[MemoAttributes.Highlight.self], todo: todo) {
            result[.backgroundColor] = UIColor(ground)
        }
        if MemoStyle.strike(todo, box: box, struck: struck) != nil { result[.strikethroughStyle] = NSUnderlineStyle.single.rawValue }
        if memo[MemoAttributes.Underline.self] == true || memo[MemoAttributes.Link.self] != nil { result[.underlineStyle] = NSUnderlineStyle.single.rawValue }
        if let offset = MemoStyle.baselineOffset(memo[MemoAttributes.Script.self]) { result[.baselineOffset] = offset }
        let style = NSMutableParagraphStyle()
        let height: CGFloat = switch paragraph {
        case .title?: TextStyle.title.lineHeight
        case .heading?: TextStyle.heading.lineHeight
        default: TextStyle.memo.lineHeight
        }
        style.minimumLineHeight = height
        style.maximumLineHeight = height
        switch memo[MemoAttributes.Align.self] {
        case .center?: style.alignment = .center
        case .right?: style.alignment = .right
        case nil: break
        }
        result[.paragraphStyle] = style
        // The line's letters sit in the middle of its height.
        if let font = result[.font] as? UIFont, result[.baselineOffset] == nil {
            result[.baselineOffset] = max(0, (height - font.lineHeight) / 4)
        }
        return result
    }

    /// `MemoStyle.font` in UIKit's fonts.
    static func font(bold: Bool, italic: Bool, code: Bool, math: Bool, script: MemoScript?, box: Bool,
                     paragraph: MemoParagraph?, inlineCode: Bool) -> UIFont {
        func size(_ paragraph: MemoParagraph?, otherwise: CGFloat) -> CGFloat {
            switch paragraph {
            case .title?: TextStyle.title.size
            case .heading?: TextStyle.heading.size
            default: otherwise
            }
        }
        func traits(_ font: UIFont, bold: Bool, italic: Bool) -> UIFont {
            var symbolic = font.fontDescriptor.symbolicTraits
            if bold { symbolic.insert(.traitBold) }
            if italic { symbolic.insert(.traitItalic) }
            return font.fontDescriptor.withSymbolicTraits(symbolic).map { UIFont(descriptor: $0, size: font.pointSize) } ?? font
        }
        if box { return .systemFont(ofSize: size(paragraph, otherwise: MemoStyle.size)) }
        if inlineCode, !code {
            let font = UIFont.monospacedSystemFont(ofSize: size(paragraph, otherwise: 13), weight: paragraph == nil ? .regular : .semibold)
            return traits(font, bold: bold, italic: italic)
        }
        if let paragraph, !code {
            let font: UIFont = switch paragraph {
            case .title: UIFont(name: "GowunBatang-Bold", size: TextStyle.title.size) ?? .boldSystemFont(ofSize: TextStyle.title.size)
            case .heading: UIFont(name: "GowunBatang-Bold", size: TextStyle.heading.size) ?? .boldSystemFont(ofSize: TextStyle.heading.size)
            case .sub: .systemFont(ofSize: MemoStyle.size, weight: bold ? .bold : .semibold)
            }
            return traits(font, bold: false, italic: italic || math)
        }
        var points: CGFloat = code ? 13 : math ? 16 : MemoStyle.size
        if script != nil { points = (points * 0.7).rounded() }
        var font: UIFont = code ? .monospacedSystemFont(ofSize: points, weight: .regular) : .systemFont(ofSize: points)
        if math, let serif = font.fontDescriptor.withDesign(.serif) { font = UIFont(descriptor: serif, size: points) }
        return traits(font, bold: bold, italic: italic || math)
    }

    /// The first row's letters in the same faces' bold.
    static func embolden(_ letters: NSMutableAttributedString) {
        letters.enumerateAttribute(.font, in: NSRange(location: 0, length: letters.length)) { value, range, _ in
            let font = (value as? UIFont) ?? bodyFont
            let bold = font.fontDescriptor.withSymbolicTraits(font.fontDescriptor.symbolicTraits.union(.traitBold)).map { UIFont(descriptor: $0, size: font.pointSize) } ?? font
            letters.addAttribute(.font, value: bold, range: range)
        }
    }
}

/// How one row is drawn: its table's column edges, whether it is the first row (with the grid's
/// top line), and where a cut cell's `…` stands.
final class PhoneTableRow: NSObject {
    let edges: [CGFloat]
    let isFirst: Bool
    let ellipses: [CGFloat]
    let font: UIFont
    /// The cell the caret is in, drawn in a 2 pt ink box.
    let caretColumn: Int?

    init(edges: [CGFloat], isFirst: Bool, ellipses: [CGFloat], font: UIFont, caretColumn: Int?) {
        self.edges = edges
        self.isFirst = isFirst
        self.ellipses = ellipses
        self.font = font
        self.caretColumn = caretColumn
    }

    var width: CGFloat { edges.last ?? 0 }
}

extension NSAttributedString.Key {
    /// A table row as the editor hands it out; never in the memo's own letters.
    static let phoneTableRow = NSAttributedString.Key("simplify.memo.phonetablerow")
    /// A rule paragraph, drawn as an ink line across the memo.
    static let phoneRule = NSAttributedString.Key("simplify.memo.phonerule")
    /// A quote paragraph, drawn with an ink line down its side.
    static let phoneQuote = NSAttributedString.Key("simplify.memo.phonequote")
}

/// The 1 pt ink grid around each table row's cells (the top line on a table's first row only, so
/// rows one under another share their lines), the caret's cell box and a cut cell's `…`, drawn over
/// the text view's rows: the Mac's `TableFragment`. UIKit keeps the layout manager's
/// delegate, so no fragment of the editor's own can draw it.
final class TableGrid: UIView {
    weak var textView: UITextView?

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        isOpaque = false
        backgroundColor = .clear
        contentMode = .redraw
    }

    required init?(coder: NSCoder) { nil }

    override func draw(_ rect: CGRect) {
        guard let textView, let manager = textView.textLayoutManager, let context = UIGraphicsGetCurrentContext() else { return }
        let inset = textView.textContainerInset
        // The grid sits over the visible part (its frame, `placeGrid`): content coordinates move
        // by its origin, and only fragments laid out there are drawn.
        context.translateBy(x: -frame.minX, y: -frame.minY)
        let top = frame.minY - inset.top, bottom = frame.maxY - inset.top
        let start = manager.textLayoutFragment(for: CGPoint(x: 0, y: max(0, top)))?.rangeInElement.location ?? manager.documentRange.location
        let ink = UIColor(Color.ink).resolvedColor(with: traitCollection)
        let soft = UIColor(Color.inkSoft).resolvedColor(with: traitCollection)
        manager.enumerateTextLayoutFragments(from: start, options: []) { fragment in
            if fragment.layoutFragmentFrame.minY > bottom { return false }
            guard let paragraph = fragment.textElement as? NSTextParagraph, paragraph.attributedString.length > 0,
                  let first = fragment.textLineFragments.first, let last = fragment.textLineFragments.last else { return true }
            let origin = CGPoint(x: fragment.layoutFragmentFrame.minX + inset.left, y: fragment.layoutFragmentFrame.minY + inset.top)
            let marks = paragraph.attributedString.attributes(at: 0, effectiveRange: nil)
            if marks[.phoneRule] != nil {
                // A 1 pt ink line across the memo, in the middle of its line (the Mac's `RuleFragment`).
                let width = textView.textContainer.size.width - textView.textContainer.lineFragmentPadding * 2
                context.setFillColor(ink.cgColor)
                let y = (origin.y + first.typographicBounds.height / 2).rounded(.down)
                context.fill(CGRect(x: origin.x + textView.textContainer.lineFragmentPadding, y: y, width: width, height: Metrics.line))
                return true
            }
            if marks[.phoneQuote] != nil {
                // An ink line down the quote's side (the Mac's `QuoteFragment`).
                context.setFillColor(ink.cgColor)
                let top = first.typographicBounds.minY
                context.fill(CGRect(x: origin.x + first.typographicBounds.minX, y: origin.y + top, width: Metrics.lineSpine,
                                    height: last.typographicBounds.maxY - top))
                return true
            }
            guard let row = marks[.phoneTableRow] as? PhoneTableRow else { return true }
            let left = origin.x + first.typographicBounds.minX + first.locationForCharacter(at: 0).x - MemoTableLayout.cellPadding
            let top = origin.y + first.typographicBounds.minY
            let height = last.typographicBounds.maxY - first.typographicBounds.minY
            let line = Metrics.line
            context.setFillColor(ink.cgColor)
            for (index, edge) in row.edges.enumerated() {
                let x = left + edge - (index == row.edges.count - 1 ? line : 0)
                context.fill(CGRect(x: x, y: top, width: line, height: height))
            }
            if row.isFirst { context.fill(CGRect(x: left, y: top, width: row.width, height: line)) }
            context.fill(CGRect(x: left, y: top + height - line, width: row.width, height: line))
            if let column = row.caretColumn, column + 1 < row.edges.count {
                let box = CGRect(x: left + row.edges[column], y: top, width: row.edges[column + 1] - row.edges[column], height: height)
                context.setStrokeColor(ink.cgColor)
                context.setLineWidth(2)
                context.stroke(box.insetBy(dx: 1, dy: 1))
            }
            let baseline = top + first.glyphOrigin.y
            for x in row.ellipses {
                (MemoTableLayout.ellipsis as NSString).draw(at: CGPoint(x: left + x, y: baseline - row.font.ascender),
                                                            withAttributes: [.font: row.font, .foregroundColor: soft])
            }
            return true
        }
    }
}
