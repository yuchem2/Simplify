package dev.yoom.simplify.core.store

import dev.yoom.simplify.core.design.Palette
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID

/** Which ToDo a chip stands for, and whether it was done when the chip was last drawn. The ToDo itself is the truth. */
data class MemoTodo(val id: UUID, val isDone: Boolean)

enum class MemoScript(val raw: String) {
    RAISED("raised"), LOWERED("lowered");

    companion object { fun of(raw: String) = entries.firstOrNull { it.raw == raw } }
}

/** A line set in the middle or to the right; left lines have none. */
enum class MemoAlign(val raw: String) {
    CENTER("center"), RIGHT("right");

    companion object { fun of(raw: String) = entries.firstOrNull { it.raw == raw } }
}

/** A line's paragraph style; plain body lines have none. */
enum class MemoParagraph(val raw: String) {
    TITLE("title"), HEADING("heading"), SUB("sub");

    companion object { fun of(raw: String) = entries.firstOrNull { it.raw == raw } }
}

/** Swift's `UUID(uuidString:)`: the 36-letter form only, either case. */
fun parseUuid(value: String): UUID? =
    if (UUID_FORM.matches(value)) UUID.fromString(value) else null

/** Swift's `uuidString`: upper case. */
val UUID.swiftString: String get() = toString().uppercase()

private val UUID_FORM = Regex("[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}")

/**
 * How a memo is written into `DiaryNote.body`: JSON runs of text with the memo formatting
 * (docs/SYNC_FORMAT.md §4). `{"runs":[{"b":true,"c":"red","t":"견적서"},{"t":" 보내기"}],"v":1}`.
 *
 * Bytes match Swift's `JSONEncoder` with `.sortedKeys` exactly (keys in code point order, `/` as
 * `\/`, no spaces), since other devices compare bodies by digest. Unknown palette names and keys
 * are dropped; neighbouring runs with the same formatting are joined. Version 2 only when `u`,
 * `x`, `p`, `tl` or `fa` is used, so older Macs keep reading every other memo.
 */
object MemoText {
    const val VERSION = 2

    /** Null for blank text (the memo is deleted rather than kept). */
    fun encode(text: AttributedText): ByteArray? {
        if (isBlank(text)) return null
        val runs = mutableListOf<Run>()
        for (run in text.runs) {
            var item = Run.from(text.substring(run.range), run.attributes)
            val last = runs.lastOrNull()
            if (last != null && last.sameFormatting(item)) {
                item = item.copy(t = last.t + item.t)
                runs.removeAt(runs.size - 1)
            }
            runs += item
        }
        val needsTwo = runs.any { it.u != null || it.x != null || it.p != null || it.tl != null || it.fa != null }
        val out = StringBuilder("{\"runs\":[")
        runs.forEachIndexed { i, run ->
            if (i > 0) out.append(',')
            run.write(out)
        }
        out.append("],\"v\":").append(if (needsTwo) VERSION else 1).append('}')
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    /** An empty memo for missing or unreadable data. */
    fun decode(data: ByteArray?): AttributedText {
        val document = data?.let(::read) ?: return AttributedText()
        val text = AttributedText()
        document.runs.forEach { text.append(it.attributed()) }
        return text
    }

    /** Like [decode], but null for data that is there and cannot be read (a newer format, or damage), so callers leave it untouched. */
    fun decodeIfReadable(data: ByteArray?): AttributedText? {
        if (data == null) return AttributedText()
        val document = read(data) ?: return null
        if (document.v > VERSION) return null
        return decode(data)
    }

    /** Nothing but spaces and line breaks. */
    fun isBlank(text: AttributedText): Boolean = Letters.isBlank(text.string)

    private class Document(val v: Int, val runs: List<Run>)

    private class Unreadable : Exception()

    /** Swift's `Codable` decoding: a wrong type under `t b i k m s c h td tx tb` makes the memo unreadable; under the newer keys it is left out. */
    private fun read(data: ByteArray): Document? = try {
        val root = Json.parseToJsonElement(strictUtf8(data)) as? JsonObject ?: throw Unreadable()
        val v = (root["v"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull() ?: throw Unreadable()
        val runs = (root["runs"] as? JsonArray ?: throw Unreadable()).map { element ->
            val o = element as? JsonObject ?: throw Unreadable()
            Run(
                t = string(o["t"]) ?: throw Unreadable(),
                b = strictBool(o["b"]), i = strictBool(o["i"]),
                u = looseBool(o["u"]), x = looseBool(o["x"]),
                p = looseString(o["p"]), tl = looseString(o["tl"]), fa = looseString(o["fa"]),
                k = strictBool(o["k"]), kc = looseBool(o["kc"]), al = looseString(o["al"]),
                m = strictBool(o["m"]), s = strictString(o["s"]), c = strictString(o["c"]), h = strictString(o["h"]),
                td = strictString(o["td"]), tx = strictBool(o["tx"]), tb = strictBool(o["tb"]),
                ln = looseString(o["ln"])?.let(MemoLinks::stored),
            )
        }
        Document(v, runs)
    } catch (_: Exception) {
        null
    }

    // Swift's JSONDecoder refuses damaged UTF-8 rather than reading U+FFFD that a save would then keep.
    private fun strictUtf8(data: ByteArray): String =
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString()

    private fun string(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString && e !is JsonNull }?.content
    private fun bool(e: JsonElement?): Boolean? =
        (e as? JsonPrimitive)?.takeIf { !it.isString && e !is JsonNull }?.content?.let { if (it == "true") true else if (it == "false") false else null }
    private fun present(e: JsonElement?) = e != null && e !is JsonNull
    private fun strictBool(e: JsonElement?): Boolean? = if (!present(e)) null else bool(e) ?: throw Unreadable()
    private fun strictString(e: JsonElement?): String? = if (!present(e)) null else string(e) ?: throw Unreadable()
    private fun looseBool(e: JsonElement?): Boolean? = if (!present(e)) null else bool(e)
    private fun looseString(e: JsonElement?): String? = if (!present(e)) null else string(e)

    private data class Run(
        val t: String,
        val b: Boolean? = null, val i: Boolean? = null, val u: Boolean? = null, val x: Boolean? = null,
        val p: String? = null, val tl: String? = null, val fa: String? = null,
        val k: Boolean? = null, val kc: Boolean? = null, val al: String? = null, val m: Boolean? = null,
        val s: String? = null, val c: String? = null, val h: String? = null,
        val td: String? = null, val tx: Boolean? = null, val tb: Boolean? = null, val ln: String? = null,
    ) {
        fun sameFormatting(o: Run) = copy(t = "") == o.copy(t = "")

        /** Keys in code point order, as `.sortedKeys` writes them. */
        fun write(out: StringBuilder) {
            val fields = listOf(
                "al" to al, "b" to b, "c" to c, "fa" to fa, "h" to h, "i" to i, "k" to k, "kc" to kc, "ln" to ln,
                "m" to m, "p" to p, "s" to s, "t" to t, "tb" to tb, "td" to td, "tl" to tl, "tx" to tx, "u" to u, "x" to x,
            ).filter { it.second != null }
            out.append('{')
            fields.forEachIndexed { index, (key, value) ->
                if (index > 0) out.append(',')
                out.append('"').append(key).append("\":")
                if (value is Boolean) out.append(value) else writeString(out, value as String)
            }
            out.append('}')
        }

        fun attributed(): AttributedText {
            val todo = td?.let(::parseUuid)?.let { MemoTodo(it, tx == true) }
            val attrs = MemoAttrs(
                bold = b == true, italic = i == true, underline = u == true, strike = x == true,
                paragraph = p?.let(MemoParagraph::of),
                table = tl?.takeIf { it.isNotEmpty() },
                code = k == true,
                inlineCode = kc == true && k != true,
                align = al?.let(MemoAlign::of),
                math = m == true,
                script = s?.let(MemoScript::of),
                ink = c?.let(Palette::of),
                highlight = if (k != true && kc != true) h?.let(Palette::of) else null,
                todo = todo,
                todoBox = tb == true && todo != null,
                link = ln,
            )
            // Only a well-formed value, and only on the placeholder letter.
            val attachment = fa?.let(MemoAttachments.Ref::of)
            val text = AttributedText(t, attrs)
            if (attrs.table != null || ln != null || attachment != null) {
                val b = Letters.boundaries(t)
                for (n in 0 until b.size - 1) {
                    val range = TextRange(b[n], b[n + 1])
                    val letter = t.substring(range.start, range.end)
                    // A table's mark stays off line breaks, which belong to no row.
                    if (attrs.table != null && Letters.isNewline(letter)) text.update(range) { it.copy(table = null) }
                    // A link stays off line breaks and a table's cell-splitting tabs.
                    if (ln != null && !MemoLinks.canCarry(letter)) text.update(range) { it.copy(link = null) }
                    if (attachment != null && letter == MemoAttachments.PLACEHOLDER) text.update(range) { it.copy(attachment = attachment.value) }
                }
            }
            return text
        }

        companion object {
            fun from(text: String, a: MemoAttrs): Run {
                val k = if (a.code) true else null
                val kc = if (k == null && a.inlineCode) true else null
                return Run(
                    t = text,
                    b = a.bold.orNull(), i = a.italic.orNull(), u = a.underline.orNull(), x = a.strike.orNull(),
                    p = a.paragraph?.raw, tl = a.table, fa = a.attachment, k = k, kc = kc, al = a.align?.raw,
                    m = a.math.orNull(), s = a.script?.raw, c = a.ink?.raw,
                    // A code block or inline code has its own shaded ground.
                    h = if (k == true || kc == true) null else a.highlight?.raw,
                    td = a.todo?.id?.swiftString,
                    tx = if (a.todo?.isDone == true) true else null,
                    tb = if (a.todo != null && a.todoBox) true else null,
                    ln = a.link?.let(MemoLinks::stored),
                )
            }

            private fun Boolean.orNull(): Boolean? = if (this) true else null
        }
    }

    /** A JSON string as Swift's `JSONEncoder` writes it: `/` escaped, other letters as UTF-8. */
    fun writeString(out: StringBuilder, value: String) {
        out.append('"')
        for (c in value) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '/' -> out.append("\\/")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (c.code < 0x20) out.append("\\u00").append("%02x".format(c.code)) else out.append(c)
            }
        }
        out.append('"')
    }
}
