package dev.yoom.simplify.core.store

import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Files attached to memos. In the memo an attachment is one placeholder letter carrying
 * [MemoAttrs.attachment], whose value `<id>/<original name>` is also the file's place in the
 * attachment folder ([AttachmentStore]) and the synced folder (docs/SYNC_FORMAT.md §7).
 */
object MemoAttachments {
    /** The letter that stands for an attachment in a memo's text. */
    const val PLACEHOLDER = "￼"
    /** The largest file that can be attached: 25 MB, as Finder counts. */
    const val LIMIT: Long = 25_000_000
    const val LIMIT_MESSAGE = "25MB까지 붙일 수 있어요"

    /** One attachment as a memo names it: [id] a UUID string (its folder), [name] the file's original name. */
    data class Ref(val id: String, val name: String) {
        val value: String get() = "$id/$name"

        /** The name's extension, lower case, or "" without one. */
        val fileExtension: String
            get() {
                val dot = name.lastIndexOf('.')
                return if (dot <= 0) "" else name.substring(dot + 1).lowercase()
            }

        companion object {
            /** From a stored `<id>/<name>`; null when the id is not a UUID or the name is empty, `.`, `..` or holds a slash. */
            fun of(value: String): Ref? {
                val slash = value.indexOf('/')
                if (slash < 0) return null
                val id = value.substring(0, slash)
                val name = value.substring(slash + 1)
                if (parseUuid(id) == null || name.isEmpty() || name.contains('/') || name == "." || name == "..") return null
                return Ref(id, name)
            }
        }
    }

    data class Found(val range: TextRange, val ref: Ref)

    /** Every attachment in the text, each placeholder letter on its own. */
    fun attachments(text: AttributedText): List<Found> {
        val found = mutableListOf<Found>()
        val string = text.string
        for ((value, range) in text.runs { it.attachment }) {
            val ref = value?.let(Ref::of) ?: continue
            eachLetter(string, range) { letter, at -> if (letter == PLACEHOLDER) found += Found(at, ref) }
        }
        return found
    }

    fun ids(text: AttributedText): Set<String> = attachments(text).map { it.ref.id }.toSet()

    /** Letters carrying the attachment mark that are not its placeholder, or whose mark cannot be read: they lose the mark. */
    fun strays(text: AttributedText): RangeSet {
        val strays = RangeSet()
        val string = text.string
        for ((value, range) in text.runs { it.attachment }) {
            if (value == null) continue
            if (Ref.of(value) == null) {
                strays.insert(range)
                continue
            }
            eachLetter(string, range) { letter, at -> if (letter != PLACEHOLDER) strays.insert(at) }
        }
        return strays
    }

    /** Placeholder letters with no attachment: they stand for nothing and go. */
    fun loosePlaceholders(text: AttributedText): RangeSet {
        val loose = RangeSet()
        val string = text.string
        for ((value, range) in text.runs { it.attachment }) {
            if (value != null) continue
            eachLetter(string, range) { letter, at -> if (letter == PLACEHOLDER) loose.insert(at) }
        }
        return loose
    }

    private inline fun eachLetter(string: String, range: TextRange, body: (String, TextRange) -> Unit) {
        var index = range.start
        while (index < range.end) {
            val next = Letters.next(string, index)
            body(string.substring(index, next), TextRange(index, next))
            index = next
        }
    }

    /** [Insertion.at] and [Insertion.caret] are in letters, as Swift's; [Insertion.piece] goes in at `at`. */
    data class Insertion(val at: Int, val piece: AttributedText, val caret: Int)

    /**
     * Where attachments go in at [offset] (letters): each on a line of its own, out of a table past
     * its last row, with a line break after so the caret starts a plain line under the last one.
     */
    fun insertion(refs: List<Ref>, text: AttributedText, offset: Int): Insertion {
        val string = text.string
        val b = Letters.boundaries(string)
        val count = b.size - 1
        fun newline(i: Int) = Letters.isNewline(string.substring(b[i], b[i + 1]))
        fun tableID(index: Int): String? {
            var line = index
            while (line > 0 && !newline(line - 1)) line--
            if (line >= count || newline(line)) return null
            return text.attributesAt(b[line]).table
        }
        var at = offset.coerceIn(0, count)
        var index = at
        val table = tableID(index)
        if (table != null) {
            while (index < count) {
                while (index < count && !newline(index)) index++
                if (index >= count) break
                val next = index + 1
                if (tableID(next) != table || next >= count || newline(next)) break
                index = next
            }
            at = index
        }
        index = at
        val piece = AttributedText()
        if (index > 0 && !newline(index - 1)) piece.append(AttributedText("\n"))
        refs.forEachIndexed { number, ref ->
            if (number > 0) piece.append(AttributedText("\n"))
            piece.append(AttributedText(PLACEHOLDER, MemoAttrs(attachment = ref.value)))
        }
        // A line break after: one added, or the one already there.
        val breakFollows = index < count && newline(index)
        if (!breakFollows) piece.append(AttributedText("\n"))
        return Insertion(at, piece, at + Letters.count(piece.string) + if (breakFollows) 1 else 0)
    }

    /** What 첨부 지우기 takes away: the attachment's letter, with its line break when nothing else is on its line. */
    fun removal(range: TextRange, text: AttributedText): TextRange {
        val string = text.string
        val startsLine = range.start == 0 || Letters.isNewline(string[Letters.previous(string, range.start)].code)
        if (!startsLine || range.end >= string.length || Letters.breakLength(string, range.end) == 0) return range
        return TextRange(range.start, Letters.next(string, range.end))
    }

    /** What an attachment reads as outside the memo. */
    fun label(ref: Ref): String = "📎 ${ref.name}"

    /** The memo as plain text: attachments as `📎 name`, formulas in `$…$` ([MemoMath.plainText]), no plain marks. */
    fun plainText(text: AttributedText): String {
        val found = attachments(text)
        if (found.isEmpty()) return MemoLists.withoutPlainMarks(MemoMath.plainText(text))
        val copy = text.copy()
        for (item in found.reversed()) copy.replace(item.range, AttributedText(label(item.ref)))
        return MemoLists.withoutPlainMarks(MemoMath.plainText(copy))
    }

    /** The ids the stored memos use, or null when one cannot be read: it may use any, so nothing is cleared away. */
    fun referenced(bodies: List<ByteArray?>): Set<String>? {
        val ids = mutableSetOf<String>()
        for (body in bodies) {
            val text = MemoText.decodeIfReadable(body) ?: return null
            ids += ids(text)
        }
        return ids
    }

    /** `248KB`, `1.4MB`: a file's size as the card shows it. */
    fun sizeText(bytes: Long): String {
        if (bytes < 1000) return "${bytes}B"
        if (bytes < 1_000_000) return "${(bytes / 1000.0).roundToLong()}KB"
        val units = listOf("MB", "GB", "TB")
        var value = bytes / 1_000_000.0
        var unit = 0
        while (value >= 1000 && unit < units.size - 1) {
            value /= 1000
            unit++
        }
        val rounded = Math.round(value * 10) / 10.0
        return (if (rounded == Math.round(rounded).toDouble()) "${rounded.toLong()}" else "%.1f".format(Locale.ROOT, rounded)) + units[unit]
    }

    /** The few letters on a card's file mark: `PDF`, `XLS`, `ZIP`. */
    fun badge(ref: Ref): String {
        val ext = ref.fileExtension
        if (ext.isEmpty()) return "FILE"
        return badges[ext] ?: Letters.split(ext.uppercase()).take(4).joinToString("")
    }

    private val badges = mapOf(
        "xlsx" to "XLS", "xlsm" to "XLS", "docx" to "DOC", "pptx" to "PPT", "numbers" to "NUM", "pages" to "PAGE", "jpeg" to "JPG", "markdown" to "MD",
    )

    // Clearing away

    /** An attachment no memo uses, waiting to be removed: when it was first found unused, and by which run of the app. */
    data class Pending(val since: Instant, val launch: String)

    /** How long an unused attachment waits within the run that found it (undo can still bring it back). The next run removes it at once. */
    val GRACE: Duration = Duration.ofMinutes(30)

    data class Sweep(val remove: Set<String>, val pending: Map<String, Pending>)

    /** Which stored attachments to remove now, and which wait. One in use again stops waiting. */
    fun sweep(stored: Set<String>, referenced: Set<String>, pending: Map<String, Pending>, launch: String, now: Instant): Sweep {
        val remove = mutableSetOf<String>()
        val waiting = mutableMapOf<String, Pending>()
        for (id in stored) {
            if (id in referenced) continue
            val found = pending[id]
            if (found != null) {
                if (found.launch != launch || Duration.between(found.since, now) >= GRACE) remove += id else waiting[id] = found
            } else {
                waiting[id] = Pending(now, launch)
            }
        }
        return Sweep(remove, waiting)
    }
}
