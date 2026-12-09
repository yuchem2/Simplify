package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.period.SimplifyCalendar
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.temporal.ChronoUnit

/** An event dragged from one day to another: it keeps its times and its length, and only its days change. */
object EventMove {
    /** Whole days from the day the event was picked up on to the day it was dropped on. */
    fun days(grabbed: Instant, dropped: Instant, calendar: SimplifyCalendar): Int =
        ChronoUnit.DAYS.between(calendar.date(grabbed), calendar.date(dropped)).toInt()

    /**
     * [start] and [end] moved by [days] on the calendar, so clock times stay as they were across a
     * daylight-saving change, and an all-day event still starts and ends at midnight.
     */
    fun shift(start: Instant, end: Instant, days: Int, calendar: SimplifyCalendar): Pair<Instant, Instant> {
        if (days == 0) return start to end
        val movedStart = calendar.addDays(start, days.toLong())
        return movedStart to maxOf(movedStart, calendar.addDays(end, days.toLong()))
    }
}

/** What an event row carries while it is dragged: the occurrence, and the day whose row was picked up (a band shows on several). */
@Serializable
data class EventDragItem(
    val occurrenceID: String,
    @Serializable(with = SwiftDateSerializer::class) val day: Instant,
)
