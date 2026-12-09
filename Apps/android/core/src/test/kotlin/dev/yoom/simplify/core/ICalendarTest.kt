package dev.yoom.simplify.core

import dev.yoom.simplify.core.caldav.ICalendar
import dev.yoom.simplify.core.calendar.OccurrenceBuilder
import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of ICalendarTests.swift. */
class ICalendarTest {
    private val cal = SimplifyCalendar(1, ZoneId.of("Asia/Seoul"))

    private fun ics(body: String) = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\n" + body.trimIndent().replace("\n", "\r\n") + "\r\nEND:VCALENDAR\r\n"

    private fun at(day: Int, hour: Int, minute: Int = 0, month: Int = 10) = cal.instant(2026, month, day, hour, minute)

    @Test fun timedEventWithZoneFoldingAndEscapes() {
        // The folded LOCATION line starts with a space; `|` marks the margin so trimIndent keeps it.
        val text = ics(
            """
            BEGIN:VEVENT
            UID:abc-1
            DTSTART;TZID=America/New_York:20261026T090000
            DTEND;TZID=America/New_York:20261026T100000
            SUMMARY:디자인 리뷰\, 2차 \; 최종
            LOCATION:3층 회의
            | 실 A
            BEGIN:VALARM
            SUMMARY:알림
            TRIGGER:-PT10M
            END:VALARM
            END:VEVENT
            """.replace("| ", " "),
        )
        val events = ICalendar.events(text, "s", "/c/abc-1.ics", cal)
        assertEquals(1, events.size)
        val event = events[0]
        assertEquals("s:abc-1", event.id)
        assertEquals("디자인 리뷰, 2차 ; 최종", event.title)
        assertEquals("3층 회의실 A", event.location)
        assertEquals("/c/abc-1.ics", event.resourceHref)
        assertEquals("America/New_York", event.timeZone)
        // 9:00 in New York (EDT, UTC-4) is 22:00 in Seoul.
        assertEquals(at(26, 22), event.start)
        assertEquals(at(26, 23), event.end)
    }

    @Test fun allDayWithEndOrDuration() {
        val text = ics(
            """
            BEGIN:VEVENT
            UID:trip
            DTSTART;VALUE=DATE:20261029
            DTEND;VALUE=DATE:20261101
            SUMMARY:제주 여행
            END:VEVENT
            BEGIN:VEVENT
            UID:day
            DTSTART;VALUE=DATE:20261009
            DURATION:P1D
            SUMMARY:한글날
            END:VEVENT
            """,
        )
        val events = ICalendar.events(text, "s", "/h", cal)
        assertEquals(listOf("2026-10-29", "2026-10-09"), events.map { it.startDay })
        assertEquals(listOf("2026-11-01", "2026-10-10"), events.map { it.endDay })
        assertTrue(events.all { it.isAllDay })
    }

    @Test fun utcFloatingAndWindowsZones() {
        val text = ics(
            """
            BEGIN:VEVENT
            UID:utc
            DTSTART:20261026T000000Z
            DURATION:PT1H30M
            END:VEVENT
            BEGIN:VEVENT
            UID:floating
            DTSTART:20261026T090000
            END:VEVENT
            BEGIN:VEVENT
            UID:outlook
            DTSTART;TZID="Korea Standard Time":20261026T140000
            DTEND;TZID="Korea Standard Time":20261026T150000
            STATUS:CANCELLED
            END:VEVENT
            """,
        )
        val events = ICalendar.events(text, "s", "/h", cal, defaultZone = "Asia/Tokyo")
        assertEquals(at(26, 9), events[0].start)
        assertEquals(at(26, 10, 30), events[0].end)
        assertEquals("(제목 없음)", events[0].title)
        // Floating: in the calendar collection's zone (Tokyo, same offset as Seoul), and repeats there.
        assertEquals(at(26, 9), events[1].start)
        assertEquals("Asia/Tokyo", events[1].timeZone)
        assertEquals("Asia/Seoul", events[2].timeZone)
        assertEquals(at(26, 14), events[2].start)
        assertTrue(events[2].isCancelled)
    }

    @Test fun seriesWithExceptionAndMovedOccurrence() {
        val text = ics(
            """
            BEGIN:VEVENT
            UID:standup
            DTSTART;TZID=Asia/Seoul:20261005T093000
            DTEND;TZID=Asia/Seoul:20261005T100000
            RRULE:FREQ=WEEKLY;BYDAY=MO
            EXDATE;TZID=Asia/Seoul:20261012T093000
            SUMMARY:스탠드업
            END:VEVENT
            BEGIN:VEVENT
            UID:standup
            RECURRENCE-ID;TZID=Asia/Seoul:20261019T093000
            DTSTART;TZID=Asia/Seoul:20261020T110000
            DTEND;TZID=Asia/Seoul:20261020T113000
            SUMMARY:스탠드업 (화요일로)
            END:VEVENT
            """,
        )
        val events = ICalendar.events(text, "s", "/h", cal)
        assertEquals(2, events.size)
        assertEquals(Recurrence.Frequency.WEEKLY, events[0].recurrence?.frequency)
        assertEquals("s:standup@20261019T093000", events[1].id)
        assertEquals("standup", events[1].recurringEventID)
        assertEquals(at(19, 9, 30), events[1].originalStart)

        val october = DateInterval(at(1, 0), at(1, 0, month = 11))
        val starts = OccurrenceBuilder.occurrences(events, october, cal).map { it.start }
        assertEquals(listOf(at(5, 9, 30), at(20, 11), at(26, 9, 30)), starts)
    }

    @Test fun allDaySeriesExcludesByDay() {
        val text = ics(
            """
            BEGIN:VEVENT
            UID:gym
            DTSTART;VALUE=DATE:20261001
            DTEND;VALUE=DATE:20261002
            RRULE:FREQ=DAILY;INTERVAL=10;UNTIL=20261031
            EXDATE;VALUE=DATE:20261011
            SUMMARY:정기 점검
            END:VEVENT
            """,
        )
        val events = ICalendar.events(text, "s", "/h", cal)
        val october = DateInterval(at(1, 0), at(1, 0, month = 11))
        assertEquals(listOf(1, 21, 31), OccurrenceBuilder.occurrences(events, october, cal).map { cal.date(it.start).dayOfMonth })
    }

    @Test fun extraDatesAndOddRulesAreLeftToTheServer() {
        val text = ics(
            """
            BEGIN:VEVENT
            UID:rdate
            DTSTART:20261001T000000Z
            RRULE:FREQ=MONTHLY
            RDATE:20261015T000000Z
            END:VEVENT
            BEGIN:VEVENT
            UID:weekno
            DTSTART:20261001T000000Z
            RRULE:FREQ=YEARLY;BYWEEKNO=20
            END:VEVENT
            """,
        )
        val events = ICalendar.events(text, "s", "/h", cal)
        assertEquals(listOf(true, true), events.map { it.recurrenceUnsupported })
        assertTrue(events.all { it.recurrence == null })
    }

    @Test fun durations() {
        fun parts(text: String) = ICalendar.parseDuration(text)?.let { listOf(it.days.toDouble(), it.seconds) }
        assertEquals(listOf(1.0, 0.0), parts("P1D"))
        assertEquals(listOf(0.0, 5400.0), parts("PT1H30M"))
        assertEquals(listOf(14.0, 0.0), parts("P2W"))
        assertEquals(listOf(1.0, 7200.0), parts("P1DT2H"))
        assertNull(parts("bogus"))
    }

    @Test fun zoneNames() {
        assertEquals("Asia/Seoul", ICalendar.timeZoneID("Asia/Seoul"))
        assertEquals("America/Los_Angeles", ICalendar.timeZoneID("Pacific Standard Time"))
        assertEquals("Europe/Berlin", ICalendar.timeZoneID("/mozilla.org/20050126_1/Europe/Berlin"))
        assertNull(ICalendar.timeZoneID("Nowhere Time"))
    }
}
