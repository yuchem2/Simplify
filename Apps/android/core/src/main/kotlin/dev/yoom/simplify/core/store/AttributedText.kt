package dev.yoom.simplify.core.store

import dev.yoom.simplify.core.design.Palette
import java.text.BreakIterator

/**
 * A half-open range of UTF-16 units: Swift's `NSRange` and `Range<AttributedString.Index>` both.
 * Swift's AttributedString indices sit on letter (grapheme) boundaries; ranges made by this port's
 * memo code do too, since they come from letter walks or from UTF-16 offsets the editor gives.
 */
data class TextRange(val start: Int, val end: Int) {
    init { require(start <= end) { "start $start > end $end" } }

    val length: Int get() = end - start
    val isEmpty: Boolean get() = start == end
    /** NSRange's `location`. */
    val location: Int get() = start

    /** Swift's `Range.overlaps`: empty ranges overlap nothing. */
    fun overlaps(other: TextRange): Boolean =
        !isEmpty && !other.isEmpty && start < other.end && other.start < end

    operator fun contains(index: Int): Boolean = index in start until end

    override fun toString(): String = "[$start, $end)"

    companion object {
        /** NSRange(location:length:). */
        fun of(location: Int, length: Int): TextRange = TextRange(location, location + length)
    }
}

/** Swift's `RangeSet`: sorted, joined, non-empty ranges. */
class RangeSet(ranges: Iterable<TextRange> = emptyList()) {
    private val parts = mutableListOf<TextRange>()

    init { ranges.forEach(::insert) }

    val ranges: List<TextRange> get() = parts.toList()
    val isEmpty: Boolean get() = parts.isEmpty()

    fun insert(range: TextRange) {
        if (range.isEmpty) return
        var start = range.start
        var end = range.end
        val kept = mutableListOf<TextRange>()
        for (part in parts) {
            if (part.end < start || part.start > end) kept += part
            else {
                start = minOf(start, part.start)
                end = maxOf(end, part.end)
            }
        }
        kept += TextRange(start, end)
        kept.sortBy { it.start }
        parts.clear()
        parts += kept
    }

    /** `insert(_:within:)`: the one letter starting at [index]. */
    fun insertLetter(index: Int, string: String) = insert(TextRange(index, Letters.next(string, index)))

    override fun equals(other: Any?): Boolean = other is RangeSet && other.parts == parts
    override fun hashCode(): Int = parts.hashCode()
    override fun toString(): String = parts.toString()
}

/**
 * Letters as Swift counts them: `Character`s (extended grapheme clusters), with Swift's
 * `isNewline`/`isWhitespace`, which look at a Character's first scalar. Line breaks are always
 * letters of their own, `\r\n` one letter of two units.
 */
object Letters {
    fun isNewline(codePoint: Int): Boolean =
        codePoint in 0x0A..0x0D || codePoint == 0x85 || codePoint == 0x2028 || codePoint == 0x2029

    /** Unicode White_Space, as Swift's `Character.isWhitespace` (not Kotlin's, which differs). */
    fun isWhitespace(codePoint: Int): Boolean = codePoint in 0x09..0x0D || codePoint == 0x20 || codePoint == 0x85 ||
        codePoint == 0xA0 || codePoint == 0x1680 || codePoint in 0x2000..0x200A || codePoint == 0x2028 ||
        codePoint == 0x2029 || codePoint == 0x202F || codePoint == 0x205F || codePoint == 0x3000

    fun isNewline(letter: String): Boolean = letter.isNotEmpty() && isNewline(letter.codePointAt(0))
    fun isWhitespace(letter: String): Boolean = letter.isNotEmpty() && isWhitespace(letter.codePointAt(0))

    /** Swift's `Character.isASCII && isNumber`: one ASCII figure (or `\r\n`'s no). */
    fun isAsciiDigit(letter: String): Boolean = letter.length == 1 && letter[0] in '0'..'9'

    /** Every letter boundary from 0 to the end, as UTF-16 offsets. */
    fun boundaries(string: String): IntArray {
        if (string.isEmpty()) return intArrayOf(0)
        val it = BreakIterator.getCharacterInstance()
        it.setText(string)
        val found = ArrayList<Int>()
        var at = it.first()
        while (at != BreakIterator.DONE) {
            found += at
            at = it.next()
        }
        return found.toIntArray()
    }

    fun split(string: String): List<String> {
        val b = boundaries(string)
        return (0 until b.size - 1).map { string.substring(b[it], b[it + 1]) }
    }

    /** Swift's `characters.count`. */
    fun count(string: String): Int = boundaries(string).size - 1

    /** Swift's `allSatisfy(\.isWhitespace)` over the letters. */
    fun isBlank(string: String): Boolean = split(string).all(::isWhitespace)

    /** The UTF-16 offset of the [n]th letter (clamped to the end). */
    fun offset(string: String, n: Int): Int {
        val b = boundaries(string)
        return b[n.coerceIn(0, b.size - 1)]
    }

    /** How many letters lie before UTF-16 offset [utf16]. */
    fun letterCount(string: String, utf16: Int): Int = count(string.substring(0, utf16))

    /** The boundary after the letter at [index]. */
    fun next(string: String, index: Int): Int {
        if (index >= string.length) return string.length
        if (string[index] == '\r' && index + 1 < string.length && string[index + 1] == '\n') return index + 2
        val it = BreakIterator.getCharacterInstance()
        it.setText(string)
        return it.following(index)
    }

    /** The boundary before [index]. */
    fun previous(string: String, index: Int): Int {
        if (index <= 0) return 0
        if (index >= 2 && string[index - 1] == '\n' && string[index - 2] == '\r') return index - 2
        val it = BreakIterator.getCharacterInstance()
        it.setText(string)
        return it.preceding(index)
    }

    /** The letter starting at [index]. */
    fun at(string: String, index: Int): String = string.substring(index, next(string, index))

    /** A line break starts at [index]: its length (2 for `\r\n`), or 0. */
    fun breakLength(string: String, index: Int): Int {
        if (index >= string.length || !isNewline(string[index].code)) return 0
        return if (string[index] == '\r' && index + 1 < string.length && string[index + 1] == '\n') 2 else 1
    }

    /** A line break ends just before [index]. */
    fun breakBefore(string: String, index: Int): Boolean = index > 0 && isNewline(string[index - 1].code)

    /**
     * NSString's `lineRange(for:)` at [location]: the line's letters and its break (`\n`, `\r`,
     * `\r\n`, U+0085, U+2028, U+2029). [paragraphsOnly] leaves out U+2028, as `paragraphRange` does.
     */
    fun lineRange(string: CharSequence, location: Int, paragraphsOnly: Boolean = false): TextRange {
        fun ends(c: Char) = c == '\n' || c == '\r' || c == '\u0085' || c == ' ' || (!paragraphsOnly && c == ' ')
        var start = minOf(location, string.length)
        // Inside a `\r\n`, the line is the one the pair ends.
        if (start > 0 && start < string.length && string[start] == '\n' && string[start - 1] == '\r') start -= 1
        while (start > 0 && !ends(string[start - 1])) start--
        var end = minOf(location, string.length)
        if (end > 0 && end < string.length && string[end] == '\n' && string[end - 1] == '\r') end -= 1
        while (end < string.length && !ends(string[end])) end++
        if (end < string.length) {
            end += if (string[end] == '\r' && end + 1 < string.length && string[end + 1] == '\n') 2 else 1
        }
        return TextRange(start, end)
    }

    /** NSString's `lineRange(for:)` over a whole range: from its first line's start to its last line's end. */
    fun lineRange(string: CharSequence, range: TextRange, paragraphsOnly: Boolean = false): TextRange {
        val first = lineRange(string, range.start, paragraphsOnly)
        if (range.isEmpty) return first
        val last = lineRange(string, range.end - 1, paragraphsOnly)
        return TextRange(first.start, maxOf(first.end, last.end))
    }
}

/** The memo letters' formatting (Swift's `MemoScope` attributes). Flags are on or absent, as Swift's are. */
data class MemoAttrs(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val paragraph: MemoParagraph? = null,
    val code: Boolean = false,
    val inlineCode: Boolean = false,
    val align: MemoAlign? = null,
    val table: String? = null,
    val attachment: String? = null,
    val math: Boolean = false,
    val script: MemoScript? = null,
    val ink: Palette? = null,
    val highlight: Palette? = null,
    val todo: MemoTodo? = null,
    val todoBox: Boolean = false,
    /** Swift's `memoLink`. */
    val link: String? = null,
) {
    companion object {
        val NONE = MemoAttrs()
    }
}

/**
 * Swift's `AttributedString` holding memo attributes: letters (UTF-16, as Kotlin strings are) and
 * one [MemoAttrs] per UTF-16 unit. Runs are neighbours with equal attributes, as Swift joins them,
 * so equality is letters + attributes whatever pieces built it. Mutable, standing in for Swift's
 * `inout` value: [copy] before changing one that is shared.
 */
class AttributedText private constructor(private val chars: StringBuilder, private val attrs: ArrayList<MemoAttrs>) {
    constructor(string: String = "", attributes: MemoAttrs = MemoAttrs.NONE) :
        this(StringBuilder(string), ArrayList<MemoAttrs>(string.length).apply { repeat(string.length) { add(attributes) } })

    /** One stretch of letters with the same attributes. */
    data class Run(val range: TextRange, val attributes: MemoAttrs)

    /** Swift's `String(text.characters)`. */
    val string: String get() = chars.toString()
    val length: Int get() = chars.length
    val isEmpty: Boolean get() = chars.isEmpty()

    fun attributesAt(index: Int): MemoAttrs = attrs[index]

    val runs: List<Run> get() = runs(TextRange(0, length))

    fun runs(range: TextRange): List<Run> {
        val found = mutableListOf<Run>()
        var start = range.start
        while (start < range.end) {
            var end = start + 1
            while (end < range.end && attrs[end] == attrs[start]) end++
            found += Run(TextRange(start, end), attrs[start])
            start = end
        }
        return found
    }

    /** Swift's `text.runs[key]`: runs of one attribute's value, the rest ignored. */
    fun <T> runs(range: TextRange = TextRange(0, length), value: (MemoAttrs) -> T): List<Pair<T, TextRange>> {
        val found = mutableListOf<Pair<T, TextRange>>()
        var start = range.start
        while (start < range.end) {
            val v = value(attrs[start])
            var end = start + 1
            while (end < range.end && value(attrs[end]) == v) end++
            found += v to TextRange(start, end)
            start = end
        }
        return found
    }

    /** Swift's `text.runs[index]`: the run holding the letter at [index]. */
    fun runAt(index: Int): Run {
        var start = index
        while (start > 0 && attrs[start - 1] == attrs[index]) start--
        var end = index + 1
        while (end < length && attrs[end] == attrs[index]) end++
        return Run(TextRange(start, end), attrs[index])
    }

    fun substring(range: TextRange): String = chars.substring(range.start, range.end)

    /** Swift's `AttributedString(text[range])`. */
    operator fun get(range: TextRange): AttributedText =
        AttributedText(StringBuilder(chars.substring(range.start, range.end)), ArrayList(attrs.subList(range.start, range.end)))

    fun replace(range: TextRange, with: AttributedText) {
        chars.replace(range.start, range.end, with.chars.toString())
        attrs.subList(range.start, range.end).clear()
        attrs.addAll(range.start, with.attrs)
    }

    fun remove(range: TextRange) = replace(range, AttributedText())

    fun insert(at: Int, text: AttributedText) = replace(TextRange(at, at), text)

    fun append(text: AttributedText) = insert(length, text)

    operator fun plus(other: AttributedText): AttributedText = copy().also { it.append(other) }

    /** Changes every letter's attributes in [range], as Swift's `text[range][Key.self] = value`. */
    fun update(range: TextRange, change: (MemoAttrs) -> MemoAttrs) {
        // Swift's ranges never split a scalar; a split pair would write as two `?` in the body.
        var start = range.start
        var end = range.end
        if (start in 1 until length && chars[start].isLowSurrogate() && chars[start - 1].isHighSurrogate()) start--
        if (end in 1 until length && chars[end].isLowSurrogate() && chars[end - 1].isHighSurrogate()) end++
        for (i in start until end) attrs[i] = change(attrs[i])
    }

    fun update(ranges: RangeSet, change: (MemoAttrs) -> MemoAttrs) = ranges.ranges.forEach { update(it, change) }

    /** Every letter in [range] gets [attributes] (`setAttributes`). */
    fun set(range: TextRange, attributes: MemoAttrs) = update(range) { attributes }

    /** Swift's `text[rangeSet]`: the pieces joined. */
    operator fun get(ranges: RangeSet): AttributedText =
        ranges.ranges.fold(AttributedText()) { all, r -> all.also { it.append(this[r]) } }

    fun copy(): AttributedText = AttributedText(StringBuilder(chars), ArrayList(attrs))

    override fun equals(other: Any?): Boolean =
        other is AttributedText && other.chars.toString() == chars.toString() && other.attrs == attrs

    override fun hashCode(): Int = 31 * chars.toString().hashCode() + attrs.hashCode()

    override fun toString(): String = runs.joinToString("") { run ->
        val a = run.attributes
        if (a == MemoAttrs.NONE) substring(run.range) else "{${substring(run.range)}|$a}"
    }
}
