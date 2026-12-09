package dev.yoom.simplify.core.recurrence

import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence.Frequency
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/** Turns a [Recurrence] into concrete start times. */
object RecurrenceExpander {
    /**
     * Start times of the occurrences that overlap [range], in order.
     *
     * [start] is the first occurrence (DTSTART) and always counts. [duration] lets an occurrence that began
     * before [range] still show. [calendar] is in the event's own zone, so wall-clock times hold across DST.
     * [excluding] holds starts removed by EXDATE or replaced by a moved occurrence.
     */
    fun occurrences(
        rule: Recurrence,
        start: Instant,
        duration: Duration = Duration.ZERO,
        calendar: SimplifyCalendar,
        range: DateInterval,
        excluding: Set<Instant> = emptySet(),
    ): List<Instant> {
        val zoned = calendar.zoned(start)
        val time = LocalTime.of(zoned.hour, zoned.minute, zoned.second)
        val first = periodStart(zoned.toLocalDate(), rule)
        val overlap = maxOf(duration, Duration.ofSeconds(1))

        val results = mutableListOf<Instant>()
        var produced = 0
        var startedDTSTART = false

        fun accept(date: Instant): Boolean {
            if (rule.until != null && date > rule.until) return false
            if (rule.count != null && produced >= rule.count) return false
            produced += 1
            if (date !in excluding && date < range.end && date + overlap > range.start) results += date
            return true
        }

        // 10,000 periods covers a daily rule for 27 years; anything longer is cut off.
        for (k in 0 until 10_000) {
            val period = advance(first, k.toLong() * rule.interval, rule.frequency)
            val periodStart = calendar.startOfDay(period)
            if (periodStart >= range.end && rule.count == null) break
            for (date in candidates(period, rule, calendar.date(start), time, calendar)) {
                if (date < start) continue
                if (!startedDTSTART) {
                    startedDTSTART = true
                    // DTSTART is the first occurrence even when it does not match the rule.
                    if (date != start && !accept(start)) return results
                }
                if (date >= range.end && rule.count == null) return results
                if (!accept(date)) return results
            }
            if (rule.until != null && periodStart > rule.until) break
            if (rule.count != null && produced >= rule.count) break
        }
        return results
    }

    // Periods

    private fun periodStart(day: LocalDate, rule: Recurrence): LocalDate = when (rule.frequency) {
        Frequency.DAILY -> day
        Frequency.WEEKLY -> day.with(TemporalAdjusters.previousOrSame(SimplifyCalendar.dayOfWeek(rule.weekStart)))
        Frequency.MONTHLY -> day.withDayOfMonth(1)
        Frequency.YEARLY -> day.withDayOfYear(1)
    }

    private fun advance(day: LocalDate, n: Long, frequency: Frequency): LocalDate = when (frequency) {
        Frequency.DAILY -> day.plusDays(n)
        Frequency.WEEKLY -> day.plusWeeks(n)
        Frequency.MONTHLY -> day.plusMonths(n)
        Frequency.YEARLY -> day.plusYears(n)
    }

    // Candidates within one period

    private fun candidates(period: LocalDate, rule: Recurrence, startDay: LocalDate, time: LocalTime, calendar: SimplifyCalendar): List<Instant> {
        var days: List<LocalDate> = when (rule.frequency) {
            Frequency.DAILY -> listOf(period)
            Frequency.WEEKLY -> {
                val weekdays = rule.byWeekday.map { it.weekday }.ifEmpty { listOf(SimplifyCalendar.weekday(startDay)) }
                (0L until 7L).map(period::plusDays).filter { SimplifyCalendar.weekday(it) in weekdays }
            }
            Frequency.MONTHLY -> days(period, rule, startDay.dayOfMonth)
            Frequency.YEARLY -> rule.byMonth.sorted().ifEmpty { listOf(startDay.monthValue) }
                .flatMap { days(LocalDate.of(period.year, it, 1), rule, startDay.dayOfMonth) }
        }

        // Filters that narrow a coarser frequency (a daily rule only in June, or only on weekdays).
        if (rule.byMonth.isNotEmpty() && rule.frequency != Frequency.YEARLY) days = days.filter { it.monthValue in rule.byMonth }
        if (rule.frequency == Frequency.DAILY) {
            if (rule.byWeekday.isNotEmpty()) {
                val weekdays = rule.byWeekday.map { it.weekday }
                days = days.filter { SimplifyCalendar.weekday(it) in weekdays }
            }
            if (rule.byMonthDay.isNotEmpty()) {
                days = days.filter { day ->
                    val length = day.lengthOfMonth()
                    rule.byMonthDay.any { (if (it > 0) it else length + 1 + it) == day.dayOfMonth }
                }
            }
        }

        var dates = days.map { ZonedDateTime.of(it, time, calendar.zone).toInstant() }.sorted()
        if (rule.bySetPosition.isNotEmpty()) {
            dates = rule.bySetPosition.mapNotNull { pos -> dates.getOrNull(if (pos > 0) pos - 1 else dates.size + pos) }.sorted()
        }
        return dates
    }

    /** The days of one month a monthly (or yearly-by-month) rule lands on. */
    private fun days(monthStart: LocalDate, rule: Recurrence, defaultDay: Int): List<LocalDate> {
        val length = monthStart.lengthOfMonth()
        if (rule.byMonthDay.isNotEmpty()) {
            // A day the month lacks (the 31st in April) is skipped, as RFC 5545 says.
            return rule.byMonthDay.map { if (it > 0) it else length + 1 + it }.toSet()
                .filter { it in 1..length }.sorted().map(monthStart::withDayOfMonth)
        }
        if (rule.byWeekday.isNotEmpty()) {
            val result = sortedSetOf<Int>()
            for (weekdayRule in rule.byWeekday) {
                val matches = (1..length).filter { SimplifyCalendar.weekday(monthStart.withDayOfMonth(it)) == weekdayRule.weekday }
                val ordinal = weekdayRule.ordinal
                if (ordinal != null) {
                    matches.getOrNull(if (ordinal > 0) ordinal - 1 else matches.size + ordinal)?.let { result += it }
                } else {
                    result += matches
                }
            }
            return result.map(monthStart::withDayOfMonth)
        }
        return if (defaultDay <= length) listOf(monthStart.withDayOfMonth(defaultDay)) else emptyList()
    }
}
