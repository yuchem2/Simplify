package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.OccurrenceBuilder
import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.google.GoogleEvent
import dev.yoom.simplify.core.google.snapshot
import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Port of OccurrenceTests.swift. */
class OccurrenceTest {
    private val cal = SimplifyCalendar(1, ZoneId.of("Asia/Seoul"))

    private fun date(m: Int, d: Int, h: Int = 0, min: Int = 0) = cal.instant(2026, m, d, h, min)

    private fun timed(id: String, start: Instant, hours: Long = 1) = EventSnapshot("s:$id", "s", id, id, false).apply {
        this.start = start
        end = start.plusSeconds(hours * 3600)
        timeZone = "Asia/Seoul"
    }

    private fun allDay(id: String, startDay: String, endDay: String) = EventSnapshot("s:$id", "s", id, id, true).apply {
        this.startDay = startDay
        this.endDay = endDay
    }

    private val october = DateInterval(date(9, 28), date(11, 2))

    @Test fun allDayEndIsExclusive() {
        val result = OccurrenceBuilder.occurrences(listOf(allDay("휴일", "2026-10-09", "2026-10-10")), october, cal)
        val days = OccurrenceBuilder.byDay(result, listOf(date(10, 9), date(10, 10)), cal)
        assertEquals(1, days[date(10, 9)]?.size)
        assertEquals(true, days[date(10, 10)]?.isEmpty())
    }

    @Test fun multiDayBandFlags() {
        val result = OccurrenceBuilder.occurrences(listOf(allDay("워크숍", "2026-10-29", "2026-10-31")), october, cal)
        val days = OccurrenceBuilder.byDay(result, listOf(date(10, 29), date(10, 30), date(10, 31)), cal)
        assertEquals(true, days[date(10, 29)]?.first()?.continuesToNext)
        assertEquals(false, days[date(10, 29)]?.first()?.continuesFromPrevious)
        assertEquals(true, days[date(10, 30)]?.first()?.continuesFromPrevious)
        assertEquals(false, days[date(10, 30)]?.first()?.continuesToNext)
        assertEquals(true, days[date(10, 31)]?.isEmpty())
    }

    /** A late-night event that ends after midnight stays on the day it starts. */
    @Test fun timedAcrossMidnightStaysOnItsDay() {
        val result = OccurrenceBuilder.occurrences(listOf(timed("야간", date(10, 26, 23), hours = 2)), october, cal)
        val days = OccurrenceBuilder.byDay(result, listOf(date(10, 26), date(10, 27)), cal)
        assertEquals(1, days[date(10, 26)]?.size)
        assertEquals(true, days[date(10, 27)]?.isEmpty())
    }

    @Test fun bandsComeBeforeTimedEvents() {
        val events = listOf(timed("스탠드업", date(10, 29, 9, 30)), allDay("워크숍", "2026-10-29", "2026-10-31"))
        val result = OccurrenceBuilder.occurrences(events, october, cal)
        val slots = OccurrenceBuilder.byDay(result, listOf(date(10, 29)), cal)[date(10, 29)]!!
        assertEquals(listOf("워크숍", "스탠드업"), slots.map { it.occurrence.title })
    }

    @Test fun seriesWithMovedAndCancelledOccurrences() {
        val series = timed("standup", date(10, 5, 9, 30)).apply {
            recurrence = Recurrence.parse("RRULE:FREQ=WEEKLY;BYDAY=MO", cal)
            exceptionDates = listOf(date(10, 12, 9, 30))
        }
        val moved = timed("standup_20261019", date(10, 20, 10)).apply {
            recurringEventID = "standup"
            originalStart = date(10, 19, 9, 30)
            title = "스탠드업(화)"
        }
        val cancelled = timed("standup_20261026", date(10, 26, 9, 30)).apply {
            recurringEventID = "standup"
            originalStart = date(10, 26, 9, 30)
            isCancelled = true
        }
        val result = OccurrenceBuilder.occurrences(listOf(series, moved, cancelled), october, cal)
        assertEquals(listOf(5, 20), result.map { cal.date(it.start).dayOfMonth })
        assertEquals("스탠드업(화)", result.last().title)
    }

    @Test fun allDaySeries() {
        val birthday = allDay("생일", "2025-10-15", "2025-10-16").apply { recurrence = Recurrence.parse("RRULE:FREQ=YEARLY", cal) }
        val result = OccurrenceBuilder.occurrences(listOf(birthday), october, cal)
        assertEquals(1, result.size)
        assertEquals(date(10, 15), result.first().start)
        assertEquals(date(10, 16), result.first().end)
    }

    /** A series the engine cannot expand shows only the occurrences stored for it. */
    @Test fun unsupportedSeriesUsesStoredOccurrences() {
        val series = timed("odd", date(10, 1, 9)).apply { recurrenceUnsupported = true }
        val instance = timed("odd_1", date(10, 7, 9)).apply {
            recurringEventID = "odd"
            originalStart = date(10, 7, 9)
        }
        val result = OccurrenceBuilder.occurrences(listOf(series, instance), october, cal)
        assertEquals(listOf(7), result.map { cal.date(it.start).dayOfMonth })
    }

    @Test fun cancelledSingleEventIsHidden() {
        val event = timed("취소", date(10, 26, 9)).apply { isCancelled = true }
        assertTrue(OccurrenceBuilder.occurrences(listOf(event), october, cal).isEmpty())
    }

    /** An all-day series keeps its EXDATE and date-only UNTIL on the same calendar days after the person moves zone. */
    @Test fun allDaySeriesExceptionsSurviveAZoneChange() {
        val event = SwiftJson.decodeFromString(
            GoogleEvent.serializer(),
            """
            {"id":"gym","summary":"헬스","start":{"date":"2026-10-05"},"end":{"date":"2026-10-06"},
             "recurrence":["RRULE:FREQ=WEEKLY;UNTIL=20261026","EXDATE;VALUE=DATE:20261012"]}
            """,
        ).snapshot("s", cal, "Asia/Seoul")
        for (zone in listOf("Asia/Seoul", "America/Los_Angeles", "Pacific/Kiritimati")) {
            val local = SimplifyCalendar(1, ZoneId.of(zone))
            val october = DateInterval(local.instant(2026, 10, 1), local.instant(2026, 11, 1))
            val days = OccurrenceBuilder.occurrences(listOf(event), october, local).map { local.date(it.start).dayOfMonth }
            assertEquals(listOf(5, 19, 26), days, zone)
        }
    }
}
