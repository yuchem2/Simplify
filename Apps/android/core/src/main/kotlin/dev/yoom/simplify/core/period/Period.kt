package dev.yoom.simplify.core.period

import java.time.Instant
import java.time.LocalDate
import java.util.Locale

/** How long a diary page lasts: one day, one week, or one month. Raw values match Swift's `PeriodScope`. */
enum class PeriodScope(val raw: String) {
    DAY("day"), WEEK("week"), MONTH("month");

    companion object {
        fun of(raw: String): PeriodScope? = entries.firstOrNull { it.raw == raw }
    }
}

/**
 * A day, week or month that memos and ToDos belong to.
 *
 * [key] is the stable storage id: `2026-10-26`, `2026-W44` (the week's number in its year), `2026-10`.
 * Week numbers are always counted in Sunday weeks, whatever day the calendar starts weeks on, so a
 * week memo stays with the week it shares six days with when the start day changes.
 * Equality is scope + start, as in Swift.
 */
class Period private constructor(val scope: PeriodScope, val firstDay: LocalDate, val calendar: SimplifyCalendar) {

    constructor(containing: Instant, scope: PeriodScope, calendar: SimplifyCalendar) :
        this(scope, firstDayOf(calendar.date(containing), scope, calendar), calendar)

    constructor(containing: LocalDate, scope: PeriodScope, calendar: SimplifyCalendar) :
        this(scope, firstDayOf(containing, scope, calendar), calendar)

    /** The first instant of the period. */
    val start: Instant get() = calendar.startOfDay(firstDay)

    /** The first instant after the period. */
    val end: Instant get() = calendar.startOfDay(nextFirstDay(1))

    fun contains(instant: Instant): Boolean = instant >= start && instant < end

    /** The period [offset] steps away of the same scope; negative goes back. */
    fun advanced(offset: Int): Period = Period(scope, nextFirstDay(offset), calendar)

    /** Every day in the period, each at its start of day. */
    val days: List<Instant> get() = localDays.map(calendar::startOfDay)

    val localDays: List<LocalDate>
        get() {
            val last = nextFirstDay(1)
            return generateSequence(firstDay) { it.plusDays(1) }.takeWhile { it < last }.toList()
        }

    val key: String
        get() = when (scope) {
            PeriodScope.DAY -> String.format(Locale.ROOT, "%04d-%02d-%02d", firstDay.year, firstDay.monthValue, firstDay.dayOfMonth)
            PeriodScope.WEEK -> {
                // The Sunday week this week starts in; the same week for Sunday-first calendars.
                val w = SimplifyCalendar.sundayWeeks
                String.format(Locale.ROOT, "%04d-W%02d", firstDay.get(w.weekBasedYear()), firstDay.get(w.weekOfWeekBasedYear()))
            }
            PeriodScope.MONTH -> String.format(Locale.ROOT, "%04d-%02d", firstDay.year, firstDay.monthValue)
        }

    /** Heading: `10월 26일 월요일`, `10월 4주차`, `2026년 10월`. */
    val title: String
        get() = when (scope) {
            PeriodScope.DAY -> "${firstDay.monthValue}월 ${firstDay.dayOfMonth}일 " +
                "${SimplifyCalendar.weekdayName(SimplifyCalendar.weekday(firstDay))}요일"
            PeriodScope.WEEK -> "${firstDay.monthValue}월 ${weekOfMonth}주차"
            PeriodScope.MONTH -> "${firstDay.year}년 ${firstDay.monthValue}월"
        }

    /** For a week: its days as `10.26 – 11.1`. Empty for other scopes. */
    val rangeText: String
        get() {
            if (scope != PeriodScope.WEEK) return ""
            val last = nextFirstDay(1).minusDays(1)
            return "${firstDay.monthValue}.${firstDay.dayOfMonth} – ${last.monthValue}.${last.dayOfMonth}"
        }

    /** A week is named after the month its first day falls in, numbered by that weekday's count in the month. */
    val weekOfMonth: Int get() = (firstDay.dayOfMonth - 1) / 7 + 1

    private fun nextFirstDay(offset: Int): LocalDate = when (scope) {
        PeriodScope.DAY -> firstDay.plusDays(offset.toLong())
        PeriodScope.WEEK -> firstDay.plusWeeks(offset.toLong())
        PeriodScope.MONTH -> firstDay.plusMonths(offset.toLong())
    }

    override fun equals(other: Any?): Boolean = other is Period && other.scope == scope && other.start == start
    override fun hashCode(): Int = 31 * scope.hashCode() + start.hashCode()
    override fun toString(): String = "Period($scope $key)"

    companion object {
        private fun firstDayOf(day: LocalDate, scope: PeriodScope, calendar: SimplifyCalendar): LocalDate = when (scope) {
            PeriodScope.DAY -> day
            PeriodScope.WEEK -> calendar.weekStart(day)
            PeriodScope.MONTH -> day.withDayOfMonth(1)
        }

        /** The period a stored [key] names, or null for a key that does not parse. */
        fun of(key: String, scope: PeriodScope, calendar: SimplifyCalendar): Period? {
            val parts = key.split("-")
            val day: LocalDate = try {
                when (scope) {
                    PeriodScope.DAY -> {
                        if (parts.size != 3) return null
                        LocalDate.of(parts[0].toInt(), parts[1].toInt(), parts[2].toInt())
                    }
                    PeriodScope.WEEK -> {
                        if (parts.size != 2 || !parts[1].startsWith("W")) return null
                        val w = SimplifyCalendar.sundayWeeks
                        val sunday = LocalDate.of(parts[0].toInt(), 1, 1)
                            .with(w.weekBasedYear(), parts[0].toLong())
                            .with(w.weekOfWeekBasedYear(), parts[1].drop(1).toLong())
                            .with(w.dayOfWeek(), 1)
                        // The week that starts within that Sunday week.
                        sunday.plusDays((calendar.firstWeekday - 1).toLong())
                    }
                    PeriodScope.MONTH -> {
                        if (parts.size != 2) return null
                        LocalDate.of(parts[0].toInt(), parts[1].toInt(), 1)
                    }
                }
            } catch (_: RuntimeException) {
                return null
            }
            return Period(day, scope, calendar).takeIf { it.key == key }
        }
    }
}

/** The weeks that cover a month, from the calendar's first weekday, as the month view shows them (4 to 6 rows). */
class MonthGrid(month: Instant, calendar: SimplifyCalendar) {
    val month: Period = Period(month, PeriodScope.MONTH, calendar)

    /** Each row holds seven days from the first weekday, at their start of day. */
    val weeks: List<List<Instant>> = run {
        val rows = mutableListOf<List<Instant>>()
        var week = Period(this.month.start, PeriodScope.WEEK, calendar)
        while (week.start < this.month.end) {
            rows += week.days
            week = week.advanced(1)
        }
        rows
    }

    fun isInMonth(day: Instant): Boolean = month.contains(day)
}

/** Whole weeks from the week of 1 January to the week of 31 December of [year] (Swift's `AppModel.yearDays`). */
fun SimplifyCalendar.yearDays(year: Int): List<Instant> {
    val first = weekStart(LocalDate.of(year, 1, 1))
    val last = weekStart(LocalDate.of(year, 12, 31)).plusDays(6)
    return generateSequence(first) { it.plusDays(1) }.takeWhile { it <= last }.map(::startOfDay).toList()
}
