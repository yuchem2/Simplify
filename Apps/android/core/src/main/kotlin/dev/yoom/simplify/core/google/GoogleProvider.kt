package dev.yoom.simplify.core.google

import kotlinx.coroutines.runInterruptible
import dev.yoom.simplify.core.calendar.CalendarChanges
import dev.yoom.simplify.core.calendar.CalendarProvider
import dev.yoom.simplify.core.calendar.EditScope
import dev.yoom.simplify.core.calendar.EventChange
import dev.yoom.simplify.core.calendar.EventDraft
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.RemoteCalendar
import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Instant

/**
 * A Google account as a [CalendarProvider] (Swift's `GoogleCalendarAPI` conformance). Its calls block on the
 * network although they are `suspend`: run them on an IO dispatcher.
 */
class GoogleProvider(val api: GoogleCalendarAPI) : CalendarProvider {
    override suspend fun calendars(): List<RemoteCalendar> = runInterruptible { api.calendarList() }.map { entry ->
        RemoteCalendar(
            entry.id, entry.displayName, entry.backgroundColor, entry.isReadOnly, entry.isHoliday, entry.timeZone, entry.primary == true,
        )
    }

    override suspend fun changes(remote: RemoteCalendar.Reference, syncToken: String?, calendar: SimplifyCalendar): CalendarChanges {
        var token = syncToken
        val fetched = try {
            runInterruptible { api.events(remote.remoteID, token) }
        } catch (_: CalendarSyncError.SyncTokenExpired) {
            token = null
            runInterruptible { api.events(remote.remoteID, null) }
        }
        val zone = fetched.timeZone ?: remote.timeZone

        val changes = mutableListOf<EventChange>()
        val unsupported = mutableListOf<String>()
        for (event in fetched.events) {
            val snapshot = event.snapshot(remote.sourceID, calendar, zone)
            if (snapshot.isCancelled && snapshot.recurringEventID == null) {
                // A deleted single event or a whole deleted series (with its changed occurrences).
                changes += EventChange.Remove(snapshot.remoteID)
                continue
            }
            changes += EventChange.Upsert(snapshot)
            if (snapshot.recurrenceUnsupported) unsupported += snapshot.remoteID
        }

        val now = calendar.zoned(Instant.now())
        val window = DateInterval(now.minusYears(INSTANCE_WINDOW_PAST).toInstant(), now.plusYears(INSTANCE_WINDOW_FUTURE).toInstant())
        for (seriesID in unsupported) {
            val occurrences = runInterruptible { api.instances(remote.remoteID, seriesID, window) }.map { instance ->
                instance.snapshot(remote.sourceID, calendar, zone).apply { isExpandedInstance = true }
            }
            changes += EventChange.ReplaceOccurrences(seriesID, occurrences)
        }
        return CalendarChanges(token == null, changes, fetched.nextSyncToken)
    }

    override suspend fun createEvent(draft: EventDraft, id: String, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) =
        runInterruptible { api.createEvent(draft, id, remote, calendar) }

    override suspend fun updateEvent(event: EventSnapshot, draft: EventDraft, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) =
        runInterruptible { api.updateEvent(event, draft, scope, remote, calendar) }

    override suspend fun deleteEvent(event: EventSnapshot, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) =
        runInterruptible { api.deleteEvent(event, scope, remote, calendar) }

    companion object {
        /** How many years around today a series the local engine cannot expand is fetched occurrence by occurrence. */
        const val INSTANCE_WINDOW_PAST = 1L
        const val INSTANCE_WINDOW_FUTURE = 2L
    }
}
