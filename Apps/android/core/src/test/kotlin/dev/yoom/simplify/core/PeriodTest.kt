package dev.yoom.simplify.core

import dev.yoom.simplify.core.period.MonthGrid
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.PeriodScope.DAY
import dev.yoom.simplify.core.period.PeriodScope.MONTH
import dev.yoom.simplify.core.period.PeriodScope.WEEK
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Duration
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of PeriodTests.swift. */
class PeriodTest {
    companion object {
        fun calendar(zone: String = "Asia/Seoul", firstWeekday: Int = 1) = SimplifyCalendar(firstWeekday, ZoneId.of(zone))
        fun date(y: Int, m: Int, d: Int, h: Int = 12, cal: SimplifyCalendar = calendar()) = cal.instant(y, m, d, h)
    }

    private val cal = calendar()
    private fun period(y: Int, m: Int, d: Int, scope: PeriodScope) = Period(date(y, m, d, cal = cal), scope, cal)

    @Test fun keys() {
        assertEquals("2026-10-26", period(2026, 10, 26, DAY).key)
        assertEquals("2026-W44", period(2026, 10, 28, WEEK).key)
        assertEquals("2026-10", period(2026, 10, 1, MONTH).key)
    }

    /** Week 1 is the week holding 1 January, so the last days of December can belong to it. */
    @Test fun weeksAcrossTheYearEnd() {
        assertEquals("2026-W52", period(2026, 12, 26, WEEK).key)
        assertEquals("2027-W01", period(2026, 12, 31, WEEK).key)
        assertEquals("2027-W01", period(2027, 1, 2, WEEK).key)
        assertEquals("2027-W02", period(2027, 1, 3, WEEK).key)
    }

    @Test fun weekStartsOnSunday() {
        val week = period(2026, 10, 28, WEEK)
        assertEquals(date(2026, 10, 25, 0, cal), week.start)
        assertEquals(7, week.days.size)
        assertEquals("10.25 – 10.31", week.rangeText)
    }

    @Test fun titles() {
        assertEquals("10월 26일 월요일", period(2026, 10, 26, DAY).title)
        assertEquals("11월 1일 일요일", period(2026, 11, 1, DAY).title)
        assertEquals("2026년 10월", period(2026, 10, 1, MONTH).title)
    }

    /** The week takes the month and number of its Sunday. */
    @Test fun weekNamesFollowTheirSunday() {
        assertEquals("10월 4주차", period(2026, 10, 28, WEEK).title)
        assertEquals("9월 4주차", period(2026, 10, 1, WEEK).title)
        assertEquals("6월 4주차", period(2026, 7, 2, WEEK).title)
        assertEquals("10월 1주차", period(2026, 10, 5, WEEK).title)
        assertEquals("11월 1주차", period(2026, 11, 1, WEEK).title)
    }

    @Test fun monthGridCoversWholeWeeks() {
        val october = MonthGrid(date(2026, 10, 15, cal = cal), cal)
        assertEquals(5, october.weeks.size)
        assertEquals(date(2026, 9, 27, 0, cal), october.weeks.first().first())
        assertEquals(date(2026, 10, 31, 0, cal), october.weeks.last().last())
        assertTrue(october.weeks.all { it.size == 7 })
        assertEquals(4, MonthGrid(date(2026, 2, 10, cal = cal), cal).weeks.size)
        assertEquals(6, MonthGrid(date(2026, 8, 10, cal = cal), cal).weeks.size)
    }

    @Test fun advancing() {
        assertEquals("2026-11", period(2026, 10, 26, MONTH).advanced(1).key)
        assertEquals("2026-W43", period(2026, 10, 26, WEEK).advanced(-1).key)
        assertEquals("2027-01-01", period(2026, 12, 31, DAY).advanced(1).key)
    }

    @Test fun contains() {
        val week = period(2026, 10, 28, WEEK)
        assertTrue(week.contains(date(2026, 10, 31, 23, cal)))
        assertFalse(week.contains(date(2026, 11, 1, 0, cal)))
    }

    /** US daylight saving ends on 2026-11-01, a Sunday: that day is 25 hours long. */
    @Test fun daysAcrossDaylightSaving() {
        val ny = calendar("America/New_York")
        val day = Period(date(2026, 11, 1, cal = ny), DAY, ny)
        assertEquals(date(2026, 11, 2, 0, ny), day.end)
        assertEquals(Duration.ofHours(25), Duration.between(day.start, day.end))
        val week = Period(date(2026, 11, 4, cal = ny), WEEK, ny)
        assertTrue(week.days.all { ny.zoned(it).hour == 0 })
        assertEquals(date(2026, 11, 1, 0, ny), week.days.first())
    }

    /** Egypt starts daylight saving at midnight (2026-04-24, a Friday), so that day begins at 01:00. */
    @Test fun daysAfterMidnightDaylightSaving() {
        val cairo = calendar("Africa/Cairo")
        val week = Period(date(2026, 4, 22, cal = cairo), WEEK, cairo)
        val hours = week.days.map { cairo.zoned(it).hour }
        assertEquals(7, week.days.size)
        assertTrue(hours.subList(0, 5).all { it == 0 })
        assertEquals(0, hours[6])
        assertEquals(cairo.startOfDay(date(2026, 4, 25, cal = cairo)), week.days[6])
    }

    /** Keys round-trip, and in Monday weeks a week keeps the Sunday-week number it shares six days with. */
    @Test fun keysRoundTrip() {
        for (scope in PeriodScope.entries) for (fw in 1..2) {
            val c = calendar(firstWeekday = fw)
            var p = Period(date(2026, 12, 20, cal = c), scope, c)
            repeat(30) {
                assertEquals(p, Period.of(p.key, scope, c))
                p = p.advanced(1)
            }
        }
        val monday = calendar(firstWeekday = 2)
        assertEquals("2026-W44", Period(date(2026, 10, 28, cal = monday), WEEK, monday).key)
        assertNull(Period.of("2026-13", MONTH, cal))
        assertNull(Period.of("2026-W1", WEEK, cal))
        assertNull(Period.of("nope", DAY, cal))
    }

    /** Swift's `TimeZone(identifier:)` takes names, not offsets. */
    @Test fun offsetsAreNotZoneNames() {
        assertNull(SimplifyCalendar.zoneOrNull("+09:00"))
        assertNull(SimplifyCalendar.zoneOrNull("Z"))
        assertEquals(ZoneId.of("Asia/Seoul"), SimplifyCalendar.zoneOrNull("Asia/Seoul"))
    }

    /** A time daylight saving skips lands where the clocks jump, as Swift's `bySettingHour` does (measured: 07:00Z). */
    @Test fun aSkippedWallTimeLandsOnTheJump() {
        val ny = calendar("America/New_York")
        assertEquals(java.time.Instant.parse("2026-03-08T07:00:00Z"), ny.wallTime(java.time.LocalDate.of(2026, 3, 8), java.time.LocalTime.of(2, 30)))
        assertEquals(java.time.Instant.parse("2026-03-09T06:30:00Z"), ny.wallTime(java.time.LocalDate.of(2026, 3, 9), java.time.LocalTime.of(2, 30)))
    }
}
