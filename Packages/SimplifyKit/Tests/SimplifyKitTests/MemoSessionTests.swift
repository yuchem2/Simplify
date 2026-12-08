import Foundation
import SwiftData
import SwiftUI
import Testing
@testable import SimplifyKit

/// The phone's open memo (`MemoSession`): the paths where words could be lost.
@MainActor
struct MemoSessionTests {
    let cal = PeriodTests.calendar()
    let container: ModelContainer
    let context: ModelContext
    var period: Period { Period(containing: cal.date(from: DateComponents(year: 2026, month: 12, day: 7))!, scope: .day, calendar: cal) }

    init() throws {
        container = try SimplifyStore.makeContainer(inMemory: true)
        context = ModelContext(container)
    }

    /// `표\n가\t나\n다\t라\n아래` with the two rows a table.
    func tableMemo() -> AttributedString {
        var text = AttributedString("표\n")
        for row in ["가\t나", "다\t라"] {
            var line = AttributedString(row)
            line[MemoAttributes.Table.self] = "t1"
            text += line + AttributedString("\n")
        }
        return text + AttributedString("아래")
    }

    func body(_ id: UUID) throws -> Data? { try #require(try Memos.note(id: id, in: context)).body }

    func typing(_ session: inout MemoSession, _ change: (inout AttributedString) -> Void) -> MemoSession.Change {
        change(&session.text)
        return session.textChanged()
    }

    @Test func openingAnotherMemoKeepsBothBodies() throws {
        let first = try #require(try Memos.saveFirst(tableMemo(), for: period, in: context))
        let second = try Memos.create(in: period, in: context)
        _ = try Memos.save(AttributedString("둘째"), note: second.id, in: context)
        let bodies = (first.body, second.body)
        var session = MemoSession(context: context)
        session.open(period, note: first.id)
        let r1 = session.choose(second.id)
        #expect(r1)
        // The text box reports the swap as a change; nothing is judged, nothing saved.
        let r2 = session.textChanged()
        #expect(r2 == .unchanged)
        let r3 = session.flush()
        #expect(r3 == .nothing)
        let r4 = session.choose(first.id)
        #expect(r4)
        let r5 = session.textChanged()
        #expect(r5 == .unchanged)
        session.flush()
        #expect(try body(first.id) == bodies.0)
        #expect(try body(second.id) == bodies.1)
    }

    @Test func tableRowsRefuseDeletionSplittingAndPastingButTakeTyping() throws {
        let note = try #require(try Memos.saveFirst(tableMemo(), for: period, in: context))
        let stored = note.body
        var session = MemoSession(context: context)
        session.open(period)
        func rowRange(_ text: AttributedString) -> Range<AttributedString.Index> {
            text.runs.first { $0[MemoAttributes.Table.self] != nil }!.range
        }
        // The whole first row, its line break with it.
        #expect(typing(&session) { text in
            let row = rowRange(text)
            text.removeSubrange(row.lowerBound..<text.characters.index(after: row.upperBound))
        } == .refused)
        // A line break inside a row.
        #expect(typing(&session) { text in
            text.insert(AttributedString("\n"), at: text.characters.index(after: rowRange(text).lowerBound))
        } == .refused)
        // Pasting over the row, the pasted words carrying its mark or not.
        #expect(typing(&session) { text in text.replaceSubrange(rowRange(text), with: AttributedString("붙임")) } == .refused)
        #expect(typing(&session) { text in
            var pasted = AttributedString("붙임")
            pasted[MemoAttributes.Table.self] = "t1"
            text.replaceSubrange(rowRange(text), with: pasted)
        } == .refused)
        // Typing at the row's start is its first cell's words, as on the Mac.
        #expect(typing(&session) { text in text.insert(AttributedString("x"), at: rowRange(text).lowerBound) } == .kept)
        // Return at the row's start makes a free line above it.
        #expect(typing(&session) { text in text.insert(AttributedString("\n"), at: rowRange(text).lowerBound) } == .kept)
        session.flush()
        let rows = MemoText.decode(try body(note.id)).runs.filter { $0[MemoAttributes.Table.self] != nil }.count
        #expect(rows == MemoText.decode(stored).runs.filter { $0[MemoAttributes.Table.self] != nil }.count)
    }

    @Test func aFailedSaveKeepsTheLettersAndTheMemoOpen() throws {
        let first = try #require(try Memos.saveFirst(AttributedString("첫째"), for: period, in: context))
        let second = try Memos.create(in: period, in: context)
        var session = MemoSession(context: context)
        session.open(period, note: first.id)
        struct Refused: Error {}
        session.write = { _, _, _, _ in throw Refused() }
        #expect(typing(&session) { (text: inout AttributedString) in text += AttributedString(" 더") } == .kept)
        let r6 = session.flush()
        #expect(r6 == .failed)
        let r7 = session.choose(second.id)
        #expect(!r7)
        let r8 = session.open(Period(containing: cal.date(byAdding: .day, value: 1, to: period.start)!, scope: .day, calendar: cal))
        #expect(!r8)
        #expect(session.noteID == first.id && String(session.text.characters) == "첫째 더")
        // Writing works again: the letters go to the memo they were typed in.
        session.write = MemoSession(context: context).write
        let r9 = session.choose(second.id)
        #expect(r9)
        #expect(MemoText.decode(try body(first.id)) == AttributedString("첫째 더"))
    }

    @Test func tickingAChipKeepsLettersTypedAfterIt() throws {
        let todo = try #require(try Todos.add("견적서 보내기", to: period, in: context))
        let note = try #require(try Memos.saveFirst(MemoChips.chip(id: todo.id, title: todo.title, isDone: false), for: period, in: context))
        var session = MemoSession(context: context)
        session.open(period)
        // Typed right after the chip: the letters take its marks.
        #expect(typing(&session) { text in
            let typing = text.runs[text.characters.index(before: text.endIndex)].attributes
            text.append(AttributedString(" 오늘 안에", attributes: typing))
        } == .kept)
        try Todos.setDone(todo.id, true, in: context)
        session.refreshChips()
        session.flush()
        #expect(String(session.text.characters) == "☑ 견적서 보내기 오늘 안에")
        #expect(String(MemoText.decode(try body(note.id)).characters) == "☑ 견적서 보내기 오늘 안에")
    }

    @Test func aStoredBodyWithStrayChipLettersKeepsThemOnOpening() throws {
        let todo = try #require(try Todos.add("견적서 보내기", to: period, in: context))
        var text = MemoChips.chip(id: todo.id, title: todo.title, isDone: false)
        // As a Mac mid-syllable might have synced it: typed letters still wearing the chip's mark.
        text.append(AttributedString(" 오늘", attributes: text.runs[text.characters.index(before: text.endIndex)].attributes))
        _ = try Memos.saveFirst(text, for: period, in: context)
        var session = MemoSession(context: context)
        session.open(period)
        #expect(String(session.text.characters) == "□ 견적서 보내기 오늘")
    }

    /// Review: a ToDo renamed on another device keeps its chip, opened or saved here, redrawn with
    /// the new title; letters typed beside it are still words.
    @Test func aRenamedToDoKeepsItsChipOnOpeningAndSaving() throws {
        let todo = try #require(try Todos.add("옛 제목", to: period, in: context))
        let note = try #require(try Memos.saveFirst(MemoChips.chip(id: todo.id, title: todo.title, isDone: false), for: period, in: context))
        try Todos.rename(todo.id, to: "새 제목", in: context)
        var session = MemoSession(context: context)
        session.open(period)
        #expect(MemoChips.chips(in: session.text).count == 1 && String(session.text.characters) == "□ 새 제목")
        // Renamed again while open, with letters typed after the chip: saved before the redraw.
        #expect(typing(&session) { text in
            text.append(AttributedString(" 오늘", attributes: text.runs[text.characters.index(before: text.endIndex)].attributes))
        } == .kept)
        try Todos.rename(todo.id, to: "세 번째", in: context)
        session.flush()
        let stored = MemoText.decode(try body(note.id))
        #expect(MemoChips.chips(in: stored).count == 1 && String(stored.characters) == "□ 새 제목 오늘")
        let redrawn = session.refreshChips()
        #expect(redrawn && MemoChips.chips(in: session.text).count == 1 && String(session.text.characters) == "□ 세 번째 오늘")
    }

    /// Review: a title cut short to the front of the old one still fits in the chip's letters; the
    /// ToDo changed after the memo, so the chip is redrawn, not cut into a chip and words.
    @Test func aToDoRenamedToTheFrontOfItsTitleKeepsItsChip() throws {
        let todo = try #require(try Todos.add("견적서 보내기 오늘", to: period, in: context))
        _ = try Memos.saveFirst(MemoChips.chip(id: todo.id, title: todo.title, isDone: false), for: period, in: context)
        try Todos.rename(todo.id, to: "견적서 보내기", in: context)
        var session = MemoSession(context: context)
        session.open(period)
        let chips = MemoChips.chips(in: session.text)
        #expect(chips.count == 1 && String(session.text.characters) == "□ 견적서 보내기")
    }

    /// Review: a period's first memo arriving by sync while letters wait to start one: they join
    /// it, and no second memo is made.
    @Test func lettersWaitingToStartAMemoJoinOneThatArrived() throws {
        var session = MemoSession(context: context)
        session.open(period)
        struct Refused: Error {}
        let works = session.write
        session.write = { _, _, _, _ in throw Refused() }
        _ = typing(&session) { (text: inout AttributedString) in text += AttributedString("여기서") }
        session.flush()
        let other = ModelContext(container)
        _ = try Memos.saveFirst(AttributedString("다른 기기"), for: period, in: other)
        session.write = works
        let result = session.reload(ModelContext(container))
        #expect(result == .saved(madeNote: false))
        let notes = try Memos.notes(for: period, in: ModelContext(container))
        let stored = String(MemoText.decode(try #require(notes.first).body).characters)
        #expect(notes.count == 1 && stored.contains("여기서") && stored.contains("다른 기기"))
    }

    @Test func aSyncKeepsUnsavedLettersOnScreen() throws {
        let note = try #require(try Memos.saveFirst(AttributedString("처음"), for: period, in: context))
        var session = MemoSession(context: context)
        session.open(period)
        struct Refused: Error {}
        session.write = { _, _, _, _ in throw Refused() }
        #expect(typing(&session) { (text: inout AttributedString) in text += AttributedString(" 쓰는 중") } == .kept)
        // Another device changed the memo meanwhile.
        let other = ModelContext(container)
        _ = try Memos.save(AttributedString("다른 기기"), note: note.id, in: other)
        try other.save()
        session.reload(ModelContext(container), notes: [note.id])
        #expect(String(session.text.characters) == "처음 쓰는 중")
        // With nothing unsaved, the other device's words show.
        session.write = MemoSession(context: context).write
        session.flush()
        let third = ModelContext(container)
        _ = try Memos.save(AttributedString("또 다른 기기"), note: note.id, in: third)
        try third.save()
        session.reload(ModelContext(container), notes: [note.id])
        #expect(String(session.text.characters) == "또 다른 기기")
    }

    /// Round 3 #1: a period change refused while letters wait, then opened once they are saved:
    /// what follows lands in the new period, and its memos are the only ones to choose.
    @Test func afterAFailedSaveTheNextPeriodOpensAndTakesTheNewWords() throws {
        let tomorrow = Period(containing: cal.date(byAdding: .day, value: 1, to: period.start)!, scope: .day, calendar: cal)
        let a = try #require(try Memos.saveFirst(AttributedString("A"), for: period, in: context))
        var session = MemoSession(context: context)
        session.open(period)
        struct Refused: Error {}
        let works = session.write
        session.write = { _, _, _, _ in throw Refused() }
        _ = typing(&session) { (text: inout AttributedString) in text += AttributedString("1") }
        let refused = session.open(tomorrow)
        #expect(!refused && session.period == period)
        session.write = works
        let retried = session.flush()
        #expect(retried == .saved(madeNote: false))
        let opened = session.open(tomorrow)
        #expect(opened && session.period == tomorrow && session.noteID == nil)
        // A memo of the other period is not one to choose here.
        let foreign = session.choose(a.id)
        #expect(!foreign && session.noteID == nil)
        _ = typing(&session) { (text: inout AttributedString) in text += AttributedString("B의 글") }
        session.flush()
        let made = try #require(session.noteID)
        let note = try #require(try Memos.note(id: made, in: context))
        #expect(note.periodKey == tomorrow.key)
        let created = session.create()
        #expect(created)
        let freshID = try #require(session.noteID)
        let fresh = try #require(try Memos.note(id: freshID, in: context))
        #expect(fresh.periodKey == tomorrow.key)
        #expect(MemoText.decode(a.body) == AttributedString("A1"))
    }

    /// Round 3 #2: a sync changed the memo while letters waited: both are kept, joined.
    @Test func unsavedLettersAreJoinedOverASyncedChangeNotWrittenOverIt() throws {
        let note = try #require(try Memos.saveFirst(AttributedString("처음"), for: period, in: context))
        var session = MemoSession(context: context)
        session.open(period)
        _ = typing(&session) { (text: inout AttributedString) in text += AttributedString(" 여기서") }
        let other = ModelContext(container)
        _ = try Memos.save(AttributedString("다른 기기에서"), note: note.id, in: other)
        try other.save()
        let result = session.reload(ModelContext(container))
        #expect(result == .saved(madeNote: false))
        let stored = String(MemoText.decode(try #require(try Memos.note(id: note.id, in: ModelContext(container))).body).characters)
        #expect(stored.contains("처음 여기서") && stored.contains("다른 기기에서") && stored.contains(SyncMerge.divider))
        #expect(String(session.text.characters) == stored)
    }

    /// Round 3 #2: a body this version cannot read is never written over.
    @Test func aNewerFormatBodyIsNeverOverwritten() throws {
        let note = try #require(try Memos.saveFirst(AttributedString("처음"), for: period, in: context))
        var session = MemoSession(context: context)
        session.open(period)
        _ = typing(&session) { (text: inout AttributedString) in text += AttributedString(" 여기서") }
        let other = ModelContext(container)
        let newer = Data(#"{"v":99,"runs":[{"t":"미래"}]}"#.utf8)
        try #require(try Memos.note(id: note.id, in: other)).body = newer
        try other.save()
        let result = session.reload(ModelContext(container))
        #expect(result == .diverged)
        #expect(try Memos.note(id: note.id, in: ModelContext(container))?.body == newer)
        #expect(String(session.text.characters) == "처음 여기서")
        let moved = session.open(Period(containing: cal.date(byAdding: .day, value: 1, to: period.start)!, scope: .day, calendar: cal))
        #expect(!moved)
    }

    /// Round 3 #3: a new memo left blank and unnamed goes when another is opened, as on the Mac.
    @Test func aBlankNewMemoGoesWhenLeft() throws {
        let first = try #require(try Memos.saveFirst(AttributedString("첫째"), for: period, in: context))
        var session = MemoSession(context: context)
        session.open(period)
        let created = session.create()
        let blank = try #require(session.noteID)
        #expect(created && blank != first.id)
        let back = session.choose(first.id)
        #expect(back)
        #expect(try Memos.note(id: blank, in: context) == nil)
        #expect(try Memos.notes(for: period, in: context).count == 1)
    }

    /// Round 4 (a): while another period waits, the old memo takes no typing.
    @Test func whileAnotherPeriodWaitsTheOldMemoTakesNoTyping() throws {
        let tomorrow = Period(containing: cal.date(byAdding: .day, value: 1, to: period.start)!, scope: .day, calendar: cal)
        _ = try Memos.saveFirst(AttributedString("A"), for: period, in: context)
        var session = MemoSession(context: context)
        session.open(period)
        struct Refused: Error {}
        let works = session.write
        session.write = { _, _, _, _ in throw Refused() }
        _ = typing(&session) { (text: inout AttributedString) in text += AttributedString("1") }
        let moved = session.open(tomorrow)
        #expect(!moved && session.waiting?.period == tomorrow && !session.canEdit)
        let blocked = typing(&session) { (text: inout AttributedString) in text += AttributedString("2") }
        #expect(blocked == .blocked && String(session.text.characters) == "A1")
        session.write = works
        session.flush()
        let reopened = session.reopenWaiting()
        #expect(reopened && session.period == tomorrow && session.waiting == nil && session.canEdit)
    }

    /// Round 4 (b): a newer-format body has ways out: the letters as a new memo, or the other device's.
    @Test func aDivergedMemoCanBeSavedAsANewMemoOrLetGo() throws {
        for resolution in [MemoSession.Resolution.saveAsNewMemo, .takeTheirs] {
            let container = try SimplifyStore.makeContainer(inMemory: true)
            let context = ModelContext(container)
            let note = try #require(try Memos.saveFirst(AttributedString("처음"), for: period, in: context))
            var session = MemoSession(context: context)
            session.open(period)
            _ = typing(&session) { (text: inout AttributedString) in text += AttributedString(" 여기서") }
            let newer = Data("{\"v\":99,\"runs\":[{\"t\":\"미래\"}]}".utf8)
            let other = ModelContext(container)
            try #require(try Memos.note(id: note.id, in: other)).body = newer
            try other.save()
            let result = session.reload(ModelContext(container))
            #expect(result == .diverged && session.isDiverged && !session.canEdit)
            session.resolveDiverged(resolution)
            #expect(!session.isDiverged)
            let fresh = ModelContext(container)
            #expect(try Memos.note(id: note.id, in: fresh)?.body == newer)
            let bodies = try Memos.notes(for: period, in: fresh).map { String(MemoText.decode($0.body).characters) }
            if resolution == .saveAsNewMemo {
                #expect(bodies.contains("처음 여기서") && session.noteID != note.id)
            } else {
                #expect(!bodies.contains("처음 여기서") && session.isUnreadable)
            }
        }
    }

    /// Round 4 (c): a failed save leaves nothing in the context for a later save to carry.
    @Test func aFailedSaveIsRolledBack() throws {
        let note = try #require(try Memos.saveFirst(AttributedString("처음"), for: period, in: context))
        var session = MemoSession(context: context)
        session.open(period)
        struct Refused: Error {}
        // As a save that got as far as changing the memo before failing.
        session.write = { body, id, _, context in
            try Memos.note(id: id!, in: context)?.body = MemoText.encode(body)
            throw Refused()
        }
        _ = typing(&session) { (text: inout AttributedString) in text += AttributedString(" 실패") }
        let failed = session.flush()
        #expect(failed == .failed && !context.hasChanges)
        // Another save in the same context (a ToDo's) carries nothing of it.
        _ = try Todos.add("할 일", to: period, in: context)
        #expect(MemoText.decode(try #require(try Memos.note(id: note.id, in: ModelContext(container))).body) == AttributedString("처음"))
    }

    @Test func aMemoRoundTripsThroughATextViewsLetters() {
        var text = AttributedString("굵게 ")
        text[text.startIndex..<text.characters.index(text.startIndex, offsetBy: 2)][MemoAttributes.Bold.self] = true
        var row = AttributedString("가\t나")
        row[MemoAttributes.Table.self] = "t1"
        var heading = AttributedString("제목")
        heading[MemoAttributes.Paragraph.self] = .heading
        heading[MemoAttributes.Ink.self] = .blue
        var power = AttributedString("2")
        power[MemoAttributes.Math.self] = true
        power[MemoAttributes.Script.self] = .raised
        text += row + AttributedString("\n") + heading + AttributedString("\n") + power + AttributedString("\n")
        text += MemoChips.chip(id: UUID(), title: "칩", isDone: true)
        let shown = MemoNSText.make(text)
        // Display attributes laid over it are left out when read back.
        shown.addAttribute(.foregroundColor, value: "red", range: NSRange(location: 0, length: shown.length))
        #expect(MemoText.encode(MemoNSText.read(shown)) == MemoText.encode(text))
    }

    /// Review: letters an editor made from memo A, sent after memo B opened (a syllable was being
    /// composed meanwhile), are not taken as an edit of B.
    @Test func lettersFromAnOlderVersionAreNotAnEditOfTheMemoNowOpen() throws {
        let first = try #require(try Memos.saveFirst(AttributedString("A 메모"), for: period, in: context))
        let second = try Memos.create(in: period, in: context)
        _ = try Memos.save(AttributedString("B 메모"), note: second.id, in: context)
        let bodies = (first.body, second.body)
        var session = MemoSession(context: context)
        session.open(period, note: first.id)
        let shownA = session.version
        let switched = session.choose(second.id)
        #expect(switched && session.version != shownA)
        // The editor still holds A's letters and a syllable it has just committed.
        let stale = session.typed(AttributedString("A 메모한"), basedOn: shownA)
        #expect(stale == nil && String(session.text.characters) == "B 메모")
        session.flush()
        #expect(first.body == bodies.0 && second.body == bodies.1)
        // Made from the version now shown, it is an edit of B.
        let fresh = session.typed(AttributedString("B 메모 더"), basedOn: session.version)
        #expect(fresh == .kept)
    }

    /// A table's new row made by the 표 menu goes past the gate that judges typing, and is saved as made.
    @Test func theAppsOwnChangesGoPastTheLocks() throws {
        var row = AttributedString("가\t나")
        row[MemoAttributes.Table.self] = "t1"
        let note = try #require(try Memos.saveFirst(row, for: period, in: context))
        var session = MemoSession(context: context)
        session.open(period)
        var text = session.text
        #expect(MemoTableEditing.perform(.rowBelow, in: &text, selection: NSRange(location: 0, length: 0)) != nil)
        // As typing, the new row's letters would lose their table mark.
        var gate = MemoEditGate()
        gate.load(session.text)
        #expect(gate.edit(text) != .accepted(text))
        #expect(session.put(text) == .kept && session.text == text)
        session.flush()
        #expect(MemoText.decode(note.body) == text)
    }

    /// Review: a line made a ToDo is read after the save, which may join another device's words;
    /// the chip goes on the line as it is then, with that line's words.
    @Test func aLineIsMadeAToDoAfterTheSaveThatMayChangeIt() throws {
        let note = try #require(try Memos.saveFirst(AttributedString("견적서"), for: period, in: context))
        var session = MemoSession(context: context)
        session.open(period)
        _ = typing(&session) { (text: inout AttributedString) in text += AttributedString(" 보내기") }
        // Another device's words arrive in the store before the save.
        try #require(try Memos.note(id: note.id, in: context)).body = MemoText.encode(AttributedString("다른 기기"))
        try context.save()
        var titles: [String] = []
        let result = session.makeTodo(caret: 2) { title, _ in
            titles.append(title)
            return try? Todos.add(title, to: period, in: context).map { ($0.id, $0.title) }
        }
        guard case .made(let id) = result else { Issue.record("no ToDo: \(result)"); return }
        #expect(titles == ["견적서 보내기"])
        let chip = try #require(MemoChips.chips(in: session.text).first)
        #expect(chip.todo.id == id && String(session.text[chip.range].characters) == "□ 견적서 보내기")
        #expect(String(session.text.characters).contains("다른 기기"))
        // A locked line is refused before any ToDo is made.
        var table = MemoSession(context: context)
        var row = AttributedString("가\t나")
        row[MemoAttributes.Table.self] = "t1"
        _ = try Memos.saveFirst(row, for: Period(containing: cal.date(byAdding: .day, value: 2, to: period.start)!, scope: .day, calendar: cal), in: context)
        table.open(Period(containing: cal.date(byAdding: .day, value: 2, to: period.start)!, scope: .day, calendar: cal))
        let refused = table.makeTodo(caret: 0) { _, _ in Issue.record("ToDo made on a locked line"); return nil }
        #expect(refused == .locked)
    }
}
