package dev.yoom.simplify.core.period

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.WeekFields

/**
 * Swift's `Calendar.simplify`: Gregorian, weeks from Sunday (1) or Monday (2) as 설정 says, week 1 is the
 * week holding 1 January, in one fixed time zone. Instants stand in for Swift's `Date`.
 * When the zone or the start day changes, build a new calendar and carry dates across by year, month and day.
 */
data class SimplifyCalendar(val firstWeekday: Int = 1, val zone: ZoneId = ZoneId.systemDefault()) {
    init { require(firstWeekday == 1 || firstWeekday == 2) }

    /** Weeks as this calendar starts them; `minimumDaysInFirstWeek = 1`. */
    val weekFields: WeekFields = WeekFields.of(if (firstWeekday == 2) DayOfWeek.MONDAY else DayOfWeek.SUNDAY, 1)

    /** The weekdays of a row from its first day, as Swift weekday numbers (1 = Sunday). */
    val weekdaysInOrder: List<Int> get() = (0 until 7).map { (firstWeekday - 1 + it) % 7 + 1 }

    fun date(instant: Instant): LocalDate = instant.atZone(zone).toLocalDate()

    fun zoned(instant: Instant): ZonedDateTime = instant.atZone(zone)

    /** First instant of that day; where daylight saving starts at midnight this is 01:00. */
    fun startOfDay(day: LocalDate): Instant = day.atStartOfDay(zone).toInstant()

    fun startOfDay(instant: Instant): Instant = startOfDay(date(instant))

    /** Local wall time to an instant, as Swift's `calendar.date(from: DateComponents(...))`. */
    fun instant(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0, second: Int = 0): Instant =
        ZonedDateTime.of(year, month, day, hour, minute, second, 0, zone).toInstant()

    /** This calendar in the zone [id] names; unchanged when [id] is null or no zone (Swift's `cal.timeZone = zone`). */
    fun inZone(id: String?): SimplifyCalendar = zoneOrNull(id)?.let { copy(zone = it) } ?: this

    /** `calendar.date(byAdding: .day, value: days, to:)`: the same wall-clock time [days] later. */
    fun addDays(instant: Instant, days: Long): Instant = zoned(instant).plusDays(days).toInstant()

    /** `calendar.dateComponents([.day], from:, to:).day`: whole days on the wall clock, truncated. */
    fun daysBetween(from: Instant, to: Instant): Int = ChronoUnit.DAYS.between(zoned(from), zoned(to)).toInt()

    /**
     * Swift's `date(bySettingHour:minute:second:of:)`: a wall time that daylight saving skips becomes the
     * moment the clocks jump (02:30 → 03:00), where `ZonedDateTime.of` would shift it by the gap (03:30).
     */
    fun wallTime(day: LocalDate, time: LocalTime): Instant {
        val local = LocalDateTime.of(day, time)
        val rules = zone.rules
        return if (rules.getValidOffsets(local).isEmpty()) rules.getTransition(local).instant
        else ZonedDateTime.of(local, zone).toInstant()
    }

    /** First day of the week holding [day]. */
    fun weekStart(day: LocalDate): LocalDate = day.with(weekFields.dayOfWeek(), 1)

    companion object {
        /** Swift weekday number (1 = Sunday … 7 = Saturday). */
        fun weekday(day: LocalDate): Int = day.dayOfWeek.value % 7 + 1

        /** `일` for 1 (Sunday) to `토` for 7. */
        fun weekdayName(weekday: Int): String = listOf("일", "월", "화", "수", "목", "금", "토")[weekday - 1]

        /** Week keys are always numbered in Sunday weeks. */
        val sundayWeeks: WeekFields = WeekFields.of(DayOfWeek.SUNDAY, 1)

        /** Swift weekday number (1 = Sunday) to [DayOfWeek]. */
        fun dayOfWeek(weekday: Int): DayOfWeek = DayOfWeek.of((weekday + 5) % 7 + 1)

        /** Swift's `TimeZone(identifier:)`: null for null or an unknown id. */
        fun zoneOrNull(id: String?): ZoneId? =
            id?.let { runCatching { ZoneId.of(it) }.getOrNull() }?.takeIf { it !is ZoneOffset }
    }
}

/** Foundation's `DateInterval`: from [start] up to [end], exclusive. */
data class DateInterval(val start: Instant, val end: Instant)
