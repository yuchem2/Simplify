import Foundation
import SwiftData
import Testing
@testable import SimplifyKit

/// The table layout the Mac and the phone draw with (`MemoTableLayout`). Widths are counted as
/// 10 pt a letter, so the arithmetic can be checked by hand.
struct MemoTableLayoutTests {
    /// `메모\n가\t나나\n다다다\t라\n끝` with the two middle lines table `t1`.
    func memo() -> NSAttributedString {
        let text = NSMutableAttributedString(string: "메모\n가\t나나\n다다다\t라\n끝")
        text.addAttribute(MemoTableLayout.key, value: "t1", range: NSRange(location: 3, length: 4))
        text.addAttribute(MemoTableLayout.key, value: "t1", range: NSRange(location: 8, length: 5))
        return text
    }

    @Test func findsATablesRowsFromAnyOfThem() throws {
        let text = memo()
        let table = try #require(MemoTableLayout.table(in: text, at: 9))
        #expect(table.id == "t1")
        #expect(table.rows == [NSRange(location: 3, length: 4), NSRange(location: 8, length: 5)])
        #expect(MemoTableLayout.table(in: text, at: 0) == nil)
        #expect(MemoTableLayout.spans(in: text) == [NSRange(location: 3, length: 10)])
    }

    @Test func columnsAreTheirWidestCellPaddedAndNeverBelowTheLeast() throws {
        let text = memo()
        let rows = try #require(MemoTableLayout.table(in: text, at: 3)).rows
        // First column: 다다다 = 30 + 20 padding = 50 → the least, 64. Second: 나나 = 20 + 20 → 64.
        let edges = MemoTableLayout.edges(rows: rows, in: text.string as NSString, width: nil) { _, cell in CGFloat(cell.length) * 10 }
        #expect(edges == [0, 64, 128])
        let wide = MemoTableLayout.edges(rows: rows, in: text.string as NSString, width: nil) { _, cell in CGFloat(cell.length) * 40 }
        #expect(wide == [0, 140, 240])
        // Into 150: neither column is under an even share, so they split it.
        let fitted = MemoTableLayout.edges(rows: rows, in: text.string as NSString, width: 150) { _, cell in CGFloat(cell.length) * 40 }
        #expect(fitted == [0, 75, 150])
    }

    @Test func sharedWidthsKeepNarrowColumnsAndSplitTheRest() {
        #expect(MemoTableLayout.shared([50, 300, 300], width: 350) == [50, 150, 150])
        #expect(MemoTableLayout.shared([200, 200, 200], width: 301) == [100, 100, 100])
    }

    @Test func aLongCellIsCutFromTheFrontOrAroundTheCaret() {
        let places = Array(0...10)
        let width: (Int, Int) -> CGFloat = { CGFloat($1 - $0) * 10 }
        #expect(MemoTableLayout.cut(places: places, room: 120, ellipsis: 10, caret: nil, width: width) == nil)
        // 100 pt of letters in 60: five letters and a `…`.
        let front = MemoTableLayout.cut(places: places, room: 60, ellipsis: 10, caret: nil, width: width)
        #expect(front.map { [$0.start, $0.end] } == [0, 5])
        // The caret at 9: the letters before it, with room for a `…` on each side.
        let around = MemoTableLayout.cut(places: places, room: 60, ellipsis: 10, caret: 9, width: width)
        #expect(around.map { [$0.start, $0.end] } == [5, 9])
    }

    @Test func formulasAreFoundInAParagraphsLetters() {
        let text = NSMutableAttributedString(string: "넓이 \\pi r^2 끝\n$$ \\frac{a}{b}\n")
        text.addAttribute(NSAttributedString.Key(MemoAttributes.Math.name), value: true, range: NSRange(location: 3, length: 7))
        let inline = MemoMath.formulas(in: text, paragraph: NSRange(location: 0, length: 13))
        #expect(inline == [MemoMath.StoredFormula(letters: NSRange(location: 3, length: 7), latex: NSRange(location: 3, length: 7), isDisplay: false)])
        let display = MemoMath.formulas(in: text, paragraph: NSRange(location: 13, length: 15))
        #expect(display == [MemoMath.StoredFormula(letters: NSRange(location: 13, length: 14), latex: NSRange(location: 16, length: 11), isDisplay: true)])
    }

    /// `머리\n가\t나\n다\t라` with the two rows table `t1`.
    func editable() -> AttributedString {
        var text = AttributedString("머리\n")
        var first = AttributedString("가\t나")
        first[MemoAttributes.Table.self] = "t1"
        var second = AttributedString("다\t라")
        second[MemoAttributes.Table.self] = "t1"
        return text + first + AttributedString("\n") + second
    }

    @Test func tableKeysMoveBetweenCellsAndLeaveTheTableAsTheMacDoes() throws {
        var text = editable()
        // Tab in 가: to the end of 나.
        #expect(MemoTableEditing.press(.tab, in: &text, selection: NSRange(location: 4, length: 0)) == NSRange(location: 6, length: 0))
        // Return in the last row's first cell, with nothing under the table: a new line under it.
        let out = MemoTableEditing.press(.returnKey, in: &text, selection: NSRange(location: 8, length: 0))
        #expect(String(text.characters) == "머리\n가\t나\n다\t라\n" && out == NSRange(location: 11, length: 0))
        // Stored as the Mac stores it: the new line break carries no table mark.
        let data = try #require(MemoText.encode(text))
        let document = try JSONSerialization.jsonObject(with: data) as? [String: Any]
        let runs = document?["runs"] as? [[String: Any]]
        #expect(runs?.last?["t"] as? String == "\n" && runs?.last?["tl"] == nil)
        // Tab in the last cell: a new row of empty cells, marked as the table's.
        var grow = editable()
        let next = MemoTableEditing.press(.tab, in: &grow, selection: NSRange(location: 10, length: 0))
        #expect(String(grow.characters) == "머리\n가\t나\n다\t라\n\t" && next == NSRange(location: 11, length: 0))
        #expect(grow.runs[grow.characters.index(before: grow.endIndex)][MemoAttributes.Table.self] == "t1")
        // Delete at a cell's front stays; inside a cell's letters it deletes as usual.
        var stay = editable()
        #expect(MemoTableEditing.press(.deleteBackward, in: &stay, selection: NSRange(location: 5, length: 0)) == NSRange(location: 5, length: 0))
        #expect(MemoTableEditing.press(.deleteBackward, in: &stay, selection: NSRange(location: 6, length: 0)) == nil)
        // Outside a table the keys are ordinary.
        var plain = editable()
        #expect(MemoTableEditing.press(.returnKey, in: &plain, selection: NSRange(location: 1, length: 0)) == nil)
    }

    @Test func aLinePartlyInATableBecomesARowThroughout() {
        var text = editable()
        text.insert(AttributedString("새"), at: text.characters.index(text.startIndex, offsetBy: 3))
        #expect(MemoTableEditing.keepRowsWhole(&text))
        let row = text.characters.index(text.startIndex, offsetBy: 3)
        #expect(text.runs[row][MemoAttributes.Table.self] == "t1")
        #expect(!MemoTableEditing.keepRowsWhole(&text))
    }

    @Test func listKeysGoOnWithTheListAndEndItOnAnEmptyItem() {
        var text = AttributedString("• 하나")
        let next = MemoListEditing.press(.returnKey, in: &text, selection: NSRange(location: 4, length: 0))
        #expect(String(text.characters) == "• 하나\n• " && next == NSRange(location: 7, length: 0))
        // Return on the empty item ends the list: the marker goes.
        let ended = MemoListEditing.press(.returnKey, in: &text, selection: NSRange(location: 7, length: 0))
        #expect(!String(text.characters).hasSuffix("• ") && ended != nil)
        // Not in a plain line.
        var plain = AttributedString("그냥")
        #expect(MemoListEditing.press(.returnKey, in: &plain, selection: NSRange(location: 2, length: 0)) == nil)
        // At a heading's end: a body line, without the heading's mark.
        var heading = AttributedString("제목")
        heading[MemoAttributes.Paragraph.self] = .heading
        let body = MemoListEditing.press(.returnKey, in: &heading, selection: NSRange(location: 2, length: 0))
        #expect(body == NSRange(location: 3, length: 0))
        #expect(heading.runs[heading.characters.index(before: heading.endIndex)][MemoAttributes.Paragraph.self] == nil)
    }

    @Test func aSessionTakesListKeysButNotIntoALockedLine() throws {
        let container = try SimplifyStore.makeContainer(inMemory: true)
        let context = ModelContext(container)
        let period = Period(containing: Date(timeIntervalSince1970: 1_800_000_000), scope: .day)
        _ = try Memos.saveFirst(AttributedString("• 하나"), for: period, in: context)
        var session = MemoSession(context: context)
        session.open(period)
        let after = session.press(.returnKey, selection: NSRange(location: 4, length: 0))
        #expect(after == NSRange(location: 7, length: 0) && String(session.text.characters) == "• 하나\n• ")
        #expect(session.isDirty)
    }

    @Test func aTableSplitInTwoIsRefused() {
        let old = editable() + AttributedString("\n아래")
        var gate = MemoEditGate()
        gate.load(old)
        // A plain line put between the two rows (a Return with a selection, a pasted line break).
        var split = old
        split.insert(AttributedString("\n끼움"), at: split.characters.index(split.startIndex, offsetBy: 6))
        #expect(gate.edit(split) == .refused)
        // A line under the table is fine.
        var under = old
        under.append(AttributedString("\n더"))
        #expect(gate.edit(under) != .refused)
    }

    @Test func aFormulaLineInACodeBlockIsCode() {
        var code = AttributedString("$$ x^2")
        code[MemoAttributes.Code.self] = true
        #expect(!MemoLocks.isLockedLine(code[code.startIndex...]))
        let formula = AttributedString("$$ x^2")
        #expect(MemoLocks.isLockedLine(formula[formula.startIndex...]))
    }

    @Test func typedLettersTakeTheirLinesLookAndNothingOfAChipOrFormula() {
        var text = AttributedString("앞줄\n")
        var heading = AttributedString("제목")
        heading[MemoAttributes.Paragraph.self] = .heading
        text += heading + AttributedString("\n")
        text += MemoChips.chip(id: UUID(), title: "칩", isDone: false)
        var raised = AttributedString("2")
        raised[MemoAttributes.Script.self] = .raised
        text += AttributedString("\nx") + raised
        let letters = MemoNSText.make(text)
        func typed(at caret: Int) -> AttributeContainer { MemoNSText.container(MemoTyping.values(in: letters, at: caret)) }
        // At the heading line's front: the heading's own look, not the line above's.
        #expect(typed(at: 3)[MemoAttributes.Paragraph.self] == .heading)
        // Right after the chip: plain.
        let chipEnd = (String(text.characters) as NSString).range(of: "□ 칩").upperBound
        #expect(typed(at: chipEnd)[MemoAttributes.Todo.self] == nil)
        // After a raised letter: it goes on raised, as on the Mac.
        #expect(typed(at: letters.length)[MemoAttributes.Script.self] == .raised)
        // In a table row: the row's mark.
        let table = MemoNSText.make(editable())
        #expect(MemoNSText.container(MemoTyping.values(in: table, at: 3))[MemoAttributes.Table.self] == "t1")
    }
}
