package dev.yoom.simplify.core.store

import java.util.UUID

/**
 * Tables pasted into a memo from elsewhere, and a memo's own pieces carried through the clipboard:
 * a Markdown table, tab-split lines that form a grid, rows read out of HTML, tidied into rows of
 * cells and made into memo letters, each table under a new id.
 */
object MemoTablePaste {
    /** One cell's letters and the little formatting kept from elsewhere. */
    data class Cell(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strike: Boolean = false,
        /** Letters of the cell that were a link elsewhere, in order, found again in [text] once it is tidied. */
        val links: List<Link> = emptyList(),
    ) {
        data class Link(val letters: String, val address: String)

        val isEmpty: Boolean get() = Letters.isBlank(text)
    }

    /** What a paste holds, in order: lines of words, or a table's rows. */
    sealed interface Piece {
        data class Lines(val words: String) : Piece
        data class Table(val rows: List<List<Cell>>) : Piece
    }

    /** Past this many rows or columns the app asks before pasting. */
    const val ASK_ROWS = 200
    const val ASK_COLUMNS = 20

    /** The clipboard type a memo's copied letters travel under ([MemoText] JSON). */
    const val PASTEBOARD_TYPE = "dev.yoom.simplify.memo"

    private fun lines(text: String) = text.split("\n").map { if (it.endsWith("\r")) it.dropLast(1) else it }

    // Markdown

    /** The text with its Markdown tables (a header row, then a `|---|` row) as tables; null when it has none. */
    fun markdownPieces(text: String): List<Piece>? {
        val lines = lines(text)
        val pieces = mutableListOf<Piece>()
        val words = mutableListOf<String>()
        var index = 0
        var found = false
        fun flush() {
            if (words.isNotEmpty()) pieces += Piece.Lines(words.joinToString("\n"))
            words.clear()
        }
        while (index < lines.size) {
            val header = if (index + 1 < lines.size) markdownCells(lines[index]) else null
            if (header != null && isDivider(lines[index + 1], header.size)) {
                val rows = mutableListOf(header)
                var next = index + 2
                while (next < lines.size) {
                    rows += markdownCells(lines[next]) ?: break
                    next++
                }
                val table = tidy(rows.map { row -> row.map(::markdownCell) })
                if (table != null) {
                    flush()
                    pieces += Piece.Table(table)
                    found = true
                    index = next
                    continue
                }
            }
            words += lines[index]
            index++
        }
        flush()
        return if (found) pieces else null
    }

    /** A Markdown row's cells: `|` splits them (`\|` is the letter), the outer pipes optional; null for a line with no pipe. */
    fun markdownCells(line: String): List<String>? {
        val trimmed = trimSpaces(line)
        if (!trimmed.contains("|")) return null
        val cells = mutableListOf<String>()
        val cell = StringBuilder()
        var escaped = false
        for (character in Letters.split(trimmed)) {
            if (escaped) {
                cell.append(if (character == "|") "|" else "\\$character")
                escaped = false
            } else if (character == "\\") {
                escaped = true
            } else if (character == "|") {
                cells += cell.toString()
                cell.clear()
            } else {
                cell.append(character)
            }
        }
        if (escaped) cell.append("\\")
        cells += cell.toString()
        if (trimmed.startsWith("|")) cells.removeAt(0)
        if (trimmed.endsWith("|") && !trimmed.endsWith("\\|") && cells.isNotEmpty()) cells.removeAt(cells.size - 1)
        return cells.map(::trimSpaces)
    }

    /** `|---|:--:|` under a header of [columns] cells. */
    fun isDivider(line: String, columns: Int): Boolean {
        val cells = markdownCells(line) ?: return false
        if (cells.size != columns) return false
        return cells.all { cell ->
            var body = cell
            if (body.startsWith(":")) body = body.drop(1)
            if (body.endsWith(":")) body = body.dropLast(1)
            body.isNotEmpty() && body.all { it == '-' }
        }
    }

    /** A Markdown cell: `**bold**`, `*italic*`/`_italic_` and `~~struck~~` around the whole cell become its formatting. */
    fun markdownCell(text: String): Cell {
        var cell = Cell(text)
        val marks: List<Pair<String, (Cell) -> Cell>> = listOf(
            "**" to { c -> c.copy(bold = true) }, "__" to { c -> c.copy(bold = true) },
            "~~" to { c -> c.copy(strike = true) }, "*" to { c -> c.copy(italic = true) }, "_" to { c -> c.copy(italic = true) },
        )
        for ((mark, set) in marks) {
            val t = cell.text
            // Only marks around the whole cell: `**a** 와 **b**` stays as typed.
            if (Letters.count(t) > mark.length * 2 && t.startsWith(mark) && t.endsWith(mark) &&
                !t.substring(mark.length, t.length - mark.length).contains(mark)) {
                cell = set(cell.copy(text = t.substring(mark.length, t.length - mark.length)))
            }
        }
        return cell
    }

    // Tab-split lines

    /**
     * Lines split by tabs that form a grid: two or more lines with the same number of cells (two or
     * more), none starting with a tab, a list marker or a timeline time. Null otherwise.
     */
    fun tabGrid(text: String): List<List<Cell>>? {
        val lines = lines(text).toMutableList()
        while (lines.lastOrNull()?.isEmpty() == true) lines.removeAt(lines.size - 1)
        if (lines.size < 2) return null
        val rows = lines.map { it.split("\t") }
        val columns = rows.first().size
        if (columns < MemoTables.LEAST_COLUMNS || rows.any { it.size != columns }) return null
        for (line in lines) {
            if (line.startsWith("\t") || MemoLists.marker(line) != null || MemoTimeline.stampLength(line) != null) return null
        }
        return tidy(rows.map { row -> row.map { Cell(it) } })
    }

    // Tidying

    private val NEWLINES = Regex("[\n\u000B\u000C\r\u0085  ]")

    private fun tidyWords(text: String): String =
        text.split(NEWLINES).map(::trimSpaces).filter { it.isNotEmpty() }.joinToString(" ").replace("\t", " ")

    /**
     * Rows as a memo table takes them: line breaks in a cell become a space, every row as long as
     * the longest, rows and columns empty all through at the edges dropped. Null for no rows or fewer than two columns.
     */
    fun tidy(rows: List<List<Cell>>): List<List<Cell>>? {
        var all = rows.map { row -> row.map { it.copy(text = tidyWords(it.text)) } }
        val width = all.maxOfOrNull { it.size } ?: 0
        all = all.map { it + List(width - it.size) { Cell("") } }.toMutableList()
        while (all.firstOrNull()?.all { it.isEmpty } == true) all.removeAt(0)
        while (all.lastOrNull()?.all { it.isEmpty } == true) all.removeAt(all.size - 1)
        var current: List<List<Cell>> = all
        fun columnIsEmpty(column: Int) = current.all { it[column].isEmpty }
        while ((current.firstOrNull()?.size ?: 0) > 0 && columnIsEmpty(current.first().size - 1)) current = current.map { it.dropLast(1) }
        while ((current.firstOrNull()?.size ?: 0) > 0 && columnIsEmpty(0)) current = current.map { it.drop(1) }
        if (current.isEmpty() || current.first().size < MemoTables.LEAST_COLUMNS) return null
        return current
    }

    /** A table's size passes [ASK_ROWS] or [ASK_COLUMNS]. */
    fun isLarge(pieces: List<Piece>): Boolean = pieces.any { piece ->
        piece is Piece.Table && (piece.rows.size > ASK_ROWS || (piece.rows.firstOrNull()?.size ?: 0) > ASK_COLUMNS)
    }

    // Memo letters

    /** The pieces as memo letters: lines plain, each table's rows one a line with tab-split cells under a new id. */
    fun memoText(pieces: List<Piece>, newID: () -> String = ::newID): AttributedText {
        val text = AttributedText()
        pieces.forEachIndexed { index, piece ->
            if (index > 0) text.append(AttributedText("\n"))
            when (piece) {
                is Piece.Lines -> text.append(AttributedText(piece.words))
                is Piece.Table -> text.append(table(piece.rows, newID()))
            }
        }
        return text
    }

    /** One table's rows under [id]. */
    fun table(rows: List<List<Cell>>, id: String): AttributedText {
        val text = AttributedText()
        rows.forEachIndexed { index, row ->
            if (index > 0) text.append(AttributedText("\n"))
            row.forEachIndexed { column, cell ->
                if (column > 0) text.append(AttributedText(MemoTables.SEPARATOR, MemoAttrs(table = id)))
                val letters = AttributedText(cell.text, MemoAttrs(
                    table = id, bold = cell.bold, italic = cell.italic, underline = cell.underline, strike = cell.strike,
                ))
                // Each link on its letters, the first place found after the one before.
                var from = 0
                for (link in cell.links) {
                    val words = tidyWords(link.letters)
                    val address = MemoLinks.stored(link.address) ?: continue
                    if (words.isEmpty()) continue
                    val found = cell.text.indexOf(words, from)
                    if (found < 0) continue
                    letters.update(TextRange(found, found + words.length)) { it.copy(link = address) }
                    from = found + words.length
                }
                text.append(letters)
            }
        }
        return text
    }

    /** A table id like the ones 표 넣기 makes. */
    fun newID(): String = UUID.randomUUID().toString().take(8).lowercase()

    private val TABLE = Regex("<table\\b.*?</table>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HIDDEN = Regex("(?U)<(head|style|script)\\b.*?</\\1\\s*>|<!--.*?-->", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val TAG = Regex("<[^>]+>")
    private val ROW = Regex("<tr\\b.*?</tr>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val CELL = Regex("<t[dh]\\b[^>]*>(.*?)</t[dh]>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val BREAK = Regex("(?U)<br\\s*/?>|</p>", RegexOption.IGNORE_CASE)

    /**
     * The first `<table>`'s cells as words, row by row, for where no platform reader takes HTML
     * tables. Null without a table of two columns or more, or with words outside the table.
     */
    fun htmlTable(html: String): List<List<Cell>>? {
        val table = TABLE.find(html) ?: return null
        // Words around the table would be lost: those paste as words.
        var outside = html.removeRange(table.range)
        outside = outside.replace(HIDDEN, "").replace(TAG, "")
        if (!Letters.isBlank(outside.replace("&nbsp;", " "))) return null
        val rows = ROW.findAll(table.value).map { row ->
            CELL.findAll(row.value).map { cell ->
                var words = cell.groupValues[1].replace(BREAK, " ").replace(TAG, "")
                for ((entity, letter) in listOf("&nbsp;" to " ", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&amp;" to "&")) {
                    words = words.replace(entity, letter)
                }
                Cell(splitWords(words).joinToString(" "))
            }.toList()
        }.toList()
        return tidy(rows.filter { it.isNotEmpty() })
    }

    /** Swift's `split(whereSeparator: \.isWhitespace)`. */
    private fun splitWords(s: String): List<String> {
        val words = mutableListOf<String>()
        val word = StringBuilder()
        for (letter in Letters.split(s)) {
            if (Letters.isWhitespace(letter)) {
                if (word.isNotEmpty()) words += word.toString()
                word.clear()
            } else {
                word.append(letter)
            }
        }
        if (word.isNotEmpty()) words += word.toString()
        return words
    }

    // A memo's own pieces

    /** The letters hold a table's rows rather than words inside one cell: a tab that splits a table's cells is among them. */
    fun holdsTable(text: AttributedText): Boolean =
        text.runs.any { it.attributes.table != null && text.substring(it.range).contains("\t") }

    /** The letters with every table under a new id, so a pasted table never joins the one it was copied from. */
    fun renewingTables(text: AttributedText, newID: () -> String = ::newID): AttributedText {
        val copy = text.copy()
        val ids = mutableMapOf<String, String>()
        for ((id, range) in text.runs { it.table }.reversed()) {
            if (id == null) continue
            val fresh = ids.getOrPut(id, newID)
            copy.update(range) { it.copy(table = fresh) }
        }
        return copy
    }

    /** A memo's copied letters for the clipboard. */
    fun clip(text: AttributedText): ByteArray? = MemoText.encode(text)

    /** Copied memo letters back, every table under a new id. Null for data that cannot be read. */
    fun unclip(data: ByteArray, newID: () -> String = ::newID): AttributedText? =
        MemoText.decodeIfReadable(data)?.let { renewingTables(it, newID) }
}
