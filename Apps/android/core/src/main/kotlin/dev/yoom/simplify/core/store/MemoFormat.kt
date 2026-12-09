package dev.yoom.simplify.core.store

/**
 * The 서식 menu's changes on the memo's letters, as the Mac's editor makes them, so the phone's
 * format bar stores the same: which lines a selection touches, paragraph styles, alignment, code
 * and 서식 지우기. `ranges` is the selection, a caret an empty range.
 */
object MemoFormat {
    /** Each range widened to the whole lines it touches, line breaks left out. A selection ending just after a break stays on its own line. */
    fun lines(ranges: List<TextRange>, text: AttributedText): RangeSet {
        val string = text.string
        val lines = RangeSet()
        for (range in ranges) {
            var start = range.start
            while (start > 0 && !Letters.isNewline(string[start - 1].code)) start--
            var end = range.end
            if (!range.isEmpty && end > start && Letters.isNewline(string[Letters.previous(string, end)].code)) {
                end = Letters.previous(string, end)
            } else {
                while (end < string.length && !Letters.isNewline(string[end].code)) end++
            }
            lines.insert(TextRange(start, end))
        }
        return lines
    }

    /** The line breaks on either side of each line, added in: taking a line style off takes it off them too. */
    fun widenToLineBreaks(lines: RangeSet, text: AttributedText) {
        val string = text.string
        for (line in lines.ranges) {
            if (line.start > 0) lines.insertLetter(Letters.previous(string, line.start), string)
            if (line.end < string.length) lines.insertLetter(line.end, string)
        }
    }

    /** What the selection's lines share: [value] null when none or they differ. */
    data class Shared<T>(val value: T?)

    /**
     * The value every letter of the selection's lines shares (inside null: none, or they differ);
     * null outside when the lines have no letters, so the caret's typing style tells.
     */
    fun <T : Any> lineValue(ranges: List<TextRange>, text: AttributedText, key: (MemoAttrs) -> T?): Shared<T>? {
        val lines = lines(ranges, text)
        if (lines.ranges.none { !it.isEmpty }) return null
        val values = lines.ranges.flatMap { r -> text.runs(r, key).map { it.first } }.toSet()
        return Shared(if (values.size == 1) values.first() else null)
    }

    // Paragraph styles

    /** 제목, 머리말, 부머리말 (null: 본문), on every line the selection touches. */
    fun setParagraph(paragraph: MemoParagraph?, ranges: List<TextRange>, text: AttributedText) {
        val lines = lines(ranges, text)
        if (paragraph == null) widenToLineBreaks(lines, text)
        text.update(lines) { it.copy(paragraph = paragraph) }
    }

    // Alignment

    /**
     * A line of words can be centred or right-set: list, quote, table, code block, timeline lines
     * and their children, and rules stay left. [run] is the line's first letter's attributes (null when empty).
     */
    fun canTakeAlign(line: TextRange, string: String, run: MemoAttrs?): Boolean {
        if (line.length <= 0 || run == null) return true
        val letters = string.substring(line.start, line.end)
        return MemoLists.marker(string, line) == null && !MemoTimeline.isChild(line, string) &&
            run.table == null && !run.code && MemoTimeline.stampLength(letters) == null && !MemoTimeline.isRule(letters)
    }

    /** The caret's line (the selection's first place) can take an alignment. */
    fun canAlign(ranges: List<TextRange>, text: AttributedText): Boolean {
        val caret = ranges.firstOrNull()?.start ?: return false
        val string = text.string
        val line = MemoLists.lineContent(Letters.lineRange(string, caret), string)
        // The line's first letter, wherever the caret is on it.
        var start = caret
        while (start > 0 && !Letters.isNewline(string[start - 1].code)) start--
        val run = if (line.length > 0) text.attributesAt(start) else null
        return canTakeAlign(line, string, run)
    }

    /**
     * Where 정렬 ([align], null for left) goes: every line the selection touches that can take it,
     * an empty line by its line break. Null when none can. Taking it off takes the breaks around too.
     */
    fun alignLines(align: MemoAlign?, ranges: List<TextRange>, text: AttributedText): RangeSet? {
        val string = text.string
        val lines = RangeSet()
        var hasEmpty = false
        for (line in MemoTodoLines.lines(text)) {
            // Judged against the selection itself: a caret is an empty range, which a range set drops.
            val touched = ranges.any { range ->
                if (range.isEmpty) line.start <= range.start && range.start <= line.end
                else range.overlaps(line) || (line.isEmpty && range.start <= line.start && line.start < range.end)
            }
            if (!touched) continue
            if (line.isEmpty) {
                hasEmpty = true
                if (line.start < string.length) lines.insertLetter(line.start, string)
                continue
            }
            if (!canTakeAlign(line, string, text.attributesAt(line.start))) continue
            lines.insert(line)
        }
        if (lines.isEmpty && !hasEmpty) return null
        if (align == null) widenToLineBreaks(lines, text)
        return lines
    }

    // Code

    /** The picked letters when they are part of one line, short of the whole line: `{ }` makes these inline code. */
    fun inlinePick(ranges: List<TextRange>, text: AttributedText): TextRange? {
        val picked = ranges.filter { !it.isEmpty }
        if (picked.size != 1) return null
        val range = picked[0]
        if (text.substring(range).any { Letters.isNewline(it.code) }) return null
        if (lines(listOf(range), text).ranges.firstOrNull() == range) return null
        return range
    }

    private fun allCode(lines: RangeSet, text: AttributedText) =
        lines.ranges.all { r -> text.runs(r) { it.code }.all { it.first } }

    /**
     * The selection's lines are a code block, or the letters picked within a line are all inline
     * code. [codeOn] and [inlineOn]: every picked letter, or the caret's typing style, has it.
     */
    fun isCode(ranges: List<TextRange>, text: AttributedText, codeOn: Boolean, inlineOn: Boolean): Boolean {
        val lines = lines(ranges, text)
        if (lines.ranges.none { !it.isEmpty }) return codeOn
        if (allCode(lines, text)) return true
        // A caret typing inline code.
        if (ranges.none { !it.isEmpty }) return inlineOn
        val pick = inlinePick(ranges, text) ?: return false
        return text.runs(pick) { it.inlineCode }.all { it.first }
    }

    sealed interface CodeChange {
        /** A caret typing inline code stops typing it. */
        data object StopTypingInline : CodeChange
        /** The letters picked within a line become inline code, or plain again. */
        data class Inline(val range: TextRange, val on: Boolean) : CodeChange
        /** Every line the selection touches becomes a code block, or plain again. */
        data class Block(val on: Boolean) : CodeChange
    }

    /** What `{ }` does: a pick within one line toggles inline code; otherwise whole lines toggle a code block. */
    fun codeChange(ranges: List<TextRange>, text: AttributedText, codeOn: Boolean, inlineOn: Boolean): CodeChange {
        val lines = lines(ranges, text)
        val inBlock = lines.ranges.any { !it.isEmpty } && allCode(lines, text)
        val hasPick = ranges.any { !it.isEmpty }
        if (!inBlock && !hasPick && inlineOn) return CodeChange.StopTypingInline
        if (!inBlock) {
            val pick = inlinePick(ranges, text)
            if (pick != null) return CodeChange.Inline(pick, !text.runs(pick) { it.inlineCode }.all { it.first })
        }
        return CodeChange.Block(!isCode(ranges, text, codeOn, inlineOn))
    }

    fun setInlineCode(on: Boolean, pick: TextRange, text: AttributedText) {
        text.update(pick) { if (on) it.copy(inlineCode = true, highlight = null) else it.copy(inlineCode = false) }
    }

    fun setCodeBlock(on: Boolean, ranges: List<TextRange>, text: AttributedText) {
        val lines = lines(ranges, text)
        if (!on) widenToLineBreaks(lines, text)
        // The block takes over any inline code in its lines.
        text.update(lines) { a -> a.copy(code = on, inlineCode = false, highlight = if (on) null else a.highlight) }
    }

    // 서식 지우기

    /** The line styles of every line the selection touches go, whole lines: a code block, a paragraph style, an alignment. */
    fun clearLines(ranges: List<TextRange>, text: AttributedText) {
        val lines = lines(ranges, text)
        widenToLineBreaks(lines, text)
        text.update(lines) { it.copy(code = false, paragraph = null, align = null) }
    }

    /** Back to plain letters: everything but a link, a chip, a table's or an attachment's mark. */
    fun clear(attributes: MemoAttrs): MemoAttrs =
        MemoAttrs(table = attributes.table, attachment = attributes.attachment, todo = attributes.todo, todoBox = attributes.todoBox, link = attributes.link)

    /** [clear] on picked letters. */
    fun clear(range: TextRange, text: AttributedText) = text.update(range, ::clear)
}
