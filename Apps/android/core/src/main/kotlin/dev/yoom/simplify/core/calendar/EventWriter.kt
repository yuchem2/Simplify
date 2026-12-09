package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.period.SimplifyCalendar
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * Where the app saves events. Every change is kept in `PendingWrites.json` first and shows on the calendar
 * at once ([overlay]); [flush] then sends the queue to the providers in order, at once when online,
 * otherwise once the connection is back.
 *
 * The queue lives in its own file next to the cache rather than in it: the cache is thrown away and
 * downloaded again when it cannot be opened, and these changes exist nowhere else.
 *
 * Swift's is an actor. Use this one from a single thread (the main dispatcher): calls then interleave only
 * while [flush] waits on a provider, as they do with the actor. [file] null keeps the queue in memory only.
 */
class EventWriter(private val file: File?) {
    var pending: List<PendingWrite> = emptyList()
        private set
    private var isFlushing = false
    /** A [flush] asked for while one runs: that one goes round again, so nothing saved meanwhile waits. */
    private var flushAgain = false
    /** The write on its way to the provider now. */
    private var sending: UUID? = null

    init {
        val file = file
        if (file != null && file.exists()) {
            val saved = runCatching { SwiftJson.decodeFromString(serializer, file.readText()) }.getOrNull()
            if (saved != null) {
                pending = saved
            } else {
                // Unreadable (a newer format?): set aside rather than overwritten by the next save.
                val aside = File(file.path + ".unreadable")
                aside.delete()
                file.renameTo(aside)
            }
        }
    }

    fun create(draft: EventDraft, source: RemoteCalendar.Reference, accountID: String) =
        enqueue(PendingWrite(UUID.randomUUID(), accountID, source, PendingWrite.Kind.Create(EventDraft.newID()), null, draft, Instant.now()))

    fun update(event: EventSnapshot, draft: EventDraft, scope: EditScope, source: RemoteCalendar.Reference, accountID: String) =
        enqueue(PendingWrite(UUID.randomUUID(), accountID, source, PendingWrite.Kind.Update(scope), event, draft, Instant.now()))

    fun delete(event: EventSnapshot, scope: EditScope, source: RemoteCalendar.Reference, accountID: String) {
        val write = PendingWrite(UUID.randomUUID(), accountID, source, PendingWrite.Kind.Delete(scope), event, null, Instant.now())
        // Deleting a whole event that never reached the provider: forget it and what followed it.
        // One being sent right now is deleted for real once it gets there.
        if (!event.isSeriesMember || scope == EditScope.AllOccurrences) {
            val made = pending.firstOrNull {
                !it.isSent && it.eventKey == write.eventKey && it.kind == PendingWrite.Kind.Create(event.seriesRemoteID)
            }
            if (made != null && made.id != sending) {
                pending = pending.filterNot { it.eventKey == write.eventKey && !it.isSent }
                save()
                return
            }
        }
        enqueue(write)
    }

    /**
     * Sends what waits, oldest first, and returns the accounts something reached; sync those.
     *
     * Being offline, a server hiccup or a lost sign-in holds that account's writes (in order) for the next
     * round; other accounts go on. A refusal (a conflict, a read-only calendar) marks that write failed and
     * holds later writes to the same event behind it, while the rest go on.
     */
    suspend fun flush(calendar: SimplifyCalendar, provider: suspend (String) -> CalendarProvider): List<String> {
        if (isFlushing) {
            flushAgain = true
            return emptyList()
        }
        isFlushing = true
        try {
            val reached = mutableListOf<String>()
            do {
                flushAgain = false
                val heldAccounts = mutableSetOf<String>()
                val heldEvents = pending.filter { it.status is PendingWrite.Status.Failed }.map { it.eventKey }.toMutableSet()
                // Round after round: writes made while one was being sent queue behind it and go too.
                var progress = true
                while (progress) {
                    progress = false
                    for (id in pending.filter { it.isWaiting }.map { it.id }) {
                        // Looked up again after every suspension: the queue may have changed meanwhile.
                        val write = pending.firstOrNull { it.id == id } ?: continue
                        if (!write.isWaiting || write.accountID in heldAccounts || write.eventKey in heldEvents) continue
                        sending = id
                        try {
                            send(write, provider(write.accountID), calendar)
                            mark(id, PendingWrite.Status.Sent(Instant.now()))
                            if (write.accountID !in reached) reached += write.accountID
                            progress = true
                        } catch (e: CancellationException) {
                            return reached
                        } catch (e: CalendarSyncError) {
                            if (e == CalendarSyncError.Offline || e.needsReconnect || isTransient(e)) {
                                heldAccounts += write.accountID
                            } else if (!forgetRefusedCreate(write)) {
                                mark(id, PendingWrite.Status.Failed(e))
                                heldEvents += write.eventKey
                            }
                        } catch (e: Exception) {
                            if (!forgetRefusedCreate(write)) {
                                mark(id, PendingWrite.Status.Failed(CalendarSyncError.InvalidResponse))
                                heldEvents += write.eventKey
                            }
                        } finally {
                            sending = null
                        }
                    }
                }
            } while (flushAgain)
            return reached
        } finally {
            isFlushing = false
        }
    }

    /** A new event deleted while it was on its way and refused: there is nothing left to do. */
    private fun forgetRefusedCreate(write: PendingWrite): Boolean {
        if (write.kind !is PendingWrite.Kind.Create) return false
        if (pending.none { it.eventKey == write.eventKey && it.isWaiting && it.kind is PendingWrite.Kind.Delete }) return false
        pending = pending.filterNot { it.eventKey == write.eventKey && !it.isSent }
        save()
        return true
    }

    /** Call when a sync of the account that started at [started] has finished: what was sent before is in the cache now. */
    fun didSync(accountID: String, started: Instant) {
        val before = pending.size
        pending = pending.filterNot { it.accountID == accountID && (it.status as? PendingWrite.Status.Sent)?.let { s -> s.at <= started } == true }
        if (pending.size != before) save()
    }

    /** [snapshots] from the cache with the changes that have not come back from the provider yet. */
    fun overlay(snapshots: List<EventSnapshot>, calendar: SimplifyCalendar): List<EventSnapshot> =
        PendingOverlay.apply(pending.filter { it.isWaiting || it.isSent }, snapshots, calendar)

    /**
     * Gives up a failed (or waiting) write, and the later writes to the same event that depend on it.
     * One on its way to the provider right now is not given up: it may already be there.
     */
    fun discard(id: UUID) {
        if (id == sending) return
        val index = pending.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        val key = pending[index].eventKey
        val later = pending.drop(index).filter { it.eventKey == key && !it.isSent }.map { it.id }.toSet()
        pending = pending.filterNot { it.id in later }
        save()
    }

    /** Puts a failed write back in line for the next [flush]. */
    fun retry(id: UUID) = mark(id, PendingWrite.Status.Waiting)

    private fun enqueue(write: PendingWrite) {
        pending = pending + write
        save()
    }

    private suspend fun send(write: PendingWrite, provider: CalendarProvider, calendar: SimplifyCalendar) {
        when (val kind = write.kind) {
            is PendingWrite.Kind.Create -> provider.createEvent(write.draft!!, kind.id, write.calendar, calendar)
            is PendingWrite.Kind.Update -> provider.updateEvent(write.event!!, write.draft!!, kind.scope, write.calendar, calendar)
            is PendingWrite.Kind.Delete -> provider.deleteEvent(write.event!!, kind.scope, write.calendar, calendar)
        }
    }

    /** Saved at once: a write sent and then sent again after a quit could move a series twice. */
    private fun mark(id: UUID, status: PendingWrite.Status) {
        val write = pending.firstOrNull { it.id == id } ?: return
        pending = pending.map { if (it === write) it.copy(status = status) else it }
        save()
    }

    private fun save() {
        val file = file ?: return
        try {
            val temp = File(file.path + ".tmp")
            temp.writeText(SwiftJson.encodeToString(serializer, pending))
            if (!temp.renameTo(file)) throw java.io.IOException("rename failed")
        } catch (_: Exception) {
            // Kept in memory; the next save tries again.
        }
    }

    companion object {
        private val serializer = ListSerializer(PendingWrite.serializer())

        /** The queue as saved, for readers outside the app (widgets). Leaves an unreadable file alone. */
        fun storedWrites(file: File): List<PendingWrite> =
            runCatching { SwiftJson.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyList())

        /** Worth trying again later as it is: a timeout, a rate limit, a server hiccup. */
        private fun isTransient(error: CalendarSyncError): Boolean =
            error is CalendarSyncError.Http && (error.status == 408 || error.status == 429 || error.status in 500..599)
    }
}
