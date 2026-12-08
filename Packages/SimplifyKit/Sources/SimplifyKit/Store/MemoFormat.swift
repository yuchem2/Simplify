import Foundation

/// The 서식 menu's changes on the memo's letters, as the Mac's editor makes them, so the phone's
/// format bar stores the same: which lines a selection touches, paragraph styles, alignment, code
/// and 서식 지우기. `ranges` is the selection, a caret an empty range. What the letters typed next
/// take (a caret's typing style) stays with each editor.
public enum MemoFormat {
    public typealias Ranges = [Range<AttributedString.Index>]

    /// Each range widened to the whole lines it touches, line breaks left out. A selection that
    /// ends just after a line break (a triple-click) stays on its own line.
    public static func lines(of ranges: Ranges, in text: AttributedString) -> RangeSet<AttributedString.Index> {
        let characters = text.characters
        var lines = RangeSet<AttributedString.Index>()
        for range in ranges {
            var start = range.lowerBound
            while start > characters.startIndex, !characters[characters.index(before: start)].isNewline {
                start = characters.index(before: start)
            }
            var end = range.upperBound
            if !range.isEmpty, end > start, characters[characters.index(before: end)].isNewline {
                end = characters.index(before: end)
            } else {
                while end < characters.endIndex, !characters[end].isNewline {
                    end = characters.index(after: end)
                }
            }
            lines.insert(contentsOf: start..<end)
        }
        return lines
    }

    /// The line breaks on either side of each line, added in: taking a line style off takes it
    /// off them too, so none is left for a later edit to spread back over the lines.
    public static func widenToLineBreaks(_ lines: inout RangeSet<AttributedString.Index>, in text: AttributedString) {
        let characters = text.characters
        for line in lines.ranges {
            if line.lowerBound > characters.startIndex { lines.insert(characters.index(before: line.lowerBound), within: characters) }
            if line.upperBound < characters.endIndex { lines.insert(line.upperBound, within: characters) }
        }
    }

    /// The value every letter of the selection's lines shares (nil inside: none, or they differ);
    /// nil outside when the lines have no letters, so the caret's typing style tells.
    public static func lineValue<K: AttributedStringKey>(_ key: K.Type, _ ranges: Ranges, in text: AttributedString) -> K.Value??
    where K.Value: Hashable & Sendable {
        let lines = lines(of: ranges, in: text)
        guard lines.ranges.contains(where: { !$0.isEmpty }) else { return nil }
        let values = Set(text[lines].runs[key].map(\.0))
        return .some(values.count == 1 ? values.first! : nil)
    }

    // MARK: Paragraph styles

    /// 제목, 머리말, 부머리말 (nil: 본문), on every line the selection touches.
    public static func setParagraph(_ paragraph: MemoParagraph?, _ ranges: Ranges, in text: inout AttributedString) {
        var lines = lines(of: ranges, in: text)
        if paragraph == nil { widenToLineBreaks(&lines, in: text) }
        text[lines][MemoAttributes.Paragraph.self] = paragraph
    }

    // MARK: Alignment

    /// A line of words can be centred or right-set: list, quote, table, code block, timeline lines
    /// and their children, and rules keep to their own columns, so stay left. `run` is the line's
    /// first run (nil when empty).
    public static func canTakeAlign(_ line: NSRange, in string: NSString, run: AttributedString.Runs.Run?) -> Bool {
        guard line.length > 0, let run else { return true }
        let letters = string.substring(with: line)
        return MemoLists.marker(in: string, line: line) == nil && !MemoTimeline.isChild(line, in: string)
            && run[MemoAttributes.Table.self] == nil && run[MemoAttributes.Code.self] != true
            && MemoTimeline.stampLength(letters) == nil && !MemoTimeline.isRule(letters)
    }

    /// The caret's line (the selection's first place) can take an alignment.
    public static func canAlign(_ ranges: Ranges, in text: AttributedString) -> Bool {
        guard let caret = ranges.first?.lowerBound else { return false }
        let string = String(text.characters) as NSString
        let location = text.characters[..<caret].reduce(0) { $0 + $1.utf16.count }
        let line = MemoLists.lineContent(of: string.lineRange(for: NSRange(location: location, length: 0)), in: string)
        // The line's first letter, wherever the caret is on it.
        var start = caret
        while start > text.startIndex, !text.characters[text.characters.index(before: start)].isNewline {
            start = text.characters.index(before: start)
        }
        let run = line.length > 0 ? text.runs[start] : nil
        return canTakeAlign(line, in: string, run: run)
    }

    /// Where 왼쪽·가운데·오른쪽 정렬 (`align`, nil for left) goes: every line the selection touches
    /// that can take it (`canTakeAlign`), an empty line by its line break (the line TextKit draws).
    /// Nil when none can. Taking it off (nil) takes the line breaks around the lines too.
    public static func alignLines(for align: MemoAlign?, _ ranges: Ranges, in text: AttributedString) -> RangeSet<AttributedString.Index>? {
        let string = String(text.characters) as NSString
        let characters = text.characters
        var lines = RangeSet<AttributedString.Index>()
        var hasEmpty = false
        var offset = 0
        for line in MemoTodoLines.lines(in: text) {
            let length = text[line].characters.reduce(0) { $0 + $1.utf16.count }
            // The line break after it, in UTF-16 units (`\r\n` is one letter of two).
            let breakLength = line.upperBound < characters.endIndex ? characters[line.upperBound].utf16.count : 0
            defer { offset += length + breakLength }
            // Judged against the selection itself: a caret is an empty range, which a range set drops.
            let touched = ranges.contains { range in
                range.isEmpty ? line.lowerBound <= range.lowerBound && range.lowerBound <= line.upperBound
                    : range.overlaps(line) || (line.isEmpty && range.lowerBound <= line.lowerBound && line.lowerBound < range.upperBound)
            }
            guard touched else { continue }
            if line.isEmpty {
                hasEmpty = true
                if line.lowerBound < characters.endIndex { lines.insert(line.lowerBound, within: characters) }
                continue
            }
            guard canTakeAlign(NSRange(location: offset, length: length), in: string, run: text.runs[line.lowerBound]) else { continue }
            lines.insert(contentsOf: line)
        }
        guard !lines.isEmpty || hasEmpty else { return nil }
        if align == nil { widenToLineBreaks(&lines, in: text) }
        return lines
    }

    // MARK: Code

    /// The picked letters when they are part of one line: one range, no line break in it, short
    /// of the whole line. `{ }` makes these inline code instead of a code block.
    public static func inlinePick(_ ranges: Ranges, in text: AttributedString) -> Range<AttributedString.Index>? {
        let picked = ranges.filter { !$0.isEmpty }
        guard picked.count == 1, let range = picked.first, !text[range].characters.contains(where: \.isNewline) else { return nil }
        guard lines(of: [range], in: text).ranges.first != range else { return nil }
        return range
    }

    /// The selection's lines are a code block, or the letters picked within a line are all inline
    /// code. Judged by the lines, since a caret at the start of a code line types with the plain
    /// line break before it. `codeOn` and `inlineOn`: every picked letter, or the caret's typing
    /// style, has it.
    public static func isCode(_ ranges: Ranges, in text: AttributedString, codeOn: Bool, inlineOn: Bool) -> Bool {
        let lines = lines(of: ranges, in: text)
        guard lines.ranges.contains(where: { !$0.isEmpty }) else { return codeOn }
        if text[lines].runs[MemoAttributes.Code.self].allSatisfy({ $0.0 == true }) { return true }
        // A caret typing inline code.
        guard ranges.contains(where: { !$0.isEmpty }) else { return inlineOn }
        guard let pick = inlinePick(ranges, in: text) else { return false }
        return text[pick].runs[MemoAttributes.InlineCode.self].allSatisfy { $0.0 == true }
    }

    public enum CodeChange: Equatable {
        /// A caret typing inline code stops typing it.
        case stopTypingInline
        /// The letters picked within a line become inline code, or plain again.
        case inline(Range<AttributedString.Index>, on: Bool)
        /// Every line the selection touches becomes a code block, or plain again; the caret's
        /// typing style follows when nothing is picked.
        case block(on: Bool)
    }

    /// What `{ }` does: letters picked within one line become inline code (or plain again when they
    /// all are); a code block takes whole lines, with no pick or a pick across lines (or the whole
    /// line); a code block line goes back to plain whole, however it is picked.
    public static func codeChange(_ ranges: Ranges, in text: AttributedString, codeOn: Bool, inlineOn: Bool) -> CodeChange {
        let lines = lines(of: ranges, in: text)
        let inBlock = lines.ranges.contains { !$0.isEmpty } && text[lines].runs[MemoAttributes.Code.self].allSatisfy { $0.0 == true }
        let hasPick = ranges.contains { !$0.isEmpty }
        if !inBlock, !hasPick, inlineOn { return .stopTypingInline }
        if !inBlock, let pick = inlinePick(ranges, in: text) {
            return .inline(pick, on: !text[pick].runs[MemoAttributes.InlineCode.self].allSatisfy { $0.0 == true })
        }
        return .block(on: !isCode(ranges, in: text, codeOn: codeOn, inlineOn: inlineOn))
    }

    public static func setInlineCode(_ on: Bool, _ pick: Range<AttributedString.Index>, in text: inout AttributedString) {
        text[pick][MemoAttributes.InlineCode.self] = on ? true : nil
        if on { text[pick][MemoAttributes.Highlight.self] = nil }
    }

    public static func setCodeBlock(_ on: Bool, _ ranges: Ranges, in text: inout AttributedString) {
        var lines = lines(of: ranges, in: text)
        if !on { widenToLineBreaks(&lines, in: text) }
        text[lines][MemoAttributes.Code.self] = on ? true : nil
        // The block takes over any inline code in its lines.
        text[lines][MemoAttributes.InlineCode.self] = nil
        if on { text[lines][MemoAttributes.Highlight.self] = nil }
    }

    // MARK: 서식 지우기

    /// The line styles of every line the selection touches go, whole lines at a time as they came:
    /// a code block, a paragraph style, an alignment. The letters' own go with `clear`.
    public static func clearLines(_ ranges: Ranges, in text: inout AttributedString) {
        var lines = lines(of: ranges, in: text)
        widenToLineBreaks(&lines, in: text)
        text[lines][MemoAttributes.Code.self] = nil
        text[lines][MemoAttributes.Paragraph.self] = nil
        text[lines][MemoAttributes.Align.self] = nil
    }

    /// Back to plain letters: everything but a link, a chip, a table's or an attachment's mark.
    public static func clear(_ container: inout AttributeContainer) {
        container[MemoAttributes.Bold.self] = nil
        container[MemoAttributes.Italic.self] = nil
        container[MemoAttributes.Underline.self] = nil
        container[MemoAttributes.Strike.self] = nil
        container[MemoAttributes.Paragraph.self] = nil
        container[MemoAttributes.Code.self] = nil
        container[MemoAttributes.InlineCode.self] = nil
        container[MemoAttributes.Align.self] = nil
        container[MemoAttributes.Math.self] = nil
        container[MemoAttributes.Script.self] = nil
        container[MemoAttributes.Ink.self] = nil
        container[MemoAttributes.Highlight.self] = nil
    }

    /// `clear` on picked letters.
    public static func clear(_ range: Range<AttributedString.Index>, in text: inout AttributedString) {
        var piece = AttributedString(text[range])
        for run in piece.runs {
            var values = run.attributes
            clear(&values)
            piece[run.range].setAttributes(values)
        }
        text.replaceSubrange(range, with: piece)
    }
}
