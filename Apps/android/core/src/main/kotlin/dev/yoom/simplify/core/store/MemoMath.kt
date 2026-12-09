package dev.yoom.simplify.core.store

import dev.yoom.simplify.core.mobile.MemoLocks

/**
 * A memo's formulas: LaTeX letters, drawn as formulas by the app. Letters marked [MemoAttrs.math]
 * on one line are a formula in the text; a line typed with `$$ ` in front is a formula of its own.
 * Nothing new is stored for either.
 */
object MemoMath {
    private val LONE_NEWLINE = Regex("(?<!\r)\n")

    /** The letters a formula line starts with. */
    const val DISPLAY_MARK = "$$ "

    /** The LaTeX of a formula line (`$$ \sum_i p_i`), or null for any other line. */
    fun displayLaTeX(line: String): String? = if (line.startsWith(DISPLAY_MARK)) line.substring(DISPLAY_MARK.length) else null

    /** A formula as it sits in the memo: [range] its LaTeX letters (after the mark, for a formula line). */
    data class Formula(val range: TextRange, val latex: String, val isDisplay: Boolean)

    /** Every formula in reading order. A code block keeps `$$ ` and marked letters as typed. */
    fun formulas(text: AttributedText): List<Formula> {
        val found = mutableListOf<Formula>()
        for (line in MemoTodoLines.lines(text)) {
            if (line.isEmpty || text.attributesAt(line.start).code) continue
            val letters = text.substring(line)
            val latex = displayLaTeX(letters)
            if (latex != null) {
                found += Formula(TextRange(line.start + DISPLAY_MARK.length, line.end), latex, true)
                continue
            }
            var open: Int? = null
            for (run in text.runs(line)) {
                val math = run.attributes.math
                if (math && open == null) open = run.range.start
                if (!math && open != null) {
                    found += Formula(TextRange(open, run.range.start), text.substring(TextRange(open, run.range.start)), false)
                    open = null
                }
            }
            if (open != null) found += Formula(TextRange(open, line.end), text.substring(TextRange(open, line.end)), false)
        }
        return found
    }

    /**
     * A memo written before formulas were LaTeX: raised and lowered letters inside a formula become
     * `^{…}` and `_{…}`, so the formula draws as it looked. Letters outside formulas keep their script.
     */
    fun upgradingScripts(text: AttributedText): AttributedText {
        if (text.runs.none { it.attributes.math && it.attributes.script != null }) return text
        val result = AttributedText()
        for (run in text.runs) {
            val a = run.attributes
            val script = a.script
            if (a.math && script != null) {
                // Each line on its own: a formula never takes in a line break. `\r\n` is one letter in Swift, not a break here.
                val mark = if (script == MemoScript.RAISED) "^" else "_"
                val lines = text.substring(run.range).split(LONE_NEWLINE)
                result.append(AttributedText(lines.joinToString("\n") { if (it.isEmpty()) "" else "$mark{$it}" }, a.copy(script = null)))
            } else {
                result.append(text[run.range])
            }
        }
        return result
    }

    /** The letters as plain text for the clipboard and other apps: each formula in `$…$`, a formula line's in `$$…$$`. */
    fun plainText(text: AttributedText): String {
        val upgraded = upgradingScripts(text)
        val out = StringBuilder()
        var at = 0
        for (formula in formulas(upgraded)) {
            val start = if (formula.isDisplay) formula.range.start - DISPLAY_MARK.length else formula.range.start
            out.append(upgraded.substring(TextRange(at, start)))
            out.append(if (formula.isDisplay) "$$${formula.latex}$$" else "$${formula.latex}$")
            at = formula.range.end
        }
        return out.append(upgraded.substring(TextRange(at, upgraded.length))).toString()
    }

    /** A formula in the editor's letters (UTF-16): [letters] what shows while it is written, [latex] its LaTeX. */
    data class StoredFormula(val letters: TextRange, val latex: TextRange, val isDisplay: Boolean)

    /** The formulas in one paragraph of the letters, as [formulas] finds them in the memo. None in a code block. */
    fun formulas(text: AttributedText, paragraph: TextRange): List<StoredFormula> {
        val string = text.string
        if (paragraph.length <= 0 || paragraph.end > string.length) return emptyList()
        var end = paragraph.end
        while (end > paragraph.start && Letters.isNewline(string[end - 1].code)) end--
        val line = TextRange(paragraph.start, end)
        if (line.isEmpty || text.attributesAt(line.start).code) return emptyList()
        if (displayLaTeX(string.substring(line.start, line.end)) != null) {
            return listOf(StoredFormula(line, TextRange(line.start + DISPLAY_MARK.length, line.end), true))
        }
        val found = mutableListOf<StoredFormula>()
        for ((math, range) in text.runs(line) { it.math }) {
            if (!math) continue
            val last = found.lastOrNull()
            if (last != null && last.latex.end == range.start) {
                val joined = TextRange(last.latex.start, range.end)
                found[found.size - 1] = last.copy(latex = joined, letters = joined)
            } else {
                found += StoredFormula(range, range, false)
            }
        }
        return found
    }

    // The phone's 수식 sheet

    private val NEWLINES = Regex("[\n\u000B\u000C\r\u0085  ]")

    /** LaTeX as a formula holds it: on one line, without spaces at its ends. */
    fun oneLine(latex: String): String = trimSpaces(latex.split(NEWLINES).joinToString(" "))

    /**
     * 수식 넣기 at [caret] (UTF-16). In the text: [latex] as formula letters there in the look
     * [typing]. [display]: a `$$ ` line of its own, on the caret's line when it is empty or a new
     * line under it, and a plain line after it. Returns the caret after it; null for an empty formula.
     */
    fun insert(latex: String, display: Boolean, text: AttributedText, caret: Int, typing: MemoAttrs = MemoAttrs.NONE): Int? {
        val formula = oneLine(latex)
        val string = text.string
        val at = caret.coerceIn(0, string.length)
        if (formula.isEmpty()) return null
        val line = MemoLists.lineContent(Letters.lineRange(string, at), string)
        if (!display) {
            val values = typing.copy(math = true)
            // In a `$$ ` line or beside a file it would break them: a line of its own under it.
            if (MemoLocks.isLockedLine(text[line])) {
                text.insert(line.end, AttributedText("\n") + AttributedText(formula, values))
                return line.end + 1 + formula.length
            }
            // Against another formula they would read as one: a space between.
            fun isMath(i: Int) = i >= 0 && i < string.length && text.attributesAt(i).math
            val before = if (isMath(at - 1)) " " else ""
            val after = if (isMath(at)) " " else ""
            text.insert(at, AttributedText(before) + AttributedText(formula, values) + AttributedText(after))
            return at + before.length + formula.length + after.length
        }
        val place = if (line.length == 0) line.start else line.end
        var piece = (if (line.length == 0) "" else "\n") + DISPLAY_MARK + formula
        // The line break after it: one added, or the one already there.
        val breakFollows = place < string.length
        if (!breakFollows) piece += "\n"
        text.insert(place, AttributedText(piece))
        return place + piece.length + if (breakFollows) 1 else 0
    }

    /**
     * 수식 고치기 on [formula]: its LaTeX becomes [latex] in its first letter's look; an empty [latex]
     * takes it away, a formula line with its line break. Returns the caret after it; null when the
     * letters there are no longer that formula.
     */
    fun replace(formula: StoredFormula, latex: String, text: AttributedText): Int? {
        val string = text.string
        if (formula.letters.end > string.length ||
            formula !in formulas(text, Letters.lineRange(string, formula.letters, paragraphsOnly = true))) return null
        val newLatex = oneLine(latex)
        if (newLatex.isNotEmpty()) {
            val look = if (formula.latex.start < text.length) text.attributesAt(formula.latex.start) else MemoAttrs.NONE
            text.replace(formula.latex, AttributedText(newLatex, look))
            return formula.latex.start + newLatex.length
        }
        if (!formula.isDisplay) {
            text.remove(formula.letters)
            return formula.letters.start
        }
        // The formula line goes with its line break: the one after it, or the one before the last line.
        var gone = formula.letters
        if (gone.end < string.length) gone = TextRange(gone.start, gone.end + 1)
        else if (gone.start > 0) gone = TextRange(gone.start - 1, gone.end)
        text.remove(gone)
        return gone.start
    }
}
