package dev.yoom.simplify.core.widget

import dev.yoom.simplify.core.calendar.swiftDate
import dev.yoom.simplify.core.calendar.swiftSeconds
import java.time.Instant

/**
 * Swift's `UserDefaults` as the shared code uses it: values by key, each a [Boolean], [Int], [Double]
 * or [String] (maps and lists are stored as JSON strings), and null for none. On Android back it with
 * `SharedPreferences`; [MemoryDefaults] holds them in memory.
 */
interface Defaults {
    operator fun get(key: String): Any?

    /** Null removes the key. */
    operator fun set(key: String, value: Any?)
}

class MemoryDefaults(private val values: MutableMap<String, Any> = mutableMapOf()) : Defaults {
    override fun get(key: String): Any? = synchronized(values) { values[key] }

    override fun set(key: String, value: Any?) {
        synchronized(values) { if (value == null) values.remove(key) else values[key] = value }
    }
}

/**
 * Settings the app and its widgets both read. The Mac-only parts (copies in the 메모 app, the Darwin
 * notification a widget posts) stay in Swift.
 */
object SharedSettings {
    /** Ticked-off reminders stay on the calendar, struck through. Off unless turned on. */
    const val SHOWS_COMPLETED_REMINDERS = "showsCompletedReminders"
    /** Timed events in the app's day cells start with their time. On unless turned off. */
    const val SHOWS_CELL_TIMES = "showsCellTimes"
    /** Event marks take their calendar's shape besides its colour. Off unless turned on. */
    const val SHOWS_PATTERNS = "showsPalettePatterns"
    /** The weekday weeks start on: 1 Sunday (the default) or 2 Monday. */
    const val FIRST_WEEKDAY = "firstWeekday"
    /** The Mac's own choice to copy memos into its 메모 app; never shared. */
    const val MIRRORS_TO_NOTES = "mirrorsToNotes"
    /** When a widget last changed the diary store, so the app knows to read it again. */
    const val DIARY_CHANGED_AT = "diaryChangedAt"

    private val movedKeys = listOf(SHOWS_COMPLETED_REMINDERS, SHOWS_CELL_TIMES)

    /** Copies the settings already chosen in [old] into [shared] where it has none, and removes them from [old]. */
    fun migrate(old: Defaults, shared: Defaults) {
        if (old === shared) return
        for (key in movedKeys) {
            val value = old[key] ?: continue
            if (shared[key] == null) shared[key] = value
            old[key] = null
        }
    }

    fun showsCellTimes(defaults: Defaults): Boolean = defaults[SHOWS_CELL_TIMES] as? Boolean ?: true

    fun showsPatterns(defaults: Defaults): Boolean = defaults[SHOWS_PATTERNS] as? Boolean ?: false

    fun showsCompletedReminders(defaults: Defaults): Boolean = defaults[SHOWS_COMPLETED_REMINDERS] as? Boolean ?: false

    /** Sunday unless Monday was chosen; anything else stored there reads as Sunday. */
    fun firstWeekday(defaults: Defaults): Int = if (defaults[FIRST_WEEKDAY] as? Int == 2) 2 else 1

    /** A widget changed the diary store (a ToDo ticked). */
    fun markDiaryChanged(defaults: Defaults, at: Instant = Instant.now()) {
        defaults[DIARY_CHANGED_AT] = at.swiftSeconds
    }

    /** The last widget change, or null when there was none. */
    fun diaryChangedAt(defaults: Defaults): Instant? = (defaults[DIARY_CHANGED_AT] as? Double)?.let(::swiftDate)
}
