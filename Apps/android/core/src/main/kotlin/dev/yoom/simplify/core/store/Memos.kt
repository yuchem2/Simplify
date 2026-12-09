package dev.yoom.simplify.core.store

/**
 * The store-free part of Swift's `Memos`: how a period's memos are named. A memo made with
 * `+ 새 메모` is `새 메모`, or `새 메모(1)`, `새 메모(2)` … when the period has that name; a memo from
 * before a period could have several has no stored name and shows as `새 메모` by the same rule.
 * Reading and writing the memos themselves comes with the Android store.
 */
object Memos {
    /** The name every new memo starts from. */
    const val DEFAULT_NAME = "새 메모"

    /**
     * The names the memos show, in their order: each stored name, `(1)` and up added to one an
     * earlier memo already shows, and the `새 메모` rule for one without a name. Stored names are
     * taken first, so a memo without one never takes a name another memo has.
     */
    fun names(titles: List<String>): List<String> {
        val taken = mutableSetOf<String>()
        val shown = titles.map { title ->
            if (title.isEmpty()) null else freeName(title, taken).also { taken += it }
        }.toMutableList()
        for (index in shown.indices) {
            if (shown[index] != null) continue
            val name = freeName(DEFAULT_NAME, taken + titles)
            taken += name
            shown[index] = name
        }
        return shown.map { it!! }
    }

    /** [name], or `name(1)`, `name(2)` … the first one not in [taken]. */
    fun freeName(name: String, taken: Set<String>): String {
        if (name !in taken) return name
        var number = 1
        while ("$name($number)" in taken) number++
        return "$name($number)"
    }

    /** `새 메모`, `새 메모(3)`: a name nobody typed. */
    fun isDefaultName(name: String): Boolean {
        if (!name.startsWith(DEFAULT_NAME)) return false
        val rest = name.substring(DEFAULT_NAME.length)
        if (rest.isEmpty()) return true
        if (!rest.startsWith("(") || !rest.endsWith(")") || rest.length < 2) return false
        val number = rest.substring(1, rest.length - 1)
        return number.isNotEmpty() && number.all { it in '0'..'9' }
    }
}
