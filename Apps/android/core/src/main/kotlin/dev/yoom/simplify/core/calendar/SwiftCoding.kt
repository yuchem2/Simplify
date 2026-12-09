package dev.yoom.simplify.core.calendar

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.util.UUID

// JSON as Swift's default JSONEncoder/JSONDecoder write it, so values read and write the same on every platform.

/** Swift's synthesized `Codable`: optionals left out when nil, defaults written, unknown keys skipped. */
val SwiftJson: Json = Json {
    encodeDefaults = true
    explicitNulls = false
    ignoreUnknownKeys = true
}

/** `Date`: seconds since 2001-01-01 UTC, as a number. */
object SwiftDateSerializer : KSerializer<Instant> {
    private const val REFERENCE = 978_307_200L
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("SwiftDate", PrimitiveKind.DOUBLE)

    override fun serialize(encoder: Encoder, value: Instant) =
        encoder.encodeDouble((value.epochSecond - REFERENCE) + value.nano / 1e9)

    override fun deserialize(decoder: Decoder): Instant {
        val seconds = decoder.decodeDouble()
        val whole = Math.floor(seconds)
        return Instant.ofEpochSecond(whole.toLong() + REFERENCE, Math.round((seconds - whole) * 1e9))
    }
}

/** `UUID`: upper-case, as `uuidString`. */
object SwiftUUIDSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("SwiftUUID", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.toString().uppercase())
    override fun deserialize(decoder: Decoder): UUID = UUID.fromString(decoder.decodeString())
}

/**
 * An enum with associated values, as Swift synthesizes it: `{"case":{"label":value}}`, unlabeled
 * values under `_0`, and `{"case":{}}` for a case without values.
 */
abstract class SwiftEnumSerializer<T>(name: String) : KSerializer<T> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor(name, PrimitiveKind.STRING)

    abstract fun encode(value: T): Pair<String, Map<String, JsonElement>>
    abstract fun decode(case: String, body: JsonObject): T

    override fun serialize(encoder: Encoder, value: T) {
        val (case, body) = encode(value)
        (encoder as JsonEncoder).encodeJsonElement(JsonObject(mapOf(case to JsonObject(body))))
    }

    override fun deserialize(decoder: Decoder): T {
        val entry = (decoder as JsonDecoder).decodeJsonElement().jsonObject.entries.singleOrNull()
            ?: throw SerializationException("expected one case")
        return decode(entry.key, entry.value.jsonObject)
    }

    protected fun date(value: Instant): JsonElement = SwiftJson.encodeToJsonElement(SwiftDateSerializer, value)
    protected fun date(body: JsonObject, key: String): Instant =
        SwiftJson.decodeFromJsonElement(SwiftDateSerializer, body[key] ?: throw SerializationException("missing $key"))
}
