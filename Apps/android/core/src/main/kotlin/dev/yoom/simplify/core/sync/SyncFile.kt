package dev.yoom.simplify.core.sync

import dev.yoom.simplify.core.calendar.SwiftDateSerializer
import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.calendar.SwiftUUIDSerializer
import dev.yoom.simplify.core.calendar.swiftDate
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.swiftString
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** What a tombstone buries. Raw values match Swift's `SyncKind` (in `Models.swift`). */
@Serializable
enum class SyncKind(val raw: String) {
    @SerialName("note") NOTE("note"),
    @SerialName("todo") TODO("todo"),
    @SerialName("link") LINK("link"),
}

/** A memo as it travels between devices (docs/SYNC_FORMAT.md §3). */
@Serializable
data class SyncNote(
    @Serializable(with = SwiftUUIDSerializer::class) val id: UUID,
    val scope: String,
    val periodKey: String,
    /** `MemoText`'s encoding as stored; empty for a memo with no words (one kept for its name). */
    @Serializable(with = SwiftDataSerializer::class) val body: ByteArray,
    @Serializable(with = SwiftDateSerializer::class) val updatedAt: Instant,
    /** [SyncMerge.digest]s of texts this one grew out of or took in. Kept by the sync engine, not the store. */
    val history: List<String> = emptyList(),
    /** Empty in format 1, which had none. */
    val title: String = "",
    /** In format 1, which had none, the earliest time, so such a memo stays first in its period. */
    @Serializable(with = SwiftDateSerializer::class) val createdAt: Instant = UNKNOWN_CREATION,
    /** Null before a memo was dragged, and from builds that did not know about places. */
    val order: Double? = null,
) {
    /** How the memo is matched across devices: its id. */
    val key: String get() = id.swiftString

    /** `day|2026-11-03`: how format 1 matched memos, and how tombstones and histories from then name them. */
    val periodSlot: String get() = "$scope|$periodKey"

    // The body is bytes: equal by content, as Swift's `Data`.
    override fun equals(other: Any?): Boolean = other is SyncNote && id == other.id && scope == other.scope &&
        periodKey == other.periodKey && body.contentEquals(other.body) && updatedAt == other.updatedAt &&
        history == other.history && title == other.title && createdAt == other.createdAt && order == other.order

    override fun hashCode(): Int = id.hashCode() * 31 + body.contentHashCode()

    companion object {
        val UNKNOWN_CREATION: Instant = swiftDate(0.0)
    }
}

@Serializable
data class SyncTodo(
    @Serializable(with = SwiftUUIDSerializer::class) val id: UUID,
    val title: String,
    val isDone: Boolean,
    val scope: String,
    val periodKey: String,
    val order: Double,
    val colorLabel: String? = null,
    @Serializable(with = SwiftUUIDSerializer::class) val sourceNoteID: UUID? = null,
    @Serializable(with = SwiftDateSerializer::class) val createdAt: Instant,
    @Serializable(with = SwiftDateSerializer::class) val updatedAt: Instant,
)

@Serializable
data class SyncLink(
    @Serializable(with = SwiftUUIDSerializer::class) val id: UUID,
    @Serializable(with = SwiftUUIDSerializer::class) val todoID: UUID,
    val scope: String,
    val periodKey: String,
    val order: Double,
    @Serializable(with = SwiftDateSerializer::class) val createdAt: Instant,
    @Serializable(with = SwiftDateSerializer::class) val updatedAt: Instant,
)

/** A tombstone as it travels between devices. */
@Serializable
data class SyncDeletion(
    val kind: SyncKind,
    val key: String,
    @Serializable(with = SwiftDateSerializer::class) val deletedAt: Instant,
) {
    val id: String get() = "${kind.raw}|$key"
}

/**
 * Everything one device shares. Empty lists are left out of the file (format 3 splits them across
 * files), and missing ones read as empty.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SyncSnapshot(
    @EncodeDefault(EncodeDefault.Mode.NEVER) val notes: List<SyncNote> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val todos: List<SyncTodo> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val links: List<SyncLink> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val deletions: List<SyncDeletion> = emptyList(),
    /** [SyncedSettings] keys. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val settings: Map<String, SyncSetting> = emptyMap(),
) {
    val withoutHistory: SyncSnapshot get() = copy(notes = notes.map { it.copy(history = emptyList()) })

    /** The same records in one order, so equal snapshots encode to equal bytes. */
    val sorted: SyncSnapshot
        get() = SyncSnapshot(
            notes = notes.sortedWith { a, b ->
                if (a.periodSlot != b.periodSlot) codePointCompare(a.periodSlot, b.periodSlot) else codePointCompare(a.key, b.key)
            },
            todos = todos.sortedWith { a, b -> codePointCompare(a.id.swiftString, b.id.swiftString) },
            links = links.sortedWith { a, b -> codePointCompare(a.id.swiftString, b.id.swiftString) },
            deletions = deletions.sortedWith { a, b -> codePointCompare(a.id, b.id) },
            settings = settings,
        )

    companion object {
        /** One device's parts put back together. */
        fun joining(parts: List<SyncSnapshot>): SyncSnapshot = parts.fold(SyncSnapshot()) { whole, part ->
            SyncSnapshot(whole.notes + part.notes, whole.todos + part.todos, whole.links + part.links,
                whole.deletions + part.deletions, whole.settings + part.settings)
        }
    }
}

/** Format 3 keeps a device's records in three files in a folder named after it, so a change rewrites only its own file. */
enum class SyncPart(val raw: String) {
    /** Memos and their tombstones. */
    NOTES("notes"),
    /** ToDos, links and their tombstones. */
    TODOS("todos"),
    SETTINGS("settings");

    val fileName: String get() = "$raw.json"

    /** What of [snapshot] goes in this part's file. */
    fun slice(snapshot: SyncSnapshot): SyncSnapshot = when (this) {
        NOTES -> SyncSnapshot(notes = snapshot.notes, deletions = snapshot.deletions.filter { it.kind == SyncKind.NOTE })
        TODOS -> SyncSnapshot(todos = snapshot.todos, links = snapshot.links, deletions = snapshot.deletions.filter { it.kind != SyncKind.NOTE })
        SETTINGS -> SyncSnapshot(settings = snapshot.settings)
    }
}

/**
 * One file in the sync store: in format 3 one part of a device's records (`<device id>/<part>.json`),
 * before that all of them (`<device id>.json`). Each device writes only its own and reads the others'.
 */
@Serializable
data class SyncFile(val format: Int, val device: String, val data: SyncSnapshot) {
    constructor(device: String, data: SyncSnapshot) : this(CURRENT_FORMAT, device, data)

    sealed interface Contents {
        data class File(val file: SyncFile) : Contents
        /** Written by a version that knows another format. */
        data class UnknownFormat(val format: Int) : Contents
        /** Not a sync file, or damaged. */
        data object Unreadable : Contents
    }

    /** Bytes as Swift's `JSONEncoder` with `.sortedKeys` writes them, the records sorted first. */
    fun encoded(): ByteArray =
        SortedJson.write(SwiftJson.encodeToJsonElement(serializer(), copy(data = data.sorted))).toByteArray(Charsets.UTF_8)

    companion object {
        /** Bumped whenever the shape changes in a way an older version cannot read. */
        const val CURRENT_FORMAT = 3
        /** A whole-device file of format 1 or 2 is taken in as one device, each memo matched by its id. */
        val READABLE_FORMATS = setOf(1, 2, 3)

        fun decode(data: ByteArray): Contents {
            val text = try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data)).toString()
            } catch (_: Exception) {
                return Contents.Unreadable
            }
            val format = runCatching {
                (SwiftJson.parseToJsonElement(text).jsonObject["format"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            }.getOrNull() ?: return Contents.Unreadable
            if (format !in READABLE_FORMATS) return Contents.UnknownFormat(format)
            return runCatching { Contents.File(SwiftJson.decodeFromString(serializer(), text)) }.getOrDefault(Contents.Unreadable)
        }
    }
}

/** Swift `String <` for the keys and ids here: code point order (UTF-16 order differs past U+FFFF). */
internal fun codePointCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val x = a.codePointAt(i)
        val y = b.codePointAt(j)
        if (x != y) return x.compareTo(y)
        i += Character.charCount(x)
        j += Character.charCount(y)
    }
    return (a.length - i).compareTo(b.length - j)
}

/** Swift's `Data`: standard base64 with padding. */
object SwiftDataSerializer : KSerializer<ByteArray> {
    override val descriptor = PrimitiveSerialDescriptor("SwiftData", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ByteArray) = encoder.encodeString(Base64.getEncoder().encodeToString(value))

    override fun deserialize(decoder: Decoder): ByteArray {
        val text = decoder.decodeString()
        // Java takes base64 without its padding; Swift does not.
        if (text.length % 4 != 0) throw SerializationException("base64 without padding")
        return try {
            Base64.getDecoder().decode(text)
        } catch (e: IllegalArgumentException) {
            throw SerializationException("not base64")
        }
    }
}

/**
 * JSON as Swift's `JSONEncoder` with `.sortedKeys` writes it (docs/SYNC_FORMAT.md §2): keys in code point
 * order, no spaces, `/` as `\/`, and numbers as Swift writes doubles: integers up to 2^53 without a
 * point, the shortest round-tripping digits otherwise, exponent form below 1e-4 and above 2^53.
 */
internal object SortedJson {
    fun write(element: JsonElement): String = StringBuilder().also { write(element, it) }.toString()

    private fun write(element: JsonElement, out: StringBuilder) {
        when (element) {
            is JsonNull -> out.append("null")
            is JsonPrimitive -> when {
                element.isString -> MemoText.writeString(out, element.content)
                element.content == "true" || element.content == "false" -> out.append(element.content)
                element.content.any { it == '.' || it == 'e' || it == 'E' } -> out.append(number(element.content.toDouble()))
                else -> out.append(element.content)
            }
            is JsonArray -> {
                out.append('[')
                element.forEachIndexed { index, item ->
                    if (index > 0) out.append(',')
                    write(item, out)
                }
                out.append(']')
            }
            is JsonObject -> {
                out.append('{')
                element.keys.sortedWith(::codePointCompare).forEachIndexed { index, key ->
                    if (index > 0) out.append(',')
                    MemoText.writeString(out, key)
                    out.append(':')
                    write(element.getValue(key), out)
                }
                out.append('}')
            }
        }
    }

    private const val TWO_TO_53 = 9_007_199_254_740_992.0

    fun number(value: Double): String {
        if (value == 0.0) return if (1.0 / value < 0) "-0" else "0"
        val magnitude = Math.abs(value)
        if (value == Math.rint(value) && magnitude <= TWO_TO_53) return BigDecimal(value).toPlainString()
        val shortest = shortest(value)
        if (magnitude >= 1e-4 && magnitude <= TWO_TO_53) return shortest.toPlainString()
        val digits = shortest.unscaledValue().abs().toString()
        val exponent = digits.length - 1 - shortest.scale()
        val mantissa = if (digits.length > 1) digits[0] + "." + digits.substring(1) else digits
        val sign = if (value < 0) "-" else ""
        return sign + mantissa + "e" + (if (exponent < 0) "-" else "+") + Math.abs(exponent).toString().padStart(2, '0')
    }

    /** The fewest digits that read back as [value], the nearest such when several: what Swift and Java 19+ print. */
    private fun shortest(value: Double): BigDecimal {
        // Not `Double.toString`: Android's runtime does not promise the shortest digits.
        val exact = BigDecimal(value)
        for (precision in 1..17) {
            val rounded = exact.round(MathContext(precision, RoundingMode.HALF_EVEN))
            if (rounded.toDouble() == value) return rounded.stripTrailingZeros()
        }
        return exact.stripTrailingZeros()
    }
}
