package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.sync.codePointCompare

import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.RecurrenceExpander
import java.time.Duration
import java.time.Instant

/** Turns stored events into the occurrences that fall in a range, and lays them out by day. */
object OccurrenceBuilder {
    /**
     * Every occurrence overlapping [range], sorted by start (all-day first on the same start).
     * Series are expanded with their rule, minus EXDATEs and occurrences that were moved or cancelled;
     * moved ones then appear at their new time.
     */
    fun occurrences(events: List<EventSnapshot>, range: DateInterval, calendar: SimplifyCalendar): List<EventOccurrence> {
        // Occurrences of a series that were changed or cancelled, keyed by series.
        val replaced = mutableMapOf<String, MutableSet<Instant>>()
        for (event in events) {
            val series = event.recurringEventID ?: continue
            val original = originalStart(event, calendar) ?: continue
            replaced.getOrPut(seriesKey(event.sourceID, series)) { mutableSetOf() } += original
        }

        val result = mutableListOf<EventOccurrence>()
        for (event in events) {
            if (event.isCancelled) continue
            val (start, end) = span(event, calendar) ?: continue
            val isSeries = (event.recurrence != null || event.recurrenceUnsupported) && event.recurringEventID == null
            // A series whose rule cannot be expanded shows only through its stored occurrences.
            if (isSeries && event.recurrenceUnsupported) continue
            var rule = event.recurrence
            if (isSeries && rule != null) {
                val zoned = if (event.isAllDay) calendar else calendar.inZone(event.timeZone)
                val duration = Duration.between(start, end)
                val replacedStarts = replaced[seriesKey(event.sourceID, event.remoteID)].orEmpty()
                val starts: List<Instant>
                if (event.isAllDay) {
                    // All-day rule dates were read in UTC; compare by calendar day so they hold in any zone.
                    val until = rule.until
                    val lastDay = until?.let { DayKey.date(DayKey.key(it, DayKey.utc), calendar) }
                    if (lastDay != null) rule = rule.copy(until = calendar.addDays(lastDay, 1).minusSeconds(1))
                    val skipDays = event.exceptionDates.map { DayKey.key(it, DayKey.utc) }.toSet() +
                        replacedStarts.map { DayKey.key(it, calendar) }
                    starts = RecurrenceExpander.occurrences(rule, start, duration, zoned, range)
                        .filter { DayKey.key(it, calendar) !in skipDays }
                } else {
                    val skip = event.exceptionDates.toSet() + replacedStarts
                    starts = RecurrenceExpander.occurrences(rule, start, duration, zoned, range, skip)
                }
                for (occurrenceStart in starts) {
                    val occurrenceEnd = if (event.isAllDay) {
                        calendar.addDays(occurrenceStart, dayCount(start, end, calendar).toLong())
                    } else {
                        occurrenceStart + duration
                    }
                    result += occurrence(event, occurrenceStart, occurrenceEnd)
                }
            } else if (start < range.end && maxOf(end, start.plusSeconds(1)) > range.start) {
                result += occurrence(event, start, end)
            }
        }
        return result.sortedWith(compareBy<EventOccurrence>({ it.start }, { if (it.isAllDay) 0 else 1 }).thenComparator { a, b -> codePointCompare(a.title, b.title) })
    }

    /** One entry of a day cell or day list. [continuesFromPrevious]/[continuesToNext]: a band from an earlier / to a later day. */
    data class Slot(val occurrence: EventOccurrence, val continuesFromPrevious: Boolean, val continuesToNext: Boolean)

    /**
     * Occurrences for each of [days]: bands (all-day or a day or longer) on every day they cover, then
     * timed events on the day they start, then completed reminders.
     */
    fun byDay(occurrences: List<EventOccurrence>, days: List<Instant>, calendar: SimplifyCalendar): Map<Instant, List<Slot>> {
        val result = mutableMapOf<Instant, List<Slot>>()
        for (day in days) {
            val dayEnd = calendar.addDays(day, 1)
            val bands = mutableListOf<Slot>()
            val timed = mutableListOf<Slot>()
            for (occurrence in occurrences) {
                if (occurrence.isBand) {
                    if (!(occurrence.start < dayEnd && occurrence.end > day)) continue
                    bands += Slot(occurrence, continuesFromPrevious = (occurrence.start < day), continuesToNext = (occurrence.end > dayEnd))
                } else if (occurrence.start >= day && occurrence.start < dayEnd) {
                    timed += Slot(occurrence, continuesFromPrevious = false, continuesToNext = false)
                }
            }
            // Earlier, then longer bands first. Views keep a band on one row through the week with `BandLanes`.
            bands.sortWith(compareBy<Slot> { it.occurrence.start }.thenByDescending { it.occurrence.end })
            val slots = bands + timed
            result[day] = slots.filter { !it.occurrence.isCompleted } + slots.filter { it.occurrence.isCompleted }
        }
        return result
    }

    private fun seriesKey(source: String, remote: String) = source + "\u001F" + remote

    private fun span(event: EventSnapshot, calendar: SimplifyCalendar): Pair<Instant, Instant>? {
        if (event.isAllDay) {
            val start = event.startDay?.let { DayKey.date(it, calendar) } ?: return null
            val nextDay = calendar.addDays(start, 1)
            val end = event.endDay?.let { DayKey.date(it, calendar) } ?: nextDay
            return start to maxOf(end, nextDay)
        }
        val start = event.start ?: return null
        return start to maxOf(event.end ?: start, start)
    }

    private fun originalStart(event: EventSnapshot, calendar: SimplifyCalendar): Instant? {
        val day = event.originalStartDay ?: return event.originalStart
        return DayKey.date(day, calendar)
    }

    private fun dayCount(start: Instant, end: Instant, calendar: SimplifyCalendar) = maxOf(1, calendar.daysBetween(start, end))

    private fun occurrence(event: EventSnapshot, start: Instant, end: Instant) = EventOccurrence(
        id = event.id + "@" + start.epochSecond, eventID = event.id, sourceID = event.sourceID, title = event.title,
        location = event.location, isAllDay = event.isAllDay, start = start, end = end, isCompleted = event.isCompleted,
    )
}
