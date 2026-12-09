package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.sync.SettingValue
import dev.yoom.simplify.core.sync.SyncedSettings
import dev.yoom.simplify.core.widget.Defaults

/** Which calendar a new event starts in (설정 › 일반 › 새 일정). */
object NewEventCalendar {
    /** The shared setting holding the choice: a calendar key, a calendar id from before keys, or nothing for the last one used. */
    const val PREFERRED_KEY = "newEventSourceID"
    /** The calendar saved to last, by calendar id (this device only). */
    const val LAST_KEY = "lastEventSourceID"

    /**
     * The chosen calendar while it can still be written to; otherwise the one saved to last, while that
     * can; otherwise the first writable one. Null when there is nothing to write to.
     */
    fun pick(preferred: String?, last: String?, writable: List<String>): String? = when {
        preferred != null && preferred in writable -> preferred
        last != null && last in writable -> last
        else -> writable.firstOrNull()
    }

    /**
     * The calendar id [choice] (a key, or an id from before keys) means on this device: a writable one
     * first, as iCloud read by both CalDAV and EventKit has two calendars with one key.
     */
    fun sourceID(choice: String?, keys: Map<String, String>, writable: List<String>): String? {
        if (choice == null) return null
        val named = keys.filterValues { it == choice }.keys.sorted()
        return named.firstOrNull { it in writable } ?: named.firstOrNull() ?: choice
    }

    /**
     * Rewrites a choice kept as a calendar id as that calendar's key, stamped 1 ms after the old choice: it
     * wins only the tie with a device still holding the old id. Safe to run on every reload.
     */
    fun migrate(keys: Map<String, String>, defaults: Defaults) {
        val choice = defaults[PREFERRED_KEY] as? String ?: return
        val key = keys[choice] ?: return
        val picked = SyncedSettings.snapshot(defaults)[PREFERRED_KEY]?.changedAt ?: return
        SyncedSettings.set(SettingValue.Str(key), PREFERRED_KEY, defaults, picked.plusMillis(1))
    }
}
