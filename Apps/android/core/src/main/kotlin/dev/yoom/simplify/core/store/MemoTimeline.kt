package dev.yoom.simplify.core.store

import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Instant

/**
 * Lines the memo draws its own way without changing a letter: a rule (`────────`) and a timeline
 * line (`11.02 08:30 …`). Lengths and offsets here are in letters (Swift `Character`s) unless named
 * UTF-16; the letters these look at are ASCII, so both counts agree on them.
 */
object MemoTimeline {
    /** Letters a rule is typed with: one of them, more than three times in a row, alone on its line. */
    val ruleLetters = setOf("─", "━", "═", "-", "=", "_", "~", "―", "—", "–")

    /** One rule letter repeated more than three times, nothing else but spaces, in one unbroken run. */
    fun isRule(line: String): Boolean {
        val all = Letters.split(line)
        val letters = all.filter { !Letters.isWhitespace(it) }
        if (letters.size <= 3) return false
        val first = letters.first()
        if (first !in ruleLetters || letters.any { it != first }) return false
        // `── ──` is two short dashes, not a rule.
        val trimmed = all.dropWhile(Letters::isWhitespace).dropLastWhile(Letters::isWhitespace)
        return trimmed.size == letters.size
    }

    /**
     * How many letters at the start of the line are its time: `11.02 08:30` (11) or
     * `11.02 08:30-09:15` (17), followed by a space or the line's end. Null for any other line.
     */
    fun stampLength(line: String): Int? {
        val letters = Letters.split(line).take(18)
        fun digits(at: Int, max: Int): Boolean {
            if (at + 1 >= letters.size || !Letters.isAsciiDigit(letters[at]) || !Letters.isAsciiDigit(letters[at + 1])) return false
            return letters[at].toInt() * 10 + letters[at + 1].toInt() <= max
        }
        fun clock(at: Int) = digits(at, 23) && at + 2 < letters.size && letters[at + 2] == ":" && digits(at + 3, 59)
        if (!(digits(0, 12) && letters.size > 2 && letters[2] == "." && digits(3, 31) && letters.size > 5 && letters[5] == " " && clock(6))) return null
        var length = 11
        if (letters.size > 11 && letters[11] == "-" && clock(12)) length = 17
        if (length != letters.size && !Letters.isWhitespace(letters[length])) return null
        return length
    }

    /**
     * A timeline line's child: a line starting with a tab right under it, or under another of its
     * children. [line] is the line's letters without its break, in UTF-16.
     */
    fun isChild(line: TextRange, string: String): Boolean {
        if (line.length <= 0 || line.start >= string.length || string[line.start] != '\t') return false
        var start = line.start
        while (start > 0) {
            val above = Letters.lineRange(string, start - 1)
            val letters = trimNewlines(string.substring(above.start, above.end))
            if (letters.startsWith("\t")) {
                start = above.start
                continue
            }
            return !isRule(letters) && stampLength(letters) != null
        }
        return false
    }

    /** Which lines (from 0) are timeline lines' children, top to bottom. */
    fun childLines(string: String): List<Int> {
        val found = mutableListOf<Int>()
        var start = 0
        var index = 0
        var underStamp = false
        while (start < string.length) {
            val line = Letters.lineRange(string, start)
            val startsWithTab = string[line.start] == '\t'
            if (startsWithTab && underStamp) {
                found += index
            } else if (!startsWithTab) {
                // A stamp is at most 18 letters.
                val head = trimNewlines(string.substring(line.start, line.start + minOf(18, line.length)))
                underStamp = stampLength(head) != null
            }
            start = line.end
            index++
        }
        return found
    }

    /** `11.03 14:25`: the month and day of [day] and the hour and minute of [now], in figures. */
    fun stamp(day: Instant, now: Instant, calendar: SimplifyCalendar): String {
        val date = calendar.zoned(day)
        val time = calendar.zoned(now)
        return String.format(java.util.Locale.ROOT, "%02d.%02d %02d:%02d", date.monthValue, date.dayOfMonth, time.hour, time.minute)
    }

    /** The day a new timeline line names: a day memo's own day; for a week or month memo today, or the chosen day when today is outside it. */
    fun stampDay(memo: Period, today: Instant, chosen: Instant): Instant = when (memo.scope) {
        PeriodScope.DAY -> memo.start
        PeriodScope.WEEK, PeriodScope.MONTH -> if (memo.contains(today)) today else chosen
    }

    data class Insertion(val offset: Int, val text: String, val caretAfter: Int)

    /**
     * Where the time goes for a caret at [caret] (in letters): at the front of its line when the
     * line is empty, otherwise on a new line under it. Offsets are in letters, as Swift's.
     */
    fun insertion(memo: String, caret: Int, stamp: String): Insertion {
        val letters = Letters.split(memo)
        val at = caret.coerceIn(0, letters.size)
        var start = at
        while (start > 0 && !Letters.isNewline(letters[start - 1])) start--
        var end = at
        while (end < letters.size && !Letters.isNewline(letters[end])) end++
        val piece = "$stamp "
        val pieceCount = Letters.count(piece)
        if (letters.subList(start, end).all(Letters::isWhitespace)) return Insertion(start, piece, start + pieceCount)
        return Insertion(end, "\n" + piece, end + 1 + pieceCount)
    }
}
