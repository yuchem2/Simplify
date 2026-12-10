package dev.yoom.simplify.core

import dev.yoom.simplify.core.mobile.MemoEditGate
import dev.yoom.simplify.core.mobile.MemoSession
import dev.yoom.simplify.core.mobile.MemoSession.Change
import dev.yoom.simplify.core.mobile.MemoSession.Save
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.DiaryStore
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoChips
import dev.yoom.simplify.core.store.MemoTableEditing
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.MemoryDiaryStore
import dev.yoom.simplify.core.store.TextRange
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.core.sync.SyncMerge
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Port of MemoSessionTests.swift: the phone's open memo, the paths where words could be lost. SwiftData's
 * separate contexts are one [MemoryDiaryStore] here (a write "on another device" is a write to the same
 * store); skipped: aMemoRoundTripsThroughATextViewsLetters (MemoNSText is the app's Spannable mapping).
 */
class MemoSessionTest {
    private val cal = PeriodTest.calendar()
    private val store = MemoryDiaryStore()
    private val period = Period(PeriodTest.date(2026, 12, 7), PeriodScope.DAY, cal)
    private fun later(days: Int) = period.advanced(days)
    private fun t(s: String) = AttributedText(s)
    private class Refused : Exception()

    /** `표\n가\t나\n다\t라\n아래` with the two rows a table. */
    private fun tableMemo(): AttributedText {
        val text = t("표\n")
        for (row in listOf("가\t나", "다\t라")) text.append(AttributedText(row, MemoAttrs(table = "t1")) + t("\n"))
        return text + t("아래")
    }

    private fun body(id: UUID, store: DiaryStore = this.store) = Memos.note(id, store)!!.body

    private fun MemoSession.typing(change: (AttributedText) -> Unit): Change {
        change(text)
        return textChanged()
    }

    private fun lastAttributes(text: AttributedText) = text.attributesAt(text.length - 1)

    @Test fun openingAnotherMemoKeepsBothBodies() {
        val first = Memos.saveFirst(tableMemo(), period, store)!!
        val second = Memos.create(period, store)
        Memos.save(t("둘째"), second.id, store)
        val bodies = body(first.id) to body(second.id)
        val session = MemoSession(store)
        session.open(period, first.id)
        assertTrue(session.choose(second.id))
        assertEquals(Change.UNCHANGED, session.textChanged())
        assertEquals(Save.Nothing, session.flush())
        assertTrue(session.choose(first.id))
        assertEquals(Change.UNCHANGED, session.textChanged())
        session.flush()
        assertContentEquals(bodies.first, body(first.id))
        assertContentEquals(bodies.second, body(second.id))
    }

    @Test fun tableRowsRefuseDeletionSplittingAndPastingButTakeTyping() {
        val note = Memos.saveFirst(tableMemo(), period, store)!!
        val stored = note.body
        val session = MemoSession(store)
        session.open(period)
        fun row(text: AttributedText) = text.runs.first { it.attributes.table != null }.range
        assertEquals(Change.REFUSED, session.typing { val r = row(it); it.remove(TextRange(r.start, r.end + 1)) })
        assertEquals(Change.REFUSED, session.typing { it.insert(row(it).start + 1, t("\n")) })
        assertEquals(Change.REFUSED, session.typing { it.replace(row(it), t("붙임")) })
        assertEquals(Change.REFUSED, session.typing { it.replace(row(it), AttributedText("붙임", MemoAttrs(table = "t1"))) })
        assertEquals(Change.KEPT, session.typing { it.insert(row(it).start, t("x")) })
        assertEquals(Change.KEPT, session.typing { it.insert(row(it).start, t("\n")) })
        session.flush()
        fun rows(body: ByteArray?) = MemoText.decode(body).runs.count { it.attributes.table != null }
        assertEquals(rows(stored), rows(body(note.id)))
    }

    @Test fun aFailedSaveKeepsTheLettersAndTheMemoOpen() {
        val first = Memos.saveFirst(t("첫째"), period, store)!!
        val second = Memos.create(period, store)
        val session = MemoSession(store)
        session.open(period, first.id)
        val works = session.write
        session.write = { _, _, _, _ -> throw Refused() }
        assertEquals(Change.KEPT, session.typing { it.append(t(" 더")) })
        assertEquals(Save.Failed, session.flush())
        assertFalse(session.choose(second.id))
        assertFalse(session.open(later(1)))
        assertTrue(session.noteID == first.id && session.text.string == "첫째 더")
        session.write = works
        assertTrue(session.choose(second.id))
        assertEquals(t("첫째 더"), MemoText.decode(body(first.id)))
    }

    @Test fun tickingAChipKeepsLettersTypedAfterIt() {
        val todo = Todos.add("견적서 보내기", period, store = store)!!
        val note = Memos.saveFirst(MemoChips.chip(todo.id, todo.title, false), period, store)!!
        val session = MemoSession(store)
        session.open(period)
        assertEquals(Change.KEPT, session.typing { it.append(AttributedText(" 오늘 안에", lastAttributes(it))) })
        Todos.setDone(todo.id, true, store)
        session.refreshChips()
        session.flush()
        assertEquals("☑ 견적서 보내기 오늘 안에", session.text.string)
        assertEquals("☑ 견적서 보내기 오늘 안에", MemoText.decode(body(note.id)).string)
    }

    @Test fun aStoredBodyWithStrayChipLettersKeepsThemOnOpening() {
        val todo = Todos.add("견적서 보내기", period, store = store)!!
        val text = MemoChips.chip(todo.id, todo.title, false)
        text.append(AttributedText(" 오늘", lastAttributes(text)))
        Memos.saveFirst(text, period, store)
        val session = MemoSession(store)
        session.open(period)
        assertEquals("□ 견적서 보내기 오늘", session.text.string)
    }

    @Test fun aRenamedToDoKeepsItsChipOnOpeningAndSaving() {
        val todo = Todos.add("옛 제목", period, store = store)!!
        val note = Memos.saveFirst(MemoChips.chip(todo.id, todo.title, false), period, store)!!
        Thread.sleep(2)
        Todos.rename(todo.id, "새 제목", store)
        val session = MemoSession(store)
        session.open(period)
        assertTrue(MemoChips.chips(session.text).size == 1 && session.text.string == "□ 새 제목")
        assertEquals(Change.KEPT, session.typing { it.append(AttributedText(" 오늘", lastAttributes(it))) })
        Todos.rename(todo.id, "세 번째", store)
        session.flush()
        val stored = MemoText.decode(body(note.id))
        assertTrue(MemoChips.chips(stored).size == 1 && stored.string == "□ 새 제목 오늘")
        val redrawn = session.refreshChips()
        assertTrue(redrawn && MemoChips.chips(session.text).size == 1 && session.text.string == "□ 세 번째 오늘")
    }

    @Test fun aToDoRenamedToTheFrontOfItsTitleKeepsItsChip() {
        val todo = Todos.add("견적서 보내기 오늘", period, store = store)!!
        Memos.saveFirst(MemoChips.chip(todo.id, todo.title, false), period, store)
        Thread.sleep(2)
        Todos.rename(todo.id, "견적서 보내기", store)
        val session = MemoSession(store)
        session.open(period)
        assertTrue(MemoChips.chips(session.text).size == 1 && session.text.string == "□ 견적서 보내기")
    }

    @Test fun lettersWaitingToStartAMemoJoinOneThatArrived() {
        val session = MemoSession(store)
        session.open(period)
        val works = session.write
        session.write = { _, _, _, _ -> throw Refused() }
        session.typing { it.append(t("여기서")) }
        session.flush()
        Memos.saveFirst(t("다른 기기"), period, store)
        session.write = works
        assertEquals(Save.Saved(madeNote = false), session.reload())
        val notes = Memos.notes(period, store)
        val stored = MemoText.decode(notes.first().body).string
        assertTrue(notes.size == 1 && stored.contains("여기서") && stored.contains("다른 기기"))
    }

    @Test fun aSyncKeepsUnsavedLettersOnScreen() {
        val note = Memos.saveFirst(t("처음"), period, store)!!
        val session = MemoSession(store)
        session.open(period)
        val works = session.write
        session.write = { _, _, _, _ -> throw Refused() }
        assertEquals(Change.KEPT, session.typing { it.append(t(" 쓰는 중")) })
        Memos.save(t("다른 기기"), note.id, store)
        session.reload(notes = setOf(note.id))
        assertEquals("처음 쓰는 중", session.text.string)
        session.write = works
        session.flush()
        Memos.save(t("또 다른 기기"), note.id, store)
        session.reload(notes = setOf(note.id))
        assertEquals("또 다른 기기", session.text.string)
    }

    @Test fun afterAFailedSaveTheNextPeriodOpensAndTakesTheNewWords() {
        val tomorrow = later(1)
        val a = Memos.saveFirst(t("A"), period, store)!!
        val session = MemoSession(store)
        session.open(period)
        val works = session.write
        session.write = { _, _, _, _ -> throw Refused() }
        session.typing { it.append(t("1")) }
        assertFalse(session.open(tomorrow))
        assertEquals(period, session.period)
        session.write = works
        assertEquals(Save.Saved(madeNote = false), session.flush())
        assertTrue(session.open(tomorrow) && session.period == tomorrow && session.noteID == null)
        assertFalse(session.choose(a.id))
        assertNull(session.noteID)
        session.typing { it.append(t("B의 글")) }
        session.flush()
        val made = assertNotNull(session.noteID)
        assertEquals(tomorrow.key, Memos.note(made, store)!!.periodKey)
        assertTrue(session.create())
        assertEquals(tomorrow.key, Memos.note(session.noteID!!, store)!!.periodKey)
        assertEquals(t("A1"), MemoText.decode(body(a.id)))
    }

    @Test fun unsavedLettersAreJoinedOverASyncedChangeNotWrittenOverIt() {
        val note = Memos.saveFirst(t("처음"), period, store)!!
        val session = MemoSession(store)
        session.open(period)
        session.typing { it.append(t(" 여기서")) }
        Memos.save(t("다른 기기에서"), note.id, store)
        assertEquals(Save.Saved(madeNote = false), session.reload())
        val stored = MemoText.decode(body(note.id)).string
        assertTrue(stored.contains("처음 여기서") && stored.contains("다른 기기에서") && stored.contains(SyncMerge.DIVIDER))
        assertEquals(stored, session.text.string)
    }

    private val newer = """{"v":99,"runs":[{"t":"미래"}]}""".toByteArray()

    @Test fun aNewerFormatBodyIsNeverOverwritten() {
        val note = Memos.saveFirst(t("처음"), period, store)!!
        val session = MemoSession(store)
        session.open(period)
        session.typing { it.append(t(" 여기서")) }
        store.put(Memos.note(note.id, store)!!.copy(body = newer))
        assertEquals(Save.Diverged, session.reload())
        assertContentEquals(newer, body(note.id))
        assertEquals("처음 여기서", session.text.string)
        assertFalse(session.open(later(1)))
    }

    @Test fun aBlankNewMemoGoesWhenLeft() {
        val first = Memos.saveFirst(t("첫째"), period, store)!!
        val session = MemoSession(store)
        session.open(period)
        assertTrue(session.create())
        val blank = session.noteID!!
        assertNotEquals(first.id, blank)
        assertTrue(session.choose(first.id))
        assertNull(Memos.note(blank, store))
        assertEquals(1, Memos.notes(period, store).size)
    }

    @Test fun whileAnotherPeriodWaitsTheOldMemoTakesNoTyping() {
        val tomorrow = later(1)
        Memos.saveFirst(t("A"), period, store)
        val session = MemoSession(store)
        session.open(period)
        val works = session.write
        session.write = { _, _, _, _ -> throw Refused() }
        session.typing { it.append(t("1")) }
        assertFalse(session.open(tomorrow))
        assertTrue(session.waiting?.period == tomorrow && !session.canEdit)
        assertEquals(Change.BLOCKED, session.typing { it.append(t("2")) })
        assertEquals("A1", session.text.string)
        session.write = works
        session.flush()
        assertTrue(session.reopenWaiting() && session.period == tomorrow && session.waiting == null && session.canEdit)
    }

    @Test fun aDivergedMemoCanBeSavedAsANewMemoOrLetGo() {
        for (resolution in MemoSession.Resolution.entries) {
            val store = MemoryDiaryStore()
            val note = Memos.saveFirst(t("처음"), period, store)!!
            val session = MemoSession(store)
            session.open(period)
            session.typing { it.append(t(" 여기서")) }
            store.put(Memos.note(note.id, store)!!.copy(body = newer))
            assertEquals(Save.Diverged, session.reload())
            assertTrue(session.isDiverged && !session.canEdit)
            session.resolveDiverged(resolution)
            assertFalse(session.isDiverged)
            assertContentEquals(newer, body(note.id, store))
            val bodies = Memos.notes(period, store).map { MemoText.decode(it.body).string }
            if (resolution == MemoSession.Resolution.SAVE_AS_NEW_MEMO) {
                assertTrue(bodies.contains("처음 여기서") && session.noteID != note.id)
            } else {
                assertTrue(!bodies.contains("처음 여기서") && session.isUnreadable)
            }
        }
    }

    @Test fun aFailedSaveIsRolledBack() {
        val note = Memos.saveFirst(t("처음"), period, store)!!
        val session = MemoSession(store)
        session.open(period)
        // As a save that got as far as changing the memo before failing.
        session.write = { body, id, _, store ->
            store.put(store.note(id!!)!!.copy(body = MemoText.encode(body)))
            throw Refused()
        }
        session.typing { it.append(t(" 실패")) }
        assertEquals(Save.Failed, session.flush())
        Todos.add("할 일", period, store = store)
        assertEquals(t("처음"), MemoText.decode(body(note.id)))
    }

    @Test fun lettersFromAnOlderVersionAreNotAnEditOfTheMemoNowOpen() {
        val first = Memos.saveFirst(t("A 메모"), period, store)!!
        val second = Memos.create(period, store)
        Memos.save(t("B 메모"), second.id, store)
        val bodies = body(first.id) to body(second.id)
        val session = MemoSession(store)
        session.open(period, first.id)
        val shownA = session.version
        assertTrue(session.choose(second.id) && session.version != shownA)
        assertNull(session.typed(t("A 메모한"), shownA))
        assertEquals("B 메모", session.text.string)
        session.flush()
        assertContentEquals(bodies.first, body(first.id))
        assertContentEquals(bodies.second, body(second.id))
        assertEquals(Change.KEPT, session.typed(t("B 메모 더"), session.version))
    }

    @Test fun theAppsOwnChangesGoPastTheLocks() {
        val note = Memos.saveFirst(AttributedText("가\t나", MemoAttrs(table = "t1")), period, store)!!
        val session = MemoSession(store)
        session.open(period)
        val text = session.text.copy()
        assertNotNull(MemoTableEditing.perform(MemoTableEditing.Action.ROW_BELOW, text, TextRange(0, 0)))
        val gate = MemoEditGate()
        gate.load(session.text)
        assertNotEquals<MemoEditGate.Outcome>(MemoEditGate.Outcome.Accepted(text), gate.edit(text))
        assertTrue(session.put(text) == Change.KEPT && session.text == text)
        session.flush()
        assertEquals(text, MemoText.decode(body(note.id)))
    }

    @Test fun aLineIsMadeAToDoAfterTheSaveThatMayChangeIt() {
        val note = Memos.saveFirst(t("견적서"), period, store)!!
        val session = MemoSession(store)
        session.open(period)
        session.typing { it.append(t(" 보내기")) }
        store.put(Memos.note(note.id, store)!!.copy(body = MemoText.encode(t("다른 기기"))))
        val titles = mutableListOf<String>()
        val result = session.makeTodo(2) { title, _ ->
            titles += title
            Todos.add(title, period, store = store)?.let { it.id to it.title }
        }
        val id = (result as? MemoSession.TodoLine.Made)?.id ?: fail("no ToDo: $result")
        assertEquals(listOf("견적서 보내기"), titles)
        val chip = MemoChips.chips(session.text).first()
        assertTrue(chip.todo.id == id && session.text.substring(chip.range) == "□ 견적서 보내기")
        assertTrue(session.text.string.contains("다른 기기"))
        val table = MemoSession(store)
        Memos.saveFirst(AttributedText("가\t나", MemoAttrs(table = "t1")), later(2), store)
        table.open(later(2))
        assertEquals(MemoSession.TodoLine.Locked, table.makeTodo(0) { _, _ -> fail("ToDo made on a locked line") })
    }
}
