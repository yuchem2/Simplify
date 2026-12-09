package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.sync.codePointCompare

import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Duration
import java.time.Instant

/** Lays out one day's timed events on an hour grid: events that overlap share the width side by side. */
object TimedLayout {
    /**
     * An event's piece on the day ([start]–[end], cut at the day's edges for an event over midnight), with
     * its side-by-side [column] of [columns] in the group it overlaps, directly or through others.
     */
    data class Block(val occurrence: EventOccurrence, val start: Instant, val end: Instant, val column: Int, val columns: Int)

    private data class Piece(val occurrence: EventOccurrence, val start: Instant, val end: Instant)

    /**
     * Timed events (not bands) on [day]. A block is drawn at least [minimumDuration] tall, so short and
     * zero-length events overlap by that height too.
     */
    fun blocks(occurrences: List<EventOccurrence>, day: Instant, calendar: SimplifyCalendar, minimumDuration: Duration = Duration.ZERO): List<Block> {
        val dayEnd = calendar.addDays(day, 1)
        val pieces = occurrences
            .filter { !it.isBand && it.start < dayEnd && (it.end > day || it.start >= day) }
            .map { Piece(it, maxOf(it.start, day), minOf(maxOf(it.end, it.start), dayEnd)) }
            .sortedWith(compareBy<Piece> { it.start }.thenByDescending { it.end }.thenComparator { a, b -> codePointCompare(a.occurrence.title, b.occurrence.title) }.thenBy { it.occurrence.id })

        val result = mutableListOf<Block>()
        val group = mutableListOf<Pair<Piece, Int>>()
        val columnEnds = mutableListOf<Instant>()
        var groupEnd = Instant.MIN
        fun closeGroup() {
            group.mapTo(result) { (piece, column) -> Block(piece.occurrence, piece.start, piece.end, column, columnEnds.size) }
            group.clear()
            columnEnds.clear()
        }
        for (piece in pieces) {
            val drawnEnd = maxOf(piece.end, piece.start + minimumDuration)
            if (group.isNotEmpty() && piece.start >= groupEnd) closeGroup()
            val column = columnEnds.indexOfFirst { it <= piece.start }.takeIf { it >= 0 } ?: columnEnds.size
            if (column == columnEnds.size) columnEnds += drawnEnd else columnEnds[column] = drawnEnd
            group += piece to column
            groupEnd = if (group.size == 1) drawnEnd else maxOf(groupEnd, drawnEnd)
        }
        closeGroup()
        return result
    }
}
