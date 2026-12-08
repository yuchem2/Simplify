import Foundation

/// A memo's formulas: LaTeX letters, drawn as formulas by the app. Letters marked `m` on one line
/// are a formula in the text; a line typed with `$$ ` in front is a formula of its own, and its
/// letters after the mark are the LaTeX whether marked or not. Nothing new is stored for either.
public enum MemoMath {
    /// The letters a formula line starts with.
    public static let displayMark = "$$ "

    /// The LaTeX of a formula line (`$$ \sum_i p_i`), or nil for any other line.
    public static func displayLaTeX(_ line: some StringProtocol) -> String? {
        line.hasPrefix(displayMark) ? String(line.dropFirst(displayMark.count)) : nil
    }

    /// A formula as it sits in the memo.
    public struct Formula: Equatable {
        /// Its LaTeX letters (after the mark, for a formula line).
        public var range: Range<AttributedString.Index>
        public var latex: String
        /// A `$$ ` line rather than letters in the text.
        public var isDisplay: Bool
    }

    /// Every formula in reading order. A code block keeps `$$ ` and marked letters as typed.
    public static func formulas(in text: AttributedString) -> [Formula] {
        var found: [Formula] = []
        for line in MemoTodoLines.lines(in: text) where !line.isEmpty {
            if text.runs[line.lowerBound][MemoAttributes.Code.self] == true { continue }
            let letters = String(text[line].characters)
            if let latex = displayLaTeX(letters) {
                let start = text.characters.index(line.lowerBound, offsetBy: displayMark.count)
                found.append(Formula(range: start..<line.upperBound, latex: latex, isDisplay: true))
                continue
            }
            var open: AttributedString.Index?
            for run in text[line].runs {
                let math = run[MemoAttributes.Math.self] == true
                if math, open == nil { open = run.range.lowerBound }
                if !math, let start = open {
                    found.append(Formula(range: start..<run.range.lowerBound, latex: String(text[start..<run.range.lowerBound].characters), isDisplay: false))
                    open = nil
                }
            }
            if let start = open {
                found.append(Formula(range: start..<line.upperBound, latex: String(text[start..<line.upperBound].characters), isDisplay: false))
            }
        }
        return found
    }

    /// A memo written before formulas were LaTeX: raised and lowered letters inside a formula
    /// become `^{…}` and `_{…}` (`w = 0.9w` with a lowered `0` reads `w = 0.9w_{0}`), so the
    /// formula draws as it looked. Letters outside formulas keep their script.
    public static func upgradingScripts(_ text: AttributedString) -> AttributedString {
        guard text.runs.contains(where: { $0[MemoAttributes.Math.self] == true && $0[MemoAttributes.Script.self] != nil }) else { return text }
        var result = AttributedString()
        for run in text.runs {
            var piece = AttributedString(text[run.range])
            if run[MemoAttributes.Math.self] == true, let script = run[MemoAttributes.Script.self] {
                // Each line on its own: a formula never takes in a line break.
                let lines = String(piece.characters).split(separator: "\n", omittingEmptySubsequences: false)
                var attributes = run.attributes
                attributes[MemoAttributes.Script.self] = nil
                let mark = script == .raised ? "^" : "_"
                piece = AttributedString(lines.map { $0.isEmpty ? "" : "\(mark){\($0)}" }.joined(separator: "\n"), attributes: attributes)
            }
            result.append(piece)
        }
        return result
    }

    /// The letters as plain text for the clipboard and other apps: each formula in `$…$`, and a
    /// formula line's in `$$…$$`.
    public static func plainText(_ text: AttributedString) -> String {
        let text = upgradingScripts(text)
        var out = ""
        var at = text.startIndex
        for formula in formulas(in: text) {
            let start = formula.isDisplay ? text.characters.index(formula.range.lowerBound, offsetBy: -displayMark.count) : formula.range.lowerBound
            out += String(text[at..<start].characters)
            out += formula.isDisplay ? "$$\(formula.latex)$$" : "$\(formula.latex)$"
            at = formula.range.upperBound
        }
        return out + String(text[at...].characters)
    }

    /// A formula in a text view's letters (UTF-16).
    public struct StoredFormula: Equatable, Sendable {
        /// What shows as letters while it is written: the LaTeX, or a formula line without its line break.
        public var letters: NSRange
        public var latex: NSRange
        public var isDisplay: Bool

        public init(letters: NSRange, latex: NSRange, isDisplay: Bool) {
            self.letters = letters
            self.latex = latex
            self.isDisplay = isDisplay
        }
    }

    /// The formulas in one paragraph of a text view's letters, as `formulas(in:)` finds them in
    /// the memo: a `$$ ` line, or runs of formula letters. None in a code block.
    public static func formulas(in text: NSAttributedString, paragraph: NSRange) -> [StoredFormula] {
        let string = text.string as NSString
        guard paragraph.length > 0, NSMaxRange(paragraph) <= string.length else { return [] }
        var line = paragraph
        while line.length > 0, string.substring(with: NSRange(location: NSMaxRange(line) - 1, length: 1)).rangeOfCharacter(from: .newlines) != nil {
            line.length -= 1
        }
        let code = NSAttributedString.Key(MemoAttributes.Code.name), math = NSAttributedString.Key(MemoAttributes.Math.name)
        guard line.length > 0, (text.attribute(code, at: line.location, effectiveRange: nil) as? Bool) != true else { return [] }
        let mark = (displayMark as NSString).length
        if displayLaTeX(string.substring(with: line)) != nil {
            return [StoredFormula(letters: line, latex: NSRange(location: line.location + mark, length: line.length - mark), isDisplay: true)]
        }
        var found: [StoredFormula] = []
        text.enumerateAttribute(math, in: line) { value, range, _ in
            guard (value as? Bool) == true else { return }
            if let last = found.last, NSMaxRange(last.latex) == range.location {
                found[found.count - 1].latex.length += range.length
                found[found.count - 1].letters = found[found.count - 1].latex
            } else {
                found.append(StoredFormula(letters: range, latex: range, isDisplay: false))
            }
        }
        return found
    }

    // MARK: The phone's 수식 sheet

    /// LaTeX as a formula holds it: on one line, without spaces at its ends.
    public static func oneLine(_ latex: String) -> String {
        latex.components(separatedBy: .newlines).joined(separator: " ").trimmingCharacters(in: .whitespaces)
    }

    /// 수식 넣기 at `caret` (UTF-16). In the text: `latex` as formula letters there, with the
    /// letters' look `typing`, as the Mac's ⌥⌘E types them. `display`: a `$$ ` line of its own,
    /// on the caret's line when it is empty or a new line under it, and a plain line after it for
    /// the caret. Returns the caret after it; nil for an empty formula.
    public static func insert(_ latex: String, display: Bool, in text: inout AttributedString, at caret: Int,
                              typing: AttributeContainer = AttributeContainer()) -> Int? {
        let latex = oneLine(latex)
        let string = String(text.characters) as NSString
        let caret = min(max(0, caret), string.length)
        guard !latex.isEmpty else { return nil }
        if !display {
            var values = typing
            values[MemoAttributes.Math.self] = true
            let line = MemoLists.lineContent(of: string.lineRange(for: NSRange(location: caret, length: 0)), in: string)
            // In a `$$ ` line or beside a file it would break them: a line of its own under it.
            if let whole = Range(line, in: text), MemoLocks.isLockedLine(text[whole]) {
                guard let place = Range(NSRange(location: NSMaxRange(line), length: 0), in: text) else { return nil }
                text.replaceSubrange(place, with: AttributedString("\n") + AttributedString(latex, attributes: values))
                return NSMaxRange(line) + 1 + (latex as NSString).length
            }
            // Against another formula they would read as one: a space between.
            func isMath(_ at: Int) -> Bool {
                guard at >= 0, at < string.length, let r = Range(NSRange(location: at, length: 1), in: text) else { return false }
                return text[r].runs.contains { $0[MemoAttributes.Math.self] == true }
            }
            let before = isMath(caret - 1) ? " " : "", after = isMath(caret) ? " " : ""
            guard let at = Range(NSRange(location: caret, length: 0), in: text) else { return nil }
            text.replaceSubrange(at, with: AttributedString(before) + AttributedString(latex, attributes: values) + AttributedString(after))
            return caret + (before as NSString).length + (latex as NSString).length + (after as NSString).length
        }
        let line = MemoLists.lineContent(of: string.lineRange(for: NSRange(location: caret, length: 0)), in: string)
        let at = line.length == 0 ? line.location : NSMaxRange(line)
        var piece = (line.length == 0 ? "" : "\n") + displayMark + latex
        // The line break after it: one added, or the one already there.
        let breakFollows = at < string.length
        if !breakFollows { piece += "\n" }
        guard let place = Range(NSRange(location: at, length: 0), in: text) else { return nil }
        text.replaceSubrange(place, with: AttributedString(piece))
        return at + (piece as NSString).length + (breakFollows ? 1 : 0)
    }

    /// 수식 고치기 on `formula` (as `formulas(in:paragraph:)` finds it in the memo's letters): its
    /// LaTeX becomes `latex`, in its first letter's look; an empty `latex` takes it away, a formula
    /// line with its line break. Returns the caret after it; nil when the letters there are no
    /// longer that formula.
    public static func replace(_ formula: StoredFormula, with latex: String, in text: inout AttributedString) -> Int? {
        let letters = MemoNSText.make(text)
        let string = letters.string as NSString
        guard NSMaxRange(formula.letters) <= string.length,
              formulas(in: letters, paragraph: string.paragraphRange(for: formula.letters)).contains(formula),
              let range = Range(formula.latex, in: text), let whole = Range(formula.letters, in: text) else { return nil }
        let latex = oneLine(latex)
        guard latex.isEmpty else {
            let look = text.runs[range.lowerBound].attributes
            text.replaceSubrange(range, with: AttributedString(latex, attributes: look))
            return formula.latex.location + (latex as NSString).length
        }
        guard formula.isDisplay else {
            text.removeSubrange(whole)
            return formula.letters.location
        }
        // The formula line goes with its line break: the one after it, or the one before the last line.
        var gone = formula.letters
        if NSMaxRange(gone) < string.length { gone.length += 1 } else if gone.location > 0 { gone.location -= 1; gone.length += 1 }
        guard let line = Range(gone, in: text) else { return nil }
        text.removeSubrange(line)
        return gone.location
    }
}
