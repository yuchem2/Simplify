package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.design.MarkShape
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.design.markShape
import dev.yoom.simplify.core.sync.SyncedSettings
import dev.yoom.simplify.core.widget.Defaults
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

// The pure parts of Swift's `CalendarStyle.swift`; inks and tints (SwiftUI colours) are the Android UI's.

/** A calendar's colour: one of the palette's, or any colour picked on the colour wheel (`#RRGGBB`). */
sealed interface CalendarColor {
    data class Of(val palette: Palette) : CalendarColor
    data class Custom(val hex: String) : CalendarColor
}

/** How a calendar is drawn: its colour and the shape its marks take when patterns are on. */
data class CalendarLook(val color: CalendarColor, val shape: MarkShape) {
    /** A palette colour with its own shape. */
    constructor(palette: Palette) : this(CalendarColor.Of(palette), palette.markShape)

    /** `파랑`, or `직접 고른 색`. */
    val name: String
        get() = when (color) {
            is CalendarColor.Of -> color.palette.label
            is CalendarColor.Custom -> "직접 고른 색"
        }

    /** The palette colour nearest, for places that only take palette colours. */
    val nearestPalette: Palette
        get() = when (color) {
            is CalendarColor.Of -> color.palette
            is CalendarColor.Custom -> Palette.nearest(color.hex)
        }
}

/**
 * What the person picked for one calendar; null fields follow the provider. Nothing here is written
 * back to Google or iCloud. Shared between devices as `calendarStyles|<key>` (docs/SYNC_FORMAT.md §3).
 */
@Serializable
data class CalendarStyle(
    val palette: Palette? = null,
    /** `#RRGGBB` from the colour wheel; wins over [palette]. */
    val hex: String? = null,
    val shape: MarkShape? = null,
) {
    val isEmpty: Boolean get() = palette == null && hex == null && shape == null
    val hasColor: Boolean get() = palette != null || hex != null

    /**
     * The look of a calendar whose provider colour is nearest [auto]. A shape left on 자동 follows the
     * colour; a holiday calendar keeps its provider's colour. A stored hex that is not `#RRGGBB` counts as none.
     */
    fun look(auto: Palette, isHoliday: Boolean = false): CalendarLook {
        if (isHoliday) return CalendarLook(auto)
        val wheel = hex?.takeIf { rgb(it) != null }
        val color = if (wheel != null) CalendarColor.Custom(wheel) else CalendarColor.Of(palette ?: auto)
        val look = CalendarLook(color, MarkShape.SQUARE)
        return look.copy(shape = shape ?: look.nearestPalette.markShape)
    }

    companion object {
        /** Swift's `Color.rgb(hex:)`: exactly six hex digits after an optional `#`. */
        fun rgb(hex: String): Int? {
            val digits = hex.removePrefix("#")
            if (!HEX.matches(digits)) return null
            return digits.toInt(16)
        }

        private val HEX = Regex("[0-9A-Fa-f]{6}")
    }
}

/**
 * The picked styles of every calendar, by calendar key ([CalendarKey]), or by calendar id
 * (`<account id>|<provider calendar id>`) from before keys. Kept on this device in [Defaults] under
 * `calendarStyles` as JSON; shared through [SyncedSettings].
 */
object CalendarStyles {
    const val KEY = "calendarStyles"

    private val mapSerializer = MapSerializer(String.serializer(), CalendarStyle.serializer())

    fun all(defaults: Defaults): Map<String, CalendarStyle> {
        val json = defaults[KEY] as? String ?: return emptyMap()
        return runCatching { SwiftJson.decodeFromString(mapSerializer, json) }.getOrDefault(emptyMap())
    }

    /** The style picked for a calendar: under its key, else under its id. */
    fun style(sourceID: String, key: String?, styles: Map<String, CalendarStyle>): CalendarStyle? =
        key?.let { styles[it] } ?: styles[sourceID]

    /**
     * Stores [style] for a calendar under its key (its id when it has none); an empty one removes it.
     * A style still under the id goes, so it cannot show through once the key's is set back to 자동.
     */
    fun set(style: CalendarStyle, sourceID: String, key: String? = null, defaults: Defaults) {
        val styles = all(defaults).toMutableMap()
        val kept = if (style.isEmpty) null else style
        val id = key ?: sourceID
        val old = id != sourceID && styles[sourceID] != null
        if (styles[id] == kept && !old) return
        if (kept == null) styles.remove(id) else styles[id] = kept
        if (old) styles.remove(sourceID)
        save(styles, defaults)
        if (old) SyncedSettings.stamp(SyncedSettings.STYLE_PREFIX + sourceID, defaults)
        SyncedSettings.stamp(SyncedSettings.STYLE_PREFIX + id, defaults)
    }

    /**
     * Forgets the styles of an account's calendars when it is disconnected, on this device only. [keys]
     * (`CalendarKey.keys`, made before the account went) names keys to forget too; a key another
     * account's calendar still has stays.
     */
    fun remove(accountID: String, keys: Map<String, String> = emptyMap(), defaults: Defaults) {
        val styles = all(defaults)
        val mine = { id: String -> id.startsWith("$accountID|") }
        val others = keys.filterKeys { !mine(it) }.values.toSet()
        val ownKeys = keys.filterKeys(mine).values.toSet() - others
        val gone = styles.keys.filter { mine(it) || it in ownKeys }
        save(styles.filterKeys { it !in gone }, defaults)
        SyncedSettings.forgetStamps(gone.map { SyncedSettings.STYLE_PREFIX + it }, defaults)
    }

    /**
     * Copies styles kept under a calendar id to that calendar's key with the time they were picked,
     * unless the key holds a newer choice. The id's copy stays for older app versions. Safe on every reload.
     */
    fun migrate(keys: Map<String, String>, defaults: Defaults) {
        val styles = all(defaults).toMutableMap()
        val stamps = SyncedSettings.stamps(defaults).toMutableMap()
        var changed = false
        for ((sourceID, key) in keys) {
            val style = styles[sourceID] ?: continue
            if (styles[key] == style) continue
            val picked = stamps[SyncedSettings.STYLE_PREFIX + sourceID] ?: SyncedSettings.CHOSEN_LONG_AGO.swiftSeconds
            val keyPicked = stamps[SyncedSettings.STYLE_PREFIX + key]
                ?: (if (styles[key] == null) SyncedSettings.NEVER_CHOSEN else SyncedSettings.CHOSEN_LONG_AGO).swiftSeconds
            if (picked <= keyPicked) continue
            styles[key] = style
            val idStamp = stamps[SyncedSettings.STYLE_PREFIX + sourceID]
            if (idStamp == null) stamps.remove(SyncedSettings.STYLE_PREFIX + key) else stamps[SyncedSettings.STYLE_PREFIX + key] = idStamp
            changed = true
        }
        if (!changed) return
        save(styles, defaults)
        SyncedSettings.saveStamps(stamps, defaults)
    }

    internal fun save(styles: Map<String, CalendarStyle>, defaults: Defaults) {
        defaults[KEY] = if (styles.isEmpty()) null else SwiftJson.encodeToString(mapSerializer, styles)
    }
}
