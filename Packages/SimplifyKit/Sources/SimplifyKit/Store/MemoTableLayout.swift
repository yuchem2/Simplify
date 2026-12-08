import CoreGraphics
import Foundation

/// How a memo's table is laid out while it is written, on the Mac and the phone alike: which lines
/// are one table's rows, its column edges, and how a cell too long for its column is cut. Only
/// the drawing uses this; the letters stay tab-split rows (`MemoTables`). Widths come from the
/// platform's text measuring, passed in, so the arithmetic here is the same everywhere.
public enum MemoTableLayout {
    /// A table row's mark in a text view's letters.
    public static let key = NSAttributedString.Key(MemoAttributes.Table.name)
    /// Room on either side of a cell's letters, as in the mockup.
    public static let cellPadding: CGFloat = 10
    /// An empty column's width, so a new table has cells to click into.
    public static let leastCellWidth: CGFloat = 64
    public static let ellipsis = "…"

    /// The table the line at `location` is a row of: its id and its rows (lines without breaks).
    public static func table(in text: NSAttributedString, at location: Int) -> (id: String, rows: [NSRange])? {
        let string = text.string as NSString
        guard location <= string.length else { return nil }
        let line = string.lineRange(for: NSRange(location: location, length: 0))
        guard let id = rowID(text, line) else { return nil }
        var rows = [line]
        while rows[0].location > 0 {
            let above = string.lineRange(for: NSRange(location: rows[0].location - 1, length: 0))
            guard rowID(text, above) == id else { break }
            rows.insert(above, at: 0)
        }
        while let last = rows.last, NSMaxRange(last) < string.length, string.character(at: NSMaxRange(last) - 1) == 0x0A {
            let below = string.lineRange(for: NSRange(location: NSMaxRange(last), length: 0))
            guard rowID(text, below) == id else { break }
            rows.append(below)
        }
        return (id, rows.map { MemoLists.lineContent(of: $0, in: string) })
    }

    /// The table id on a line's first letter; nil for an empty line or one outside a table.
    public static func rowID(_ text: NSAttributedString, _ line: NSRange) -> String? {
        guard line.length > 0, line.location < text.length, (text.string as NSString).character(at: line.location) != 0x0A else { return nil }
        return text.attribute(key, at: line.location, effectiveRange: nil) as? String
    }

    /// Every table's letters in the memo, first row to last.
    public static func spans(in text: NSAttributedString) -> [NSRange] {
        var spans: [NSRange] = []
        var location = 0
        while location < text.length {
            if let table = table(in: text, at: location), let last = table.rows.last {
                spans.append(MemoTables.span(of: table.rows))
                location = NSMaxRange(last) + 1
            } else {
                location = NSMaxRange((text.string as NSString).lineRange(for: NSRange(location: location, length: 0)))
            }
        }
        return spans
    }

    /// The column edges of a table, from 0: each column as wide as its widest cell (`measure`
    /// gives a cell's letters' width, the first row's in bold) and its padding. Past `width` the
    /// columns share it (`shared`).
    public static func edges(rows: [NSRange], in string: NSString, width: CGFloat?, measure: (_ row: Int, _ cell: NSRange) -> CGFloat) -> [CGFloat] {
        var widths: [CGFloat] = []
        for (index, row) in rows.enumerated() {
            for (column, cell) in MemoTables.cellRanges(of: row, in: string).enumerated() {
                let width = max(leastCellWidth, ceil(measure(index, cell)) + 2 * cellPadding)
                if column < widths.count { widths[column] = max(widths[column], width) } else { widths.append(width) }
            }
        }
        while widths.count < MemoTables.leastColumns { widths.append(leastCellWidth) }
        if let width, widths.reduce(0, +) > width {
            widths = shared(widths, width: width)
        }
        var edges: [CGFloat] = [0]
        for width in widths { edges.append(edges[edges.count - 1] + width) }
        return edges
    }

    /// Columns fitted into `width`: those narrower than an even share keep their width, and the
    /// others split the rest evenly, in whole points.
    public static func shared(_ widths: [CGFloat], width: CGFloat) -> [CGFloat] {
        var result = widths
        var open = Array(widths.indices)
        var left = width
        while !open.isEmpty {
            let share = left / CGFloat(open.count)
            let narrow = open.filter { widths[$0] <= share }
            guard !narrow.isEmpty else {
                for index in open { result[index] = floor(share) }
                break
            }
            for index in narrow { left -= widths[index] }
            open.removeAll { narrow.contains($0) }
        }
        return result
    }

    /// Which of a cell's letters show when they do not fit `room`: kept from the front, or, when
    /// the caret is past what fits, the letters just before the caret. `places` are the offsets
    /// between whole letters from the cell's start to its end; `width` measures the letters
    /// between two of them. Nil when the whole cell fits.
    public static func cut(places: [Int], room: CGFloat, ellipsis: CGFloat, caret: Int?,
                           width: (_ from: Int, _ to: Int) -> CGFloat) -> (start: Int, end: Int)? {
        guard let first = places.first, let last = places.last, last > first, width(first, last) > room + 0.5 else { return nil }
        /// The most letters from `from` on that fit in `limit`.
        func fitting(from: Int, limit: CGFloat) -> Int {
            var low = places.firstIndex(of: from) ?? 0, high = places.count - 1
            while low < high {
                let middle = (low + high + 1) / 2
                if width(from, places[middle]) <= limit { low = middle } else { high = middle - 1 }
            }
            return places[low]
        }
        var start = first
        var end = fitting(from: start, limit: room - ellipsis)
        if let caret, caret > end {
            // The letters before the caret, with a `…` before them and one after when more follow.
            let tail = caret < last ? ellipsis : 0
            let limit = room - ellipsis - tail
            var low = 0, high = places.firstIndex(of: caret) ?? places.count - 1
            while low < high {
                let middle = (low + high) / 2
                if width(places[middle], caret) <= limit { high = middle } else { low = middle + 1 }
            }
            start = places[low]
            end = caret
        }
        return (start, end)
    }
}

public extension NSAttributedString {
    /// `range`'s letters and attributes as a string of its own. Not `attributedSubstring(from:)`:
    /// on the memo's text (SwiftUI's storage) that makes a substring tied to itself, never freed,
    /// and the memo makes one for each paragraph it draws again, on every key.
    func copiedPart(_ range: NSRange) -> NSMutableAttributedString {
        let part = NSMutableAttributedString(string: (string as NSString).substring(with: range))
        enumerateAttributes(in: range) { attributes, run, _ in
            part.setAttributes(attributes, range: NSRange(location: run.location - range.location, length: run.length))
        }
        return part
    }
}
