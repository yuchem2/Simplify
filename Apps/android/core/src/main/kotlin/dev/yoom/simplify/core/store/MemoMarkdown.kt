package dev.yoom.simplify.core.store

/**
 * Markdown pasted into a memo. Only telling Markdown apart ([looks]) is ported: Swift's
 * `memoText` converts through Foundation's CommonMark parser (`AttributedString(markdown:)`),
 * which has no counterpart here without a new dependency (e.g. commonmark-java with the GFM
 * table and strikethrough extensions). Until then a paste stays plain letters.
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
}
