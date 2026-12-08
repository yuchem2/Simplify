import Foundation
import SwiftData
import Testing
@testable import SimplifyKit

/// The 서식 menu's changes (`MemoFormat`), which the Mac's editor and the phone's format bar both
/// make, and the phone's memo tab menu: 지우기 and 앞으로·뒤로 옮기기.
@MainActor
struct MemoFormatTests {
    /// `text` with a selection from UTF-16 `location`, `length` long.
    private func pick(_ text: AttributedString, _ location: Int, _ length: Int = 0) -> MemoFormat.Ranges {
        [Range(NSRange(location: location, length: length), in: text)!]
    }

    private func values<K: AttributedStringKey>(_ key: K.Type, _ text: AttributedString) -> [String] where K.Value: Hashable & Sendable {
        text.runs[key].map { "\(String(text[$1].characters).debugDescription)=\($0.map { "\($0)" } ?? "nil")" }
    }

    @Test func aParagraphStyleTakesWholeLinesAndComesOffWithTheirLineBreaks() {
        var text = AttributedString("첫 줄\n둘째 줄\n셋째")
        // A caret inside the second line: that whole line, its line breaks left out.
        MemoFormat.setParagraph(.heading, pick(text, 6), in: &text)
        #expect(values(MemoAttributes.Paragraph.self, text) == [#""첫 줄\n"=nil"#, #""둘째 줄"=heading"#, #""\n셋째"=nil"#])
        #expect(MemoFormat.lineValue(MemoAttributes.Paragraph.self, pick(text, 5, 2), in: text) == .some(.heading))
        // A pick across two lines: both, mixed values read as none.
        #expect(MemoFormat.lineValue(MemoAttributes.Paragraph.self, pick(text, 2, 4), in: text) == .some(nil))
        // 본문 takes the line breaks around it too.
        text[text.characters.index(text.startIndex, offsetBy: 3)..<text.characters.index(text.startIndex, offsetBy: 4)][MemoAttributes.Paragraph.self] = .heading
        MemoFormat.setParagraph(nil, pick(text, 6), in: &text)
        #expect(text.runs[MemoAttributes.Paragraph.self].allSatisfy { $0.0 == nil })
        // An empty line has no letters: the caret's typing style tells.
        let empty = AttributedString("가\n\n나")
        #expect(MemoFormat.lineValue(MemoAttributes.Paragraph.self, pick(empty, 2), in: empty) == nil)
    }

    @Test func aSelectionEndingAfterALineBreakStaysOnItsLine() {
        let text = AttributedString("하나\n둘\n")
        let lines = MemoFormat.lines(of: pick(text, 0, 3), in: text)
        #expect(lines.ranges.map { String(text[$0].characters) } == ["하나"])
    }

    @Test func alignmentSkipsListsTablesAndCodeAndTakesAnEmptyLinesBreak() throws {
        var text = AttributedString("글\n• 목록\n\n코드")
        let code = text.characters.index(text.endIndex, offsetBy: -2)..<text.endIndex
        text[code][MemoAttributes.Code.self] = true
        let all = pick(text, 0, (String(text.characters) as NSString).length)
        let lines = try #require(MemoFormat.alignLines(for: .center, all, in: text))
        text[lines][MemoAttributes.Align.self] = .center
        // The words' line and the empty line's break; the list and the code block stay left.
        #expect(values(MemoAttributes.Align.self, text) == [#""글"=center"#, #""\n• 목록\n"=nil"#, #""\n"=center"#, #""코드"=nil"#])
        #expect(!MemoFormat.canAlign(pick(text, 3), in: text))
        #expect(MemoFormat.canAlign(pick(text, 0), in: text))
        // Only a list line: nothing can take it.
        #expect(MemoFormat.alignLines(for: .right, pick(text, 3), in: text) == nil)
        // 왼쪽 takes the line breaks around the lines.
        let left = try #require(MemoFormat.alignLines(for: nil, pick(text, 0), in: text))
        text[left][MemoAttributes.Align.self] = nil
        #expect(values(MemoAttributes.Align.self, text).first == #""글\n• 목록\n"=nil"#)
    }

    @Test func codeIsInlineWithinALineAndABlockOtherwise() {
        var text = AttributedString("설치는 install.sh 로\n둘째")
        text[text.startIndex..<text.endIndex][MemoAttributes.Highlight.self] = .yellow
        // Letters within one line: inline code, the highlighter off them.
        let word = pick(text, 4, 10)
        guard case .inline(let range, on: true) = MemoFormat.codeChange(word, in: text, codeOn: false, inlineOn: false) else {
            Issue.record("a pick within a line is not inline code")
            return
        }
        MemoFormat.setInlineCode(true, range, in: &text)
        #expect(String(text[range].characters) == "install.sh")
        #expect(text[range].runs.allSatisfy { $0[MemoAttributes.InlineCode.self] == true && $0[MemoAttributes.Highlight.self] == nil })
        #expect(MemoFormat.isCode(word, in: text, codeOn: false, inlineOn: false))
        #expect(MemoFormat.codeChange(word, in: text, codeOn: false, inlineOn: false) == .inline(range, on: false))
        // A caret typing inline code stops typing it.
        #expect(MemoFormat.codeChange(pick(text, 2), in: text, codeOn: false, inlineOn: true) == .stopTypingInline)
        // A caret otherwise: its line becomes a block, which takes over the inline code.
        #expect(MemoFormat.codeChange(pick(text, 2), in: text, codeOn: false, inlineOn: false) == .block(on: true))
        MemoFormat.setCodeBlock(true, pick(text, 2), in: &text)
        #expect(values(MemoAttributes.Code.self, text) == [#""설치는 install.sh 로"=true"#, #""\n둘째"=nil"#])
        #expect(text.runs.allSatisfy { $0[MemoAttributes.InlineCode.self] == nil })
        // Any pick in a block line takes the whole block off, line breaks too.
        #expect(MemoFormat.codeChange(pick(text, 4, 3), in: text, codeOn: true, inlineOn: false) == .block(on: false))
        MemoFormat.setCodeBlock(false, pick(text, 4, 3), in: &text)
        #expect(text.runs.allSatisfy { $0[MemoAttributes.Code.self] == nil })
    }

    @Test func clearingTakesTheFormattingButNotLinksOrChips() {
        var text = AttributedString("굵은 링크")
        text[text.startIndex..<text.endIndex][MemoAttributes.Bold.self] = true
        text[text.startIndex..<text.endIndex][MemoAttributes.Ink.self] = .red
        text[text.startIndex..<text.endIndex][MemoAttributes.Paragraph.self] = .title
        let link = text.characters.index(text.endIndex, offsetBy: -2)..<text.endIndex
        text[link][MemoAttributes.Link.self] = "https://example.com"
        let all = pick(text, 0, 5)
        MemoFormat.clearLines(all, in: &text)
        MemoFormat.clear(all[0], in: &text)
        #expect(text.runs.allSatisfy { $0[MemoAttributes.Bold.self] == nil && $0[MemoAttributes.Ink.self] == nil && $0[MemoAttributes.Paragraph.self] == nil })
        #expect(String(text[link].characters) == "링크" && text[link].runs.allSatisfy { $0[MemoAttributes.Link.self] == "https://example.com" })
        // Stored as plain letters and the link, nothing else.
        let saved = String(decoding: MemoText.encode(text)!, as: UTF8.self)
        #expect(!saved.contains(#""b""#) && !saved.contains(#""c""#) && saved.contains("example.com"))
    }

    @Test func linksGoOnLettersOfOneLineAndCell() {
        #expect(MemoLinks.canTake("회의록"))
        #expect(!MemoLinks.canTake("두\n줄") && !MemoLinks.canTake("칸\t칸") && !MemoLinks.canTake(""))
        let string = "ab\ncd\te" as NSString
        #expect(MemoLinks.carried(NSRange(location: 0, length: string.length), in: string)
            == [NSRange(location: 0, length: 2), NSRange(location: 3, length: 2), NSRange(location: 6, length: 1)])
        var text = AttributedString("앞 링크 뒤")
        let range = text.characters.index(text.startIndex, offsetBy: 2)..<text.characters.index(text.startIndex, offsetBy: 4)
        text[range][MemoAttributes.Link.self] = "https://a.example"
        text[range][MemoAttributes.Bold.self] = true
        let letters = MemoNSText.make(text)
        // Over the runs bold splits it into, and at a caret just after its end.
        #expect(MemoLinks.link(in: letters, caret: 4)?.range == NSRange(location: 2, length: 2))
        #expect(MemoLinks.link(in: letters, caret: 0) == nil)
        #expect(MemoLinks.memoLinks(in: letters, range: NSRange(location: 0, length: 6)).map(\.address) == ["https://a.example"])
    }

    // MARK: The phone's memo tabs

    private let cal = PeriodTests.calendar()
    private var day: Period { Period(containing: PeriodTests.date(2026, 12, 8, in: cal), scope: .day, calendar: cal) }

    private func deleted(_ session: inout MemoSession, _ id: UUID) -> Bool { session.delete(id) }

    @Test func deletingTheOpenMemoOpensTheOneBeforeAndLeavesATombstone() throws {
        let container = try SimplifyStore.makeContainer(inMemory: true)
        let context = container.mainContext
        let notes = try (0..<3).map { _ in try Memos.create(in: day, in: context) }
        for (index, note) in notes.enumerated() { _ = try Memos.save(AttributedString("메모 \(index)"), note: note.id, in: context) }
        var session = MemoSession(context: context)
        session.open(day, note: notes[1].id)
        session.text = AttributedString("메모 1, 저장 안 한 글")
        #expect(deleted(&session, notes[1].id))
        #expect(session.noteID == notes[0].id && String(session.text.characters) == "메모 0" && !session.isDirty)
        #expect(try context.fetch(FetchDescriptor<SyncTombstone>()).map(\.key) == [notes[1].id.uuidString])
        // Another memo goes while the open one stays, unsaved letters and all.
        session.text = AttributedString("메모 0 더")
        #expect(deleted(&session, notes[2].id))
        #expect(session.noteID == notes[0].id && session.isDirty)
        // The first: the one after it opens; the last: none, an empty memo.
        let save = session.flush()
        #expect(save == .saved(madeNote: false))
        let more = try Memos.create(in: day, in: context)
        #expect(deleted(&session, notes[0].id))
        #expect(session.noteID == more.id)
        #expect(deleted(&session, more.id))
        #expect(session.noteID == nil && session.text.characters.isEmpty)
        #expect(try Memos.notes(for: day, in: context).isEmpty)
    }

    @Test func movingOnePlaceOverFollowsTheMacsOrder() throws {
        let container = try SimplifyStore.makeContainer(inMemory: true)
        let context = container.mainContext
        let notes = try (0..<3).map { _ in try Memos.create(in: day, in: context) }
        let ids = { try Memos.notes(for: self.day, in: context).map(\.id) }
        #expect(try Memos.move(notes[2].id, by: -1, in: context))
        #expect(try ids() == [notes[0].id, notes[2].id, notes[1].id])
        #expect(try Memos.move(notes[0].id, by: 1, in: context))
        #expect(try ids() == [notes[2].id, notes[0].id, notes[1].id])
        // Nowhere to go at either end.
        #expect(try !Memos.move(notes[2].id, by: -1, in: context))
        #expect(try !Memos.move(notes[1].id, by: 1, in: context))
        // A memo this version cannot read stays where it is.
        notes[1].body = Data(#"{"v":99}"#.utf8)
        let session = MemoSession(context: context)
        #expect(!session.canMove(notes[1].id) && session.canMove(notes[0].id))
    }
}
