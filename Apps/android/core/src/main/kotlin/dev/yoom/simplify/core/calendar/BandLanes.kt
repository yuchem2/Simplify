package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.sync.codePointCompare

import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Instant

/**
 * Rows for the bands of one week, so a band keeps the same row on every day it covers.
 *
 * Bands are placed open first, then by start, longer first on the same start; each takes the lowest
 * row free on all its days, so a row a band leaves is picked up by the next one to start.
 * [days] are the week's days in order; occurrences that are not bands are ignored.
 */
class BandLanes(occurrences: List<EventOccurrence>, days: List<Instant>, calendar: SimplifyCalendar) {
    /** One band in the week: its row and the first and last day it covers (0 = the week's first day). */
    data class Placement(val occurrence: EventOccurrence, val lane: Int, val firstDay: Int, val lastDay: Int)

    /** In placing order. */
    val placements: List<Placement>
    /** How many rows the week uses. */
    val count: Int
    private val lanes: Map<String, Int>

    init {
        val bands = occurrences.filter { it.isBand }.sortedWith(
            compareBy<EventOccurrence> { if (it.isCompleted) 1 else 0 }.thenBy { it.start }.thenByDescending { it.end }
                .thenComparator { a, b -> codePointCompare(a.title, b.title) }.thenBy { it.id },
        )
        val dayEnds = days.map { calendar.addDays(it, 1) }
        val taken = mutableListOf<BooleanArray>()
        val placed = mutableListOf<Placement>()
        for (band in bands) {
            val covered = days.indices.filter { band.start < dayEnds[it] && band.end > days[it] }
            val first = covered.firstOrNull() ?: continue
            val last = covered.last()
            var lane = 0
            while (lane < taken.size && (first..last).any { taken[lane][it] }) lane += 1
            if (lane == taken.size) taken += BooleanArray(days.size)
            for (day in first..last) taken[lane][day] = true
            placed += Placement(band, lane, first, last)
        }
        placements = placed
        count = taken.size
        lanes = placed.reversed().associate { it.occurrence.id to it.lane } // first placement wins
    }

    fun lane(occurrence: EventOccurrence): Int? = lanes[occurrence.id]

    /** A day's slots with its bands at their rows, null where a row is free that day, then the rest in their given order. */
    fun rows(slots: List<OccurrenceBuilder.Slot>): List<OccurrenceBuilder.Slot?> {
        val placed = mutableListOf<OccurrenceBuilder.Slot?>()
        val rest = mutableListOf<OccurrenceBuilder.Slot>()
        for (slot in slots) {
            val lane = if (slot.occurrence.isBand) lanes[slot.occurrence.id] else null
            if (lane == null) {
                rest += slot
                continue
            }
            while (placed.size <= lane) placed += null
            placed[lane] = slot
        }
        return placed + rest
    }
}
