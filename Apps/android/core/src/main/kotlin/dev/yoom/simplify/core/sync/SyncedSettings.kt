package dev.yoom.simplify.core.sync

import dev.yoom.simplify.core.calendar.CalendarStyle
import dev.yoom.simplify.core.calendar.CalendarStyles
import dev.yoom.simplify.core.calendar.DISTANT_PAST
import dev.yoom.simplify.core.calendar.NewEventCalendar
import dev.yoom.simplify.core.calendar.SwiftDateSerializer
import dev.yoom.simplify.core.calendar.SwiftEnumSerializer
import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.calendar.swiftDate
import dev.yoom.simplify.core.calendar.swiftSeconds
import dev.yoom.simplify.core.widget.Defaults
import dev.yoom.simplify.core.widget.SharedSettings
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.time.Instant

/** A setting's value as it travels between devices: `{"bool":{"_0":true}}` and so on. */
@Serializable(with = SettingValue.Serializer::class)
sealed interface SettingValue {
    data class Bool(val value: Boolean) : SettingValue
    data class Int(val value: kotlin.Int) : SettingValue
    data class Str(val value: String) : SettingValue
    data class Style(val value: CalendarStyle) : SettingValue

    object Serializer : SwiftEnumSerializer<SettingValue>("SettingValue") {
        override fun encode(value: SettingValue): Pair<String, Map<String, JsonElement>> = when (value) {
            is Bool -> "bool" to mapOf("_0" to JsonPrimitive(value.value))
            is Int -> "int" to mapOf("_0" to JsonPrimitive(value.value))
            is Str -> "string" to mapOf("_0" to JsonPrimitive(value.value))
            is Style -> "style" to mapOf("_0" to SwiftJson.encodeToJsonElement(CalendarStyle.serializer(), value.value))
        }

        // Strict as Swift's decoding: a value of another type makes the whole file unreadable.
        override fun decode(case: String, body: JsonObject): SettingValue {
            val raw = body["_0"] ?: throw SerializationException("missing _0")
            val primitive = raw as? JsonPrimitive
            return when (case) {
                "bool" -> Bool(primitive?.takeIf { !it.isString }?.booleanOrNull ?: throw SerializationException("not a bool"))
                "int" -> Int(primitive?.takeIf { !it.isString }?.intOrNull ?: throw SerializationException("not an int"))
                "string" -> Str(primitive?.takeIf { it.isString }?.content ?: throw SerializationException("not a string"))
                "style" -> Style(SwiftJson.decodeFromJsonElement(CalendarStyle.serializer(), raw))
                else -> throw SerializationException("unknown setting kind $case")
            }
        }
    }
}

/** One setting on one device: its value (null for none, or back to 자동) and when it was chosen. */
@Serializable
data class SyncSetting(
    val value: SettingValue? = null,
    @Serializable(with = SwiftDateSerializer::class) val changedAt: Instant,
)

/**
 * The settings every device shares, and when each was last chosen on this device. They stay where they
 * live in [Defaults]; the times sit beside them under `syncSettingsChangedAt` (JSON, key → seconds since
 * 2001). Calendar styles go one calendar at a time (`calendarStyles|<calendar key>`, or `|<calendar id>`
 * from before keys). Everything else in the defaults stays on this device.
 */
object SyncedSettings {
    enum class Kind { BOOL, INT, STRING }

    val plain: Map<String, Kind> = mapOf(
        SharedSettings.SHOWS_PATTERNS to Kind.BOOL,
        SharedSettings.FIRST_WEEKDAY to Kind.INT,
        SharedSettings.SHOWS_CELL_TIMES to Kind.BOOL,
        SharedSettings.SHOWS_COMPLETED_REMINDERS to Kind.BOOL,
        NewEventCalendar.PREFERRED_KEY to Kind.STRING,
    )
    const val STYLE_PREFIX = "calendarStyles|"
    const val STAMPS_KEY = "syncSettingsChangedAt"

    /** A setting never chosen on this device: it loses to any choice made anywhere. */
    val NEVER_CHOSEN: Instant = DISTANT_PAST
    /** Chosen before times were kept: beats one never chosen, loses to any choice with a time. */
    val CHOSEN_LONG_AGO: Instant = DISTANT_PAST.plusSeconds(1)

    /** Called after a synced setting is changed on this device, so the next sync writes it out (Swift's `didChange`). */
    @Volatile var didChange: (() -> Unit)? = null

    private val stampsSerializer = MapSerializer(String.serializer(), Double.serializer())

    /** Writes a shared setting and notes when, if it changed. Null removes it. */
    fun set(value: SettingValue?, key: String, defaults: Defaults, now: Instant = Instant.now()) {
        if (plain[key] == null || value(key, defaults) == value) return
        write(value, key, defaults)
        stamp(key, defaults, now)
    }

    /** Notes that [key] was just chosen on this device. */
    fun stamp(key: String, defaults: Defaults, now: Instant = Instant.now()) {
        saveStamps(stamps(defaults) + (key to now.swiftSeconds), defaults)
        didChange?.invoke()
    }

    /** Forgets when calendars' styles were chosen, alongside [CalendarStyles.remove]. */
    fun forgetStamps(keys: List<String>, defaults: Defaults) {
        saveStamps(stamps(defaults) - keys.toSet(), defaults)
    }

    /** Every shared setting on this device with its time. */
    fun snapshot(defaults: Defaults): Map<String, SyncSetting> {
        val stamps = stamps(defaults)
        fun time(key: String, present: Boolean): Instant =
            stamps[key]?.let(::swiftDate) ?: if (present) CHOSEN_LONG_AGO else NEVER_CHOSEN
        val result = mutableMapOf<String, SyncSetting>()
        for (key in plain.keys) {
            val value = value(key, defaults)
            result[key] = SyncSetting(value, time(key, value != null))
        }
        val styles = CalendarStyles.all(defaults)
        val styleKeys = styles.keys.map { STYLE_PREFIX + it }.toSet() + stamps.keys.filter { it.startsWith(STYLE_PREFIX) }
        for (key in styleKeys) {
            val style = styles[key.removePrefix(STYLE_PREFIX)]
            result[key] = SyncSetting(style?.let(SettingValue::Style), time(key, style != null))
        }
        return result
    }

    /** Takes the merged settings in, quietly ([didChange] is not called). Returns the keys whose value changed. */
    fun apply(settings: Map<String, SyncSetting>, defaults: Defaults): Set<String> {
        val current = snapshot(defaults)
        val stamps = stamps(defaults).toMutableMap()
        val styles = CalendarStyles.all(defaults).toMutableMap()
        val changed = mutableSetOf<String>()
        for ((key, setting) in settings) {
            if (plain[key] == null && !key.startsWith(STYLE_PREFIX)) continue
            if (current[key]?.value != setting.value) {
                changed += key
                if (key.startsWith(STYLE_PREFIX)) {
                    val id = key.removePrefix(STYLE_PREFIX)
                    val style = (setting.value as? SettingValue.Style)?.value
                    if (style != null && !style.isEmpty) styles[id] = style else styles.remove(id)
                } else {
                    write(setting.value, key, defaults)
                }
            }
            if (setting.changedAt > NEVER_CHOSEN) stamps[key] = setting.changedAt.swiftSeconds
        }
        if (changed.any { it.startsWith(STYLE_PREFIX) }) CalendarStyles.save(styles, defaults)
        saveStamps(stamps, defaults)
        return changed
    }

    fun value(key: String, defaults: Defaults): SettingValue? = when (plain[key]) {
        Kind.BOOL -> (defaults[key] as? Boolean)?.let(SettingValue::Bool)
        Kind.INT -> (defaults[key] as? Int)?.let(SettingValue::Int)
        Kind.STRING -> (defaults[key] as? String)?.let(SettingValue::Str)
        null -> null
    }

    private fun write(value: SettingValue?, key: String, defaults: Defaults) {
        defaults[key] = when (value) {
            is SettingValue.Bool -> value.value
            is SettingValue.Int -> value.value
            is SettingValue.Str -> value.value
            is SettingValue.Style, null -> null
        }
    }

    fun stamps(defaults: Defaults): Map<String, Double> {
        val json = defaults[STAMPS_KEY] as? String ?: return emptyMap()
        return runCatching { SwiftJson.decodeFromString(stampsSerializer, json) }.getOrDefault(emptyMap())
    }

    internal fun saveStamps(stamps: Map<String, Double>, defaults: Defaults) {
        defaults[STAMPS_KEY] = SwiftJson.encodeToString(stampsSerializer, stamps)
    }
}
