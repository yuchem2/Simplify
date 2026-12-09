package dev.yoom.simplify.core.store

import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Document
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.LinkReferenceDefinition
import org.commonmark.node.ListBlock
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser

/**
 * Markdown pasted into a memo, as the memo's own formatting rather than its marks: `#` lines
 * become a title, heading or subheading; `**` `*` `~~` bold, italic and strikethrough; code
 * spans and blocks inline code and code blocks; lists and quotes the memo's own list letters
 * (`• `, `- `, `1. `, `> `, a tab a level); links whose address [MemoLinks] takes links; `---`
 * a rule; tables a memo table; `$…$` and `$$…$$` formulas. A ToDo line (`- [ ] 글`) becomes a
 * dash item, struck through when done, never a ToDo chip. HTML tags and footnotes stay letters.
 *
 * Swift parses with Foundation's `AttributedString(markdown:)` and reads its runs' intents; this
 * port walks commonmark-java's tree (GFM tables, strikethrough and bare-address links, as Foundation
 * links them) to the same memo letters.
 *
 * [looks] decides whether pasted words are Markdown at all, by one sure sign; lists, quotes and
 * rules alone are not one, as the memo already reads those letters as they are.
 */
object MemoMarkdown {
    /** The letters a rule becomes ([MemoTimeline.isRule]). */
    const val RULE = "────"

    // ICU's `\w` and `\s` are Unicode-wide; Java's are ASCII, so they are spelled out.
    private const val W = "\\p{IsAlphabetic}\\p{M}\\p{Nd}\\p{Pc}\\u200C\\u200D"
    private const val S = "\\t\\n\\u000B\\f\\r\\u0085\\p{Z}"

    /**
     * Signs only Markdown gives: a `#` heading, a code fence, `**bold**` `__bold__` `~~struck~~`,
     * `*italic*` `_italic_` on word edges, a code span, a link or picture, a ToDo line, `$$`.
     * `a*b*c`, `snake_case_name`, file paths, dates and sums of money are not.
     */
    private val signs: List<Regex> = listOf(
        "^ {0,3}#{1,6}[ \\t]+[^$S]",
        "^ {0,3}(```|~~~)",
        "(?<![$W*])\\*\\*(?![$S*])[^\\n]*?(?<![$S*])\\*\\*(?!\\*)",
        // Not a Python name (`__init__`, `__name__`).
        "(?<![${W}_])__(?![${S}_])(?![A-Za-z0-9_]+__)[^\\n]*?(?<![${S}_])__(?![${W}_]|\\.[$W])",
        "(?<![$W~])~~(?![$S~])[^\\n]*?(?<![$S~])~~(?!~)",
        "(?<![$W*])\\*(?![$S*])[^*\\n]+?(?<![$S*])\\*(?!\\*)",
        "(?<![${W}_])_(?![${S}_])[^_\\n]+?(?<![${S}_])_(?![${W}_]|\\.[$W])",
        "`[^`\\n]+`",
        "!?\\[[^\\]\\n]*\\]\\([^)$S]+(?:[$S]+\"[^\"\\n]*\")?\\)",
        "^[ \\t]*(?:>[ \\t]*)?[-*+][ \\t]+\\[[ xX]\\][ \\t]",
        "\\$\\$",
    ).map { Regex(it, RegexOption.MULTILINE) }

    /** The words carry at least one sure sign of Markdown. */
    fun looks(text: String): Boolean = signs.any { it.containsMatchIn(text) }

    // Converting

    private val parser: Parser = Parser.builder()
        .extensions(listOf(TablesExtension.create(), StrikethroughExtension.create(), AutolinkExtension.create()))
        .includeSourceSpans(IncludeSourceSpans.BLOCKS)
        .build()

    /** The Markdown as memo letters. Tables get new ids from [newID]. */
    fun memoText(markdown: String, newID: () -> String = MemoTablePaste::newID): AttributedText {
        val normalized = markdown.replace("\r\n", "\n").replace("\r", "\n")
        val (source, formulas) = takingFormulas(normalized)
        return Builder(source.split("\n"), formulas, newID).build(parser.parse(source))
    }

    // Formulas

    /**
     * A formula taken out before parsing (so `_` and `*` in it are not read as emphasis) and the
     * letters it was written with, which code and tables keep as they were.
     */
    internal data class Formula(val latex: String, val original: String, val isDisplay: Boolean)

    internal const val OPEN_MARK = ''
    internal const val CLOSE_MARK = ''
    private val placeholder = Regex("(\\d+)")

    private fun placeholder(index: Int) = "$OPEN_MARK$index$CLOSE_MARK"

    /**
     * The Markdown with every `$…$` and `$$…$$` outside code put aside as a placeholder. `$$`
     * lines on their own (one line or several) are a display formula; within a line, `$` opens
     * only before a letter that is not a space or a figure and closes only after one that is not
     * a space, and never before a figure, so sums of money stay as written.
     */
    internal fun takingFormulas(text: String): Pair<String, List<Formula>> {
        val formulas = mutableListOf<Formula>()
        val lines = text.split("\n")
        val out = mutableListOf<String>()
        var fence: String? = null
        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trimStart(' ')
            val open = fence
            if (open != null) {
                if (trimmed.startsWith(open)) fence = null
                out += line
                index++
                continue
            }
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                fence = trimmed.take(3)
                out += line
                index++
                continue
            }
            // A quote's marks and spaces in front stay; the rest is looked at.
            val lead = line.takeWhile { it == ' ' || it == '>' || it == '\t' }
            val rest = trimSpaces(line.substring(lead.length))
            if (rest.startsWith("$$")) {
                if (Letters.count(rest) > 4 && rest.endsWith("$$")) {
                    val latex = trimSpaces(rest.substring(2, rest.length - 2))
                    if (latex.isNotEmpty()) {
                        formulas += Formula(latex, rest, true)
                        out += lead + placeholder(formulas.size - 1)
                        index++
                        continue
                    }
                }
                // `$$` and more lines up to one ending in `$$`.
                // Not past a blank line or a code fence: an unclosed `$$` takes nothing more in.
                val stop = (index + 1 until lines.size).firstOrNull { at ->
                    trimSpaces(lines[at]).let { it.isEmpty() || it.startsWith("```") || it.startsWith("~~~") }
                } ?: lines.size
                val end = (index + 1 until stop).firstOrNull { trimSpaces(lines[it]).endsWith("$$") }
                if (end != null) {
                    val inner = lines.subList(index + 1, end + 1)
                    val parts = listOf(rest.substring(2)) + inner.map { line ->
                        val piece = trimSpaces(line.trimStart(' ', '>', '\t'))
                        if (line == lines[end]) piece.dropLast(2) else piece
                    }
                    val latex = parts.map(::trimSpaces).filter { it.isNotEmpty() }.joinToString(" ")
                    if (latex.isNotEmpty()) {
                        val original = (listOf(rest) + inner.map(::trimSpaces)).joinToString("\n")
                        formulas += Formula(latex, original, true)
                        out += lead + placeholder(formulas.size - 1)
                        index = end + 1
                        continue
                    }
                }
            }
            out += inlineFormulas(line, formulas)
            index++
        }
        return out.joinToString("\n") to formulas
    }

    /** The line with its `$…$` and `$$…$$` as placeholders, code spans and `\$` left alone. */
    private fun inlineFormulas(line: String, formulas: MutableList<Formula>): String {
        if ('$' !in line) return line
        val letters = Letters.split(line)
        val result = StringBuilder()
        var at = 0
        fun isSpace(i: Int) = i < 0 || i >= letters.size || Letters.isWhitespace(letters[i])
        fun isFigure(i: Int) = i in letters.indices && Letters.isAsciiDigit(letters[i])
        fun joined(from: Int, to: Int) = letters.subList(from, to).joinToString("")
        while (at < letters.size) {
            val letter = letters[at]
            if (letter == "\\" && at + 1 < letters.size) {
                result.append(letter).append(letters[at + 1])
                at += 2
                continue
            }
            // A code span: as many backticks closing it as opened it.
            if (letter == "`") {
                var ticks = 0
                while (at + ticks < letters.size && letters[at + ticks] == "`") ticks++
                var close = at + ticks
                var found: Int? = null
                while (close < letters.size) {
                    if (letters[close] == "`") {
                        var run = 0
                        while (close + run < letters.size && letters[close + run] == "`") run++
                        if (run == ticks) {
                            found = close
                            break
                        }
                        close += run
                    } else {
                        close++
                    }
                }
                val end = found?.let { it + ticks } ?: (at + ticks)
                result.append(joined(at, end))
                at = end
                continue
            }
            if (letter == "$") {
                val double = at + 1 < letters.size && letters[at + 1] == "$"
                val width = if (double) 2 else 1
                val start = at + width
                if (!isSpace(start) && (double || !isFigure(start))) {
                    var close = start
                    var found: Int? = null
                    while (close < letters.size) {
                        if (letters[close] == "\\") {
                            close += 2
                            continue
                        }
                        if (letters[close] == "$") {
                            val closes = !double || (close + 1 < letters.size && letters[close + 1] == "$")
                            if (closes && !isSpace(close - 1) && close > start && (double || !isFigure(close + 1))) found = close
                            break
                        }
                        close++
                    }
                    if (found != null) {
                        formulas += Formula(joined(start, found), joined(at, found + width), false)
                        result.append(placeholder(formulas.size - 1))
                        at = found + width
                        continue
                    }
                }
                result.append(joined(at, start))
                at = start
                continue
            }
            result.append(letter)
            at++
        }
        return result.toString()
    }

    // Building

    private class Builder(
        private val sourceLines: List<String>,
        private val formulas: List<Formula>,
        private val newID: () -> String,
    ) {
        /** Pieces of the memo in order, each one or more lines; null is a blank line. */
        private val pieces = mutableListOf<AttributedText?>()
        /** List items whose first line has been written (later blocks of the item follow it). */
        private val startedItems = mutableSetOf<ListItem>()
        private var lastLine: Int? = null

        fun build(document: Node): AttributedText {
            leaves(document).forEach(::add)
            // No blank lines at the ends.
            while (pieces.isNotEmpty() && pieces.first() == null) pieces.removeAt(0)
            while (pieces.isNotEmpty() && pieces.last() == null) pieces.removeAt(pieces.size - 1)
            val text = AttributedText()
            pieces.forEachIndexed { index, piece ->
                if (index > 0) text.append(AttributedText("\n"))
                if (piece != null) text.append(piece)
            }
            return text
        }

        /** The leaf blocks in order: paragraphs, headings, code blocks, rules, tables, HTML. */
        private fun leaves(node: Node): List<Node> = when (node) {
            is Document, is BlockQuote, is ListBlock, is ListItem -> children(node).flatMap(::leaves)
            // Foundation gives no runs for these, so no block.
            is LinkReferenceDefinition -> emptyList()
            is Heading -> if (node.firstChild == null) emptyList() else listOf(node)
            is FencedCodeBlock -> if (node.literal.isEmpty()) emptyList() else listOf(node)
            else -> listOf(node)
        }

        private fun children(node: Node) = generateSequence(node.firstChild) { it.next }.toList()

        // Blank lines

        /** One blank line where the Markdown had blank lines before the block (several are one). */
        private fun spaceBefore(block: Node) {
            val spans = block.sourceSpans
            if (spans.isEmpty()) return
            val start = spans.first().lineIndex + 1
            val end = maxOf(start, spans.last().lineIndex + 1)
            val last = lastLine
            if (last != null && start > last + 1) {
                val between = sourceLines.subList(last, minOf(start - 1, sourceLines.size))
                if (between.any { trimSpaces(it).isEmpty() } && pieces.isNotEmpty() && pieces.last() != null) pieces += null
            }
            lastLine = maxOf(last ?: 0, end)
        }

        // Blocks

        private fun add(block: Node) {
            spaceBefore(block)
            when (block) {
                is TableBlock -> pieces += table(block)
                is FencedCodeBlock -> pieces += code(block.literal)
                is IndentedCodeBlock -> pieces += code(block.literal)
                is ThematicBreak -> pieces += AttributedText(RULE)
                is Heading -> {
                    val line = prefix(block).letters + withFormulas(inline(block))
                    val style = when (block.level) {
                        1 -> MemoParagraph.TITLE
                        2 -> MemoParagraph.HEADING
                        else -> MemoParagraph.SUB
                    }
                    line.update(TextRange(0, line.length)) { it.copy(paragraph = style) }
                    pieces += line
                }
                is Paragraph -> pieces += paragraph(block)
                // HTML on lines of its own: its letters.
                is HtmlBlock -> pieces += AttributedText(trimmingBreak(literal(block.literal)))
            }
        }

        private fun code(letters: String) = AttributedText(trimmingBreak(literal(letters)), MemoAttrs(code = true))

        /** A paragraph's lines, each after the quote, tabs and list marker it sits in. */
        private fun paragraph(block: Paragraph): AttributedText {
            val front = prefix(block)
            val words = inline(block)
            // A ToDo line: a list item, no chip; done ones struck through.
            if (front.isItem) {
                val end = Letters.offset(words.string, 4)
                val letters = words.string.substring(0, end)
                if (letters == "[ ] " || letters.lowercase() == "[x] ") {
                    words.remove(TextRange(0, end))
                    if (letters != "[ ] ") words.update(TextRange(0, words.length)) { it.copy(strike = true) }
                }
            }
            val text = AttributedText()
            split(words).forEachIndexed { index, line ->
                if (index > 0) text.append(AttributedText("\n"))
                val before = if (index == 0) front.letters else front.following
                // A formula alone on its line (written between lines with no blank line around
                // it, it is still in their paragraph): a `$$ ` line.
                val formula = formulaIndex(line.string)
                if (before.isEmpty && formula != null && formulas[formula].isDisplay) {
                    text.append(AttributedText(MemoMath.DISPLAY_MARK + formulas[formula].latex))
                    return@forEachIndexed
                }
                text.append(before)
                text.append(withFormulas(line))
            }
            return text
        }

        /**
         * The letters in front of a block's first line (quote, tabs, list marker) and of its
         * later lines (quote and tabs under the item's words), and whether it starts an item.
         */
        private class Front(val letters: AttributedText, val following: AttributedText, val isItem: Boolean)

        private fun prefix(block: Node): Front {
            val containers = generateSequence(block.parent) { it.parent }.toList()
            val quote = if (containers.any { it is BlockQuote }) "> " else ""
            val item = containers.firstOrNull { it is ListItem } as ListItem?
                ?: return Front(AttributedText(quote), AttributedText(quote), false)
            val level = maxOf(0, containers.count { it is ListBlock } - 1)
            val under = AttributedText(quote + "\t".repeat(level + 1))
            if (!startedItems.add(item)) return Front(under, under, false)
            val marker = when (val list = item.parent) {
                // Numbered on from the list's first number, as Markdown shows it.
                is OrderedList -> MemoLists.label(list.startNumber + children(list).indexOf(item), level) + " "
                is BulletList -> if (list.marker == "-") "- " else "• "
                else -> "• "
            }
            return Front(AttributedText(quote + "\t".repeat(level) + marker), under, true)
        }

        /** A table's rows as a memo table (cells keeping bold, italic, strikethrough all through and their links), or lines when it has one column. */
        private fun table(block: TableBlock): AttributedText {
            // Foundation gives an empty cell no runs, and so a row of empty cells no row.
            val rows = children(block).flatMap(::children).filterIsInstance<TableRow>()
                .map { row -> children(row).filterIsInstance<TableCell>() }
                .filter { row -> row.any { it.firstChild != null } }
                .map { row -> row.map(::cell) }
            MemoTablePaste.tidy(rows)?.let { return MemoTablePaste.table(it, newID()) }
            return AttributedText(rows.joinToString("\n") { row -> row.map { it.text }.filter { it.isNotEmpty() }.joinToString(" ") })
        }

        private fun cell(node: TableCell): MemoTablePaste.Cell {
            val words = inline(node)
            var bold = true
            var italic = true
            var strike = true
            val links = mutableListOf<MemoTablePaste.Cell.Link>()
            val text = StringBuilder()
            for (run in words.runs) {
                val letters = literal(words.substring(run.range))
                text.append(letters)
                run.attributes.link?.let { links += MemoTablePaste.Cell.Link(letters, it) }
                if (Letters.isBlank(letters)) continue
                bold = bold && run.attributes.bold
                italic = italic && run.attributes.italic
                strike = strike && run.attributes.strike
            }
            if (Letters.isBlank(text.toString())) return MemoTablePaste.Cell("")
            return MemoTablePaste.Cell(text.toString(), bold = bold, italic = italic, strike = strike, links = links)
        }

        // Letters

        /** The block's letters with the memo's formatting; soft and hard breaks are line breaks. */
        private fun inline(block: Node): AttributedText = AttributedText().also { inline(block, MemoAttrs.NONE, null, it) }

        /** [url]: the link or picture address the letters sit in, as written. */
        private fun inline(node: Node, attrs: MemoAttrs, url: String?, into: AttributedText) {
            fun words(letters: String, attributes: MemoAttrs = attrs) =
                into.append(AttributedText(letters, attributes.copy(link = url?.let(::address))))
            when (node) {
                is Text -> words(node.literal)
                is HtmlInline -> words(node.literal)
                is Code -> words(literal(node.literal), attrs.copy(inlineCode = true))
                is SoftLineBreak, is HardLineBreak -> into.append(AttributedText("\n"))
                is StrongEmphasis -> children(node).forEach { inline(it, attrs.copy(bold = true), url, into) }
                is Emphasis -> children(node).forEach { inline(it, attrs.copy(italic = true), url, into) }
                is Strikethrough -> children(node).forEach { inline(it, attrs.copy(strike = true), url, into) }
                is Link -> children(node).forEach { inline(it, attrs, node.destination, into) }
                // A picture is its description, or its address when it has none.
                is Image -> if (node.firstChild == null) {
                    into.append(AttributedText(node.destination, attrs.copy(link = address(url ?: node.destination))))
                } else {
                    children(node).forEach { inline(it, attrs, url ?: node.destination, into) }
                }
                else -> children(node).forEach { inline(it, attrs, url, into) }
            }
        }

        /** Swift's `MemoLinks.address(url.absoluteString)`: the address as `URL` writes it, then the memo's check. */
        private fun address(destination: String) = MemoLinks.address(urlEncoded(destination))

        /** Placeholders back to the formulas as they were written (in code and tables). */
        private fun literal(letters: String): String {
            if (OPEN_MARK !in letters) return letters
            return placeholder.replace(letters) { match ->
                match.groupValues[1].toIntOrNull()?.let(formulas::getOrNull)?.original ?: match.value
            }
        }

        /** Placeholders in words as formula letters (`math`), LaTeX without the `$`. */
        private fun withFormulas(words: AttributedText): AttributedText {
            val text = words.copy()
            while (true) {
                val found = text.string.indexOf(OPEN_MARK)
                if (found < 0) break
                val close = text.string.indexOf(CLOSE_MARK, found)
                if (close < 0) break
                val index = text.substring(TextRange(found + 1, close)).toIntOrNull()
                if (index == null || index >= formulas.size) break
                val attributes = text.attributesAt(found).copy(inlineCode = false, link = null, math = true)
                text.replace(TextRange(found, close + 1), AttributedText(formulas[index].latex, attributes))
            }
            return text
        }

        /** The formula a placeholder alone stands for. */
        private fun formulaIndex(letters: String): Int? {
            if (letters.length < 2 || letters.first() != OPEN_MARK || letters.last() != CLOSE_MARK) return null
            return letters.substring(1, letters.length - 1).toIntOrNull()?.takeIf { it < formulas.size }
        }

        /** The words split at their line breaks. */
        private fun split(words: AttributedText): List<AttributedText> {
            val lines = mutableListOf<AttributedText>()
            var start = 0
            words.string.forEachIndexed { index, c ->
                if (c == '\n') {
                    lines += words[TextRange(start, index)]
                    start = index + 1
                }
            }
            lines += words[TextRange(start, words.length)]
            return lines
        }

        private fun trimmingBreak(letters: String) = letters.removeSuffix("\n")
    }

    private val urlLetters = Regex("[A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=]|%[0-9A-Fa-f]{2}")

    /** `URL(string:)`'s `absoluteString`: letters a URL cannot hold (not ASCII, spaces, a lone `%`) as UTF-8 `%XX`, `%XX` kept. */
    internal fun urlEncoded(address: String): String {
        val out = StringBuilder()
        var at = 0
        while (at < address.length) {
            val kept = urlLetters.matchAt(address, at)
            if (kept != null) {
                out.append(kept.value)
                at = kept.range.last + 1
                continue
            }
            val end = at + Character.charCount(address.codePointAt(at))
            address.substring(at, end).toByteArray(Charsets.UTF_8).forEach { out.append("%%%02X".format(java.util.Locale.ROOT, it)) }
            at = end
        }
        return out.toString()
    }
}
