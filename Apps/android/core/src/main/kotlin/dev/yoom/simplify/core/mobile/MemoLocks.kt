package dev.yoom.simplify.core.mobile

import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.Letters
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoMath
import dev.yoom.simplify.core.store.MemoTableEditing
import dev.yoom.simplify.core.store.MemoTables
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.TextRange

/**
 * What typing in the phone's memo editor does not change: a formula's letters, a `$$ ` formula
 * line and a line holding an attached file stay as stored; a table's cells take typing, but its
 * rows and columns stay unless a table key changes them. An edit that would break any is turned back.
 */
object MemoLocks {
    /** The marks a 할 일 line cannot be made from. */
    fun isLocked(attributes: MemoAttrs): Boolean = attributes.table != null || attributes.attachment != null || attributes.math

    /** A line locked whole: a `$$ ` formula line, or an attached file. */
    fun isLockedLine(line: AttributedText): Boolean {
        if (line.runs.any { it.attributes.attachment != null }) return true
        // A `$$ ` line in a code block is code, not a formula.
        val first = line.runs.firstOrNull() ?: return false
        if (first.attributes.code) return false
        return MemoMath.displayLaTeX(line.string) != null
    }

    /**
     * What must not change, line by line: each formula's letters and a locked line as the store
     * writes them, a table row as its table and number of cells. Bytes kept as strings (they are
     * UTF-8 JSON) so the lists compare by value.
     */
    internal fun lockedLines(text: AttributedText): List<String?> {
        val lines = mutableListOf<String?>()
        fun encoded(t: AttributedText) = MemoText.encode(t)?.toString(Charsets.UTF_8)
        // A line put between two rows of one table splits it.
        val tables = mutableListOf<String>()
        val string = text.string
        var start = 0
        while (start < string.length) {
            var end = start
            while (end < string.length && Letters.breakLength(string, end) == 0) end++
            val line = text[TextRange(start, end)]
            start = if (end < string.length) end + Letters.breakLength(string, end) else end
            for ((math, range) in line.runs { it.math }) if (math) lines += encoded(line[range])
            val table = line.runs.firstNotNullOfOrNull { it.attributes.table }
            if (!isLockedLine(line) && table != null) {
                val cells = line.string.split(MemoTables.SEPARATOR).size
                lines += "table $table $cells"
                if (tables.lastOrNull() != table) {
                    // Seen before, then left: the table is in two parts now.
                    if (table in tables) lines += "split $table"
                    tables += table
                }
                continue
            }
            if (isLockedLine(line)) lines += encoded(line)
            // Any other line ends the run of the table above it.
            if (tables.lastOrNull()?.isNotEmpty() == true) tables += ""
        }
        return lines
    }

    /**
     * The edit from [accepted] to [edited] as it may be kept: letters just typed lose the table,
     * attachment and formula marks they took from their neighbours. Null when the edit changes a
     * locked line. [edited] is not changed.
     */
    fun accept(edited: AttributedText, accepted: AttributedText): AttributedText? {
        val result = edited.copy()
        typedRange(accepted, result)?.let { typed ->
            for (run in result.runs(typed)) if (run.attributes.math) result.update(run.range) { it.copy(script = null) }
            result.update(typed) { it.copy(table = null, attachment = null, math = false) }
        }
        // Letters typed in a cell or at a row's front are the row's again.
        MemoTableEditing.keepRowsWhole(result)
        return if (lockedLines(accepted) == lockedLines(result)) result else null
    }

    /**
     * The letters of [new] that are not in [old]: what is left between their common start and end.
     * A letter is compared with whether it is a formula's, so `x` typed before the formula `xy` is new.
     */
    internal fun typedRange(old: AttributedText, new: AttributedText): TextRange? {
        data class Letter(val letter: String, val isMath: Boolean, val start: Int, val end: Int)
        fun letters(text: AttributedText): List<Letter> = text.runs.flatMap { run ->
            val s = text.substring(run.range)
            val b = Letters.boundaries(s)
            (0 until b.size - 1).map { Letter(s.substring(b[it], b[it + 1]), run.attributes.math, run.range.start + b[it], run.range.start + b[it + 1]) }
        }
        val a = letters(old)
        val b = letters(new)
        fun same(x: Letter, y: Letter) = x.letter == y.letter && x.isMath == y.isMath
        var prefix = 0
        while (prefix < a.size && prefix < b.size && same(a[prefix], b[prefix])) prefix++
        var suffix = 0
        while (suffix < a.size - prefix && suffix < b.size - prefix && same(a[a.size - 1 - suffix], b[b.size - 1 - suffix])) suffix++
        if (b.size - suffix <= prefix) return null
        val start = if (prefix < b.size) b[prefix].start else new.length
        return TextRange(start, b[b.size - suffix - 1].end)
    }
}

/**
 * The phone memo editor's gate: what was last accepted, and what an edit does to it. Text the app
 * puts in itself (another memo opened, a sync) goes through [load], never [edit].
 */
class MemoEditGate {
    sealed interface Outcome {
        /** The text is what was accepted: the app's own change, or a reverted edit coming back. */
        data object Unchanged : Outcome
        /** The edit is kept, as given here (typed letters may have lost inherited marks). */
        data class Accepted(val text: AttributedText) : Outcome
        /** The edit reached a locked line; the accepted text stays. */
        data object Refused : Outcome
    }

    private var current = AttributedText()

    /** A copy, so a caller editing it cannot move the lock check. */
    val accepted: AttributedText get() = current.copy()

    /** The app shows [text] now (a memo opened, read afresh, a chip ticked). */
    fun load(text: AttributedText) {
        current = text.copy()
    }

    fun edit(text: AttributedText): Outcome {
        if (text == current) return Outcome.Unchanged
        val kept = MemoLocks.accept(text, current) ?: return Outcome.Refused
        current = kept
        return Outcome.Accepted(kept.copy())
    }
}
