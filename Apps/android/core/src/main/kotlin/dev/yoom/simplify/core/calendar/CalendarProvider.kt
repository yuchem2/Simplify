package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.period.SimplifyCalendar
import kotlinx.serialization.Serializable

/**
 * One calendar service account as the sync engine sees it: a list of calendars, and the changes in each
 * since the last sync. Google, iCloud (CalDAV) and the device's own calendars each have an adapter; the
 * engine does the bookkeeping (cache, sync tokens, errors) for all of them. Errors are [dev.yoom.simplify.core.google.CalendarSyncError].
 */
interface CalendarProvider {
    /** The account's calendars, in the provider's order. */
    suspend fun calendars(): List<RemoteCalendar>

    /** What changed in one calendar since [syncToken], or everything when it is null. [calendar] reads dates that carry no zone. */
    suspend fun changes(remote: RemoteCalendar.Reference, syncToken: String?, calendar: SimplifyCalendar): CalendarChanges

    /**
     * Writes a new event. [id] is chosen by the caller ([EventDraft.newID]), so a queued event can be
     * edited again before it reaches the provider and a retry never makes two.
     */
    suspend fun createEvent(draft: EventDraft, id: String, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar)

    /**
     * Changes [event] (a single event, a series, or one changed occurrence) as [draft] says, over [scope].
     * Nothing is written to the cache; the account is synced again afterwards.
     */
    suspend fun updateEvent(event: EventSnapshot, draft: EventDraft, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar)

    suspend fun deleteEvent(event: EventSnapshot, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar)
}

data class RemoteCalendar(
    /** The provider's calendar id: a Google calendar id, a CalDAV collection URL, a reminders list id. */
    val id: String,
    val name: String,
    /** `#4986e7`, or `#4986e7ff` from CalDAV. */
    val colorHex: String? = null,
    val isReadOnly: Boolean = false,
    val isHoliday: Boolean = false,
    /** The calendar's own zone, for timed events that do not name one. */
    val timeZone: String? = null,
    /** The account's main calendar, listed first. */
    val isPrimary: Boolean = false,
) {
    /** What `changes` needs to know about a stored calendar. */
    @Serializable
    data class Reference(val sourceID: String, val remoteID: String, val timeZone: String? = null)
}

data class CalendarChanges(
    /** The provider sent everything, not a delta: whatever is stored and not sent is gone. */
    val isFullFetch: Boolean,
    val changes: List<EventChange>,
    /** Where the next fetch starts. */
    val nextSyncToken: String?,
)

/** One change to the stored events of a calendar, applied in order. */
sealed class EventChange {
    /** A new or changed event, series, or changed occurrence of a series. */
    data class Upsert(val event: EventSnapshot) : EventChange()
    /** A deleted event or series, with every changed occurrence of it. */
    data class Remove(val remoteID: String) : EventChange()
    /** The occurrences of a series the engine cannot expand, fetched one by one; they replace the ones stored before. */
    data class ReplaceOccurrences(val seriesID: String, val occurrences: List<EventSnapshot>) : EventChange()
    /** Everything one CalDAV resource holds (a series and its changed occurrences); empty means the resource was deleted. */
    data class ReplaceResource(val href: String, val events: List<EventSnapshot>) : EventChange()
}
