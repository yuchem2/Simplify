package dev.yoom.simplify.core.recurrence

import dev.yoom.simplify.core.calendar.SwiftDateSerializer
import dev.yoom.simplify.core.period.SimplifyCalendar
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * A repeat rule, independent of any calendar service.
 *
 * Covers what people make in Google Calendar and Apple Calendar: every N days, weeks, months or
 * years, on chosen weekdays or month days, "the 2nd Tuesday" or "the last Friday", ending after a
 * count or on a date. Rules outside this subset fail to parse; their occurrences come from the service.
 * JSON matches Swift's `Recurrence`.
 */
@Serializable
data class Recurrence(
    val frequency: Frequency,
    val interval: Int = 1,
    val count: Int? = null,
    /** The last moment an occurrence may start (inclusive). */
    @Serializable(with = SwiftDateSerializer::class) val until: Instant? = null,
    val byWeekday: List<WeekdayRule> = emptyList(),
    /** 1…31, or -1 for the last day of the month. */
    val byMonthDay: List<Int> = emptyList(),
    val byMonth: List<Int> = emptyList(),
    /** Picks from each period's candidates in order: 1 = first, -1 = last. */
    val bySetPosition: List<Int> = emptyList(),
    /** The weekday a week starts on, for weekly rules with an interval (1 = Sunday, 2 = Monday). */
    val weekStart: Int = 2,
) {
    @Serializable
    enum class Frequency {
        @SerialName("daily") DAILY,
        @SerialName("weekly") WEEKLY,
        @SerialName("monthly") MONTHLY,
        @SerialName("yearly") YEARLY,
    }

    /** A weekday (1 = Sunday … 7 = Saturday), optionally numbered in the month: 2 is "the 2nd", -1 "the last". */
    @Serializable
    data class WeekdayRule(val weekday: Int, val ordinal: Int? = null)

    companion object {
        private val weekdayCodes = mapOf("SU" to 1, "MO" to 2, "TU" to 3, "WE" to 4, "TH" to 5, "FR" to 6, "SA" to 7)

        /**
         * Parses an `RRULE` line (`RRULE:FREQ=WEEKLY;BYDAY=MO,WE`), or null when the rule uses parts this
         * engine does not expand. A floating or date-only `UNTIL` is read in [calendar]'s zone.
         */
        fun parse(line: String, calendar: SimplifyCalendar): Recurrence? {
            val body = line.removePrefix("RRULE:")
            val parts = mutableMapOf<String, String>()
            for (pair in body.split(";").filter { it.isNotEmpty() }) {
                val kv = pair.split("=", limit = 2)
                // Swift's split drops empty pieces, so `BYDAY=` has no value and the rule is unreadable.
                if (kv.size != 2 || kv[0].isEmpty() || kv[1].isEmpty()) return null
                parts[kv[0].uppercase()] = kv[1]
            }
            val frequency = parts.remove("FREQ")?.let { f -> Frequency.entries.firstOrNull { it.name == f.uppercase() } }
                ?: return null
            var interval = 1
            var count: Int? = null
            var until: Instant? = null
            val byWeekday = mutableListOf<WeekdayRule>()
            val byMonthDay = mutableListOf<Int>()
            val byMonth = mutableListOf<Int>()
            val bySetPosition = mutableListOf<Int>()
            var weekStart = 2

            parts.remove("INTERVAL")?.let { interval = it.toIntOrNull()?.takeIf { n -> n > 0 } ?: return null }
            parts.remove("COUNT")?.let { count = it.toIntOrNull()?.takeIf { n -> n > 0 } ?: return null }
            parts.remove("UNTIL")?.let { until = parseDateTime(it, calendar, dateOnlyMeansEndOfDay = true) ?: return null }
            parts.remove("BYDAY")?.let { value ->
                for (code in value.split(",").filter { it.isNotEmpty() }) byWeekday += parseWeekday(code) ?: return null
            }
            parts.remove("BYMONTHDAY")?.let { value ->
                for (n in value.split(",").filter { it.isNotEmpty() }) {
                    byMonthDay += n.toIntOrNull()?.takeIf { it != 0 && it in -31..31 } ?: return null
                }
            }
            parts.remove("BYMONTH")?.let { value ->
                for (n in value.split(",").filter { it.isNotEmpty() }) byMonth += n.toIntOrNull()?.takeIf { it in 1..12 } ?: return null
            }
            parts.remove("BYSETPOS")?.let { value ->
                for (n in value.split(",").filter { it.isNotEmpty() }) bySetPosition += n.toIntOrNull()?.takeIf { it != 0 } ?: return null
            }
            parts.remove("WKST")?.let { weekStart = weekdayCodes[it.uppercase()] ?: return null }
            // BYHOUR, BYWEEKNO, BYYEARDAY and friends are left to the service.
            if (parts.isNotEmpty()) return null
            // Combinations the expander would get wrong go to the service instead.
            if (byWeekday.any { it.ordinal != null }) {
                // Numbered weekdays only inside a month.
                if (!(frequency == Frequency.MONTHLY || (frequency == Frequency.YEARLY && byMonth.isNotEmpty()))) return null
            }
            // "Friday the 13th" style rules intersect weekday and month day; not expanded here.
            if (byWeekday.isNotEmpty() && byMonthDay.isNotEmpty() && frequency != Frequency.DAILY) return null
            // Yearly weekday or month-day rules without months mean "across the whole year".
            if (frequency == Frequency.YEARLY && byMonth.isEmpty() && (byWeekday.isNotEmpty() || byMonthDay.isNotEmpty())) return null
            if (frequency == Frequency.WEEKLY && byMonthDay.isNotEmpty()) return null
            return Recurrence(frequency, interval, count, until, byWeekday, byMonthDay, byMonth, bySetPosition, weekStart)
        }

        private fun parseWeekday(code: String): WeekdayRule? {
            val upper = code.uppercase()
            if (upper.length < 2) return null
            val weekday = weekdayCodes[upper.takeLast(2)] ?: return null
            val prefix = upper.dropLast(2)
            if (prefix.isEmpty()) return WeekdayRule(weekday)
            // Swift's Int() takes a leading `+` too.
            val ordinal = prefix.toIntOrNull()?.takeIf { it != 0 && it in -5..5 } ?: return null
            return WeekdayRule(weekday, ordinal)
        }

        /** `20261026T093000Z` (UTC), `20261026T093000` (in [calendar]'s zone) or `20261026` (a date). */
        fun parseDateTime(value: String, calendar: SimplifyCalendar, dateOnlyMeansEndOfDay: Boolean = false): Instant? {
            val digits = value.filter { it.isDigit() }
            if (digits.length != 8 && digits.length != 14) return null
            fun int(from: Int, length: Int) = digits.substring(from, from + length).toInt()
            return try {
                if (digits.length == 14) {
                    val local = LocalDateTime.of(int(0, 4), int(4, 2), int(6, 2), int(8, 2), int(10, 2), int(12, 2))
                    local.atZone(if (value.endsWith("Z")) ZoneOffset.UTC else calendar.zone).toInstant()
                } else if (dateOnlyMeansEndOfDay) {
                    calendar.instant(int(0, 4), int(4, 2), int(6, 2), 23, 59, 59)
                } else {
                    calendar.instant(int(0, 4), int(4, 2), int(6, 2))
                }
            } catch (_: java.time.DateTimeException) {
                // shortcut: Foundation rolls an impossible date (11/31) over; refused here. Never seen from a server.
                null
            }
        }

        /** Reads `EXDATE` lines into instants. Date-only values become the start of that day in [calendar]. */
        fun exceptionDates(lines: List<String>, calendar: SimplifyCalendar): List<Instant> {
            val dates = mutableListOf<Instant>()
            for (line in lines) {
                if (!line.uppercase().startsWith("EXDATE")) continue
                val colon = line.indexOf(':').takeIf { it >= 0 } ?: continue
                var cal = calendar
                for (param in line.substring(0, colon).split(";").filter { it.isNotEmpty() }.drop(1)) {
                    if (param.uppercase().startsWith("TZID=")) cal = cal.inZone(param.drop(5))
                }
                for (value in line.substring(colon + 1).split(",").filter { it.isNotEmpty() }) {
                    parseDateTime(value, cal)?.let { dates += it }
                }
            }
            return dates
        }
    }
}
