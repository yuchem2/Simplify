package dev.yoom.simplify.core.store

import java.util.UUID

/**
 * ToDo chips inside a memo: `□ 제목` letters carrying [MemoAttrs.todo]. A chip is ordinary text the
 * editor keeps whole: typing next to it never joins it, and editing inside it turns it back into words.
 */
object MemoChips {
    const val OPEN_BOX = "□"
    const val DONE_BOX = "☑"

    data class Chip(val range: TextRange, val todo: MemoTodo)

    /** A ToDo's current title and state, as the lookup gives it. */
    data class Current(val title: String, val isDone: Boolean)

    /** What a ToDo looks like as a chip. */
    fun chip(id: UUID, title: String, isDone: Boolean): AttributedText {
        val chip = MemoAttrs(todo = MemoTodo(id, isDone))
        return AttributedText(if (isDone) DONE_BOX else OPEN_BOX, chip.copy(todoBox = true)) + AttributedText(" $title", chip)
    }

    fun chips(text: AttributedText): List<Chip> =
        text.runs { it.todo }.mapNotNull { (todo, range) -> todo?.let { Chip(range, it) } }

    /** Every chip redrawn from its ToDo, and chips whose ToDo is gone turned into words. Null when nothing changes. */
    fun refreshed(text: AttributedText, lookup: (UUID) -> Current?): AttributedText? {
        val copy = text.copy()
        return if (refresh(copy, lookup)) copy else null
    }

    /** [refreshed] in place. Returns whether anything changed. */
    fun refresh(text: AttributedText, lookup: (UUID) -> Current?): Boolean {
        var changed = false
        // Last chip first, so a chip that stops being one leaves the earlier ones at their numbers.
        for (number in chips(text).indices.reversed()) {
            val chip = chips(text)[number]
            val todo = lookup(chip.todo.id)
            if (todo == null) {
                text.update(chip.range) { it.copy(todo = null, todoBox = false) }
                changed = true
                continue
            }
            val fresh = chip(chip.todo.id, todo.title, todo.isDone)
            // Chips saved before the box had its own mark are redrawn too.
            val hasBox = text.attributesAt(chip.range.start).todoBox
            val letters = text.substring(chip.range)
            val freshLetters = fresh.string
            if (hasBox && nfc(dropFirstLetter(letters)) == nfc(dropFirstLetter(freshLetters))) {
                // Only ticked or unticked: swap the box letter and keep the chip's formatting.
                if (chip.todo.isDone == todo.isDone && Letters.at(letters, 0) == Letters.at(freshLetters, 0)) continue
                val start = chip.range.start
                val box = TextRange(start, Letters.next(text.string, start))
                text.replace(box, AttributedText(if (todo.isDone) DONE_BOX else OPEN_BOX, text.attributesAt(start)))
                val count = letters.length - box.length + 1
                text.update(TextRange(start, start + count)) { it.copy(todo = MemoTodo(chip.todo.id, todo.isDone)) }
                text.update(TextRange(start, start + 1)) { it.copy(todoBox = true) }
                changed = true
            } else if (nfc(letters) != nfc(freshLetters) || chip.todo.isDone != todo.isDone || !hasBox) {
                text.replace(chip.range, fresh)
                changed = true
            }
        }
        return changed
    }

    /** Swift's `==` treats composed and decomposed Hangul as the same text; Kotlin's does not. */
    private fun nfc(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC)

    private fun dropFirstLetter(s: String) = if (s.isEmpty()) s else s.substring(Letters.next(s, 0))

    /**
     * Letters wearing a chip's attribute that are not the chip itself: typed right against it, or a
     * chip broken by editing inside it. [title] gives each ToDo's current title; chips it does not
     * know are left for [refreshed].
     */
    fun strays(text: AttributedText, title: (UUID) -> String?): RangeSet {
        val strays = RangeSet()
        for (chip in chips(text)) {
            val name = title(chip.todo.id) ?: continue
            val letters = text.substring(chip.range)
            val expected = "${if (chip.todo.isDone) DONE_BOX else OPEN_BOX} $name"
            if (nfc(letters) == nfc(expected)) continue
            val found = letters.indexOf(expected)
            if (found < 0) {
                strays.insert(chip.range)
                continue
            }
            val keptStart = chip.range.start + found
            val keptEnd = keptStart + expected.length
            if (keptStart > chip.range.start) strays.insert(TextRange(chip.range.start, keptStart))
            if (keptEnd < chip.range.end) strays.insert(TextRange(keptEnd, chip.range.end))
        }
        // A box mark left on letters that are no longer a chip.
        for ((box, range) in text.runs { it.todoBox }) {
            if (box && text.attributesAt(range.start).todo == null) strays.insert(range)
        }
        return strays
    }

    /** Letters typed against a chip go back to words, a chip edited inside turns into words, stray box marks come off. Returns whether anything changed. */
    fun keepWhole(text: AttributedText, title: (UUID) -> String?): Boolean {
        if (chips(text).isEmpty()) return false
        val strays = strays(text, title)
        val boxMarks = strayBoxMarks(text)
        if (strays.isEmpty && boxMarks.isEmpty) return false
        text.update(strays) { it.copy(todo = null, todoBox = false) }
        text.update(boxMarks) { it.copy(todoBox = false) }
        return true
    }

    /** Letters wearing the box mark that are not a chip's first letter. */
    fun strayBoxMarks(text: AttributedText): RangeSet {
        val starts = chips(text).map { it.range.start }.toSet()
        val strays = RangeSet()
        val string = text.string
        for ((box, range) in text.runs { it.todoBox }) {
            if (!box) continue
            var index = range.start
            while (index < range.end) {
                val next = Letters.next(string, index)
                if (index !in starts) strays.insert(TextRange(index, next))
                index = next
            }
        }
        return strays
    }

    /** The chip whose box is just before [index]: where a click on the box puts the caret. */
    fun chipWithBoxAt(index: Int, text: AttributedText): Chip? = chips(text).firstOrNull { chip ->
        chip.range.start < text.length && index == Letters.next(text.string, chip.range.start)
    }
}

/** A line of a memo that reads like a ToDo: `[ ] 할 일`, `- [ ] 할 일` or `TODO: 할 일`. */
data class MemoTodoLine(
    /** The line's number in the memo, from 0. */
    val line: Int,
    /** The words after the marker. */
    val title: String,
    /** The line as written, marker included. */
    val text: String,
)

/** Finding ToDo-like lines in memos and turning lines into chips. */
object MemoTodoLines {
    private val bullets = setOf("-", "–", "•", "*", "·")

    /** Every unticked ToDo line that is not already a chip. */
    fun find(text: AttributedText): List<MemoTodoLine> {
        val chipped = MemoChips.chips(text)
        return lines(text).mapIndexedNotNull { number, range ->
            if (chipped.any { it.range.overlaps(range) }) return@mapIndexedNotNull null
            val letters = text.substring(range)
            val title = candidateTitle(letters) ?: return@mapIndexedNotNull null
            MemoTodoLine(number, title, trimSpaces(letters))
        }
    }

    /** The ToDo a candidate line names, or null when the line is not one. A ticked `[x]` is not. */
    fun candidateTitle(line: String): String? {
        // A line left plain with ⌘Z (`MemoLists.PLAIN_MARK`) reads as its letters.
        var rest = dropWhitespace(MemoLists.withoutPlainMarks(line))
        if (rest.isNotEmpty() && Letters.at(rest, 0) in bullets) rest = dropWhitespace(rest.substring(Letters.next(rest, 0)))
        rest = when {
            rest.startsWith("[ ]") || rest.startsWith("[]") -> rest.substring(rest.indexOf(']') + 1)
            Letters.split(rest).take(5).joinToString("").uppercase() == "TODO:" -> rest.substring(Letters.offset(rest, 5))
            else -> return null
        }
        val title = trimSpaces(rest)
        return title.ifEmpty { null }
    }

    /** A line made into a ToDo: its candidate title, or the words without a list bullet. */
    fun title(line: String): String {
        candidateTitle(line)?.let { return it }
        var rest = dropWhitespace(MemoLists.withoutPlainMarks(line))
        if (rest.isNotEmpty() && Letters.at(rest, 0) in bullets) rest = rest.substring(Letters.next(rest, 0))
        return trimSpaces(rest)
    }

    private fun dropWhitespace(s: String): String {
        var at = 0
        while (at < s.length && Letters.isWhitespace(Letters.at(s, at))) at = Letters.next(s, at)
        return s.substring(at)
    }

    /** Each line's letters, line breaks left out; an empty memo has one empty line. */
    fun lines(text: AttributedText): List<TextRange> = lines(text.string)

    fun lines(string: String): List<TextRange> {
        val result = mutableListOf<TextRange>()
        var start = 0
        var index = 0
        while (index < string.length) {
            val br = Letters.breakLength(string, index)
            if (br > 0) {
                result += TextRange(start, index)
                index += br
                start = index
            } else {
                index++
            }
        }
        result += TextRange(start, string.length)
        return result
    }

    /** Puts [chip] where line [number] was, keeping the line's leading indent. */
    fun replaceLine(number: Int, text: AttributedText, chip: AttributedText) {
        val all = lines(text)
        if (number !in all.indices) return
        val range = all[number]
        val letters = text.substring(range)
        val indent = letters.takeWhile { it == ' ' || it == '\t' }.length
        text.replace(TextRange(range.start + indent, range.end), chip)
    }
}
