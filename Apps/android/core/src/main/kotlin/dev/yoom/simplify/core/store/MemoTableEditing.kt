package dev.yoom.simplify.core.store

/**
 * Editing a memo's tables as the Mac does, on the memo's own letters: the keys that move between
 * cells or would take a table apart ([MemoTables]' rules), the 표 menu's items, and a line partly
 * in a table made a row throughout. Both platforms make table edits this way, so the same key
 * stores the same letters.
 */
object MemoTableEditing {
    enum class Key {
        /** The next cell (a new row after the last). */
        TAB,
        /** The previous cell. */
        BACK_TAB,
        /** The same column of the next row, or out under the last row. */
        RETURN,
        /** With a caret: nothing at a cell's front; from the line under a table, to its last cell. */
        DELETE_BACKWARD,
    }

    /**
     * What [key] does at [selection], made in [text]: the selection after it, or null where the key
     * works as usual. New letters are plain letters of the caret's table, line breaks of none.
     */
    fun press(key: Key, text: AttributedText, selection: TextRange): TextRange? {
        val string = text.string
        val caret = selection.start
        val change: MemoLists.Change?
        var id: String? = null
        when (key) {
            Key.DELETE_BACKWARD -> {
                if (selection.length != 0) return null
                val rows = MemoTableLayout.table(text, caret)?.rows
                val lineStart = Letters.lineRange(string, caret).start
                val above = if (rows == null && caret > 0 && caret == lineStart) MemoTableLayout.table(text, caret - 1)?.rows else null
                change = MemoTables.deleteBackward(string, rows, above, caret)
            }
            Key.TAB, Key.BACK_TAB, Key.RETURN -> {
                val table = MemoTableLayout.table(text, caret) ?: return null
                id = table.id
                change = if (key == Key.RETURN) MemoTables.returnKey(string, table.rows, caret)
                else MemoTables.tab(string, table.rows, caret, backward = key == Key.BACK_TAB)
                // In a table these keys are always the table's, even where they change nothing.
                if (change == null) return selection
            }
        }
        return apply(change ?: return null, id, text)
    }

    /** The 표 menu's items. */
    enum class Action {
        INSERT, ROW_ABOVE, ROW_BELOW, COLUMN_LEFT, COLUMN_RIGHT, DELETE_ROW, DELETE_COLUMN,
        /** 표를 글로 바꾸기: the rows lose their mark, no letter changes; the app makes it itself. */
        TO_TEXT,
        DELETE_TABLE,
    }

    /**
     * What [action] does at [caret], and the table its new letters are rows of (a new id for
     * 표 넣기). Null where it makes none: 표 넣기 in a table, an item outside one, a column taken from two, or 표를 글로 바꾸기.
     */
    fun change(action: Action, letters: AttributedText, caret: Int, newID: () -> String = MemoTablePaste::newID): Pair<MemoLists.Change, String>? {
        val string = letters.string
        if (action == Action.INSERT) {
            if (MemoTableLayout.table(letters, caret) != null) return null
            return MemoTables.newTable(string, caret) to newID()
        }
        val table = MemoTableLayout.table(letters, caret) ?: return null
        val here = MemoTables.cell(caret, table.rows, string) ?: return null
        val change = when (action) {
            Action.INSERT, Action.TO_TEXT -> null
            Action.ROW_ABOVE -> MemoTables.insertRow(table.rows, here.row, below = false, text = string)
            Action.ROW_BELOW -> MemoTables.insertRow(table.rows, here.row, below = true, text = string)
            Action.COLUMN_LEFT -> MemoTables.insertColumn(table.rows, here.column, right = false, caretRow = here.row, text = string)
            Action.COLUMN_RIGHT -> MemoTables.insertColumn(table.rows, here.column, right = true, caretRow = here.row, text = string)
            Action.DELETE_ROW -> MemoTables.deleteRow(table.rows, here.row, string)
            Action.DELETE_COLUMN -> MemoTables.deleteColumn(table.rows, here.column, here.row, string)
            Action.DELETE_TABLE -> MemoTables.deleteTable(table.rows, string)
        }
        return change?.let { it to table.id }
    }

    /** The 표 menu's [action] made in [text]: the selection after it, or null where it makes none. */
    fun perform(action: Action, text: AttributedText, selection: TextRange, newID: () -> String = MemoTablePaste::newID): TextRange? {
        val made = change(action, text, selection.start, newID) ?: return null
        return apply(made.first, made.second, text)
    }

    /** The edits one after another: new letters plain letters of table [id], line breaks of none. Returns the selection after. */
    private fun apply(change: MemoLists.Change, id: String?, text: AttributedText): TextRange? {
        for (edit in change.edits) {
            if (edit.range.end > text.length) return null
            val added = AttributedText(edit.text)
            if (id != null) {
                for (i in edit.text.indices) if (!Letters.isNewline(edit.text[i].code)) added.update(TextRange(i, i + 1)) { it.copy(table = id) }
            }
            text.replace(edit.range, added)
        }
        val length = text.length
        val location = minOf(change.selection.start, length)
        return TextRange.of(location, minOf(change.selection.length, length - location))
    }

    /** A line partly in a table is a row throughout, of the first table in it. Returns whether anything changed. */
    fun keepRowsWhole(text: AttributedText): Boolean {
        val fixes = rowFixes(text)
        for ((line, id) in fixes) text.update(line) { it.copy(table = id) }
        return fixes.isNotEmpty()
    }

    /** The lines [keepRowsWhole] marks, and the table each joins. */
    fun rowFixes(text: AttributedText): List<Pair<TextRange, String>> {
        val fixes = mutableListOf<Pair<TextRange, String>>()
        for (line in MemoTodoLines.lines(text)) {
            if (line.isEmpty) continue
            val values = text.runs(line) { it.table }.map { it.first }
            val first = values.firstNotNullOfOrNull { it } ?: continue
            if (values.none { it != first }) continue
            fixes += line to first
        }
        return fixes
    }
}
