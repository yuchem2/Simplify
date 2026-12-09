package dev.yoom.simplify.core.store

/**
 * The addresses a memo's links may hold, and finding one in typed or pasted letters.
 *
 * Only http, https and mailto: a link opens on a click, so an address that would run something
 * (`javascript:`) or open a local file (`file:`) is never made a link, and one read from a memo or
 * a paste is dropped.
 */
object MemoLinks {
    val schemes = setOf("http", "https", "mailto")

    /** [typed] as a link's address: trimmed, `https://` before a bare `www.…`; null for anything not one whole address. */
    fun address(typed: String): String? {
        val trimmed = trimWhitespace(typed)
        if (trimmed.isEmpty() || Letters.split(trimmed).any(Letters::isWhitespace)) return null
        val full = if (trimmed.lowercase().startsWith("www.")) "https://$trimmed" else trimmed
        return stored(full)
    }

    /** [value] if a link may keep it, else null. For addresses already made, so nothing is added in front. */
    fun stored(value: String): String? {
        if (Letters.split(value).any { Letters.isWhitespace(it) || Letters.isNewline(it) }) return null
        val scheme = SCHEME.find(value)?.groupValues?.get(1)?.lowercase() ?: return null
        if (scheme !in schemes) return null
        if (scheme == "mailto") return if (value.length > "mailto:".length) value else null
        // http and https need a host past `//`.
        if (!value.lowercase().startsWith("$scheme://")) return null
        return if (host(value.substring(scheme.length + 3)).isNotEmpty()) value else null
    }

    private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.\\-]*):")

    /** URL's `host()` from what follows `//`: before the path, past any user, without the port. */
    private fun host(rest: String): String {
        var authority = rest.substring(0, rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it })
        authority = authority.substringAfterLast('@')
        if (authority.startsWith("[")) return authority.substringBefore(']').drop(1)
        val port = authority.substringAfter(':', "")
        // URL(string:) refuses a port that is not a number.
        return if (port.all(Char::isDigit)) authority.substringBefore(':') else ""
    }

    /** A letter a link may be on: not a line break, nor a table's cell-splitting tab. */
    fun canCarry(letter: String): Boolean = !Letters.isNewline(letter) && letter != "\t"

    /** Letters a link may be put on as one: within one line and one table cell, no attached file. */
    fun canTake(letters: String): Boolean =
        letters.isNotEmpty() && Letters.split(letters).none { Letters.isNewline(it) || it == "\t" || it == MemoAttachments.PLACEHOLDER }

    /** The parts of [range] a link may cover: its letters between line breaks and table tabs. */
    fun carried(range: TextRange, string: String): List<TextRange> {
        val parts = mutableListOf<TextRange>()
        var start = range.start
        for (index in range.start..range.end) {
            val ends = index == range.end || string[index].code in setOf(0x0A, 0x0D, 0x09, 0x2028, 0x2029)
            if (!ends) continue
            if (index > start) parts += TextRange(start, index)
            start = index + 1
        }
        return parts
    }

    data class Found(val range: TextRange, val address: String)

    /** The link a letter belongs to, all of it (over the runs other formatting splits it into). */
    fun link(text: AttributedText, at: Int): Found? {
        if (at < 0 || at >= text.length) return null
        val value = text.attributesAt(at).link ?: return null
        val address = stored(value) ?: return null
        var start = at
        while (start > 0 && text.attributesAt(start - 1).link == value) start--
        var end = at + 1
        while (end < text.length && text.attributesAt(end).link == value) end++
        return Found(TextRange(start, end), address)
    }

    /** The link a caret stands in or at the end of. */
    fun linkAtCaret(text: AttributedText, caret: Int): Found? = link(text, caret) ?: link(text, caret - 1)

    /** The memo's own links in [range], their letters and address. */
    fun memoLinks(text: AttributedText, range: TextRange): List<Found> {
        val found = mutableListOf<Found>()
        for ((value, part) in text.runs(range) { it.link }) {
            val address = value?.let(::stored) ?: continue
            val last = found.lastOrNull()
            if (last != null && last.address == address && last.range.end == part.start) {
                found[found.size - 1] = Found(TextRange(last.range.start, part.end), address)
            } else {
                found += Found(part, address)
            }
        }
        return found
    }

    data class Typed(val address: String, val length: Int)

    /**
     * The address a typed word stands for, for links made as the word is finished: one starting
     * `http://`, `https://`, `mailto:` or `www.`, without the closing punctuation a sentence puts
     * after it. [Typed.length] is the UTF-16 units of the word it covers, from the word's start.
     */
    fun typedAddress(word: String): Typed? {
        val lower = word.lowercase()
        if (listOf("http://", "https://", "mailto:", "www.").none { lower.startsWith(it) }) return null
        val letters = Letters.split(word).toMutableList()
        val closing = setOf(".", ",", ";", ":", "!", "?", ")", "]", "}", "'", "\"", "’", "”", "。", "、")
        while (letters.isNotEmpty() && letters.last() in closing) {
            // A `)` that closes one opened inside the address stays (`wiki/Swift_(language)`).
            if (letters.last() == ")" && letters.count { it == "(" } >= letters.count { it == ")" }) break
            letters.removeAt(letters.size - 1)
        }
        val kept = letters.joinToString("")
        val address = address(kept) ?: return null
        if (address == "https://www.") return null
        // Something after `www.` or the scheme.
        val least = when {
            lower.startsWith("www.") -> 4
            lower.startsWith("mailto:") -> 7
            lower.startsWith("https://") -> 8
            else -> 7
        }
        if (letters.size <= least) return null
        return Typed(address, kept.length)
    }
}

/** Swift's `trimmingCharacters(in: .whitespacesAndNewlines)`. */
internal fun trimWhitespace(s: String): String {
    var start = 0
    var end = s.length
    while (start < end && Letters.isWhitespace(s.codePointAt(start))) start += Character.charCount(s.codePointAt(start))
    while (end > start && Letters.isWhitespace(s.codePointBefore(end))) end -= Character.charCount(s.codePointBefore(end))
    return s.substring(start, end)
}

/** Swift's `trimmingCharacters(in: .whitespaces)`: spaces and tabs (Unicode Zs and tab), line breaks kept. */
internal fun trimSpaces(s: String): String {
    fun space(cp: Int) = cp == 0x09 || Character.getType(cp) == Character.SPACE_SEPARATOR.toInt()
    var start = 0
    var end = s.length
    while (start < end && space(s.codePointAt(start))) start += Character.charCount(s.codePointAt(start))
    while (end > start && space(s.codePointBefore(end))) end -= Character.charCount(s.codePointBefore(end))
    return s.substring(start, end)
}

/** Swift's `trimmingCharacters(in: .newlines)`. */
internal fun trimNewlines(s: String): String {
    var start = 0
    var end = s.length
    while (start < end && Letters.isNewline(s[start].code)) start++
    while (end > start && Letters.isNewline(s[end - 1].code)) end--
    return s.substring(start, end)
}
