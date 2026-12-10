package dev.yoom.simplify.core.caldav

import kotlinx.coroutines.runInterruptible
import dev.yoom.simplify.core.calendar.CalendarChanges
import dev.yoom.simplify.core.calendar.CalendarProvider
import dev.yoom.simplify.core.calendar.DISTANT_PAST
import dev.yoom.simplify.core.calendar.EditScope
import dev.yoom.simplify.core.calendar.EventChange
import dev.yoom.simplify.core.calendar.EventDraft
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.RemoteCalendar
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.net.URI
import java.time.Instant

/**
 * An iCloud (or any CalDAV) account as a [CalendarProvider]. Its calls block on the network although they
 * are `suspend`: run them on an IO dispatcher.
 */
class CalDAVProvider(val client: CalDAVClient, private val home: URI) : CalendarProvider {

    override suspend fun calendars(): List<RemoteCalendar> =
        // Apple's calendar-order, then the server's order for calendars without one.
        runInterruptible { client.calendars(home) }.withIndex()
            .sortedWith(compareBy({ it.value.order ?: Int.MAX_VALUE }, { it.index }))
            .map { (_, calendar) ->
                RemoteCalendar(calendar.url.toString(), calendar.name, calendar.color, calendar.isReadOnly, timeZone = calendar.timeZone)
            }

    override suspend fun changes(remote: RemoteCalendar.Reference, syncToken: String?, calendar: SimplifyCalendar): CalendarChanges {
        val collection = runCatching { URI(remote.remoteID) }.getOrNull() ?: throw CalendarSyncError.InvalidResponse
        var token = syncToken
        val delta = try {
            runInterruptible { client.syncCollection(collection, token) }
        } catch (e: CalendarSyncError.SyncTokenExpired) {
            if (token == null) throw e
            token = null
            runInterruptible { client.syncCollection(collection, null) }
        }

        val changes = delta.deleted.map<String, EventChange> { EventChange.ReplaceResource(CalDAVClient.normalize(it), emptyList()) }.toMutableList()
        val now = calendar.zoned(Instant.now())
        val window = DateInterval(now.minusYears(EXPAND_WINDOW_PAST).toInstant(), now.plusYears(EXPAND_WINDOW_FUTURE).toInstant())
        for ((href, ics) in runInterruptible { client.multiget(collection, delta.changed) }) {
            val key = CalDAVClient.normalize(href)
            var events = ICalendar.events(ics, remote.sourceID, key, calendar, remote.timeZone)
            val master = events.firstOrNull { it.recurrenceUnsupported && it.recurringEventID == null }
            if (master != null) events = expanded(master, href, collection, window, calendar, remote.timeZone)
            changes += EventChange.ReplaceResource(key, events)
        }
        return CalendarChanges(token == null, changes, delta.token)
    }

    /**
     * A series the engine cannot expand: the server writes its occurrences out. Should the server refuse (a 4xx)
     * or write nothing out, the series shows as its first occurrence only, rather than not at all; any other
     * failure is thrown so the sync token stays put and the next round asks again.
     */
    private suspend fun expanded(
        master: EventSnapshot, href: String, collection: URI, window: DateInterval, calendar: SimplifyCalendar, zone: String?,
    ): List<EventSnapshot> {
        try {
            val occurrences = runInterruptible { client.multiget(collection, listOf(href), window) }.flatMap { (_, ics) ->
                ICalendar.events(ics, master.sourceID, master.resourceHref ?: href, calendar, zone)
            }.onEach { occurrence ->
                // Every written-out occurrence carries a RECURRENCE-ID; one without is the series start.
                if (occurrence.recurringEventID == null) {
                    occurrence.id += "@" + (occurrence.start ?: DISTANT_PAST).epochSecond
                    occurrence.recurringEventID = master.remoteID
                    occurrence.originalStart = occurrence.start
                    occurrence.originalStartDay = occurrence.startDay
                }
                occurrence.isExpandedInstance = true
            }
            if (occurrences.isNotEmpty()) return listOf(master) + occurrences
        } catch (e: CalendarSyncError.Http) {
            // Refused; a timeout or rate limit is thrown instead, to be asked again next round.
            if (e.status !in 400..499 || e.status == 408 || e.status == 429) throw e
        }
        return listOf(master.copy(recurrenceUnsupported = false))
    }

    override suspend fun createEvent(draft: EventDraft, id: String, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) =
        runInterruptible { client.createEvent(draft, id, remote, calendar) }

    override suspend fun updateEvent(event: EventSnapshot, draft: EventDraft, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) =
        runInterruptible { client.updateEvent(event, draft, scope, remote, calendar) }

    override suspend fun deleteEvent(event: EventSnapshot, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) =
        runInterruptible { client.deleteEvent(event, scope, remote, calendar) }

    companion object {
        /** How many years around today a series the local engine cannot expand is written out by the server. */
        const val EXPAND_WINDOW_PAST = 1L
        const val EXPAND_WINDOW_FUTURE = 2L
    }
}
