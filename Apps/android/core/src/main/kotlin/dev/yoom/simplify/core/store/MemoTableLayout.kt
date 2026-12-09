package dev.yoom.simplify.core.store

import kotlin.math.ceil
import kotlin.math.floor

/**
 * How a memo's table is laid out while it is written: which lines are one table's rows, its column
 * edges, and how a cell too long for its column is cut. Only drawing uses this; widths come from
 * the platform's text measuring, passed in, so the arithmetic is the same everywhere.
 */
object MemoTableLayout {
    /** Room on either side of a cell's letters. */
    const val CELL_PADDING = 10.0
    /** An empty column's width, so a new table has cells to click into. */
    const val LEAST_CELL_WIDTH = 64.0
    const val ELLIPSIS = "…"

    /** A table's id and its rows (lines without breaks). */
    data class Table(val id: String, val rows: List<TextRange>)

    /** The table the line at [location] is a row of. */
    fun table(text: AttributedText, location: Int): Table? {
        val string = text.string
        if (location > string.length) return null
        val line = Letters.lineRange(string, location)
        val id = rowID(text, line) ?: return null
        val rows = mutableListOf(line)
        while (rows[0].start > 0) {
            val above = Letters.lineRange(string, rows[0].start - 1)
            if (rowID(text, above) != id) break
            rows.add(0, above)
        }
        while (rows.last().end < string.length && string[rows.last().end - 1] == '\n') {
            val below = Letters.lineRange(string, rows.last().end)
            if (rowID(text, below) != id) break
            rows += below
        }
        return Table(id, rows.map { MemoLists.lineContent(it, string) })
    }

    /** The table id on a line's first letter; null for an empty line or one outside a table. */
    fun rowID(text: AttributedText, line: TextRange): String? {
        if (line.length <= 0 || line.start >= text.length || text.string[line.start] == '\n') return null
        return text.attributesAt(line.start).table
    }

    /** Every table's letters in the memo, first row to last. */
    fun spans(text: AttributedText): List<TextRange> {
        val spans = mutableListOf<TextRange>()
        var location = 0
        while (location < text.length) {
            val table = table(text, location)
            val last = table?.rows?.lastOrNull()
            if (table != null && last != null) {
                spans += MemoTables.span(table.rows)
                location = last.end + 1
            } else {
                location = Letters.lineRange(text.string, location).end
            }
        }
        return spans
    }

    /**
     * The column edges of a table, from 0: each column as wide as its widest cell ([measure] gives a
     * cell's letters' width, the first row's in bold) and its padding. Past [width] the columns share it.
     */
    fun edges(rows: List<TextRange>, string: String, width: Double?, measure: (row: Int, cell: TextRange) -> Double): List<Double> {
        var widths = mutableListOf<Double>()
        rows.forEachIndexed { index, row ->
            MemoTables.cellRanges(row, string).forEachIndexed { column, cell ->
                val w = maxOf(LEAST_CELL_WIDTH, ceil(measure(index, cell)) + 2 * CELL_PADDING)
                if (column < widths.size) widths[column] = maxOf(widths[column], w) else widths += w
            }
        }
        while (widths.size < MemoTables.LEAST_COLUMNS) widths += LEAST_CELL_WIDTH
        if (width != null && widths.sum() > width) widths = shared(widths, width).toMutableList()
        val edges = mutableListOf(0.0)
        for (w in widths) edges += edges.last() + w
        return edges
    }

    /** Columns fitted into [width]: those narrower than an even share keep their width, the others split the rest evenly, in whole points. */
    fun shared(widths: List<Double>, width: Double): List<Double> {
        val result = widths.toMutableList()
        val open = widths.indices.toMutableList()
        var left = width
        while (open.isNotEmpty()) {
            val share = left / open.size
            val narrow = open.filter { widths[it] <= share }
            if (narrow.isEmpty()) {
                for (index in open) result[index] = floor(share)
                break
            }
            for (index in narrow) left -= widths[index]
            open.removeAll(narrow)
        }
        return result
    }

    data class Cut(val start: Int, val end: Int)

    /**
     * Which of a cell's letters show when they do not fit [room]: kept from the front, or, when the
     * caret is past what fits, the letters just before the caret. [places] are the offsets between
     * whole letters; [width] measures the letters between two. Null when the whole cell fits.
     */
    fun cut(places: List<Int>, room: Double, ellipsis: Double, caret: Int?, width: (from: Int, to: Int) -> Double): Cut? {
        val first = places.firstOrNull() ?: return null
        val last = places.last()
        if (last <= first || width(first, last) <= room + 0.5) return null
        /** The most letters from [from] on that fit in [limit]. */
        fun fitting(from: Int, limit: Double): Int {
            var low = places.indexOf(from).let { if (it < 0) 0 else it }
            var high = places.size - 1
            while (low < high) {
                val middle = (low + high + 1) / 2
                if (width(from, places[middle]) <= limit) low = middle else high = middle - 1
            }
            return places[low]
        }
        var start = first
        var end = fitting(start, room - ellipsis)
        if (caret != null && caret > end) {
            // The letters before the caret, with a `…` before them and one after when more follow.
            val tail = if (caret < last) ellipsis else 0.0
            val limit = room - ellipsis - tail
            var low = 0
            var high = places.indexOf(caret).let { if (it < 0) places.size - 1 else it }
            while (low < high) {
                val middle = (low + high) / 2
                if (width(places[middle], caret) <= limit) high = middle else low = middle + 1
            }
            start = places[low]
            end = caret
        }
        return Cut(start, end)
    }
}
