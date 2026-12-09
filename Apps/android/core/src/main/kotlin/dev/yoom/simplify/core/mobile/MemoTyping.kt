package dev.yoom.simplify.core.mobile

import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoTableLayout

/** The memo formatting the next typed letters take at a caret, set before a syllable starts so composing never needs a fix afterwards. */
object MemoTyping {
    /**
     * The letter before the caret's formatting goes on, but nothing of a chip, an attachment, a
     * formula or a link; raised or lowered letters go on unless they were a formula's. At a line's
     * front only the line's own look (title, alignment, code) goes on, from its first letter. A
     * table's mark only inside its rows.
     */
    fun values(letters: AttributedText, caret: Int): MemoAttrs {
        val string = letters.string
        val at = caret.coerceIn(0, string.length)
        var values = if (at > 0) letters.attributesAt(at - 1) else MemoAttrs.NONE
        if (at == 0 || string[at - 1] == '\n') {
            // The caret's own line: its first letter (or, on an empty line, its line break).
            val own = if (at < string.length) letters.attributesAt(at) else MemoAttrs.NONE
            values = MemoAttrs(paragraph = own.paragraph, align = own.align, code = own.code)
        }
        val wasFormula = values.math
        values = values.copy(todo = null, todoBox = false, attachment = null, math = false, link = null, table = null)
        if (wasFormula) values = values.copy(script = null)
        MemoTableLayout.table(letters, at)?.let { values = values.copy(table = it.id) }
        return values
    }
}
