package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.EventDragItem
import dev.yoom.simplify.core.calendar.EventMove
import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Duration
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

/** Port of EventMoveTests.swift: dragging an event to another day, only its days change. */
class EventMoveTest {
    @Test fun allDayKeepsMidnights() {
        // 11/16–11/17 (ends at midnight after the 17th), dropped from the 16th onto the 20th.
        val days = EventMove.days(kst(11, 16), kst(11, 20), seoul)
        assertEquals(4, days)
        val moved = EventMove.shift(kst(11, 16), kst(11, 18), days, seoul)
        assertEquals(kst(11, 20), moved.first)
        assertEquals(kst(11, 22), moved.second)
    }

    @Test fun timedKeepsClockAndLength() {
        // Picked up anywhere in the day: the time of day of the drop day does not matter.
        val days = EventMove.days(kst(11, 16, 23, 30), kst(11, 13, 0, 5), seoul)
        assertEquals(-3, days)
        val moved = EventMove.shift(kst(11, 16, 9, 30), kst(11, 16, 11), days, seoul)
        assertEquals(kst(11, 13, 9, 30), moved.first)
        assertEquals(kst(11, 13, 11), moved.second)
    }

    @Test fun bandMovesFromTheDayPickedUp() {
        // A band over 11/16–11/18, picked up on its middle day (17th) and dropped on the 25th: it runs 11/24–11/26.
        val days = EventMove.days(kst(11, 17), kst(11, 25), seoul)
        assertEquals(8, days)
        val moved = EventMove.shift(kst(11, 16), kst(11, 19), days, seoul)
        assertEquals(kst(11, 24), moved.first)
        assertEquals(kst(11, 27), moved.second)
        // A timed band too: 11/16 22:00 → 11/18 08:00.
        val timed = EventMove.shift(kst(11, 16, 22), kst(11, 18, 8), days, seoul)
        assertEquals(kst(11, 24, 22), timed.first)
        assertEquals(kst(11, 26, 8), timed.second)
    }

    @Test fun daylightSavingKeepsClockTimes() {
        val newYork = SimplifyCalendar(1, ZoneId.of("America/New_York"))
        fun ny(month: Int, day: Int, hour: Int = 0) = newYork.instant(2026, month, day, hour)
        // Clocks go forward on Sunday 2026-03-08: 9 to 10 on the 6th becomes 9 to 10 on the 9th.
        val days = EventMove.days(ny(3, 6), ny(3, 9), newYork)
        assertEquals(3, days)
        val moved = EventMove.shift(ny(3, 6, 9), ny(3, 6, 10), days, newYork)
        assertEquals(ny(3, 9, 9), moved.first)
        assertEquals(ny(3, 9, 10), moved.second)
        assertEquals(Duration.ofSeconds(3 * 86400L - 3600), Duration.between(ny(3, 6, 9), moved.first))
        // All day across the change still runs midnight to midnight.
        val allDay = EventMove.shift(ny(3, 7), ny(3, 8), 1, newYork)
        assertEquals(ny(3, 8), allDay.first)
        assertEquals(ny(3, 9), allDay.second)
    }

    @Test fun sameDayIsNoMove() {
        assertEquals(0, EventMove.days(kst(11, 16, 1), kst(11, 16, 23), seoul))
        val moved = EventMove.shift(kst(11, 16, 9), kst(11, 16, 10), 0, seoul)
        assertEquals(kst(11, 16, 9), moved.first)
        assertEquals(kst(11, 16, 10), moved.second)
    }

    @Test fun dragItemReadsBack() {
        val item = EventDragItem("google:abc:20261116T090000Z", kst(11, 16))
        val data = SwiftJson.encodeToString(EventDragItem.serializer(), item)
        assertEquals(item, SwiftJson.decodeFromString(EventDragItem.serializer(), data))
    }
}
