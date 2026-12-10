package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.CalendarStyle
import dev.yoom.simplify.core.calendar.CalendarStyles
import dev.yoom.simplify.core.calendar.swiftDate
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoChips
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.MemoryDiaryStore
import dev.yoom.simplify.core.store.SyncTombstone
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.core.store.swiftString
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.sync.SyncRecords
import dev.yoom.simplify.core.sync.DiarySync
import dev.yoom.simplify.core.sync.DriveSyncStore
import dev.yoom.simplify.core.sync.SettingValue
import dev.yoom.simplify.core.sync.SyncDeletion
import dev.yoom.simplify.core.sync.SyncFile
import dev.yoom.simplify.core.sync.SyncKind
import dev.yoom.simplify.core.sync.SyncLink
import dev.yoom.simplify.core.sync.SyncListing
import dev.yoom.simplify.core.sync.SyncMerge
import dev.yoom.simplify.core.sync.SyncNote
import dev.yoom.simplify.core.sync.SyncPart
import dev.yoom.simplify.core.sync.SyncSetting
import dev.yoom.simplify.core.sync.SyncSnapshot
import dev.yoom.simplify.core.sync.SyncStamp
import dev.yoom.simplify.core.sync.SyncStore
import dev.yoom.simplify.core.sync.SyncTodo
import dev.yoom.simplify.core.sync.SyncedSettings
import dev.yoom.simplify.core.widget.MemoryDefaults
import dev.yoom.simplify.core.widget.SharedSettings
import java.io.File
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Runs a suspending call that never really waits (the fakes here answer at once). */
internal fun <T> blocking(block: suspend () -> T): T {
    var result: Result<T>? = null
    block.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
    return result!!.getOrThrow()
}

/**
 * A sync store in memory, laid out as Google Drive's app folder (names are paths, docs/SYNC_FORMAT.md §1.1),
 * so listing goes through [DriveSyncStore]'s naming rules. One file per name.
 */
internal class MemorySyncStore : SyncStore {
    val files = mutableMapOf<String, Pair<ByteArray, Instant>>()
    private var clock = swiftDate(900_000_000.0)

    fun put(path: String, data: ByteArray) {
        clock = clock.plusSeconds(1)
        files[DriveSyncStore.ROOT + path] = data to clock
    }

    fun contents(path: String): String? = files[DriveSyncStore.ROOT + path]?.first?.toString(Charsets.UTF_8)

    private fun listed() = DriveSyncStore.byName(files.map { (name, file) -> DriveSyncStore.DriveFile(name, name, file.second.toString()) })

    override suspend fun list(except: String) = DriveSyncStore.listing(listed(), except)
    override suspend fun read(path: String) = files[DriveSyncStore.ROOT + path]?.first
    override suspend fun write(data: ByteArray, path: String) {
        val old = files[DriveSyncStore.ROOT + path]?.first
        if (old != null && SyncFile.decode(old) is SyncFile.Contents.UnknownFormat) throw DiarySync.NewerFormat()
        put(path, data)
    }
    override suspend fun remove(path: String) { files.remove(DriveSyncStore.ROOT + path) }
    override suspend fun attachments() = DriveSyncStore.attachments(files.keys)
    override suspend fun upload(ref: MemoAttachments.Ref, from: File) {
        files[DriveSyncStore.attachmentName(ref)] = from.readBytes() to clock
    }
    override suspend fun download(ref: MemoAttachments.Ref, to: File): Boolean {
        val data = files[DriveSyncStore.attachmentName(ref)]?.first ?: return false
        to.parentFile.mkdirs()
        to.writeBytes(data)
        return true
    }
    override suspend fun removeAttachment(id: String) { files.keys.removeAll { it.startsWith(DriveSyncStore.ATTACHMENTS + id + "/") } }
    override suspend fun mark(id: String) { files[DriveSyncStore.markName(id)] = ByteArray(0) to clock }
    override suspend fun unmark(id: String) { files.remove(DriveSyncStore.markName(id)) }
}

/** One device: its diary store and defaults, and the sync engine over [store]. */
internal class Device<S : SyncStore>(val store: S, id: String? = null) {
    val diary = MemoryDiaryStore()
    val defaults = MemoryDefaults().also { d -> id?.let { d[DiarySync.DEVICE_ID_KEY] = it } }
    val sync = DiarySync(store, diary, defaults)
}

/**
 * Port of DiarySyncTests.swift; the store and engine cases run over [MemoryDiaryStore] and [MemorySyncStore].
 * Skipped: versionTwoFileOpensAsVersionThree (SwiftData migration, Android has no older store).
 * aFileOfAnotherFormatIsNeitherReadNorWrittenOver and aDeviceWithAPartOnItsWayWaits keep their store-free
 * parts (the folder's own write refusal and iCloud's `.icloud` stand-ins are FolderSyncStore's, not ported).
 */
class DiarySyncTest {
    private val t0 = swiftDate(800_000_000.0)

    private fun at(seconds: Double): Instant = swiftDate(800_000_000.0 + seconds)

    private fun body(text: AttributedText): ByteArray = MemoText.encode(text)!!
    private fun body(text: String): ByteArray = body(AttributedText(text))

    /** The same id for a period's memo on every device, as after their first meeting. */
    private fun memoID(key: String): UUID =
        UUID.fromString("00000000-0000-0000-0000-" + "%012d".format(key.filter(Char::isDigit).toLong() % 1_000_000_000_000))

    private fun note(text: String, at: Double, id: UUID? = null, key: String = "2026-11-03", from: List<String> = emptyList(),
                     title: String = "") =
        SyncNote(id ?: memoID(key), "day", key, body(text), at(at), from.map { SyncMerge.digest(body(it)) }, title)

    private fun todo(id: UUID, title: String, done: Boolean = false, at: Double) =
        SyncTodo(id, title, done, "day", "2026-11-03", 1.0, null, null, t0, at(at))

    private fun text(note: SyncNote?): String = MemoText.decode(note?.body).string

    private fun merge(local: SyncSnapshot, remote: SyncSnapshot, a: String = "A", b: String = "B",
                      taken: Map<String, String> = emptyMap(), now: Double = 1000.0) =
        SyncMerge.merge(local, a, remote, b, taken, at(now))

    // Records

    @Test fun changesMadeApartBothArrive() {
        val one = UUID.randomUUID()
        val two = UUID.randomUUID()
        val start = listOf(todo(one, "견적서", at = 0.0), todo(two, "회의록", at = 0.0))
        val a = SyncSnapshot(todos = listOf(todo(one, "견적서 보내기", at = 10.0), start[1]))
        val b = SyncSnapshot(todos = listOf(start[0], todo(two, "회의록", done = true, at = 20.0), todo(UUID.randomUUID(), "새 할 일", at = 30.0)))
        val fromA = merge(a, b)
        assertEquals(fromA, merge(b, a, "B", "A"), "both devices reach the same records")
        val byID = fromA.todos.associateBy { it.id }
        assertEquals("견적서 보내기", byID[one]?.title)
        assertEquals(true, byID[two]?.isDone)
        assertEquals(3, fromA.todos.size)
    }

    @Test fun deepListsArriveAsWritten() {
        val deep = "• 하나\n\t• 둘\n\t\t• 셋\n\t\t\t• 넷\n\t\t\t\t\t1. 여섯"
        val result = merge(SyncSnapshot(notes = listOf(note("• 하나", 0.0))), SyncSnapshot(notes = listOf(note(deep, 10.0, from = listOf("• 하나")))))
        assertEquals(deep, text(result.notes.first()))
    }

    @Test fun aDeletionAndAnEditMeetByTime() {
        val id = UUID.randomUUID()
        val gone = SyncSnapshot(deletions = listOf(SyncDeletion(SyncKind.TODO, id.toString().uppercase(), at(20.0))))
        // Edited before it was deleted elsewhere: it goes.
        assertTrue(merge(SyncSnapshot(todos = listOf(todo(id, "고침", at = 10.0))), gone).todos.isEmpty())
        // Edited after: it stays, and the tombstone travels on.
        val kept = merge(SyncSnapshot(todos = listOf(todo(id, "고침", at = 30.0))), gone)
        assertEquals(listOf("고침"), kept.todos.map { it.title })
        assertEquals(1, kept.deletions.size)
        // A memo deleted on one device is deleted on the other unless written again after.
        val memoGone = SyncSnapshot(deletions = listOf(SyncDeletion(SyncKind.NOTE, "day|2026-11-03", at(20.0))))
        assertTrue(merge(SyncSnapshot(notes = listOf(note("오늘", 10.0))), memoGone).notes.isEmpty())
        assertEquals(1, merge(SyncSnapshot(notes = listOf(note("다시 씀", 30.0))), memoGone).notes.size)
        // Since format 2 a memo's tombstone names its id: the period's other memo stays.
        val two = SyncSnapshot(notes = listOf(note("하나", 10.0), note("둘", 10.0, id = UUID.randomUUID())))
        val oneGone = SyncSnapshot(deletions = listOf(SyncDeletion(SyncKind.NOTE, memoID("2026-11-03").toString().uppercase(), at(20.0))))
        assertEquals(listOf("둘"), merge(two, oneGone).notes.map(::text))
    }

    @Test fun equalTimesGoTheSameWayOnBothDevices() {
        val id = UUID.randomUUID()
        val a = SyncSnapshot(todos = listOf(todo(id, "가", at = 10.0)), settings = mapOf("firstWeekday" to SyncSetting(SettingValue.Int(1), at(5.0))))
        val b = SyncSnapshot(todos = listOf(todo(id, "나", at = 10.0)), settings = mapOf("firstWeekday" to SyncSetting(SettingValue.Int(2), at(5.0))))
        val fromA = merge(a, b)
        val fromB = merge(b, a, "B", "A")
        assertEquals(fromA.todos, fromB.todos)
        assertEquals(fromA.settings, fromB.settings)
        // The device whose id sorts later wins.
        assertEquals("나", fromA.todos.first().title)
    }

    // Memos

    @Test fun aMemoWrittenOnBothDevicesKeepsBothTexts() {
        val bold = AttributedText("굵은 글", MemoAttrs(bold = true))
        val chip = MemoChips.chip(UUID.randomUUID(), "견적서", false)
        val mine = SyncSnapshot(notes = listOf(SyncNote(memoID("2026-11-03"), "day", "2026-11-03", body(bold + AttributedText("\n") + chip),
            at(10.0), listOf(SyncMerge.digest(body("처음"))))))
        val theirs = SyncSnapshot(notes = listOf(note("저쪽에서 고침", 20.0, from = listOf("처음"))))

        val result = merge(mine, theirs)
        val joined = MemoText.decode(result.notes.first().body)
        // The later text first, then the line, then the earlier text with its bold and its chip.
        assertEquals("저쪽에서 고침\n\n${SyncMerge.DIVIDER}\n굵은 글\n□ 견적서", joined.string)
        assertTrue(joined.runs.any { it.attributes.bold })
        assertEquals(1, MemoChips.chips(joined).size)
        assertTrue(result.notes.first().updatedAt > at(20.0))

        // The other device, still on its own text, takes the joined memo without adding again.
        val back = merge(theirs, result, "B", "A")
        assertEquals(text(result.notes.first()), text(back.notes.first()))
        // And more rounds change nothing.
        var a = result
        var b = back
        repeat(3) {
            a = merge(a, b)
            b = merge(b, a, "B", "A")
        }
        assertEquals(text(result.notes.first()), text(a.notes.first()))
        assertEquals(text(result.notes.first()), text(b.notes.first()))
    }

    @Test fun bothDevicesJoiningAtOnceReachTheSameText() {
        val a = SyncSnapshot(notes = listOf(note("이쪽", 10.0, from = listOf("처음"))))
        val b = SyncSnapshot(notes = listOf(note("저쪽", 20.0, from = listOf("처음"))))
        val onA = merge(a, b, now = 100.0)
        val onB = merge(b, a, "B", "A", now = 200.0)
        assertEquals(text(onA.notes.first()), text(onB.notes.first()))
        // Their files then meet: same words, nothing added.
        assertEquals("저쪽\n\n${SyncMerge.DIVIDER}\n이쪽", text(merge(onA, onB).notes.first()))
    }

    @Test fun aTextThatGrewOutOfTheOtherReplacesIt() {
        val unchanged = SyncSnapshot(notes = listOf(note("처음", 0.0, from = listOf("처음"))))
        val edited = SyncSnapshot(notes = listOf(note("처음에서 지운 줄", 20.0, from = listOf("처음"))))
        assertEquals("처음에서 지운 줄", text(merge(unchanged, edited).notes.first()))
        assertEquals("처음에서 지운 줄", text(merge(edited, unchanged, "B", "A").notes.first()))
        // The same words on both sides are not added under each other.
        assertEquals("같은 글", text(merge(SyncSnapshot(notes = listOf(note("같은 글", 10.0))), SyncSnapshot(notes = listOf(note("같은 글", 20.0)))).notes.first()))
        // A short text found inside a longer one is still its own writing.
        val short = merge(SyncSnapshot(notes = listOf(note("ok", 10.0))), SyncSnapshot(notes = listOf(note("book list", 20.0))))
        assertEquals("book list\n\n${SyncMerge.DIVIDER}\nok", text(short.notes.first()))
    }

    @Test fun aTextPutBackTheWayItWasStillSettles() {
        // X wrote A, then B (which Y took), then put A back. Each has passed through the other's text.
        val onX = SyncSnapshot(notes = listOf(note("abc", 30.0, from = listOf("abc", "abcd"))))
        val onY = SyncSnapshot(notes = listOf(note("abcd", 20.0, from = listOf("abc", "abcd"))))
        assertEquals("abc", text(merge(onX, onY).notes.first()))
        assertEquals("abc", text(merge(onY, onX, "B", "A").notes.first()))
    }

    @Test fun aMemoDeletedAndWrittenAgainDoesNotBringTheOldTextBack() {
        val gone = SyncDeletion(SyncKind.NOTE, "day|2026-11-03", at(20.0))
        val mine = SyncSnapshot(notes = listOf(note("새 글", 30.0)), deletions = listOf(gone))
        // A device switched off since still has the text from before the deletion.
        assertEquals("새 글", text(merge(mine, SyncSnapshot(notes = listOf(note("지운 글", 10.0)))).notes.first()))
    }

    @Test fun anOldFileAlreadyTakenInBringsNothingNew() {
        // Far more edits than the history keeps, made after the old text was taken in.
        val old = note("오래된 글", 10.0)
        val mine = SyncSnapshot(notes = listOf(note("오늘의 글", 500.0, from = (0 until 100).map { "고친 글 $it" })))
        val theirs = SyncSnapshot(notes = listOf(old))
        assertEquals("오늘의 글", text(merge(mine, theirs, taken = mapOf(old.key to SyncMerge.digest(old.body))).notes.first()))
        // Without having taken it in, it is written apart and kept under the line.
        assertEquals("오늘의 글\n\n${SyncMerge.DIVIDER}\n오래된 글", text(merge(mine, theirs).notes.first()))
    }

    @Test fun threeDevicesWritingAtOnceSettleOnOneText() {
        val a = SyncSnapshot(notes = listOf(note("사과", 10.0)))
        val b = SyncSnapshot(notes = listOf(note("포도", 20.0)))
        val c = SyncSnapshot(notes = listOf(note("귤", 30.0)))
        // Each joins the other two in its own order.
        var onA = merge(merge(a, b, "A", "B", now = 100.0), c, "A", "C", now = 100.0)
        var onB = merge(merge(b, a, "B", "A", now = 200.0), c, "B", "C", now = 200.0)
        var onC = merge(merge(c, b, "C", "B", now = 300.0), a, "C", "A", now = 300.0)
        repeat(2) {
            onA = merge(merge(onA, onB, "A", "B"), onC, "A", "C")
            onB = merge(merge(onB, onA, "B", "A"), onC, "B", "C")
            onC = merge(merge(onC, onA, "C", "A"), onB, "C", "B")
        }
        val texts = listOf(onA, onB, onC).map { text(it.notes.first()) }.toSet()
        assertEquals(1, texts.size)
        // Each text once.
        for (word in listOf("사과", "포도", "귤")) assertEquals(2, texts.first().split(word).size)
    }

    @Test fun meetingForTheFirstTimeKeepsEverything() {
        // Each device wrote a memo of the same day before they met: two memos of that day.
        val mine = SyncSnapshot(notes = listOf(note("이 Mac", 10.0, id = UUID.randomUUID()), note("이 Mac만", 10.0, key = "2026-11-04")),
            todos = listOf(todo(UUID.randomUUID(), "이 Mac 할 일", at = 10.0)))
        val theirs = SyncSnapshot(notes = listOf(note("저 Mac", 20.0, id = UUID.randomUUID()), note("저 Mac만", 20.0, key = "2026-11-05")),
            todos = listOf(todo(UUID.randomUUID(), "저 Mac 할 일", at = 20.0)))
        val result = merge(mine, theirs)
        assertEquals(2, result.todos.size)
        val byKey = result.notes.groupBy { it.periodKey }.mapValues { (_, notes) -> notes.map(::text).toSet() }
        assertEquals(mapOf("2026-11-03" to setOf("이 Mac", "저 Mac"), "2026-11-04" to setOf("이 Mac만"), "2026-11-05" to setOf("저 Mac만")), byKey)
        // Either coming back changes nothing.
        assertEquals(result.withoutHistory.notes, merge(result, theirs).withoutHistory.notes)
        assertEquals(result.withoutHistory.notes, merge(result, mine).withoutHistory.notes)
    }

    @Test fun aClockBehindDoesNotLoseAnEdit() {
        // B's text arrived; this device's clock is behind, so its next edit carries an earlier time.
        val theirs = note("저쪽 글", 100.0, from = listOf("옛 글"))
        val edited = SyncSnapshot(notes = listOf(note("저쪽 글에 덧붙임", 50.0, from = listOf("옛 글", "저쪽 글"))))
        assertEquals("저쪽 글에 덧붙임", text(merge(edited, SyncSnapshot(notes = listOf(theirs))).notes.first()))
        // A device still holding an older text does not bring it back, whatever its time.
        assertEquals("저쪽 글", text(merge(SyncSnapshot(notes = listOf(theirs)), SyncSnapshot(notes = listOf(note("옛 글", 500.0)))).notes.first()))
        // Changes made here are always stamped after what they change.
        assertTrue(SyncStamp.after(at(100.0), now = at(50.0)) > at(100.0))
        assertEquals(at(50.0), SyncStamp.after(at(10.0), now = at(50.0)))
    }

    @Test fun twoMemosOfOnePeriodSurviveAMerge() {
        // A made a second memo of the day and named it; B wrote on in the first.
        val second = UUID.randomUUID()
        val made = todo(UUID.randomUUID(), "회의록에서 만든 할 일", at = 30.0).copy(sourceNoteID = second)
        val onA = SyncSnapshot(notes = listOf(note("처음", 10.0), note("안건", 30.0, id = second, title = "회의록")), todos = listOf(made))
        val onB = SyncSnapshot(notes = listOf(note("처음 고침", 20.0, from = listOf("처음"))))
        val fromA = merge(onA, onB)
        assertEquals(fromA.withoutHistory, merge(onB, onA, "B", "A").withoutHistory)
        assertEquals(setOf("처음 고침", "안건"), fromA.notes.map(::text).toSet())
        assertEquals("회의록", fromA.notes.first { it.id == second }.title)
        // The ToDo keeps pointing at the memo it was made from.
        assertEquals(second, fromA.todos.first().sourceNoteID)
    }

    @Test fun aNameGoesByTimeAndTheTextByItsHistory() {
        // B renamed the memo later; A wrote on in it, from the text B has.
        val onA = SyncSnapshot(notes = listOf(note("처음\n덧붙임", 20.0, from = listOf("처음"), title = "새 메모")))
        val onB = SyncSnapshot(notes = listOf(note("처음", 30.0, title = "회의록")))
        val result = merge(onA, onB)
        assertEquals("처음\n덧붙임", text(result.notes.first()))
        assertEquals("회의록", result.notes.first().title)
        // The name's time comes with it, so merging again keeps it.
        assertEquals(at(30.0), result.notes.first().updatedAt)
        assertEquals("회의록", merge(result, onA).notes.first().title)
        assertEquals(merge(onB, onA, "B", "A").withoutHistory, result.withoutHistory)
    }

    @Test fun aFormatOneFileIsTakenInMemoByMemo() {
        // An older version's file: no title or creation time, memos matched by period then.
        val id = memoID("2026-11-03")
        val old = """{"format":1,"device":"B","data":{"notes":[{"id":"${id.toString().uppercase()}","scope":"day","periodKey":"2026-11-03","body":"${Base64.getEncoder().encodeToString(body("저쪽 글"))}","updatedAt":800000040,"history":["${SyncMerge.digest(body("처음"))}"]}],"todos":[],"links":[],"deletions":[{"kind":"note","key":"day|2026-11-04","deletedAt":800000050}],"settings":{}}}"""
        val file = (SyncFile.decode(old.toByteArray()) as SyncFile.Contents.File).file
        assertEquals("", file.data.notes.first().title)
        assertEquals(SyncNote.UNKNOWN_CREATION, file.data.notes.first().createdAt)
        // Here: that memo, renamed after B last wrote, a second one of the day, and the 4th's memo from before its
        // deletion there (an older version names the period).
        val mine = SyncSnapshot(notes = listOf(note("처음", 45.0, title = "회의록"), note("둘째", 60.0, id = UUID.randomUUID()),
            note("4일 메모", 30.0, key = "2026-11-04"), note("4일에 새로", 60.0, id = UUID.randomUUID(), key = "2026-11-04"),
            note("4일 회의록", 30.0, id = UUID.randomUUID(), key = "2026-11-04", title = "회의록")))
        val result = merge(mine, file.data, b = "B")
        val texts = result.notes.groupBy { it.periodKey }.mapValues { (_, notes) -> notes.map(::text).toSet() }
        // The older version's deletion takes the 4th's memo it knew, not one named here since.
        assertEquals(mapOf("2026-11-03" to setOf("저쪽 글", "둘째"), "2026-11-04" to setOf("4일에 새로", "4일 회의록")), texts)
        // Its text grew out of this one; the name it has here is newer than its file.
        assertEquals("회의록", result.notes.first { it.id == id }.title)
        // Written back in the current format.
        assertTrue(SyncFile("A", result).encoded().toString(Charsets.UTF_8).contains("\"format\":3"))
    }

    // Settings

    @Test fun settingsAndCalendarColoursMergeOneByOne() {
        val defaults = MemoryDefaults()
        // Chosen before times were kept: beats a device that never chose.
        defaults[SharedSettings.SHOWS_PATTERNS] = true
        CalendarStyles.set(CalendarStyle(palette = Palette.TEAL), "google:me|work", defaults = defaults)
        val mine = SyncedSettings.snapshot(defaults)
        assertEquals(SyncedSettings.CHOSEN_LONG_AGO, mine[SharedSettings.SHOWS_PATTERNS]?.changedAt)
        assertEquals(SyncSetting(null, SyncedSettings.NEVER_CHOSEN), mine[SharedSettings.FIRST_WEEKDAY])

        val other = MemoryDefaults()
        SyncedSettings.set(SettingValue.Int(2), SharedSettings.FIRST_WEEKDAY, other, at(10.0))
        CalendarStyles.set(CalendarStyle(hex = "#123456"), "google:me|home", defaults = other)
        val theirs = SyncedSettings.snapshot(other)
        assertNull(theirs[SharedSettings.SHOWS_PATTERNS]?.value)

        val merged = merge(SyncSnapshot(settings = mine), SyncSnapshot(settings = theirs)).settings
        assertEquals(setOf(SharedSettings.SHOWS_PATTERNS, "calendarStyles|google:me|work"), SyncedSettings.apply(merged, other))
        assertTrue(SharedSettings.showsPatterns(other))
        assertEquals(2, SharedSettings.firstWeekday(other))
        assertEquals(mapOf("google:me|work" to CalendarStyle(palette = Palette.TEAL), "google:me|home" to CalendarStyle(hex = "#123456")),
            CalendarStyles.all(other))

        // A calendar set back to 자동 later wins over the colour picked before.
        CalendarStyles.set(CalendarStyle(), "google:me|work", defaults = other)
        val cleared = merge(SyncSnapshot(settings = SyncedSettings.snapshot(defaults)), SyncSnapshot(settings = SyncedSettings.snapshot(other))).settings
        SyncedSettings.apply(cleared, defaults)
        assertNull(CalendarStyles.all(defaults)["google:me|work"])
        assertEquals(2, SharedSettings.firstWeekday(defaults))
    }

    @Test fun choosingTheSameValueAgainIsNotAChange() {
        val defaults = MemoryDefaults()
        SyncedSettings.set(SettingValue.Bool(false), SharedSettings.SHOWS_CELL_TIMES, defaults, at(10.0))
        SyncedSettings.set(SettingValue.Bool(false), SharedSettings.SHOWS_CELL_TIMES, defaults, at(20.0))
        assertEquals(at(10.0), SyncedSettings.snapshot(defaults)[SharedSettings.SHOWS_CELL_TIMES]?.changedAt)
        // This device's own choices are never written out.
        SyncedSettings.set(SettingValue.Bool(true), SharedSettings.MIRRORS_TO_NOTES, defaults)
        assertNull(SyncedSettings.snapshot(defaults)[SharedSettings.MIRRORS_TO_NOTES])
    }

    // Files

    @Test fun aFileOfAnotherFormatIsNeitherReadNorWrittenOver() {
        val file = SyncFile("A", SyncSnapshot(todos = listOf(todo(UUID.randomUUID(), "할 일", at = 1.0))))
        val data = file.encoded()
        assertEquals(SyncFile.Contents.File(file), SyncFile.decode(data))
        val newer = """{"format":4,"device":"A","everything":"else"}""".toByteArray()
        assertEquals(SyncFile.Contents.UnknownFormat(4), SyncFile.decode(newer))
        assertEquals(SyncFile.Contents.Unreadable, SyncFile.decode("아님".toByteArray()))

        val store = MemorySyncStore()
        store.put("A.json", newer)
        assertFailsWith<DiarySync.NewerFormat> { blocking { store.write(data, "A.json") } }
        store.put("B.json", newer)
        assertEquals(emptyList(), blocking { DiarySync.readOthers(store, "C", null) }?.files)
    }

    @Test fun onlyTheChangedPartIsWrittenAgain() {
        val a = Device(MemorySyncStore())
        Memos.save(AttributedText("메모"), day(3), a.diary)
        val item = Todos.add("할 일", day(3), store = a.diary)!!
        blocking { a.sync.push() }
        // Gone from the store, so a write would bring it back.
        val own = a.sync.deviceID
        a.store.files.remove(DriveSyncStore.ROOT + "$own/${SyncPart.NOTES.fileName}")
        a.store.files.remove(DriveSyncStore.ROOT + "$own/${SyncPart.SETTINGS.fileName}")
        val before = a.store.contents("$own/${SyncPart.TODOS.fileName}")

        Todos.setDone(item.id, true, a.diary)
        blocking { a.sync.push() }
        assertTrue(a.store.contents("$own/${SyncPart.TODOS.fileName}") != before)
        assertNull(a.store.contents("$own/${SyncPart.NOTES.fileName}"))
        assertNull(a.store.contents("$own/${SyncPart.SETTINGS.fileName}"))
    }

    /** Kotlin only: what goes out, part by part, and each memo's text joining its history. */
    @Test fun filesToWriteHoldOnlyTheChangedParts() {
        val item = todo(UUID.randomUUID(), "할 일", at = 1.0)
        val records = SyncSnapshot(notes = listOf(note("메모", 1.0)), todos = listOf(item))
        val first = DiarySync.filesToWrite(records, "A", emptyMap())!!
        assertEquals(SyncPart.entries.toSet(), first.parts.keys)
        assertNull(DiarySync.filesToWrite(records, "A", first.parts))
        val ticked = records.copy(todos = listOf(item.copy(isDone = true, updatedAt = at(2.0))))
        assertEquals(setOf(SyncPart.TODOS), DiarySync.filesToWrite(ticked, "A", first.parts)!!.parts.keys)
        assertEquals(listOf(SyncMerge.digest(body("메모"))), first.history.values.single())
    }

    @Test fun aFormatTwoFileIsTakenInAndReplaced() {
        val store = MemorySyncStore()
        val own = UUID.randomUUID().toString().uppercase()
        val other = UUID.randomUUID().toString().uppercase()
        // Another device still on format 2, and this device's own file from before.
        val old = SyncFile(other, SyncSnapshot(todos = listOf(todo(UUID.randomUUID(), "옛 기기의 할 일", at = 1.0))))
        store.put("$other.json", old.encoded())
        store.put("$own.json", SyncFile(own, SyncSnapshot()).encoded())
        val a = Device(store, own)
        blocking { a.sync.sync() }
        assertEquals(listOf("옛 기기의 할 일"), Todos.entries(day(3), a.diary).map { it.title })
        assertNull(store.contents("$own.json"))
        assertNotNull(store.contents("$other.json"))

        // Once that device has a folder, its old file is no longer read.
        val renamed = SyncFile(other, SyncSnapshot(todos = listOf(todo(old.data.todos[0].id, "새 이름", at = 2.0))))
        for (part in SyncPart.entries) store.put("$other/${part.fileName}", SyncFile(other, part.slice(renamed.data)).encoded())
        val again = blocking { DiarySync.readOthers(store, own, null) }!!
        assertEquals(listOf(renamed.data.todos), again.files.map { it.data.todos })
        assertEquals(SyncPart.entries.map { "$other/${it.fileName}" }.sorted(), again.fingerprint.keys.sorted())
        // An unchanged store is not read again.
        assertNull(blocking { DiarySync.readOthers(store, own, again.fingerprint) })
    }

    @Test fun aDeviceWithAPartOnItsWayWaits() {
        val store = MemorySyncStore()
        val other = UUID.randomUUID().toString().uppercase()
        val data = SyncSnapshot(todos = listOf(todo(UUID.randomUUID(), "할 일", at = 1.0)))
        store.put("$other/todos.json", SyncFile(other, data).encoded())
        store.put("$other/settings.json", SyncFile(other, SyncSnapshot()).encoded())
        // Not here yet.
        assertEquals(emptyList(), blocking { DiarySync.readOthers(store, "C", null) }?.files)
        store.put("$other/notes.json", SyncFile(other, SyncSnapshot()).encoded())
        // The attachments and other names are no device.
        store.put("Attachments/${UUID.randomUUID().toString().uppercase()}/a.pdf", "a".toByteArray())
        store.put("메모/x.json", "{}".toByteArray())
        assertEquals(listOf(SyncFile(other, data)), blocking { DiarySync.readOthers(store, "C", null) }?.files)
        // A part copied under another device's name is not taken in, nor the rest of that device.
        store.put("$other/notes.json", SyncFile("C", SyncSnapshot()).encoded())
        assertEquals(emptyList(), blocking { DiarySync.readOthers(store, "C", null) }?.files)
    }

    @Test fun aListingWaitsForEveryPart() {
        val here = dev.yoom.simplify.core.sync.SyncPresence.Here(t0)
        val listing = SyncListing(
            folders = mapOf("X" to mapOf(SyncPart.NOTES to here, SyncPart.TODOS to here),
                "Y" to SyncPart.entries.associateWith { here }),
            oldFiles = mapOf("Z" to here, "W" to dev.yoom.simplify.core.sync.SyncPresence.Coming),
        )
        val (fingerprint, readable) = DiarySync.toRead(listing)
        assertEquals(setOf("Y", "Z"), readable.keys)
        assertEquals(6, fingerprint.size)
    }

    @Test fun aLinkToADeletedTodoGoesWithIt() {
        val todoID = UUID.randomUUID()
        val link = SyncLink(UUID.randomUUID(), todoID, "day", "2026-11-04", 1.0, t0, at(30.0))
        val deleted = SyncSnapshot(deletions = listOf(SyncDeletion(SyncKind.TODO, todoID.toString().uppercase(), at(20.0))))
        assertTrue(merge(SyncSnapshot(todos = listOf(todo(todoID, "할 일", at = 10.0)), links = listOf(link)), deleted).links.isEmpty())
        // A link to a ToDo that is simply not here yet stays.
        assertEquals(listOf(link), merge(SyncSnapshot(links = listOf(link)), SyncSnapshot()).links)
    }

    // The store

    private val cal = PeriodTest.calendar()

    private fun day(d: Int) = Period(PeriodTest.date(2026, 11, d), PeriodScope.DAY, cal)

    @Test fun storeChangesLeaveTimesAndTombstones() {
        val store = MemoryDiaryStore()
        val item = Todos.add("견적서", day(3), store = store)!!
        Todos.setDone(item.id, true, store)
        assertTrue(store.todo(item.id)!!.updatedAt > item.updatedAt)
        assertTrue(Todos.link(item.id, day(4), store))
        val link = Todos.entries(day(4), store).first()
        Todos.remove(link, store)
        Todos.delete(item.id, store)
        val buried = store.tombstones().map { "${it.kindRaw}|${it.key}" }.sorted()
        assertEquals(listOf("link|${link.linkID!!.swiftString}", "todo|${item.id.swiftString}"), buried)

        Memos.save(AttributedText("오늘"), day(3), store)
        val memo = Memos.note(day(3), store)!!
        Memos.save(AttributedText(" "), day(3), store)
        assertTrue(store.tombstones().any { it.kindRaw == "note" && it.key == memo.id.swiftString })
    }

    @Test fun aMergedSnapshotGoesIntoTheStoreAndBackOut() {
        val store = MemoryDiaryStore()
        val defaults = MemoryDefaults()
        Memos.save(AttributedText("지울 메모"), day(5), store)
        val goneMemo = Memos.note(day(5), store)!!.id
        val kept = Todos.add("남을 할 일", day(3), store = store)!!
        val gone = Todos.add("지울 할 일", day(3), store = store)!!

        val read = SyncRecords.read(store, defaults)
        val arrived = note("새 메모", 10.0, key = day(3).key, title = "회의록")
        val todos = read.todos.filter { it.id != gone.id }
        val snapshot = read.copy(notes = listOf(arrived), todos = listOf(todos[0].copy(title = "이름 바뀐 할 일")) + todos.drop(1),
            settings = read.settings + (SharedSettings.FIRST_WEEKDAY to SyncSetting(SettingValue.Int(2), at(5.0))))
        val applied = SyncRecords.apply(snapshot, store, defaults)
        assertEquals(setOf(arrived.id, goneMemo), applied.notes)
        assertEquals(setOf("day|${day(3).key}", "day|${day(5).key}"), applied.periods)
        assertEquals("회의록", Memos.note(day(3), store)?.title)
        assertTrue(applied.todosChanged)
        assertEquals(setOf(SharedSettings.FIRST_WEEKDAY), applied.settings)
        assertEquals("새 메모", Memos.text(day(3), store).string)
        assertNull(Memos.note(day(5), store))
        assertEquals(listOf("이름 바뀐 할 일"), Todos.entries(day(3), store).map { it.title })
        assertNotNull(Todos.item(kept.id, store))
        // Reading it back gives what went in; applying again changes nothing.
        assertEquals(snapshot.sorted, SyncRecords.read(store, defaults))
        assertTrue(SyncRecords.apply(snapshot, store, defaults).isEmpty)
    }

    @Test fun aMemoWrittenAgainOutlivesItsDeletion() {
        val store = MemoryDiaryStore()
        // Deleted with a time ahead of this device's clock (the memo came from a faster one).
        val ahead = Instant.now().plusSeconds(3600)
        store.put(SyncTombstone("note", "day|${day(3).key}", ahead))
        Memos.save(AttributedText("다시 씀"), day(3), store)
        assertTrue(Memos.note(day(3), store)!!.updatedAt > ahead)
    }

    // Two devices, one store

    private fun text(device: Device<*>, d: Int = 3): String = Memos.text(day(d), device.diary).string

    @Test fun twoDevicesTradeThroughOneStore() {
        val store = MemorySyncStore()
        val a = Device(store)
        val b = Device(store)
        assertTrue(a.sync.deviceID != b.sync.deviceID)

        // A writes a memo and a ToDo, and picks Monday.
        Memos.save(AttributedText("A에서 쓴 메모"), day(3), a.diary, at(1.0))
        val item = Todos.add("A의 할 일", day(3), store = a.diary)!!
        SyncedSettings.set(SettingValue.Int(2), SharedSettings.FIRST_WEEKDAY, a.defaults)
        blocking { a.sync.sync(at(2.0)) }
        assertTrue(SyncPart.entries.all { store.contents("${a.sync.deviceID}/${it.fileName}") != null })

        val applied = blocking { b.sync.sync(at(3.0)) }!!
        assertEquals(setOf(Memos.note(day(3), a.diary)!!.id), applied.notes)
        assertEquals("A에서 쓴 메모", text(b))
        assertEquals(listOf("A의 할 일"), Todos.entries(day(3), b.diary).map { it.title })
        assertEquals(2, SharedSettings.firstWeekday(b.defaults))

        // B ticks it and deletes the memo; A takes both in.
        Todos.setDone(item.id, true, b.diary)
        Memos.save(AttributedText(), day(3), b.diary, at(4.0))
        blocking { b.sync.sync(at(5.0)) }
        blocking { a.sync.sync(at(6.0)) }
        assertEquals(true, Todos.item(item.id, a.diary)?.isDone)
        assertNull(Memos.note(day(3), a.diary))

        // An unchanged store is not read again, and a pass put off takes nothing in.
        assertEquals(SyncRecords.Applied(), blocking { a.sync.sync(at(6.5)) })
        assertNull(blocking { b.sync.sync(at(6.5), force = true, prepare = { false }) })

        // Kotlin only: both edit one memo apart; each keeps both texts, the same on both devices, and it settles.
        Memos.save(AttributedText("처음"), day(4), a.diary, at(7.0))
        blocking { a.sync.sync(at(8.0)) }
        blocking { b.sync.sync(at(9.0)) }
        Memos.save(AttributedText("처음 A가 고침"), day(4), a.diary, at(10.0))
        Memos.save(AttributedText("처음 B가 고침"), day(4), b.diary, at(11.0))
        blocking { a.sync.sync(at(12.0)) }
        blocking { b.sync.sync(at(13.0)) }
        blocking { a.sync.sync(at(14.0)) }
        val joined = "처음 B가 고침\n\n${SyncMerge.DIVIDER}\n처음 A가 고침"
        assertEquals(joined, text(a, 4))
        assertEquals(joined, text(b, 4))
        repeat(2) { blocking { b.sync.sync(at(15.0 + it), force = true) }; blocking { a.sync.sync(at(17.0 + it), force = true) } }
        assertEquals(joined, text(a, 4))
        assertEquals(joined, text(b, 4))
    }

    @Test fun aDeviceThatFellBehindDoesNotBringOldTextBack() {
        val store = MemorySyncStore()
        val (a, b, c) = List(3) { Device(store) }
        // All three agree on the first text.
        Memos.save(AttributedText("처음 글"), day(3), a.diary, at(1.0))
        blocking { a.sync.sync(at(2.0)); b.sync.sync(at(3.0)); c.sync.sync(at(4.0)) }
        assertEquals("처음 글", text(c))
        // C is away while A and B move on, and A then cuts a line.
        Memos.save(AttributedText("처음 글\n덧붙인 줄"), day(3), b.diary, at(5.0))
        blocking { b.sync.sync(at(6.0)); a.sync.sync(at(7.0)) }
        Memos.save(AttributedText("덧붙인 줄"), day(3), a.diary, at(8.0))
        blocking { a.sync.sync(at(9.0), force = true) }
        // C's old file is no news: nothing comes back under the line.
        assertEquals("덧붙인 줄", text(a))
        blocking { c.sync.sync(at(10.0)); b.sync.sync(at(11.0)); a.sync.sync(at(12.0), force = true) }
        assertEquals(listOf("덧붙인 줄", "덧붙인 줄", "덧붙인 줄"), listOf(a, b, c).map(::text))
    }
}
