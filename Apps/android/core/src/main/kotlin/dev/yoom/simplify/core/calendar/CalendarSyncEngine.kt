package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/**
 * Writes one account's calendars and events into the cache, whatever the provider.
 *
 * Swift's is an actor, reentrant across network awaits. Here calls may overlap while [sync] waits on a provider
 * just the same, so after every provider call the account and calendar are looked up again by id: an account
 * disconnected mid-sync is left alone.
 */
class CalendarSyncEngine(private val store: CalendarCacheStore) {
    /** Records a newly signed-in account, or updates the email of one already known. */
    fun upsertAccount(id: String, provider: CalendarProviderKind, email: String) = store.transaction {
        val account = store.account(id)
        store.putAccount(account?.copy(email = email, status = CalendarAccount.Status.OK) ?: CalendarAccount(id, provider, email))
    }

    /** Marks an account for connecting again when its sign-in is gone before any request is made (an iCloud password missing). */
    fun markNeedsReauth(accountID: String) = store.transaction {
        store.account(accountID)?.let { store.putAccount(it.copy(status = CalendarAccount.Status.NEEDS_REAUTH)) }
    }

    /** Removes an account and everything cached for it. */
    fun removeAccount(id: String) = store.transaction {
        for (source in store.sources(id)) {
            store.deleteEvents(source.id)
            store.deleteSource(source.id)
        }
        store.deleteAccount(id)
    }

    /**
     * Fetches the calendar list and every calendar's changes.
     *
     * Errors that only signing in again fixes (a revoked token, a missing permission) mark the account and stop,
     * as does being offline. Any other error in one calendar is remembered while the rest still sync; the first
     * such error is thrown at the end, and `lastSyncedAt` only moves when every calendar synced.
     */
    suspend fun sync(accountID: String, provider: CalendarProvider, calendar: SimplifyCalendar) {
        try {
            val remotes = provider.calendars()
            if (!updateSources(accountID, remotes)) return

            var firstError: Exception? = null
            for (sourceID in store.sources(accountID).map { it.id }) {
                try {
                    syncSource(sourceID, provider, calendar)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: CalendarSyncError) {
                    if (e.needsReconnect || e == CalendarSyncError.Offline) throw e
                    firstError = firstError ?: e
                } catch (e: Exception) {
                    firstError = firstError ?: e
                }
            }
            store.transaction {
                val account = store.account(accountID) ?: return@transaction
                store.putAccount(account.copy(status = CalendarAccount.Status.OK, lastSyncedAt = if (firstError == null) Instant.now() else account.lastSyncedAt))
            }
            firstError?.let { throw it }
        } catch (e: CalendarSyncError) {
            if (e.needsReconnect) markNeedsReauth(accountID)
            throw e
        }
    }

    // Calendars

    /** False when the account was removed while its calendars were being fetched: nothing is written for it. */
    private fun updateSources(accountID: String, remotes: List<RemoteCalendar>): Boolean = store.transaction {
        if (store.account(accountID) == null) return@transaction false
        val existing = store.sources(accountID).associateBy { it.remoteID }.toMutableMap()
        for ((index, remote) in remotes.withIndex()) {
            val old = existing.remove(remote.id)
            var source = (old ?: CalendarSource(accountID, remote.id, remote.name)).copy(
                name = remote.name,
                isReadOnly = remote.isReadOnly,
                isHoliday = remote.isHoliday,
                timeZone = remote.timeZone,
                order = if (remote.isPrimary) -1 else index,
            )
            if (source.colorHex != remote.colorHex) source = source.copy(colorHex = remote.colorHex, palette = Palette.nearest(remote.colorHex))
            // Written only when something changed, so an unchanged list writes nothing every minute.
            if (source != old) store.putSource(source)
        }
        // Calendars the person unsubscribed from or deleted.
        for (gone in existing.values) {
            store.deleteEvents(gone.id)
            store.deleteSource(gone.id)
        }
        true
    }

    // Events

    private suspend fun syncSource(sourceID: String, provider: CalendarProvider, calendar: SimplifyCalendar) {
        val before = store.source(sourceID) ?: return
        val reference = RemoteCalendar.Reference(sourceID, before.remoteID, before.timeZone)
        val fetched = provider.changes(reference, before.syncToken, calendar)
        // One transaction: the token moves on only with everything else, so a failure part-way repeats this fetch
        // next round instead of skipping what was missed.
        store.transaction {
            // The calendar may have been removed while the request was out.
            val done = store.source(sourceID) ?: return@transaction
            if (fetched.isFullFetch) store.deleteEvents(sourceID)

            var refetchEverything = false
            for (change in fetched.changes) {
                when (change) {
                    is EventChange.Upsert -> {
                        val snapshot = change.event
                        // A series the engine can expand now, after being fetched occurrence by occurrence: those
                        // stored occurrences cannot be told apart from real exceptions, so the whole calendar is
                        // fetched again next round and the true exceptions come back with it.
                        if (!snapshot.recurrenceUnsupported && snapshot.recurringEventID == null && store.event(snapshot.id)?.recurrenceUnsupported == true) {
                            refetchEverything = true
                        }
                        store.putEvent(snapshot)
                    }
                    is EventChange.Remove -> store.deleteSeries(sourceID, change.remoteID)
                    is EventChange.ReplaceOccurrences -> {
                        store.deleteOccurrences(sourceID, change.seriesID)
                        change.occurrences.forEach(store::putEvent)
                    }
                    is EventChange.ReplaceResource -> {
                        val keep = change.events.map { it.id }.toSet()
                        for (stored in store.events(sourceID, change.href)) if (stored.id !in keep) store.deleteEvent(stored.id)
                        change.events.forEach(store::putEvent)
                    }
                }
            }
            store.putSource(done.copy(syncToken = if (refetchEverything) null else fetched.nextSyncToken))
        }
    }
}

/** Reads the cache for the views. */
object CalendarCache {
    /** Every stored event of the visible calendars, read once so a month change does not touch the store again. */
    fun visibleSnapshots(store: CalendarCacheStore): List<EventSnapshot> {
        val visible = store.sources().filter { it.isVisible }.map { it.id }
        if (visible.isEmpty()) return emptyList()
        return store.events(visible)
    }

    /** Occurrences from visible calendars that overlap [range]. */
    fun occurrences(range: DateInterval, store: CalendarCacheStore, calendar: SimplifyCalendar): List<EventOccurrence> =
        OccurrenceBuilder.occurrences(visibleSnapshots(store), range, calendar)
}
