package dev.yoom.simplify.core.calendar

import java.text.Normalizer

/**
 * A calendar's name across devices and engines: `apple:icloud:집`, `apple:reminders:장보기`,
 * `google:me@example.com:업무`. Calendar ids differ between engines and devices; the key does not, so
 * picked colours and the new event's calendar follow it (`docs/SYNC_FORMAT.md`).
 *
 * The name is NFC and trimmed. Two calendars of one account with the same name get `#2`, `#3` in the
 * provider's order; shortcut: that order may differ per device or engine, so such twins can swap styles
 * between devices. Renaming a calendar loses its style.
 */
object CalendarKey {
    /** Every calendar's key, by calendar id. */
    fun keys(sources: List<CalendarSource>, accounts: List<CalendarAccount>): Map<String, String> {
        val byID = accounts.reversed().associateBy { it.id } // first one wins
        val result = mutableMapOf<String, String>()
        val taken = mutableMapOf<String, Int>()
        for (source in sources.sortedWith(compareBy({ it.order }, { it.remoteID }))) {
            val account = byID[source.accountID] ?: continue
            val name = name(source.name)
            // Numbered per account in (order, remote id) order, which may differ by engine or device.
            val seen = (taken[source.accountID + "|" + name] ?: 0) + 1
            taken[source.accountID + "|" + name] = seen
            result[source.id] = prefix(account) + ":" + name + (if (seen > 1) "#$seen" else "")
        }
        return result
    }

    /** `apple:icloud` for iCloud however it is read, `apple:reminders`, `google:<email>`. */
    fun prefix(account: CalendarAccount): String = when (account.provider) {
        CalendarProviderKind.ICLOUD -> "apple:icloud"
        CalendarProviderKind.REMINDERS -> "apple:reminders"
        CalendarProviderKind.GOOGLE -> "google:" + account.email.lowercase()
    }

    fun name(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFC).trim()
}
