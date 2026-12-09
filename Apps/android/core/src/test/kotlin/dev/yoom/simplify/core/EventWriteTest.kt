package dev.yoom.simplify.core

import dev.yoom.simplify.core.caldav.ICSResource
import dev.yoom.simplify.core.caldav.ICalendar
import dev.yoom.simplify.core.caldav.ICalendarWriter
import dev.yoom.simplify.core.calendar.EventDraft
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.RepeatPreset
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The person's calendar in these tests. */
val seoul = SimplifyCalendar(1, ZoneId.of("Asia/Seoul"))

/** A moment in 2026 on Seoul's wall clock. */
fun kst(month: Int, day: Int, hour: Int = 0, minute: Int = 0): Instant = seoul.instant(2026, month, day, hour, minute)

/** The CalDAV resource the Swift write tests start from (`FakeDAVStore.series`). */
val seriesICS = """
    BEGIN:VCALENDAR
    VERSION:2.0
    PRODID:-//Apple Inc.//macOS 26//EN
    BEGIN:VTIMEZONE
    TZID:Asia/Seoul
    BEGIN:STANDARD
    DTSTART:19700101T000000
    TZOFFSETFROM:+0900
    TZOFFSETTO:+0900
    END:STANDARD
    END:VTIMEZONE
    BEGIN:VEVENT
    UID:S1
    DTSTART;TZID=Asia/Seoul:20261001T090000
    DTEND;TZID=Asia/Seoul:20261001T100000
    SUMMARY:주간 회의
    RRULE:FREQ=WEEKLY;COUNT=10
    EXDATE;TZID=Asia/Seoul:20261015T090000
    ATTENDEE;CN=Kim:mailto:kim@example.com
    X-APPLE-TRAVEL-ADVISORY-BEHAVIOR:AUTOMATIC
    SEQUENCE:2
    BEGIN:VALARM
    ACTION:DISPLAY
    TRIGGER:-PT10M
    END:VALARM
    END:VEVENT
    BEGIN:VEVENT
    UID:S1
    RECURRENCE-ID;TZID=Asia/Seoul:20261008T090000
    DTSTART;TZID=Asia/Seoul:20261008T110000
    DTEND;TZID=Asia/Seoul:20261008T120000
    SUMMARY:주간 회의 (늦게)
    END:VEVENT
    BEGIN:VEVENT
    UID:S1
    RECURRENCE-ID;TZID=Asia/Seoul:20261112T090000
    DTSTART;TZID=Asia/Seoul:20261112T090000
    DTEND;TZID=Asia/Seoul:20261112T100000
    SUMMARY:주간 회의 (외부)
    END:VEVENT
    END:VCALENDAR
""".trimIndent().replace("\n", "\r\n")

/**
 * Port of EventWriteTests.swift: `EventDraftTests` and `ICalendarWriterTests`. Skipped here:
 * `notesAreCached` (SwiftData `EventRecord`), `remindersAreReadOnly` (EventKit reminders provider), and
 * all of `GoogleWriteTests` and `CalDAVWriteTests` (network providers, A2).
 */
class EventWriteTest {
    private val master = EventSnapshot("s:S1", "s", "S1", "주간 회의", false).apply {
        start = kst(10, 1, 9)
        end = kst(10, 1, 10)
        timeZone = "Asia/Seoul"
        recurrence = Recurrence.parse("RRULE:FREQ=WEEKLY;INTERVAL=2;BYDAY=TH", seoul)
        notes = "안건 정리"
    }

    // EventDraftTests

    @Test fun editingATimedOccurrence() {
        val draft = EventDraft.editing(master, kst(11, 12, 9), seoul)
        assertEquals("주간 회의", draft.title)
        assertEquals(kst(11, 12, 9), draft.start)
        assertEquals(kst(11, 12, 10), draft.end)
        assertEquals("Asia/Seoul", draft.timeZone)
        assertEquals("안건 정리", draft.notes)
        // Every other Thursday shows as weekly, and is kept unless another preset is picked.
        assertEquals(RepeatPreset.WEEKLY, draft.repeatRule)
        assertFalse(draft.changesRule(master, seoul))
        val daily = draft.copy(repeatRule = RepeatPreset.DAILY)
        assertTrue(daily.changesRule(master, seoul))
        assertEquals(kst(11, 12, 9), draft.occurrenceStart)
    }

    @Test fun editingAnAllDayOccurrence() {
        val event = EventSnapshot("s:A", "s", "A", "(제목 없음)", true).apply {
            startDay = "2026-11-02"
            endDay = "2026-11-05"
        }
        val draft = EventDraft.editing(event, kst(11, 9, 0), seoul)
        assertEquals("", draft.title)
        assertEquals(kst(11, 9), draft.start)
        assertEquals(kst(11, 12), draft.end)
        assertNull(draft.timeZone)
        assertEquals(RepeatPreset.NONE, draft.repeatRule)
    }

    @Test fun aChangedOccurrenceHasNoRuleOfItsOwn() {
        val event = master.copy(recurringEventID = "S1", originalStart = kst(10, 15, 9))
        val draft = EventDraft.editing(event, kst(10, 15, 9), seoul)
        assertEquals(RepeatPreset.NONE, draft.repeatRule)
        assertFalse(draft.changesRule(event, seoul))
    }

    /** Changing every occurrence moves the series' first day by as many days as the occurrence moved. */
    @Test fun seriesMoveByTheDaysTheOccurrenceMoved() {
        val draft = EventDraft.editing(master, kst(11, 12, 9), seoul).apply {
            start = kst(11, 13, 10, 30)
            end = kst(11, 13, 12)
        }
        val span = draft.seriesSpan(LocalDate.of(2026, 10, 1), seoul)
        assertEquals(kst(10, 2, 10, 30), span.first)
        assertEquals(kst(10, 2, 12), span.second)

        val allDay = draft.copy(isAllDay = true, start = kst(11, 14), end = kst(11, 16))
        val days = allDay.seriesSpan(LocalDate.of(2026, 10, 1), seoul)
        assertEquals(kst(10, 3), days.first)
        assertEquals(kst(10, 5), days.second)
    }

    // ICalendarWriterTests

    @Test fun longTextIsFoldedAndEscapedAndReadsBack() {
        val title = "가나다, 라;마\\바\n".repeat(8)
        val draft = EventDraft(title, false, kst(11, 5, 9), kst(11, 5, 10), notes = "첫 줄\n둘째 줄")
        val resource = ICSResource(ICSResource.newCalendar(), seoul, null)
        val event = ICalendar.Component("VEVENT", mutableListOf(ICalendar.Property("UID", emptyMap(), "U1")))
        resource.apply(draft, draft.start, draft.end, event)
        resource.calendar.children += event
        resource.defineZone(draft)
        val text = resource.text

        assertTrue(text.split("\r\n").all { it.toByteArray().size <= 75 })
        assertTrue(text.contains("DTSTART;TZID=Asia/Seoul:20261105T090000"))
        assertTrue(text.contains("BEGIN:VTIMEZONE\r\nTZID:Asia/Seoul"))
        val read = ICalendar.events(text, "s", "/x.ics", seoul)
        assertEquals(1, read.size)
        assertEquals(title, read[0].title)
        assertEquals("첫 줄\n둘째 줄", read[0].notes)
        assertEquals(kst(11, 5, 9), read[0].start)
        assertEquals(kst(11, 5, 10), read[0].end)
        assertEquals("Asia/Seoul", read[0].timeZone)
    }

    @Test fun allDayAndUTCTimes() {
        assertEquals(
            "DTSTART;VALUE=DATE:20261105",
            ICalendarWriter.line(ICalendarWriter.time("DTSTART", kst(11, 5), true, "Asia/Seoul", seoul)),
        )
        assertEquals(
            "DTSTART:20261105T000000Z",
            ICalendarWriter.line(ICalendarWriter.time("DTSTART", kst(11, 5, 9), false, "UTC", seoul)),
        )
    }

    @Test fun daylightZonesGetYearlyRules() {
        val zone = ICalendarWriter.timeZone("America/New_York", kst(6, 1))!!
        val text = ICalendarWriter.text(listOf(zone))
        // Rules from this year, starting on the day they pick in 1970.
        assertTrue(text.contains("BEGIN:DAYLIGHT\r\nDTSTART:19700308T020000\r\nTZOFFSETFROM:-0500\r\nTZOFFSETTO:-0400\r\nRRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=2SU"), text)
        assertTrue(text.contains("BEGIN:STANDARD\r\nDTSTART:19701101T020000\r\nTZOFFSETFROM:-0400\r\nTZOFFSETTO:-0500\r\nRRULE:FREQ=YEARLY;BYMONTH=11;BYDAY=1SU"), text)
        val london = ICalendarWriter.text(listOf(ICalendarWriter.timeZone("Europe/London", kst(6, 1))!!))
        assertTrue(london.contains("DTSTART:19700329T010000\r\nTZOFFSETFROM:+0000\r\nTZOFFSETTO:+0100\r\nRRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU"), london)
        val fixed = ICalendarWriter.text(listOf(ICalendarWriter.timeZone("Asia/Seoul")!!))
        assertTrue(fixed.contains("DTSTART:19700101T000000\r\nTZOFFSETFROM:+0900\r\nTZOFFSETTO:+0900"), fixed)
    }

    @Test fun untouchedLinesAreWrittenBackAsTheyCame() {
        val parsed = ICalendar.parse(seriesICS)
        assertEquals(seriesICS + "\r\n", ICalendarWriter.text(parsed))
    }
}
