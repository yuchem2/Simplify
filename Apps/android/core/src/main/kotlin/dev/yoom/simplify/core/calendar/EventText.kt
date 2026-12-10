package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** How an event's time and repeat read in words (Swift's `DateText` and `EventText`). */
object EventText {
    private val formatters = ConcurrentHashMap<String, DateTimeFormatter>()

    /** [date] in [pattern] (`a h:mm`), in Korean, in [calendar]'s zone. */
    fun format(date: Instant, pattern: String, calendar: SimplifyCalendar): String =
        formatters.getOrPut(pattern) { DateTimeFormatter.ofPattern(pattern, Locale.KOREAN) }.format(calendar.zoned(date))

    /** `오후 7:00` */
    fun clock(date: Instant, calendar: SimplifyCalendar) = format(date, "a h:mm", calendar)

    /** `19:00`, for tight places such as day cells. */
    fun shortClock(date: Instant, calendar: SimplifyCalendar) = format(date, "HH:mm", calendar)

    /** `10월 28일 (수)`, with the year when it is not this year. */
    fun day(date: Instant, calendar: SimplifyCalendar, now: Instant = Instant.now()): String =
        format(date, if (calendar.date(now).year == calendar.date(date).year) "M월 d일 (E)" else "yyyy년 M월 d일 (E)", calendar)

    /** `10월 28일 (수) 오후 7:00 – 8:00`, `10월 22일 (목) – 23일 (금) 종일`; a reminder shows its time alone. */
    fun `when`(occurrence: EventOccurrence, isReminder: Boolean, calendar: SimplifyCalendar, now: Instant = Instant.now()): String {
        val start = occurrence.start
        if (occurrence.isAllDay) {
            val last = calendar.addDays(occurrence.end, -1)
            if (calendar.startOfDay(last) == calendar.startOfDay(start) || last <= start) return day(start, calendar, now) + " 종일"
            return "${day(start, calendar, now)} – ${day(last, calendar, now)} 종일"
        }
        if (isReminder || occurrence.end <= start) return "${day(start, calendar, now)} ${clock(start, calendar)}"
        // An event ending at midnight ends on the day it started.
        val endDay = occurrence.end.minusSeconds(1)
        if (calendar.date(endDay) == calendar.date(start)) {
            return "${day(start, calendar, now)} ${clock(start, calendar)} – ${clock(occurrence.end, calendar)}"
        }
        return "${day(start, calendar, now)} ${clock(start, calendar)} – ${day(occurrence.end, calendar, now)} ${clock(occurrence.end, calendar)}"
    }

    /**
     * `매주 (수요일)` with where it ends (`12월 16일까지`, `10회`), `반복 (사용자 지정)`, or null for an event
     * that does not repeat.
     */
    fun repeats(event: EventSnapshot, start: Instant, calendar: SimplifyCalendar, now: Instant = Instant.now()): Pair<String, String?>? {
        if (event.recurringEventID != null) return "반복 일정 중 이날만 바뀐 일정" to null
        if (event.recurrenceUnsupported) return "반복 (사용자 지정)" to null
        val recurrence = event.recurrence ?: return null
        val choice = EventEditor.RepeatChoice.of(recurrence, start, calendar)
        if (choice == EventEditor.RepeatChoice.CUSTOM) return "반복 (사용자 지정)" to null
        val end = when (val e = RepeatEnd.of(event, calendar)) {
            RepeatEnd.Never -> null
            is RepeatEnd.Until -> endDay(e.day, calendar, now) + "까지"
            is RepeatEnd.Count -> "${e.count}회"
        }
        return choice.label(start, calendar) to end
    }

    /** `12월 16일`, with the year when it is more than about ten months off. */
    fun endDay(date: Instant, calendar: SimplifyCalendar, now: Instant = Instant.now()): String {
        val near = abs(Duration.between(now, date).seconds) < 300 * 86_400L
        return format(date, if (near) "M월 d일" else "yyyy년 M월 d일", calendar)
    }

    /** `12.9 수 12:30`, the day part or the time part alone where the row says the rest (the phone's event sheet). */
    fun stamp(date: Instant, day: Boolean, time: Boolean, calendar: SimplifyCalendar): String = listOfNotNull(
        if (day) format(date, "M.d E", calendar) else null,
        if (time) shortClock(date, calendar) else null,
    ).joinToString(" ")
}
