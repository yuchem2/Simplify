package dev.yoom.simplify.core.store

import dev.yoom.simplify.core.store.MemoLists.Change
import dev.yoom.simplify.core.store.MemoLists.Edit

/**
 * Tables in a memo: one line a row, cells split by tab letters, every row of one table marked with
 * the table's id ([MemoAttrs.table]). The editing rules work on the memo's plain letters and the
 * table's rows and give back the edits to make. Offsets and ranges are in UTF-16 units.
 */
object MemoTables {
    /** What splits a row into cells. */
    const val SEPARATOR = "\t"
    /** A table has at least two columns, so every row keeps a tab to carry its mark. */
    const val LEAST_COLUMNS = 2

    data class Cell(val row: Int, val column: Int)

    // Reading rows

    /** The cells of a row's letters (no line break); a row with no tab is one cell. */
    fun cells(line: String): List<String> = line.split(SEPARATOR)

    /** Each cell's letters in the text: [row] is the row's line without its break. */
    fun cellRanges(row: TextRange, string: String): List<TextRange> {
        val ranges = mutableListOf<TextRange>()
        var start = row.start
        for (at in row.start until row.end) {
            if (string[at] == '\t') {
                ranges += TextRange(start, at)
                start = at + 1
            }
        }
        ranges += TextRange(start, row.end)
        return ranges
    }

    /** A cell that holds a number only (`1,200,000`, `-3.5`, `12%`, `₩4,600`): drawn against its right edge. */
    fun isNumber(cell: String): Boolean {
        var letters = Letters.split(trimSpaces(cell))
        if (letters.isEmpty()) return false
        if (letters.first() in setOf("+", "-", "−", "₩", "$", "€", "¥", "£")) letters = letters.drop(1)
        if (letters.lastOrNull() == "%") letters = letters.dropLast(1)
        if (letters.isEmpty() || !Letters.isAsciiDigit(letters.first()) || !Letters.isAsciiDigit(letters.last())) return false
        return letters.all { Letters.isAsciiDigit(it) || it == "," || it == "." }
    }

    /** Every row's letters from the first row's start to the last row's end. */
    fun span(rows: List<TextRange>): TextRange =
        if (rows.isEmpty()) TextRange(0, 0) else TextRange(rows.first().start, rows.last().end)

    /** The table's columns: its widest row's cells, at least [LEAST_COLUMNS]. */
    fun columnCount(rows: List<TextRange>, string: String): Int =
        maxOf(LEAST_COLUMNS, rows.maxOfOrNull { cellRanges(it, string).size } ?: 0)

    /** The row and column the caret is in; null outside the rows. */
    fun cell(caret: Int, rows: List<TextRange>, string: String): Cell? {
        val row = rows.indexOfFirst { caret >= it.start && caret <= it.end }
        if (row < 0) return null
        val column = cellRanges(rows[row], string).indexOfFirst { caret <= it.end }
        if (column < 0) return null
        return Cell(row, column)
    }

    // Moving between cells

    /** Tab (⇧Tab with [backward]): the caret to the end of the next (previous) cell. Tab in the last cell makes a new row. */
    fun tab(text: String, rows: List<TextRange>, caret: Int, backward: Boolean): Change? {
        val here = cell(caret, rows, text) ?: return null
        val columns = columnCount(rows, text)
        if (backward) {
            if (here.column > 0) return go(Cell(here.row, here.column - 1), rows, text)
            if (here.row <= 0) return Change(emptyList(), TextRange(caret, caret))
            return go(Cell(here.row - 1, columns - 1), rows, text)
        }
        if (here.column + 1 < columns) return go(Cell(here.row, here.column + 1), rows, text)
        if (here.row + 1 < rows.size) return go(Cell(here.row + 1, 0), rows, text)
        return insertRow(rows, here.row, below = true, text = text)
    }

    /** Return in a cell: the same column of the next row; in the last row, out to the line under it (an empty one there, or a new one). */
    fun returnKey(text: String, rows: List<TextRange>, caret: Int): Change? {
        val here = cell(caret, rows, text) ?: return null
        val last = rows.lastOrNull() ?: return null
        if (here.row + 1 < rows.size) return go(Cell(here.row + 1, here.column), rows, text)
        val end = last.end
        if (end < text.length) {
            val below = lineContent(end + 1, text)
            if (below.length == 0) return Change(emptyList(), TextRange(end + 1, end + 1))
        }
        return Change(listOf(Edit(TextRange(end, end), "\n")), TextRange(end + 1, end + 1))
    }

    /**
     * Delete with a caret where it would take a table apart: at a cell's or row's front nothing;
     * at the front of the line under a table (with words) the caret goes to the table's last cell.
     * [rows] is the caret's table, [above] the table ending on the line before. Null where Delete deletes as usual.
     */
    fun deleteBackward(text: String, rows: List<TextRange>?, above: List<TextRange>?, caret: Int): Change? {
        val stay = Change(emptyList(), TextRange(caret, caret))
        if (rows != null) {
            val here = cell(caret, rows, text)
            if (here != null) {
                val start = cellRanges(rows[here.row], text)[here.column].start
                return if (caret == start && caret > 0) stay else null
            }
        }
        val last = above?.lastOrNull()
        if (last != null && caret == last.end + 1) {
            // An empty line goes as usual; words stay on their own line.
            if (lineContent(caret, text).length <= 0) return null
            return Change(emptyList(), TextRange(last.end, last.end))
        }
        return null
    }

    /** Forward delete at a cell's end, where it would join the next cell or row: nothing. Null where it deletes as usual. */
    fun deleteForward(text: String, rows: List<TextRange>, caret: Int): Change? {
        val here = cell(caret, rows, text) ?: return null
        if (caret >= text.length) return null
        val cell = cellRanges(rows[here.row], text)[here.column]
        return if (caret == cell.end) Change(emptyList(), TextRange(caret, caret)) else null
    }

    /** The caret at the end of a cell's letters; a row short of cells gets tabs up to it. */
    private fun go(target: Cell, rows: List<TextRange>, string: String): Change {
        val row = rows[target.row]
        val cells = cellRanges(row, string)
        if (target.column < cells.size) return Change(emptyList(), TextRange(cells[target.column].end, cells[target.column].end))
        val pad = SEPARATOR.repeat(target.column - cells.size + 1)
        return Change(listOf(Edit(TextRange(row.end, row.end), pad)), TextRange.of(row.end + pad.length, 0))
    }

    // Changing the table

    /** A new row of empty cells above or below row [index]; the caret in its first cell. */
    fun insertRow(rows: List<TextRange>, index: Int, below: Boolean, text: String): Change? {
        if (index !in rows.indices) return null
        val empty = SEPARATOR.repeat(columnCount(rows, text) - 1)
        val row = rows[index]
        if (below) return Change(listOf(Edit(TextRange(row.end, row.end), "\n" + empty)), TextRange(row.end + 1, row.end + 1))
        return Change(listOf(Edit(TextRange(row.start, row.start), empty + "\n")), TextRange(row.start, row.start))
    }

    /** A new column of empty cells left or right of [column]; the caret in the caret row's new cell. */
    fun insertColumn(rows: List<TextRange>, column: Int, right: Boolean, caretRow: Int, text: String): Change? {
        if (caretRow !in rows.indices) return null
        val edits = mutableListOf<Edit>()
        var caret = 0
        var shift = 0
        rows.forEachIndexed { index, row ->
            val cells = cellRanges(row, text).toMutableList()
            // A short row is filled out first, so the new column lands in its place.
            var pad = ""
            if (cells.size <= column) {
                pad = SEPARATOR.repeat(column + 1 - cells.size)
                repeat(column + 1 - cells.size) { cells += TextRange(row.end, row.end) }
            }
            val at = if (right) cells[column].end else cells[column].start
            val letters = if (right || pad.isNotEmpty()) pad + SEPARATOR else SEPARATOR
            val place = if (pad.isEmpty()) at else row.end
            edits += Edit(TextRange(place, place), letters)
            if (index == caretRow) caret = shift + if (right || pad.isNotEmpty()) place + letters.length else at
            if (index < caretRow) shift += letters.length
        }
        return change(edits, caret)
    }

    /** Row [index] taken out; the last row takes the table with it. */
    fun deleteRow(rows: List<TextRange>, index: Int, text: String): Change? {
        if (index !in rows.indices) return null
        if (rows.size <= 1) return deleteTable(rows, text)
        val row = rows[index]
        if (index + 1 < rows.size) return Change(listOf(Edit(TextRange.of(row.start, row.length + 1), "")), TextRange(row.start, row.start))
        val above = rows[index - 1]
        return Change(listOf(Edit(TextRange(above.end, row.end), "")), TextRange(above.end, above.end))
    }

    /** Column [column] taken out of every row; null for a table of [LEAST_COLUMNS]. */
    fun deleteColumn(rows: List<TextRange>, column: Int, caretRow: Int, text: String): Change? {
        if (columnCount(rows, text) <= LEAST_COLUMNS || caretRow !in rows.indices) return null
        val edits = mutableListOf<Edit>()
        var caret = 0
        var shift = 0
        rows.forEachIndexed { index, row ->
            val cells = cellRanges(row, text)
            var cut: TextRange? = null
            if (column < cells.size && cells.size > 1) {
                // With the tab before it, or the first cell with the tab after it.
                cut = if (column == 0) TextRange.of(cells[0].start, cells[0].length + 1)
                else TextRange(cells[column - 1].end, cells[column].end)
            }
            var edit = cut?.let { Edit(it, "") }
            // A row of nothing but tabs keeps enough of them to stay a row.
            if (cut != null && cut.length == row.length) edit = Edit(row, SEPARATOR.repeat(LEAST_COLUMNS - 1))
            if (edit != null) edits += edit
            if (index == caretRow) caret = shift + (edit?.range?.start ?: row.end)
            if (index < caretRow) shift += edit?.let { it.text.length - it.range.length } ?: 0
        }
        return change(edits, caret)
    }

    /** The whole table taken out, with the line break after it (or before it, at the memo's end). */
    fun deleteTable(rows: List<TextRange>, text: String): Change? {
        if (rows.isEmpty()) return null
        var cut = span(rows)
        if (cut.end < text.length) cut = TextRange(cut.start, cut.end + 1)
        else if (cut.start > 0) cut = TextRange(cut.start - 1, cut.end)
        return Change(listOf(Edit(cut, "")), TextRange(cut.start, cut.start))
    }

    /** 표 넣기: a two-by-two table on the caret's line when it is empty, or on new lines under it; the caret in its first cell. */
    fun newTable(text: String, caret: Int): Change {
        val line = lineContent(minOf(caret, text.length), text)
        val rows = SEPARATOR.repeat(LEAST_COLUMNS - 1) + "\n" + SEPARATOR.repeat(LEAST_COLUMNS - 1)
        if (line.length == 0) return Change(listOf(Edit(TextRange(line.start, line.start), rows)), TextRange(line.start, line.start))
        return Change(listOf(Edit(TextRange(line.end, line.end), "\n" + rows)), TextRange(line.end + 1, line.end + 1))
    }

    private fun lineContent(location: Int, string: String): TextRange =
        MemoLists.lineContent(Letters.lineRange(string, location), string)

    /** Edits given in the text before any of them, made from the last back to the first; [caret] is in the text after them all. */
    private fun change(edits: List<Edit>, caret: Int): Change =
        Change(edits.sortedByDescending { it.range.start }, TextRange(caret, caret))
}
