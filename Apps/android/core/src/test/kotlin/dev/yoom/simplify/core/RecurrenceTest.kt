package dev.yoom.simplify.core

import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import dev.yoom.simplify.core.recurrence.Recurrence.Frequency
import dev.yoom.simplify.core.recurrence.Recurrence.WeekdayRule
import dev.yoom.simplify.core.recurrence.RecurrenceExpander
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Port of RecurrenceTests.swift. */
class RecurrenceTest {
    private val cal = SimplifyCalendar(1, ZoneId.of("Asia/Seoul"))

    private fun date(y: Int, m: Int, d: Int, h: Int = 9, min: Int = 30, calendar: SimplifyCalendar = cal) = calendar.instant(y, m, d, h, min)

    private fun days(dates: List<Instant>, calendar: SimplifyCalendar = cal) =
        dates.map { calendar.date(it).let { d -> "${d.monthValue}/${d.dayOfMonth}" } }

    private fun expand(rrule: String, start: Instant, end: Instant, excluding: Set<Instant> = emptySet()): List<Instant> {
        val rule = Recurrence.parse(rrule, cal)!!
        return RecurrenceExpander.occurrences(rule, start, calendar = cal, range = DateInterval(start, end), excluding = excluding)
    }

    // Parsing

    @Test fun parsesCommonRules() {
        val rule = assertNotNull(Recurrence.parse("RRULE:FREQ=MONTHLY;INTERVAL=2;BYDAY=2TU,-1FR;COUNT=6", cal))
        assertEquals(Frequency.MONTHLY, rule.frequency)
        assertEquals(2, rule.interval)
        assertEquals(6, rule.count)
        assertEquals(listOf(WeekdayRule(3, 2), WeekdayRule(6, -1)), rule.byWeekday)
    }

    @Test fun untilFormats() {
        val utc = assertNotNull(Recurrence.parse("RRULE:FREQ=DAILY;UNTIL=20261031T145959Z", cal))
        assertEquals(date(2026, 10, 31, 23, 59).plusSeconds(59), utc.until)
        val dateOnly = assertNotNull(Recurrence.parse("RRULE:FREQ=DAILY;UNTIL=20261031", cal))
        assertEquals(date(2026, 10, 31, 23, 59).plusSeconds(59), dateOnly.until)
    }

    @Test fun rejectsWhatItCannotExpand() {
        assertNull(Recurrence.parse("RRULE:FREQ=HOURLY", cal))
        assertNull(Recurrence.parse("RRULE:FREQ=YEARLY;BYWEEKNO=20", cal))
        assertNull(Recurrence.parse("RRULE:FREQ=WEEKLY;BYDAY=2MO", cal))
        assertNull(Recurrence.parse("RRULE:FREQ=MONTHLY;BYMONTHDAY=0", cal))
    }

    @Test fun exceptionDates() {
        val dates = Recurrence.exceptionDates(
            listOf(
                "EXDATE;TZID=Asia/Seoul:20261028T093000,20261104T093000",
                "EXDATE;VALUE=DATE:20261225",
                "EXDATE:20261111T003000Z",
            ),
            cal,
        )
        assertEquals(listOf(date(2026, 10, 28), date(2026, 11, 4), date(2026, 12, 25, 0, 0), date(2026, 11, 11)), dates)
    }

    // Expanding

    @Test fun weeklyOnSeveralDays() {
        val result = expand("RRULE:FREQ=WEEKLY;BYDAY=MO,WE", date(2026, 10, 26), date(2026, 11, 9))
        assertEquals(listOf("10/26", "10/28", "11/2", "11/4"), days(result))
    }

    @Test fun everyOtherWeek() {
        val result = expand("RRULE:FREQ=WEEKLY;INTERVAL=2;BYDAY=TU", date(2026, 10, 27), date(2026, 12, 1))
        assertEquals(listOf("10/27", "11/10", "11/24"), days(result))
    }

    @Test fun secondTuesdayAndLastFriday() {
        val second = expand("RRULE:FREQ=MONTHLY;BYDAY=2TU", date(2026, 10, 13), date(2027, 1, 1))
        assertEquals(listOf("10/13", "11/10", "12/8"), days(second))
        val last = expand("RRULE:FREQ=MONTHLY;BYDAY=-1FR", date(2026, 10, 30), date(2027, 1, 1))
        assertEquals(listOf("10/30", "11/27", "12/25"), days(last))
    }

    @Test fun the31stSkipsShortMonths() {
        val result = expand("RRULE:FREQ=MONTHLY", date(2026, 10, 31), date(2027, 4, 1))
        assertEquals(listOf("10/31", "12/31", "1/31", "3/31"), days(result))
    }

    @Test fun lastDayOfMonth() {
        val result = expand("RRULE:FREQ=MONTHLY;BYMONTHDAY=-1", date(2027, 1, 31), date(2027, 4, 1))
        assertEquals(listOf("1/31", "2/28", "3/31"), days(result))
    }

    @Test fun leapDayYearly() {
        val result = expand("RRULE:FREQ=YEARLY", date(2028, 2, 29), date(2033, 1, 1))
        assertEquals(listOf(2028, 2032), result.map { cal.date(it).year })
    }

    @Test fun countAndUntil() {
        val counted = expand("RRULE:FREQ=DAILY;COUNT=3", date(2026, 10, 26), date(2026, 12, 1))
        assertEquals(listOf("10/26", "10/27", "10/28"), days(counted))
        val until = expand("RRULE:FREQ=WEEKLY;UNTIL=20261109T003000Z", date(2026, 10, 26), date(2026, 12, 1))
        assertEquals(listOf("10/26", "11/2", "11/9"), days(until))
    }

    /** COUNT is spent from DTSTART, even for occurrences before the range asked about. */
    @Test fun countIsSpentBeforeTheRange() {
        val rule = Recurrence.parse("RRULE:FREQ=WEEKLY;COUNT=4", cal)!!
        val result = RecurrenceExpander.occurrences(
            rule, date(2026, 10, 5), calendar = cal, range = DateInterval(date(2026, 10, 20, 0, 0), date(2026, 12, 1)),
        )
        assertEquals(listOf("10/26"), days(result))
    }

    @Test fun weekdaysOnlyDaily() {
        val result = expand("RRULE:FREQ=DAILY;BYDAY=MO,TU,WE,TH,FR", date(2026, 10, 30), date(2026, 11, 4))
        assertEquals(listOf("10/30", "11/2", "11/3"), days(result))
    }

    @Test fun lastWeekdayOfMonthBySetPosition() {
        val result = expand("RRULE:FREQ=MONTHLY;BYDAY=MO,TU,WE,TH,FR;BYSETPOS=-1", date(2026, 10, 30), date(2027, 1, 1))
        assertEquals(listOf("10/30", "11/30", "12/31"), days(result))
    }

    @Test fun exceptionsAreLeftOut() {
        val result = expand("RRULE:FREQ=WEEKLY", date(2026, 10, 26), date(2026, 11, 17), excluding = setOf(date(2026, 11, 2)))
        assertEquals(listOf("10/26", "11/9", "11/16"), days(result))
    }

    /** DTSTART counts even when it does not fit the rule (a Monday start for a Tuesday rule). */
    @Test fun startAlwaysCounts() {
        val result = expand("RRULE:FREQ=WEEKLY;BYDAY=TU;COUNT=3", date(2026, 10, 26), date(2026, 12, 1))
        assertEquals(listOf("10/26", "10/27", "11/3"), days(result))
    }

    /** 9:00 in New York stays 9:00 local across the November DST change. */
    @Test fun wallClockHoldsAcrossDaylightSaving() {
        val ny = SimplifyCalendar(1, ZoneId.of("America/New_York"))
        val start = date(2026, 10, 30, 9, 0, ny)
        val rule = Recurrence.parse("RRULE:FREQ=DAILY;COUNT=4", ny)!!
        val result = RecurrenceExpander.occurrences(rule, start, calendar = ny, range = DateInterval(start, date(2026, 12, 1, calendar = ny)))
        assertEquals(listOf(9, 9, 9, 9), result.map { ny.zoned(it).hour })
        assertEquals(listOf("10/30", "10/31", "11/1", "11/2"), days(result, ny))
    }

    /** An occurrence that started before the range but is still going shows up. */
    @Test fun overlapUsesDuration() {
        val rule = Recurrence.parse("RRULE:FREQ=WEEKLY", cal)!!
        val start = date(2026, 10, 25, 22, 0)
        val result = RecurrenceExpander.occurrences(
            rule, start, Duration.ofHours(4), cal, DateInterval(date(2026, 11, 2, 0, 0), date(2026, 11, 3, 0, 0)),
        )
        assertEquals(listOf("11/1"), days(result))
    }

    /** Combinations the expander would get wrong are left to the provider. */
    @Test fun rejectsCombinationsItWouldGetWrong() {
        assertNull(Recurrence.parse("RRULE:FREQ=MONTHLY;BYDAY=FR;BYMONTHDAY=13", cal))
        assertNull(Recurrence.parse("RRULE:FREQ=YEARLY;BYDAY=MO", cal))
        assertNull(Recurrence.parse("RRULE:FREQ=YEARLY;BYMONTHDAY=1", cal))
        assertNull(Recurrence.parse("RRULE:FREQ=WEEKLY;BYMONTHDAY=1", cal))
        assertNotNull(Recurrence.parse("RRULE:FREQ=YEARLY;BYMONTH=5;BYMONTHDAY=8", cal))
    }

    /** Swift drops an empty value, so the rule is unreadable and the server expands it. */
    @Test fun anEmptyValueMakesTheRuleUnreadable() {
        assertNull(Recurrence.parse("RRULE:FREQ=WEEKLY;BYDAY=", cal))
        assertNull(Recurrence.parse("RRULE:FREQ=MONTHLY;BYMONTHDAY=", cal))
    }
}
