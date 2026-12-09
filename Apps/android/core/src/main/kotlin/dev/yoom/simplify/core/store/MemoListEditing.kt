package dev.yoom.simplify.core.store

/**
 * The list keys as the Mac makes them, on the memo's own letters: Return goes on with the list (or
 * ends it on an empty item), Delete takes a marker off, Tab and ⇧Tab move items a level, and Return
 * at the end of a title line starts a body line. The rules are [MemoLists]'; this makes their edits
 * the way the Mac's text view does, so both store the same.
 */
object MemoListEditing {
    enum class Key { RETURN, DELETE_BACKWARD, TAB, BACK_TAB }

    /** What [key] does at [selection], made in [text]: the selection after, or null where the key works as usual (also in a code block or table). */
    fun press(key: Key, text: AttributedText, selection: TextRange): TextRange? {
        val string = text.string
        if (selection.start > string.length || MemoTableLayout.table(text, selection.start) != null || isCode(selection.start, text)) return null
        val change: MemoLists.Change? = when (key) {
            Key.RETURN -> {
                if (selection.length != 0) return null
                MemoLists.returnKey(string, selection.start)
                    ?: if (endsParagraphLine(selection.start, text)) {
                        // A body line after a title, heading or subheading, not another of it.
                        MemoLists.Change(listOf(MemoLists.Edit(selection, "\n")), TextRange.of(selection.start + 1, 0))
                    } else null
            }
            Key.DELETE_BACKWARD -> {
                if (selection.length != 0) return null
                MemoLists.deleteBackward(string, selection.start)
            }
            Key.TAB, Key.BACK_TAB -> MemoLists.indent(string, selection, if (key == Key.BACK_TAB) -1 else 1)
        }
        if (change == null) return null
        apply(change, text)
        val length = text.length
        val location = minOf(change.selection.start, length)
        return TextRange.of(location, minOf(change.selection.length, length - location))
    }

    /**
     * Makes the edits one after another as the Mac's text view does: new letters take the look of
     * the front of their line (a marker's plain letters, not the bold word before the caret), never
     * a chip's, and a line break never carries a title on.
     */
    fun apply(change: MemoLists.Change, text: AttributedText) {
        for (edit in change.edits) {
            val string = text.string
            if (edit.range.end > string.length) continue
            var values = MemoAttrs.NONE
            if (edit.range.length > 0) {
                values = text.attributesAt(edit.range.start)
            } else {
                val line = Letters.lineRange(string, edit.range.start)
                if (line.start < string.length && line.length > 0 && !string.startsWith("\n", line.start)) values = text.attributesAt(line.start)
            }
            values = values.copy(todo = null, todoBox = false)
            if (edit.text.contains("\n")) values = values.copy(paragraph = null)
            text.replace(edit.range, AttributedText(edit.text, values))
        }
    }

    /** The caret's line is a code block's. */
    internal fun isCode(location: Int, text: AttributedText): Boolean {
        if (text.length <= 0) return false
        val line = Letters.lineRange(text.string, minOf(location, text.length))
        return text.attributesAt(minOf(line.start, text.length - 1)).code
    }

    /** The caret is at the end of a title, heading or subheading line with words on it. */
    internal fun endsParagraphLine(caret: Int, text: AttributedText): Boolean {
        val string = text.string
        if (caret <= 0 || caret > string.length) return false
        val line = MemoLists.lineContent(Letters.lineRange(string, caret), string)
        if (line.end != caret || line.length <= 0) return false
        return text.attributesAt(caret - 1).paragraph != null
    }
}
