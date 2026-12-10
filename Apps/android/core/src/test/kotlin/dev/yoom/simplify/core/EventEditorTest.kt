package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.EventEditor
import dev.yoom.simplify.core.calendar.EventEditor.EndKind
import dev.yoom.simplify.core.calendar.EventEditor.RepeatChoice
import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.EventText
import dev.yoom.simplify.core.calendar.PendingWrite
import dev.yoom.simplify.core.calendar.RemoteCalendar
import dev.yoom.simplify.core.calendar.RepeatEnd
import dev.yoom.simplify.core.calendar.RepeatPreset
import dev.yoom.simplify.core.calendar.UnsentWrites
import dev.yoom.simplify.core.calendar.EventDraft
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.recurrence.Recurrence
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The phone's event editor (Swift's `EventEditorModel`), the words of an event's details, and the unsent-writes rules. */
class EventEditorTest {
    private fun weekly(count: Int? = null) = EventSnapshot(
        "s:e1", "s", "e1", "주간 회의", false, start = kst(12, 2, 10), end = kst(12, 2, 11), timeZone = "Asia/Seoul",
        recurrence = Recurrence.parse("RRULE:FREQ=WEEKLY" + (count?.let { ";COUNT=$it" } ?: ""), seoul),
    )

    private fun occurrence(event: EventSnapshot, start: Instant, end: Instant) =
        EventOccurrence("${event.id}@${start.epochSecond}", event.id, event.sourceID, event.title, event.location, event.isAllDay, start, end)

    @Test fun newEventStartsAtTheNextHourForAnHour() {
        val editor = EventEditor.new(kst(12, 9), "s", seoul, now = kst(12, 7, 14, 25))
        assertEquals(kst(12, 9, 15), editor.fields.start)
        assertEquals(kst(12, 9, 16), editor.fields.end)
        assertTrue(editor.isNew)
        // Untitled: 저장 waits for a title.
        assertEquals("제목을 적으면 저장할 수 있어요.", editor.problem)
        editor.fields = editor.fields.copy(title = "점심")
        assertTrue(editor.canSave(isSaving = false))
        assertFalse(editor.canSave(isSaving = true))
        // Late at night it stays on the day.
        assertEquals(kst(12, 9, 23), EventEditor.new(kst(12, 9), "s", seoul, now = kst(12, 7, 23, 30)).fields.start)
    }

    @Test fun movingTheStartCarriesTheEnd() {
        val editor = EventEditor.new(kst(12, 9), "s", seoul, now = kst(12, 9, 9))
        editor.setStartDay(kst(12, 11))
        assertEquals(kst(12, 11, 10), editor.fields.start)
        assertEquals(kst(12, 11, 11), editor.fields.end)
        editor.setEndDay(kst(12, 12))
        assertEquals(kst(12, 12, 11), editor.fields.end)
    }

    @Test fun anAllDayEventMovedAcrossDaylightSavingEndsAtMidnight() {
        val newYork = dev.yoom.simplify.core.period.SimplifyCalendar(zone = java.time.ZoneId.of("America/New_York"))
        val day = { d: Int -> newYork.startOfDay(java.time.LocalDate.of(2026, 3, d)) }
        val editor = EventEditor.new(day(6), "s", newYork, now = day(6))
        editor.setAllDay(true)
        editor.setEndDay(day(7))
        // 3월 8일 is 23 hours long there; two days from the 7th still end at midnight on the 9th.
        editor.setStartDay(day(7))
        assertEquals(day(7), editor.fields.start)
        assertEquals(day(9), editor.fields.end)
    }

    @Test fun allDayRoundTrip() {
        val editor = EventEditor.new(kst(12, 9), "s", seoul, now = kst(12, 9, 9))
        editor.setAllDay(true)
        assertEquals(kst(12, 9), editor.fields.start)
        assertEquals(kst(12, 10), editor.fields.end)
        assertEquals(kst(12, 9), editor.lastDay)
        editor.setEndDay(kst(12, 11))
        assertEquals(kst(12, 12), editor.fields.end)
        // Back to a time: the one it had.
        editor.setAllDay(false)
        assertEquals(kst(12, 9, 10), editor.fields.start)
        // Moved to another day first, it becomes 9 to 10.
        editor.setAllDay(true)
        editor.setStartDay(kst(12, 20))
        editor.setAllDay(false)
        assertEquals(kst(12, 20, 9), editor.fields.start)
        assertEquals(kst(12, 20, 10), editor.fields.end)
    }

    @Test fun editingReadsTheSeries() {
        val event = weekly(count = 5)
        val editor = EventEditor.editing(occurrence(event, kst(12, 9, 10), kst(12, 9, 11)), event, seoul)
        assertEquals(RepeatChoice.WEEKLY, editor.fields.repeatChoice)
        assertEquals(EndKind.COUNT, editor.fields.endKind)
        assertEquals("5", editor.fields.endCount)
        assertTrue(editor.isRepeating)
        assertFalse(editor.isDirty)
        assertEquals("매주 (수요일)", RepeatChoice.WEEKLY.label(kst(12, 9, 10), seoul))
        // "005" is the 5 it was: no change.
        editor.fields = editor.fields.copy(endCount = "005")
        assertFalse(editor.isDirty)
        // Only the end changed: it goes to the whole series without asking.
        editor.fields = editor.fields.copy(endCount = "8")
        assertTrue(editor.changesOnlyEnd)
        assertEquals(RepeatEnd.Count(8), editor.draft().repeatEnd)
        editor.fields = editor.fields.copy(title = "회의")
        assertFalse(editor.changesOnlyEnd)
        editor.fields = editor.fields.copy(endCount = "0")
        assertEquals("반복 횟수는 1–999회로 적어 주세요.", editor.problem)
    }

    @Test fun repeatChangedAndFirstOccurrence() {
        val event = weekly()
        val first = occurrence(event, kst(12, 2, 10), kst(12, 2, 11))
        val later = occurrence(event, kst(12, 9, 10), kst(12, 9, 11))
        assertTrue(EventEditor.isFirstOccurrence(first, event, seoul))
        assertFalse(EventEditor.isFirstOccurrence(later, event, seoul))
        val editor = EventEditor.editing(later, event, seoul)
        editor.fields = editor.fields.copy(title = "회의")
        assertFalse(editor.repeatChanged)
        editor.setEndKind(EndKind.COUNT)
        assertTrue(editor.repeatChanged)
    }

    @Test fun endKindStartsAMonthLater() {
        val editor = EventEditor.new(kst(12, 9), "s", seoul, now = kst(12, 9, 9))
        editor.fields = editor.fields.copy(title = "운동", repeatChoice = RepeatChoice.DAILY)
        editor.setEndKind(EndKind.DATE)
        assertEquals(seoul.instant(2027, 1, 9), editor.fields.endDay)
        // Back to 안 함 is no change from the start.
        editor.setEndKind(EndKind.NEVER)
        val draft = editor.draft()
        assertEquals(RepeatPreset.DAILY, draft.repeatRule)
        assertEquals(RepeatEnd.Never, draft.repeatEnd)
    }

    @Test fun draftKeepsTheStoredZoneAndTrims() {
        val event = weekly().copy(timeZone = "America/New_York", location = "3층")
        val editor = EventEditor.editing(occurrence(event, kst(12, 9, 10), kst(12, 9, 11)), event, seoul)
        editor.fields = editor.fields.copy(title = "  회의 ", location = "  ", notes = " 안건 ")
        val draft = editor.draft()
        assertEquals("회의", draft.title)
        assertEquals("America/New_York", draft.timeZone)
        assertNull(draft.location)
        assertEquals("안건", draft.notes)
        assertEquals(kst(12, 9, 10), draft.occurrenceStart)
    }

    @Test fun untitledIsNotSavedAsItsTitle() {
        val event = EventSnapshot("s:x", "s", "x", "(제목 없음)", false, start = kst(12, 9, 10), end = kst(12, 9, 11))
        assertEquals("", EventEditor.editing(occurrence(event, kst(12, 9, 10), kst(12, 9, 11)), event, seoul).fields.title)
    }

    @Test fun whenReads() {
        val now = kst(12, 1)
        fun occ(start: Instant, end: Instant, allDay: Boolean = false) = EventOccurrence("o", "e", "s", "t", null, allDay, start, end)
        assertEquals("12월 9일 (수) 오후 7:00 – 오후 8:00", EventText.`when`(occ(kst(12, 9, 19), kst(12, 9, 20)), false, seoul, now))
        assertEquals("12월 9일 (수) 종일", EventText.`when`(occ(kst(12, 9), kst(12, 10), true), false, seoul, now))
        assertEquals("12월 9일 (수) – 12월 10일 (목) 종일", EventText.`when`(occ(kst(12, 9), kst(12, 11), true), false, seoul, now))
        // Ending at midnight ends on the day it started.
        assertEquals("12월 9일 (수) 오후 11:00 – 오전 12:00", EventText.`when`(occ(kst(12, 9, 23), kst(12, 10)), false, seoul, now))
        assertEquals("12.9 수 19:00", EventText.stamp(kst(12, 9, 19), day = true, time = true, calendar = seoul))
        assertEquals("매주 (수요일)" to "5회", EventText.repeats(weekly(5), kst(12, 9, 10), seoul, now))
        assertNull(EventText.repeats(weekly().copy(recurrence = null), kst(12, 9, 10), seoul, now))
    }

    @Test fun unsentShowsAfterTheGraceOrOnceRefused() {
        fun write(at: Instant, status: PendingWrite.Status = PendingWrite.Status.Waiting, title: String = "운동") = PendingWrite(
            UUID.randomUUID(), "a", RemoteCalendar.Reference("s", "r"), PendingWrite.Kind.Create("x"),
            draft = EventDraft(title, false, at, at), createdAt = at, status = status,
        )
        val now = kst(12, 9, 10)
        assertFalse(UnsentWrites.isShown(listOf(write(now.minusSeconds(1))), isOffline = false, now = now))
        assertTrue(UnsentWrites.isShown(listOf(write(now.minusSeconds(3))), isOffline = false, now = now))
        assertTrue(UnsentWrites.isShown(listOf(write(now)), isOffline = true, now = now))
        assertTrue(UnsentWrites.isShown(listOf(write(now, PendingWrite.Status.Failed(CalendarSyncError.Conflict))), isOffline = false, now = now))
        assertEquals("'운동' 일정을 캘린더에 보내지 못했어요.", UnsentWrites.failureMessage(listOf(write(now))))
        assertEquals("제목 없는 일정을 캘린더에 보내지 못했어요.", UnsentWrites.failureMessage(listOf(write(now, title = ""))))
        assertEquals("일정 2건을 캘린더에 보내지 못했어요.", UnsentWrites.failureMessage(listOf(write(now), write(now))))
        assertNull(UnsentWrites.failureMessage(emptyList()))
    }

}
