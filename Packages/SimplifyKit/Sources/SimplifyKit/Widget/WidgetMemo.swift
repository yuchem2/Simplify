import Foundation
import SwiftData

/// Today's memo as the phone's 오늘 메모 widget reads it: the period's first memo, its name, and
/// its first lines in plain words.
public struct WidgetMemo: Hashable, Sendable {
    public struct Line: Hashable, Sendable {
        public enum Kind: Hashable, Sendable {
            case plain
            /// A title, heading or subheading line.
            case heading
            /// A ToDo chip's line, ticked or not.
            case todo(isDone: Bool)
        }

        public var kind: Kind
        /// `08:30` for a timeline line (`12.07 08:30 …`), whose words follow in `text`.
        public var time: String?
        public var text: String
    }

    /// Nil for a day with no memo yet.
    public var noteID: UUID?
    public var name: String
    public var lines: [Line]
    /// Lines with words past the ones kept.
    public var more: Int

    /// The memo's lines with words, the first `limit` kept. Rules and empty lines are left out;
    /// attachments read as their names and formulas as `$…$`.
    public static func lines(of text: AttributedString, limit: Int) -> (lines: [Line], more: Int) {
        var lines: [Line] = []
        var start = text.startIndex
        var all = 0
        while start < text.endIndex {
            var end = start
            while end < text.endIndex, !text.characters[end].isNewline { end = text.characters.index(after: end) }
            let piece = text[start..<end]
            let words = MemoAttachments.plainText(AttributedString(piece)).trimmingCharacters(in: .whitespaces)
            if !words.isEmpty, !MemoTimeline.isRule(words) {
                all += 1
                if lines.count < limit { lines.append(line(piece, words: words)) }
            }
            start = end < text.endIndex ? text.characters.index(after: end) : end
        }
        return (lines, all - lines.count)
    }

    private static func line(_ piece: AttributedSubstring, words: String) -> Line {
        if let todo = piece.runs.lazy.compactMap({ $0[MemoAttributes.Todo.self] }).first {
            let title = words.drop { $0 == MemoChips.openBox || $0 == MemoChips.doneBox || $0 == " " }
            return Line(kind: .todo(isDone: todo.isDone), time: nil, text: String(title))
        }
        let kind: Line.Kind = piece.runs.contains { $0[MemoAttributes.Paragraph.self] != nil } ? .heading : .plain
        // `12.07 08:30 words` or `12.07 08:30-09:15 words`: the clock, then the words.
        if let length = MemoTimeline.stampLength(words) {
            let stamp = Array(words.prefix(length))
            return Line(kind: kind, time: String(stamp[6..<11]), text: String(words.dropFirst(length)).trimmingCharacters(in: .whitespaces))
        }
        return Line(kind: kind, time: nil, text: words)
    }

    /// The day's first memo (`Memos.notes` order), or nil when the store cannot be read. A day
    /// without a memo reads as an empty one named `하루`.
    static func load(day: Date, calendar: Calendar, context: ModelContext, limit: Int = 5) -> WidgetMemo? {
        let period = Period(containing: day, scope: .day, calendar: calendar)
        guard let notes = try? Memos.notes(for: period, in: context) else { return nil }
        guard let note = notes.first else { return WidgetMemo(noteID: nil, name: dayName, lines: [], more: 0) }
        let names = Memos.names(notes.map(\.title))
        let text = MemoText.decodeIfReadable(note.body) ?? AttributedString()
        let found = lines(of: text, limit: limit)
        return WidgetMemo(noteID: note.id, name: note.title.isEmpty ? dayName : names[0], lines: found.lines, more: found.more)
    }

    /// The tab name of a day's one memo without a name of its own, as the phone's memo tabs show it.
    public static let dayName = "하루"
}
