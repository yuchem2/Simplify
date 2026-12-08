import Foundation
import SwiftData
import SwiftUI
import Testing
@testable import SimplifyKit

/// The phone app's pure parts: links, the shared day, the memo locks and the 달력만 cells.
struct MobileTests {
    let cal = PeriodTests.calendar()

    func day(_ month: Int, _ day: Int, year: Int = 2026) -> Date {
        cal.date(from: DateComponents(year: year, month: month, day: day))!
    }

    // MARK: Links

    @Test func linksRoundTripWithTabScopeAndNote() {
        let note = UUID()
        let url = AppLink.url(.memo, day: day(12, 7), scope: .week, note: note, calendar: cal)
        #expect(url.absoluteString == "simplify://memo/2026-12-07?scope=week&note=\(note.uuidString)")
        #expect(AppLink.target(from: url, calendar: cal) == AppLink.Target(tab: .memo, day: day(12, 7), scope: .week, note: note))
        #expect(AppLink.url(.todo, day: day(12, 7), calendar: cal).absoluteString == "simplify://todo/2026-12-07")
    }

    @Test func theMacDayLinkOpensTheCalendarTab() {
        let url = DayLink.url(for: day(12, 25), calendar: cal)
        #expect(AppLink.target(from: url, calendar: cal) == AppLink.Target(tab: .calendar, day: day(12, 25)))
    }

    @Test func badLinksAreRefusedOrReadPlainly() {
        #expect(AppLink.target(from: URL(string: "simplify://memo/2026-02-31")!, calendar: cal) == nil)
        #expect(AppLink.target(from: URL(string: "simplify://settings/2026-12-07")!, calendar: cal) == nil)
        #expect(AppLink.target(from: URL(string: "https://memo/2026-12-07")!, calendar: cal) == nil)
        // An unknown scope or a note that is no UUID reads as the day without a note.
        let loose = AppLink.target(from: URL(string: "simplify://todo/2026-12-07?scope=year&note=x")!, calendar: cal)
        #expect(loose == AppLink.Target(tab: .todo, day: day(12, 7)))
    }

    // MARK: The shared day

    @Test func arrowsMoveByThePeriodOnScreen() {
        #expect(DayFollow.step(day(12, 7), scope: .day, by: -1, calendar: cal) == day(12, 6))
        #expect(DayFollow.step(day(12, 7), scope: .week, by: 1, calendar: cal) == day(12, 14))
        #expect(DayFollow.step(day(12, 31), scope: .day, by: 1, calendar: cal) == day(1, 1, year: 2027))
        // A month keeps the day number, clamped to the shorter month.
        #expect(DayFollow.step(day(1, 31), scope: .month, by: 1, calendar: cal) == day(2, 28))
        #expect(DayFollow.step(day(12, 7), scope: .month, by: -1, calendar: cal) == day(11, 7))
    }

    @Test func headersNameTheDayWeekAndMonth() {
        #expect(DayFollow.title(day(12, 7), scope: .day, calendar: cal) == ("12월 7일", "월"))
        #expect(DayFollow.title(day(12, 9), scope: .week, calendar: cal) == ("12월 1주차", "12.6 – 12.12"))
        #expect(DayFollow.title(day(12, 7), scope: .month, calendar: cal) == ("12월", "2026"))
    }

    // MARK: Memo locks

    /// A memo with a plain line, a table, a formula, an attachment and a ToDo chip.
    func richMemo() -> AttributedString {
        var text = AttributedString("출근길에 견적서 확인\n")
        var bold = AttributedString("굵게")
        bold[MemoAttributes.Bold.self] = true
        text += bold + AttributedString("\n")
        for row in ["항목\t견적", "디자인\t1,200,000"] {
            var line = AttributedString(row)
            line[MemoAttributes.Table.self] = "t1"
            text += line + AttributedString("\n")
        }
        var formula = AttributedString("E=mc")
        formula[MemoAttributes.Math.self] = true
        var square = AttributedString("2")
        square[MemoAttributes.Math.self] = true
        square[MemoAttributes.Script.self] = .raised
        text += formula + square + AttributedString("\n")
        var file = AttributedString(String(MemoAttachments.placeholder))
        file[MemoAttributes.Attachment.self] = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE/견적서.pdf"
        text += file + AttributedString("\n")
        text += MemoChips.chip(id: UUID(uuidString: "11111111-2222-3333-4444-555555555555")!, title: "견적서 보내기", isDone: false)
        return text
    }

    /// The stored runs of a memo, as JSON objects.
    func runs(_ data: Data?) throws -> [[String: AnyHashable]] {
        let document = try JSONSerialization.jsonObject(with: try #require(data)) as! [String: Any]
        return (document["runs"] as! [[String: Any]]).map { $0.mapValues { $0 as! AnyHashable } }
    }

    @Test func anEditElsewhereKeepsTablesFormulasAttachmentsAndChipsAsStored() throws {
        let stored = MemoText.encode(richMemo())
        var gate = MemoEditGate()
        gate.load(MemoText.decode(stored))
        var text = MemoText.decode(stored)
        // Typing at the end of the first line, as the text box does, and the box's own display
        // attributes laid over everything.
        let end = text.characters.firstIndex(of: "\n")!
        text.insert(AttributedString(" 다시"), at: end)
        text.foregroundColor = .red
        guard case .accepted(let kept) = gate.edit(text) else { Issue.record("edit refused"); return }

        let before = try runs(stored), after = try runs(MemoText.encode(kept))
        let keptRun: (([String: AnyHashable]) -> Bool) = { $0["tl"] != nil || $0["m"] != nil || $0["fa"] != nil || $0["td"] != nil || $0["b"] != nil }
        #expect(before.filter(keptRun) == after.filter(keptRun))
        #expect(before.filter(keptRun).count == 8)
        #expect(after.first?["t"] as? String == "출근길에 견적서 확인 다시\n")
    }

    @Test func editsChangingALockedLineAreRefused() {
        let old = richMemo()
        func judged(_ change: (inout AttributedString) -> Void) -> MemoEditGate.Outcome {
            var gate = MemoEditGate()
            gate.load(old)
            var edited = old
            change(&edited)
            return gate.edit(edited)
        }
        // Typing inside a table cell is the cell's words, as on the Mac; a tab typed there would
        // make another cell, and is refused.
        #expect(judged { text in
            var row = AttributeContainer()
            row[MemoAttributes.Table.self] = "t1"
            text.insert(AttributedString("x", attributes: row), at: text.characters.firstIndex(of: "\t")!)
        } != .refused)
        #expect(judged { text in
            text.insert(AttributedString("\t"), at: text.characters.firstIndex(of: "\t")!)
        } == .refused)
        // A letter typed just before a formula is the new one, not the formula's first letter.
        var formula = MemoEditGate()
        var xy = AttributedString("xy")
        xy[MemoAttributes.Math.self] = true
        let before = AttributedString("a ") + xy
        formula.load(before)
        var typed = before
        typed.insert(AttributedString("x"), at: typed.characters.index(typed.startIndex, offsetBy: 2))
        #expect(formula.edit(typed) != .refused)
        // A line break typed inside a `$$ ` formula line (its letters are plain, not formula-marked).
        var display = MemoEditGate()
        let line = AttributedString("$$ \\frac{a}{b}\n끝")
        display.load(line)
        var split = line
        split.insert(AttributedString("\n"), at: split.characters.index(split.startIndex, offsetBy: 10))
        #expect(display.edit(split) == .refused)
        // Deleting the attachment's letter.
        #expect(judged { text in
            let placeholder = text.characters.firstIndex(of: MemoAttachments.placeholder)!
            text.removeSubrange(placeholder..<text.characters.index(after: placeholder))
        } == .refused)
        // Bold over a table row's words is the words' formatting; bold over a formula is refused.
        #expect(judged { text in
            let row = text.runs.first { $0[MemoAttributes.Table.self] != nil }!.range
            text[row][MemoAttributes.Bold.self] = true
        } != .refused)
        #expect(judged { text in
            let math = text.runs.first { $0[MemoAttributes.Math.self] == true }!.range
            text[math][MemoAttributes.Bold.self] = true
        } == .refused)
        // A row taken apart: two rows joined by deleting the line break between them.
        #expect(judged { text in
            let row = text.runs.first { $0[MemoAttributes.Table.self] != nil }!.range
            text.removeSubrange(row.upperBound..<text.characters.index(after: row.upperBound))
        } == .refused)
        // Taking the formula's raised letter down.
        #expect(judged { text in
            let raised = text.runs.first { $0[MemoAttributes.Script.self] == .raised }!.range
            text[raised][MemoAttributes.Script.self] = nil
        } == .refused)
        // A whole new line above the table is fine.
        #expect(judged { text in
            text.insert(AttributedString("표 위에 한 줄\n"), at: text.runs.first { $0[MemoAttributes.Table.self] != nil }!.range.lowerBound)
        } != .refused)
    }

    /// Letters typed beside a formula are kept; typing into it is refused (the 수식 sheet changes it).
    @Test func typingBesideAFormulaIsKeptAndIntoItRefused() {
        var formula = AttributedString("E=mc^2")
        formula[MemoAttributes.Math.self] = true
        let line = AttributedString("식 ") + formula + AttributedString(" 끝")
        var gate = MemoEditGate()
        gate.load(line)
        var beside = line
        beside.append(AttributedString(" 더"))
        #expect(gate.edit(beside) != .refused)
        var into = gate.accepted
        let math = into.runs.first { $0[MemoAttributes.Math.self] == true }!.range
        into.insert(AttributedString("x"), at: into.characters.index(after: math.lowerBound))
        #expect(gate.edit(into) == .refused)
    }

    @Test func lettersTypedAfterATableOrFileLoseTheirMarks() {
        // A memo ending in a table row, then one ending in an attachment.
        var table = AttributedString("표\n")
        var row = AttributedString("가\t나")
        row[MemoAttributes.Table.self] = "t1"
        table += row
        var file = AttributedString("첨부\n")
        var letter = AttributedString(String(MemoAttachments.placeholder))
        letter[MemoAttributes.Attachment.self] = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE/a.pdf"
        file += letter
        for memo in [table, file] {
            var gate = MemoEditGate()
            gate.load(memo)
            // Return, then letters, typed where the text box carries the last letter's marks on.
            var typing = memo.runs[memo.characters.index(before: memo.endIndex)].attributes
            typing.foregroundColor = .red
            var edited = memo
            edited.append(AttributedString("\n다음 줄", attributes: typing))
            guard case .accepted(let kept) = gate.edit(edited) else { Issue.record("typing after a locked line was refused"); continue }
            let added = kept[kept.characters.index(kept.endIndex, offsetBy: -5)..<kept.endIndex]
            #expect(added.runs.allSatisfy { $0[MemoAttributes.Table.self] == nil && $0[MemoAttributes.Attachment.self] == nil })
            #expect(MemoText.decode(MemoText.encode(kept)).characters.count == memo.characters.count + 5)
            // The same text again is already accepted: no second judgement, no ping-pong.
            #expect(gate.edit(kept) == .unchanged)
        }
    }

    /// Review #1: opening another memo is not an edit of the one left. A memo with a table, then
    /// another one opened in its place and saved: both stored bodies stay byte for byte.
    @Test func openingAnotherMemoNeverWritesTheFirstOnesLettersIntoIt() throws {
        let container = try SimplifyStore.makeContainer(inMemory: true)
        let context = ModelContext(container)
        let period = Period(containing: day(12, 7), scope: .day, calendar: cal)
        let first = try #require(try Memos.saveFirst(richMemo(), for: period, in: context))
        let second = try Memos.create(in: period, in: context)
        _ = try Memos.save(AttributedString("둘째 메모"), note: second.id, in: context)
        let bodies = (first.body, second.body)

        var gate = MemoEditGate()
        var shown = MemoText.decode(first.body)
        gate.load(shown)
        // The phone opens the second memo: the app loads it, then the text box reports the change.
        shown = MemoText.decode(second.body)
        gate.load(shown)
        #expect(gate.edit(shown) == .unchanged)
        // A save of what is shown goes to the second memo, as it was.
        _ = try Memos.save(gate.accepted, note: second.id, in: context)
        #expect(first.body == bodies.0)
        #expect(second.body == bodies.1)
    }

    /// Review #2: letters typed right after a chip take its mark; they are kept as words, so the
    /// chip's refresh from its ToDo does not swallow them.
    @Test func lettersTypedAfterAChipSurviveTheChipsRefresh() {
        let id = UUID()
        var text = MemoChips.chip(id: id, title: "견적서 보내기", isDone: false)
        var typing = text.runs[text.characters.index(before: text.endIndex)].attributes
        typing.foregroundColor = .red
        text.append(AttributedString(" 오늘 안에", attributes: typing))
        // Without tidying, the refresh takes the typed words for the chip's title and drops them.
        let lost = MemoChips.refreshed(text) { _ in ("견적서 보내기", false) } ?? text
        #expect(!String(lost.characters).contains("오늘 안에"))

        var saved = text
        #expect(MemoChips.keepWhole(&saved) { _ in "견적서 보내기" })
        let reopened = MemoChips.refreshed(MemoText.decode(MemoText.encode(saved))) { _ in ("견적서 보내기", true) }
        #expect(String((reopened ?? saved).characters) == "☑ 견적서 보내기 오늘 안에")
        #expect(!MemoChips.keepWhole(&saved) { _ in "견적서 보내기" })
    }

    // MARK: Widgets

    /// Review #6: the memo widget's midnight entry shows the new day's memo, not the old one.
    @Test func theMemoWidgetFollowsTheEntrysDay() throws {
        let container = try SimplifyStore.makeContainer(inMemory: true)
        let context = ModelContext(container)
        _ = try Memos.saveFirst(AttributedString("오늘 메모"), for: Period(containing: day(12, 7), scope: .day, calendar: cal), in: context)
        _ = try Memos.saveFirst(AttributedString("내일 메모"), for: Period(containing: day(12, 8), scope: .day, calendar: cal), in: context)
        let data = WidgetStore.load(now: day(12, 7).addingTimeInterval(23 * 3600), calendar: cal, cache: nil, diary: container,
                                    pending: [], defaults: UserDefaults(suiteName: "MobileTests-\(UUID())")!)
        #expect(data.memo(on: day(12, 7), calendar: cal)?.lines.first?.text == "오늘 메모")
        #expect(data.memo(on: day(12, 8), calendar: cal)?.lines.first?.text == "내일 메모")
        #expect(data.memo(on: day(12, 9), calendar: cal)?.lines.isEmpty == true)
    }

    @Test func titlesOnlyCellsShowThreeOrTwoAndMore() {
        #expect(WidgetContent.cellFit(count: 0) == (0, 0))
        #expect(WidgetContent.cellFit(count: 3) == (3, 0))
        #expect(WidgetContent.cellFit(count: 4) == (2, 2))
        #expect(WidgetContent.cellFit(count: 9) == (2, 7))
        #expect(WidgetContent.cellFit(count: 2, lines: 1) == (0, 2))
    }

    @Test func titlesOnlyCellsListHolidaysThenAllDayThenTimed() {
        let start = day(12, 25)
        func event(_ title: String, hour: Int?, holiday: Bool = false) -> WidgetEvent {
            let from = hour.map { cal.date(byAdding: .hour, value: $0, to: start)! } ?? start
            return WidgetEvent(id: title, title: title, start: from, end: hour == nil ? day(12, 26) : from.addingTimeInterval(3600),
                               isAllDay: hour == nil, isBand: hour == nil, palette: .blue, isHoliday: holiday)
        }
        let events = [event("저녁", hour: 19), event("성탄절", hour: nil, holiday: true), event("여행", hour: nil), event("점심", hour: 12)]
        let cell = WidgetContent.ledger(month: start, today: day(12, 7), events: events, calendar: cal)
            .flatMap { $0 }.first { $0.date == start }!
        #expect(cell.titled.map(\.title) == ["성탄절", "여행", "점심", "저녁"])
        #expect(cell.isRed && cell.count == 3)
    }

    @Test func theMemoWidgetReadsFirstLinesInPlainWords() {
        var text = AttributedString("12.07 08:30 출근길 확인\n\n")
        var heading = AttributedString("디자인 리뷰")
        heading[MemoAttributes.Paragraph.self] = .heading
        text += heading + AttributedString("\n────────\n")
        text += MemoChips.chip(id: UUID(), title: "견적서 보내기", isDone: true) + AttributedString("\n셋째\n넷째")
        let found = WidgetMemo.lines(of: text, limit: 3)
        #expect(found.lines == [
            .init(kind: .plain, time: "08:30", text: "출근길 확인"),
            .init(kind: .heading, time: nil, text: "디자인 리뷰"),
            .init(kind: .todo(isDone: true), time: nil, text: "견적서 보내기"),
        ])
        #expect(found.more == 2)
    }
}
