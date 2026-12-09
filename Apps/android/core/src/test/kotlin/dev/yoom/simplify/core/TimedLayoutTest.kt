package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.core.calendar.TimedLayout
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

/** Port of TimedLayoutTests.swift. */
class TimedLayoutTest {
    private val cal = SimplifyCalendar(1, ZoneId.of("Asia/Seoul"))

    private fun date(d: Int, h: Int, min: Int = 0) = cal.instant(2026, 10, d, h, min)

    private fun event(title: String, start: Instant, minutes: Long = 60) =
        EventOccurrence(title, title, "s", title, null, false, start, start.plusSeconds(minutes * 60))

    private fun layout(events: List<EventOccurrence>, minimum: Duration = Duration.ZERO) =
        TimedLayout.blocks(events, date(30, 0), cal, minimum).map { "${it.occurrence.title} ${it.column}/${it.columns}" }

    @Test fun separateEventsTakeTheFullWidth() {
        assertEquals(listOf("A 0/1", "B 0/1"), layout(listOf(event("A", date(30, 9)), event("B", date(30, 10)))))
    }

    @Test fun overlappingEventsSitSideBySide() {
        assertEquals(listOf("리뷰 0/2", "면담 1/2"), layout(listOf(event("리뷰", date(30, 14)), event("면담", date(30, 14, 30)))))
    }

    @Test fun aFreedColumnIsReusedWithinTheGroup() {
        // A runs long; B ends before C starts, so C takes B's column and the group stays two wide.
        val result = layout(listOf(event("A", date(30, 9), minutes = 180), event("B", date(30, 9, 30)), event("C", date(30, 11))))
        assertEquals(listOf("A 0/2", "B 1/2", "C 1/2"), result)
    }

    @Test fun zeroLengthEventsOverlapByTheirDrawnHeight() {
        val events = listOf(event("미리알림", date(30, 17), minutes = 0), event("회의", date(30, 17, 10)))
        assertEquals(listOf("미리알림 0/1", "회의 0/1"), layout(events))
        assertEquals(listOf("미리알림 0/2", "회의 1/2"), layout(events, Duration.ofMinutes(20)))
    }

    @Test fun eventOverMidnightIsCutOnBothDays() {
        val late = event("야간", date(29, 23), minutes = 120)
        val blocks = TimedLayout.blocks(listOf(late), date(30, 0), cal)
        assertEquals(1, blocks.size)
        assertEquals(date(30, 0), blocks[0].start)
        assertEquals(date(30, 1), blocks[0].end)
        val before = TimedLayout.blocks(listOf(late), date(29, 0), cal)
        assertEquals(date(29, 23), before[0].start)
        assertEquals(date(30, 0), before[0].end)
    }

    @Test fun bandsAndOtherDaysAreLeftOut() {
        val allDay = EventOccurrence("휴가", "휴가", "s", "휴가", null, true, date(30, 0), date(31, 0))
        assertEquals(listOf("오늘 0/1"), layout(listOf(allDay, event("어제", date(29, 9)), event("오늘", date(30, 9)))))
    }
}
