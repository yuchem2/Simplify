package dev.yoom.simplify.core.store

/**
 * Finding words in one memo (⌘F): where they are, which letters are left out, and what a
 * replacement may put in. Places are UTF-16 ranges, as the editor counts.
 */
object MemoFind {
    /**
     * Every place [query] stands in [text], front to back, without overlaps. Upper and lower case are
     * one; Korean is matched letter for letter, so `회` finds `회의`. A ToDo chip's letters and an
     * attachment's placeholder are left out: a place that touches one does not count.
     */
    fun matches(query: String, text: AttributedText): List<TextRange> {
        if (query.isEmpty()) return emptyList()
        val string = text.string
        if (string.isEmpty()) return emptyList()
        val skipped = skippedRanges(text)
        val found = mutableListOf<TextRange>()
        var start = 0
        while (start < string.length) {
            // shortcut: Java's per-unit case folding, not NSString's full folding (`ß` vs `SS` differ); fine for Korean and ASCII.
            val at = (start..string.length - query.length).firstOrNull { string.regionMatches(it, query, 0, query.length, ignoreCase = true) } ?: break
            val hit = TextRange.of(at, query.length)
            if (skipped.none { it.overlaps(hit) }) found += hit
            start = hit.end
        }
        return found
    }

    /** The letters finding passes over: ToDo chips and attachments, as UTF-16 ranges. */
    fun skippedRanges(text: AttributedText): List<TextRange> {
        val ranges = mutableListOf<TextRange>()
        for (run in text.runs) {
            if (run.attributes.todo == null && run.attributes.attachment == null) continue
            val last = ranges.lastOrNull()
            if (last != null && last.end == run.range.start) ranges[ranges.size - 1] = TextRange(last.start, run.range.end)
            else ranges += run.range
        }
        return ranges
    }

    /** The place to show first: the first at or after [caret], else the first of all. */
    fun firstIndex(caret: Int, matches: List<TextRange>): Int? {
        if (matches.isEmpty()) return null
        return matches.indexOfFirst { it.start >= caret }.let { if (it < 0) 0 else it }
    }

    /** The next ([step] 1) or previous (-1) place from [index], going round at either end. */
    fun step(index: Int?, step: Int, count: Int): Int? {
        if (count <= 0) return null
        if (index == null) return if (step < 0) count - 1 else 0
        return ((index + step) % count + count) % count
    }

    /** What a replacement puts in: without line breaks, and in a table row without the tabs that split its cells. */
    fun replacement(letters: String, inTable: Boolean): String =
        letters.filter { !(it == '\n' || it == '\r' || it == ' ' || it == ' ' || (inTable && it == '\t')) }

    /** The places that change when every one is replaced, back to front so each range is still where it was found. */
    fun replaceAllOrder(matches: List<TextRange>): List<TextRange> = matches.sortedByDescending { it.start }
}
