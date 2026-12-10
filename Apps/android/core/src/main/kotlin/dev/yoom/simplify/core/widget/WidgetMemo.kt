package dev.yoom.simplify.core.widget

import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.Letters
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.MemoChips
import dev.yoom.simplify.core.store.MemoTimeline
import dev.yoom.simplify.core.store.TextRange
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.DiaryStore
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.Memos
import java.time.Instant
import java.util.UUID

/** Today's memo as the phone's 오늘 메모 widget reads it: the period's first memo, its name, and its first lines in plain words. */
data class WidgetMemo(
    /** Null for a day with no memo yet. */
    val noteID: UUID?,
    val name: String,
    val lines: List<Line>,
    /** Lines with words past the ones kept. */
    val more: Int,
) {
    data class Line(
        val kind: Kind,
        /** `08:30` for a timeline line (`12.07 08:30 …`), whose words follow in [text]. */
        val time: String?,
        val text: String,
    )

    sealed interface Kind {
        data object Plain : Kind
        /** A title, heading or subheading line. */
        data object Heading : Kind
        /** A ToDo chip's line, ticked or not. */
        data class Todo(val isDone: Boolean) : Kind
    }

    companion object {
        /** The tab name of a day's one memo without a name of its own. */
        const val DAY_NAME = "하루"

        /** The day's first memo (`Memos.notes` order), or null when the store cannot be read. A day without one reads as an empty `하루`. */
        fun load(day: Instant, calendar: SimplifyCalendar, store: DiaryStore, limit: Int = 5): WidgetMemo? {
            val notes = runCatching { Memos.notes(Period(day, PeriodScope.DAY, calendar), store) }.getOrNull() ?: return null
            val note = notes.firstOrNull() ?: return WidgetMemo(null, DAY_NAME, emptyList(), 0)
            val names = Memos.names(notes.map { it.title })
            val (lines, more) = lines(MemoText.decodeIfReadable(note.body) ?: AttributedText(""), limit)
            return WidgetMemo(note.id, if (note.title.isEmpty()) DAY_NAME else names[0], lines, more)
        }

        /**
         * The memo's lines with words, the first [limit] kept. Rules and empty lines are left out; attachments
         * read as their names and formulas as `$…$`. Finding the day's first memo is the store's (Swift `load`).
         */
        fun lines(text: AttributedText, limit: Int): Pair<List<Line>, Int> {
            val lines = mutableListOf<Line>()
            var all = 0
            val string = text.string
            val bounds = Letters.boundaries(string)
            var start = 0
            var i = 0
            while (start < string.length) {
                // The line runs to the next newline letter.
                while (bounds[i] < start) i++
                var j = i
                while (j < bounds.size - 1 && !Letters.isNewline(string.substring(bounds[j], bounds[j + 1]))) j++
                val end = bounds[j]
                val piece = text[TextRange(start, end)]
                val words = trimmed(MemoAttachments.plainText(piece))
                if (words.isNotEmpty() && !MemoTimeline.isRule(words)) {
                    all += 1
                    if (lines.size < limit) lines += line(piece, words)
                }
                start = if (j < bounds.size - 1) bounds[j + 1] else end
            }
            return lines to all - lines.size
        }

        private fun line(piece: AttributedText, words: String): Line {
            val todo = piece.runs.firstNotNullOfOrNull { it.attributes.todo }
            if (todo != null) {
                val title = words.dropWhile { it.toString() == MemoChips.OPEN_BOX || it.toString() == MemoChips.DONE_BOX || it == ' ' }
                return Line(Kind.Todo(todo.isDone), null, title)
            }
            val kind = if (piece.runs.any { it.attributes.paragraph != null }) Kind.Heading else Kind.Plain
            // `12.07 08:30 words` or `12.07 08:30-09:15 words`: the clock, then the words. The stamp is ASCII.
            val length = MemoTimeline.stampLength(words) ?: return Line(kind, null, words)
            return Line(kind, words.substring(6, 11), trimmed(words.substring(length)))
        }

        /** Swift's `trimmingCharacters(in: .whitespaces)`; a line holds no newlines. */
        private fun trimmed(s: String): String {
            var start = 0
            var end = s.length
            while (start < end && Letters.isWhitespace(s.codePointAt(start))) start += Character.charCount(s.codePointAt(start))
            while (end > start && Letters.isWhitespace(s.codePointBefore(end))) end -= Character.charCount(s.codePointBefore(end))
            return s.substring(start, end)
        }
    }
}
