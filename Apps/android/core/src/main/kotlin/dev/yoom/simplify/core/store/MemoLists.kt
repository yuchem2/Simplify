package dev.yoom.simplify.core.store

/**
 * Lists and quotes in a memo: letters at the front of a line. A list item is tabs (its level) and
 * a marker: `• `, `- `, or a number (`1. `, `a. ` one level in, `i. ` two levels in, again every
 * three levels); a quote is `> `, and an item can sit in a quote (`> • `, `> \t1. `). The letters
 * are what is stored and synced; the editor only draws them with a hanging indent.
 *
 * The editing rules work on the memo's plain letters and give back the edits to make. Offsets and
 * ranges are in UTF-16 units, as the text view counts them.
 */
object MemoLists {
    enum class Kind { BULLET, DASH, NUMBER, QUOTE }

    /** The front of a list or quote line. */
    data class Marker(
        /** [Kind.QUOTE] for a quote line with no list item in it. */
        val kind: Kind,
        /** Tabs before the marker, from 0. */
        val level: Int,
        /** The marker's letters (`•`, `-`, `12.`, `b.`, `>`), without tabs or the space after. */
        val label: String,
        /** Quote, tabs, label and the space after, in UTF-16 units: where the item's words start. */
        val length: Int,
        /** A number item's place (`b.` is 2, `iv.` is 4). */
        val number: Int?,
        /** A list item inside a quote. */
        val quoted: Boolean = false,
        /** Tabs that belong to a timeline line above: 1 for a list in a timeline line's child. */
        val offset: Int = 0,
    ) {
        /** The level the list's labels and bullets go by: its tabs past the timeline line's. */
        val labelLevel: Int get() = level - offset
        val isQuoted: Boolean get() = kind == Kind.QUOTE || quoted
        /** Where the label starts in the line: after the quote and the tabs. */
        val labelOffset: Int get() = (if (quoted) 2 else 0) + level
    }

    /** One change: [range] (in the text as it is when this edit is made) becomes [text]. */
    data class Edit(val range: TextRange, val text: String)

    /** Edits to make one after another, and the selection after the last. */
    data class Change(val edits: List<Edit>, val selection: TextRange)

    /**
     * An invisible letter (U+2060, word joiner) at a line's front (after its tabs) or just after a
     * quote's `> `: what was typed there stays plain words (an undone auto list). Left out of copies.
     */
    const val PLAIN_MARK = "⁠"

    /** Levels look alike every three (bullets `●○■`, numbers `1. a. i.`). */
    const val LEVEL_CYCLE = 3
    /** Each level's indent, in points. */
    const val LEVEL_INDENT = 22.0

    // Reading lines

    /** [offset]: tabs at the front that belong to a timeline line above. A line starting with [PLAIN_MARK] has none. */
    fun marker(line: String, offset: Int = 0): Marker? {
        if (line.startsWith(PLAIN_MARK)) return null
        if (!line.startsWith("> ")) return listMarker(line, offset)
        val rest = line.substring(2)
        val item = (if (rest.startsWith(PLAIN_MARK)) null else listMarker(rest, 0)) ?: return Marker(Kind.QUOTE, 0, ">", 2, null)
        return item.copy(quoted = true, length = item.length + 2)
    }

    /** The marker of [line] (its letters without the break) in [string], a timeline line's child counting from it. */
    fun marker(string: String, line: TextRange): Marker? =
        marker(string.substring(line.start, line.end), if (MemoTimeline.isChild(line, string)) 1 else 0)

    private fun listMarker(line: String, offset: Int): Marker? {
        var level = 0
        while (level < line.length && line[level] == '\t') level++
        val off = minOf(offset, level)
        val rest = line.substring(level)
        if (rest.startsWith(PLAIN_MARK)) return null
        if (rest.startsWith("• ")) return Marker(Kind.BULLET, level, "•", level + 2, null, offset = off)
        if (rest.startsWith("- ")) return Marker(Kind.DASH, level, "-", level + 2, null, offset = off)
        // `12. `, `b. `, `iv. `: letters up to a full stop and a space.
        val stop = rest.indexOf('.')
        if (stop < 0 || !rest.startsWith(" ", stop + 1)) return null
        val label = rest.substring(0, stop)
        if (label.isEmpty() || Letters.count(label) > (if ((level - off) % LEVEL_CYCLE == 0) 3 else 4)) return null
        val number = number(label, level - off) ?: return null
        // `11. 4. 회의` is a date, not item 11; `1. 3.5%` is an item.
        val words = rest.substring(stop + 2)
        val figures = words.takeWhile { it in '0'..'9' }
        if (figures.isNotEmpty() && words.startsWith(".", figures.length)) {
            val after = words.substring(figures.length + 1)
            if (after.isEmpty() || after.startsWith(" ")) return null
        }
        return Marker(Kind.NUMBER, level, "$label.", level + label.length + 2, number, offset = off)
    }

    /** A number label's place. Figures at every level; letters only one level in, roman figures two. */
    fun number(label: String, level: Int): Int? {
        if (label.all { it in '0'..'9' }) return label.toIntOrNull()
        return when (level % LEVEL_CYCLE) {
            1 -> alphabetic(label)
            2 -> roman(label)
            else -> null
        }
    }

    /** `1.`, `a.`, `i.` for the item's level, again from `1.` every three levels. */
    fun label(number: Int, level: Int): String = when (level % LEVEL_CYCLE) {
        1 -> alphabetic(number) + "."
        2 -> roman(number) + "."
        else -> "$number."
    }

    /** What a marker looks like on screen: bullets `●○■` by level, a dash `–`. As many UTF-16 units as the stored letter. */
    fun shownLabel(marker: Marker): String = when (marker.kind) {
        Kind.BULLET -> listOf("●", "○", "■")[marker.labelLevel % LEVEL_CYCLE]
        Kind.DASH -> "–"
        Kind.NUMBER, Kind.QUOTE -> marker.label
    }

    /** The letters a new item of [kind] starts with at [level], after `> ` in a quote. */
    fun prefix(kind: Kind, level: Int, number: Int = 1, quoted: Boolean = false, offset: Int = 0): String =
        (if (quoted && kind != Kind.QUOTE) "> " else "") + listPrefix(kind, level, number, minOf(offset, level))

    private fun listPrefix(kind: Kind, level: Int, number: Int, offset: Int): String = when (kind) {
        Kind.BULLET -> "\t".repeat(level) + "• "
        Kind.DASH -> "\t".repeat(level) + "- "
        Kind.NUMBER -> "\t".repeat(level) + label(number, level - offset) + " "
        Kind.QUOTE -> "> "
    }

    // Typing

    /**
     * A space about to be typed at [caret] that makes its line a list item or quote: where
     * [PLAIN_MARK] goes in with it. Null where the space changes nothing, or it was an item already.
     */
    fun autoFormat(text: String, caret: Int): Int? {
        if (caret > text.length) return null
        val line = lineContent(Letters.lineRange(text, caret), text)
        if (caret <= line.start) return null
        val before = marker(text, line)
        val letters = text.substring(line.start, line.end)
        val spaced = StringBuilder(letters).insert(caret - line.start, " ").toString()
        val offset = if (MemoTimeline.isChild(line, text)) 1 else 0
        // The space just typed is the marker's last letter.
        val after = marker(spaced, offset) ?: return null
        if (after.length != caret - line.start + 1) return null
        // After a line's leading tabs, which keep a timeline line's child its own.
        val tabs = letters.takeWhile { it == '\t' }.length
        if (before == null) return line.start + tabs
        if (before.kind == Kind.QUOTE && after.quoted && after.kind != Kind.QUOTE) return line.start + 2
        return null
    }

    /** Where a line's [PLAIN_MARK] is: at its front after any tabs, or ([inQuote]) just after `> `. */
    fun plainMarkRange(line: TextRange, string: String, inQuote: Boolean = true): TextRange? {
        val letters = string.substring(line.start, line.end)
        val tabs = letters.takeWhile { it == '\t' }.length
        if (letters.substring(tabs).startsWith(PLAIN_MARK)) return TextRange.of(line.start + tabs, PLAIN_MARK.length)
        if (inQuote && letters.startsWith("> $PLAIN_MARK")) return TextRange.of(line.start + 2, PLAIN_MARK.length)
        return null
    }

    fun withoutPlainMarks(letters: String): String = letters.replace(PLAIN_MARK, "")

    /** A space just typed after `*` at a line's front (tabs before are fine): the star becomes a bullet. [caret] is after the space. */
    fun autoBullet(text: String, caret: Int): Change? {
        if (caret < 2 || caret > text.length) return null
        val line = Letters.lineRange(text, caret)
        var typed = text.substring(line.start, caret)
        if (typed.startsWith("> ")) typed = typed.substring(2)
        if (!typed.endsWith("* ") || typed.dropLast(2).any { it != '\t' }) return null
        return Change(listOf(Edit(TextRange.of(caret - 2, 1), "•")), TextRange(caret, caret))
    }

    /**
     * Return at [caret] on a list or quote line, past its marker: the next item (a number one up)
     * with the words after the caret; on an empty item, one level out, or a plain line at the
     * outermost. Null where Return is an ordinary line break.
     */
    fun returnKey(text: String, caret: Int): Change? {
        if (caret > text.length) return null
        val line = lineContent(Letters.lineRange(text, caret), text)
        val marker = marker(text, line) ?: return childReturn(text, line, caret)
        if (caret < line.start + marker.length) return null
        val words = text.substring(line.start + marker.length, line.end)
        val builder = Builder(text, TextRange(caret, caret))
        if (Letters.isBlank(words)) {
            when {
                // The list ends; the timeline line's child goes on.
                marker.offset > 0 && marker.level <= marker.offset ->
                    builder.replace(TextRange.of(line.start, marker.length), "\t".repeat(marker.offset))
                marker.level > 0 && marker.kind != Kind.QUOTE ->
                    builder.replace(TextRange.of(line.start, marker.length),
                        prefix(marker.kind, marker.level - 1, quoted = marker.quoted, offset = marker.offset))
                // The list ends; the quote goes on.
                marker.quoted -> builder.replace(TextRange.of(line.start, marker.length), "> ")
                else -> builder.replace(line, "")
            }
        } else {
            val next = prefix(marker.kind, marker.level, (marker.number ?: 0) + 1, marker.quoted, marker.offset)
            builder.replace(TextRange(caret, caret), "\n" + next)
            // The caret after the new marker, not before it.
            builder.selection = TextRange.of(caret + 1 + next.length, 0)
        }
        builder.renumberAround(line.start)
        return builder.change
    }

    /** Return on a timeline line's child with no list: the next line is a child too; on an empty one the children end. */
    private fun childReturn(string: String, line: TextRange, caret: Int): Change? {
        if (!MemoTimeline.isChild(line, string)) return null
        val letters = string.substring(line.start, line.end)
        val tabs = letters.takeWhile { it == '\t' }
        if (caret < line.start + tabs.length) return null
        val builder = Builder(string, TextRange(caret, caret))
        if (letters.all { it == '\t' || it == ' ' }) {
            builder.replace(line, "")
            builder.selection = TextRange(line.start, line.start)
        } else {
            builder.replace(TextRange(caret, caret), "\n" + tabs)
            builder.selection = TextRange.of(caret + 1 + tabs.length, 0)
        }
        return builder.change
    }

    /** Delete with the caret just after an item's marker: the marker goes and the words stay as a plain (or quote) line. */
    fun deleteBackward(text: String, caret: Int): Change? {
        if (caret > text.length) return null
        val line = lineContent(Letters.lineRange(text, caret), text)
        val marker = marker(text, line) ?: return null
        if (caret != line.start + marker.length) return null
        val builder = Builder(text, TextRange(caret, caret))
        // In a timeline line's child, the words stay in it.
        builder.replace(TextRange.of(line.start, marker.length), if (marker.quoted) "> " else "\t".repeat(marker.offset))
        builder.renumberAround(line.start)
        return builder.change
    }

    /**
     * Tab and ⇧Tab ([step] 1 or -1): every item the selection touches moves a level, numbers
     * following. [listsOnly] false (⌘] ⌘[) moves plain lines too, by a leading tab. Null when nothing moves.
     */
    fun indent(text: String, selection: TextRange, step: Int, listsOnly: Boolean = true): Change? {
        val builder = Builder(text, selection)
        var moved = false
        // Bottom to top, so the lines above keep their offsets.
        for (line in lines(selection, text).reversed()) {
            val letters = text.substring(line.start, line.end)
            val marker = marker(text, line)
            if (marker != null) {
                if (marker.kind == Kind.QUOTE) continue
                val level = marker.level + step
                // Not out of a timeline line's child: its first tab is the child's.
                if (level < marker.offset) continue
                builder.replace(TextRange.of(line.start, marker.length),
                    prefix(marker.kind, level, marker.number ?: 1, marker.quoted, marker.offset))
                moved = true
            } else if (!listsOnly) {
                val tabs = letters.takeWhile { it == '\t' }.length
                if (step > 0) {
                    builder.replace(TextRange(line.start, line.start), "\t")
                    moved = true
                } else if (step < 0 && tabs > 0) {
                    builder.replace(TextRange.of(line.start, 1), "")
                    moved = true
                }
            }
        }
        if (!moved) return null
        builder.renumber(builder.selection)
        return builder.change
    }

    /**
     * The 서식 menu's list and quote items: every line the selection touches becomes [kind] (keeping
     * its level), or, when they all are already, plain lines again. Blank lines in a longer
     * selection are left alone. A line an undo left plain ([PLAIN_MARK]) is made [kind] too.
     */
    fun setKind(kind: Kind, text: String, selection: TextRange): Change {
        fun targets(string: String, selection: TextRange): List<TextRange> {
            var targets = lines(selection, string)
            if (targets.size > 1) {
                // A line holding only a plain mark is blank too.
                val filled = targets.filter { !Letters.isBlank(withoutPlainMarks(string.substring(it.start, it.end))) }
                if (filled.isNotEmpty()) targets = filled
            }
            return targets
        }
        // On or off is judged by the lines as they show, marks and all.
        val shown = targets(text, selection).map { marker(text, it) }
        val builder = Builder(text, selection)
        for (line in targets(text, selection).reversed()) {
            plainMarkRange(line, text, inQuote = kind != Kind.QUOTE)?.let { builder.replace(it, "") }
        }
        val string = builder.string.toString()
        val targets = targets(string, builder.selection)
        val markers = targets.map { marker(string, it) }
        if (kind == Kind.QUOTE) {
            val isOff = shown.all { it?.isQuoted == true }
            for ((line, marker) in targets.zip(markers).reversed()) {
                if ((marker?.isQuoted == true) != isOff) continue
                builder.replace(TextRange.of(line.start, if (isOff) 2 else 0), if (isOff) "" else "> ")
            }
        } else {
            val isOff = shown.all { it?.kind == kind }
            for ((line, marker) in targets.zip(markers).reversed()) {
                val quote = if (marker?.isQuoted == true) 2 else 0
                val isItem = marker != null && marker.kind != Kind.QUOTE
                if (isOff) {
                    // A timeline line's child stays one.
                    builder.replace(TextRange.of(line.start + quote, marker!!.length - quote), "\t".repeat(marker.offset))
                } else {
                    // A plain line's own leading tabs become its level.
                    val rest = string.substring(line.start + quote, line.end)
                    val tabs = if (isItem) marker!!.level else rest.takeWhile { it == '\t' }.length
                    val old = TextRange.of(line.start + quote, if (isItem) marker!!.length - quote else tabs)
                    val offset = if (quote == 0 && MemoTimeline.isChild(line, string)) 1 else 0
                    builder.replace(old, prefix(kind, tabs, 1, offset = offset))
                }
            }
        }
        builder.renumber(builder.selection)
        return builder.change
    }

    /** The marker of the line [location] is on. */
    fun markerAt(text: String, at: Int): Marker? {
        if (at > text.length) return null
        return marker(text, lineContent(Letters.lineRange(text, at), text))
    }

    // Numbering

    /** Edits that number every list the lines in [range] belong to. */
    fun renumber(text: String, range: TextRange): List<Edit> {
        val builder = Builder(text, TextRange(0, 0))
        builder.renumber(range)
        return builder.change.edits
    }

    // Helpers

    /** A line's range without its line break. */
    fun lineContent(line: TextRange, string: String): TextRange {
        var length = line.length
        while (length > 0 && string[line.start + length - 1].code in setOf(0x0A, 0x0D, 0x2028, 0x2029)) length--
        return TextRange.of(line.start, length)
    }

    /** Every line [selection] touches, without breaks. A selection ending just after a break stays off the next line. */
    fun lines(selection: TextRange, string: CharSequence): List<TextRange> {
        val s = string.toString()
        val result = mutableListOf<TextRange>()
        var location = selection.start
        val end = if (selection.length > 0) selection.end - 1 else selection.start
        do {
            val line = Letters.lineRange(s, minOf(location, s.length))
            result += lineContent(line, s)
            location = line.end
        } while (location <= end && location < s.length)
        return result
    }

    /** Makes edits on a copy of the letters, keeping the selection where the words are. */
    internal class Builder(text: String, var selection: TextRange) {
        val string = StringBuilder(text)
        val edits = mutableListOf<Edit>()

        val change: Change get() = Change(edits.toList(), selection)

        fun replace(range: TextRange, text: String) {
            if (string.substring(range.start, range.end) == text) return
            edits += Edit(range, text)
            string.replace(range.start, range.end, text)
            val delta = text.length - range.length
            fun moved(location: Int): Int = when {
                location >= range.end -> location + delta
                location > range.start -> minOf(location, range.start + text.length)
                else -> location
            }
            val start = moved(selection.start)
            selection = TextRange.of(start, maxOf(0, moved(selection.end) - start))
        }

        fun renumberAround(location: Int) = renumber(TextRange.of(minOf(location, string.length), 0))

        /** Numbers the lists the lines in [range] belong to, line by line from each list's top. */
        fun renumber(range: TextRange) {
            val loc = minOf(range.start, string.length)
            val r = TextRange.of(loc, minOf(range.length, string.length - loc))
            var s = string.toString()
            val lines = lines(r, s).toMutableList()
            // Out to the whole run of list lines around them.
            while (lines.isNotEmpty() && lines.first().start > 0) {
                val above = lineContent(Letters.lineRange(s, lines.first().start - 1), s)
                if (marker(s, above)?.let { it.kind != Kind.QUOTE } != true) break
                lines.add(0, above)
            }
            var next = lines.lastOrNull()?.let { Letters.lineRange(s, it).end } ?: s.length
            while (next < s.length) {
                val below = lineContent(Letters.lineRange(s, next), s)
                if (marker(s, below)?.let { it.kind != Kind.QUOTE } != true) break
                lines += below
                next = Letters.lineRange(s, below).end
            }
            // Top to bottom, finding each line again after the edits above it.
            var location = lines.firstOrNull()?.start ?: 0
            val counts = mutableListOf<Int?>()
            // A quote above starts a list as a plain line does.
            var startsBlock = location == 0 ||
                (lineContent(Letters.lineRange(s, location - 1), s).let { marker(s.substring(it.start, it.end)) }?.let { it.kind == Kind.QUOTE } ?: true)
            var quoted: Boolean? = null
            for (ignored in lines) {
                s = string.toString()
                val line = lineContent(Letters.lineRange(s, location), s)
                val marker = marker(s, line)
                if (marker != null && marker.kind != Kind.QUOTE) {
                    // Items in a quote and items out of it are two lists.
                    if (quoted != null && quoted != marker.quoted) {
                        for (i in counts.indices) counts[i] = null
                        startsBlock = true
                    }
                    quoted = marker.quoted
                    while (counts.size <= marker.level) counts += null
                    for (deeper in marker.level + 1 until counts.size) counts[deeper] = null
                    if (marker.kind == Kind.NUMBER) {
                        // A list's first item keeps the place it was typed with (`3. `); a list
                        // under an item, or after a bullet, counts from one.
                        val number = counts[marker.level]?.plus(1)
                            ?: if (startsBlock && marker.labelLevel == 0) marker.number ?: 1 else 1
                        counts[marker.level] = number
                        replace(TextRange.of(line.start + marker.labelOffset, marker.label.length), label(number, marker.labelLevel))
                    } else {
                        // A bullet between numbers starts the count again.
                        counts[marker.level] = null
                    }
                    startsBlock = false
                } else {
                    for (i in counts.indices) counts[i] = null
                    startsBlock = true
                    quoted = null
                }
                s = string.toString()
                location = Letters.lineRange(s, location).end
                if (location >= s.length) break
            }
        }
    }

    // Letters and roman figures

    fun alphabetic(number: Int): String {
        var n = maxOf(1, number)
        var letters = ""
        while (n > 0) {
            n -= 1
            letters = ('a' + n % 26) + letters
            n /= 26
        }
        return letters
    }

    fun alphabetic(label: String): Int? {
        if (!label.all { it in 'a'..'z' }) return null
        return label.fold(0) { total, c -> total * 26 + (c - 'a' + 1) }
    }

    private val romans = listOf(1000 to "m", 900 to "cm", 500 to "d", 400 to "cd", 100 to "c", 90 to "xc",
        50 to "l", 40 to "xl", 10 to "x", 9 to "ix", 5 to "v", 4 to "iv", 1 to "i")

    fun roman(number: Int): String {
        var n = maxOf(1, number)
        val letters = StringBuilder()
        for ((value, figure) in romans) {
            while (n >= value) {
                letters.append(figure)
                n -= value
            }
        }
        return letters.toString()
    }

    fun roman(label: String): Int? {
        var rest = label
        var total = 0
        for ((value, figure) in romans) {
            while (rest.startsWith(figure)) {
                total += value
                rest = rest.substring(figure.length)
            }
        }
        // Only the usual way of writing it: `iiii` and `vx` are words.
        return if (rest.isEmpty() && total > 0 && roman(total) == label) total else null
    }
}
