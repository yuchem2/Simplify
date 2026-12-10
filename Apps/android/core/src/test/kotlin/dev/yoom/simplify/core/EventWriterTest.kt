package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.CalendarChanges
import dev.yoom.simplify.core.calendar.CalendarProvider
import dev.yoom.simplify.core.calendar.EditScope
import dev.yoom.simplify.core.calendar.EventDraft
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.EventWriter
import dev.yoom.simplify.core.calendar.OccurrenceBuilder
import dev.yoom.simplify.core.calendar.PendingOverlay
import dev.yoom.simplify.core.calendar.PendingWrite
import dev.yoom.simplify.core.calendar.RemoteCalendar
import dev.yoom.simplify.core.calendar.UnsentWrites
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Runs [block] on this thread until it finishes or suspends, as a Swift `Task` would start; [value] once it has finished. */
class Started<T>(block: suspend () -> T) {
    private var result: Result<T>? = null
    init {
        block.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
    }
    val value: T get() = checkNotNull(result) { "still suspended" }.getOrThrow()
}

fun <T> runSuspend(block: suspend () -> T): T = Started(block).value

/** Records the writes it gets; [refuse] decides which fail and how. With [holdCreates], a create waits for [release]. */
class RecordingProvider : CalendarProvider {
    val calls = mutableListOf<String>()
    var refuse: (String) -> CalendarSyncError? = { null }
    var holdCreates = false
    private var held: Continuation<Unit>? = null

    fun release() = checkNotNull(held).also { held = null }.resume(Unit)

    override suspend fun calendars(): List<RemoteCalendar> = emptyList()
    override suspend fun changes(remote: RemoteCalendar.Reference, syncToken: String?, calendar: SimplifyCalendar) =
        CalendarChanges(false, emptyList(), syncToken)

    private fun record(call: String) {
        refuse(call)?.let { throw it }
        calls += call
    }

    override suspend fun createEvent(draft: EventDraft, id: String, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) {
        if (holdCreates) suspendCoroutine { held = it }
        record("create $id ${draft.title}")
    }

    override suspend fun updateEvent(event: EventSnapshot, draft: EventDraft, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) =
        record("update ${event.remoteID} ${draft.title}")

    override suspend fun deleteEvent(event: EventSnapshot, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) =
        record("delete ${event.remoteID}")
}

/**
 * Port of EventWriterTests.swift. Swift's tests wait 100–300 ms for a slow provider; here the provider holds
 * a create until the test releases it, which tests the same interleaving without timing.
 */
class EventWriterTest {
    companion object {
        val google = RemoteCalendar.Reference("g|c", "c", null)
        const val ACCOUNT = "google:1"

        fun event(id: String, title: String) = EventSnapshot(google.sourceID + ":" + id, google.sourceID, id, title, false).apply {
            start = kst(10, 1, 9)
            end = kst(10, 1, 10)
        }

        val weekly: EventSnapshot
            get() = event("S1", "주간 회의").apply {
                timeZone = "Asia/Seoul"
                recurrence = Recurrence(Recurrence.Frequency.WEEKLY)
            }
    }

    private val account = ACCOUNT

    private fun tempFile(): File = File.createTempFile("pending-", ".json").apply { delete(); deleteOnExit() }

    private fun draft(title: String, event: EventSnapshot? = null): EventDraft =
        (event?.let { EventDraft.editing(it, it.start!!, seoul) } ?: EventDraft("", false, kst(11, 5, 12), kst(11, 5, 13)))
            .apply { this.title = title }

    private fun EventWriter.flushNow(provider: CalendarProvider) = runSuspend { flush(seoul) { provider } }

    /** A change shows at once and reaches the provider with the next flush, online or not. */
    @Test fun aChangeShowsAtOnceAndGoesWithTheFlush() {
        val provider = RecordingProvider()
        val writer = EventWriter(tempFile())
        writer.create(draft("점심"), google, account)
        assertEquals(listOf("점심"), writer.overlay(emptyList(), seoul).map { it.title })
        assertTrue(provider.calls.isEmpty())
        assertEquals(listOf(account), writer.flushNow(provider))
        assertEquals(1, provider.calls.size)
    }

    @Test fun offlineChangesWaitAndSurviveARestart() {
        val file = tempFile()
        val provider = RecordingProvider()
        provider.refuse = { CalendarSyncError.Offline }
        val writer = EventWriter(file)
        writer.create(draft("점심"), google, account)
        assertTrue(writer.flushNow(provider).isEmpty())

        val restarted = EventWriter(file)
        assertEquals(1, restarted.pending.size)
        val shown = restarted.overlay(emptyList(), seoul)
        assertEquals(listOf("점심"), shown.map { it.title })
        assertEquals(kst(11, 5, 12), shown[0].start)
        assertEquals(null, shown[0].resourceHref)

        provider.refuse = { null }
        val started = Instant.now()
        assertEquals(listOf(account), restarted.flushNow(provider))
        assertEquals(listOf("create ${shown[0].remoteID} 점심"), provider.calls)
        // Still shown until the account's sync brings it in.
        assertEquals(1, restarted.overlay(emptyList(), seoul).size)
        restarted.didSync(account, started.minusSeconds(60))
        assertEquals(1, restarted.pending.size, "sent after that sync started")
        restarted.didSync(account, Instant.now())
        assertTrue(restarted.pending.isEmpty())
        assertTrue(EventWriter(file).pending.isEmpty())
    }

    /** Changes reach the provider in the order they were made. */
    @Test fun laterChangesKeepTheirOrder() {
        val provider = RecordingProvider()
        provider.refuse = { CalendarSyncError.Offline }
        val writer = EventWriter(tempFile())
        writer.update(event("A", "a"), draft("A1", event("A", "a")), EditScope.AllOccurrences, google, account)
        writer.flushNow(provider)
        provider.refuse = { null }
        writer.update(event("B", "b"), draft("B1", event("B", "b")), EditScope.AllOccurrences, google, account)
        writer.update(event("C", "c"), draft("C1", event("C", "c")), EditScope.AllOccurrences, google, "google:2")

        assertEquals(listOf(account, "google:2"), writer.flushNow(provider))
        assertEquals(listOf("update A A1", "update B B1", "update C C1"), provider.calls)
    }

    /** A flush asked for while one runs is not lost: the running one goes round again. */
    @Test fun aChangeSavedDuringAFlushGoesToo() {
        val provider = RecordingProvider()
        provider.holdCreates = true
        provider.refuse = { if (it.endsWith("점심")) CalendarSyncError.Conflict else null }
        val writer = EventWriter(tempFile())
        writer.create(draft("점심"), google, account)
        val flushing = Started { writer.flush(seoul) { provider } }
        writer.update(event("B", "b"), draft("B1", event("B", "b")), EditScope.AllOccurrences, google, "google:2")
        assertTrue(writer.flushNow(provider).isEmpty())
        provider.release()
        assertEquals(listOf("google:2"), flushing.value)
        assertEquals(listOf("update B B1"), provider.calls)
    }

    @Test fun anEventMadeAndDeletedOfflineIsForgotten() {
        val provider = RecordingProvider()
        provider.refuse = { CalendarSyncError.Offline }
        val writer = EventWriter(tempFile())
        writer.create(draft("점심"), google, account)
        val made = writer.overlay(emptyList(), seoul)[0]
        writer.update(made, draft("점심 (변경)", made), EditScope.AllOccurrences, google, account)
        assertEquals(listOf("점심 (변경)"), writer.overlay(emptyList(), seoul).map { it.title })

        writer.delete(made, EditScope.AllOccurrences, google, account)
        assertTrue(writer.pending.isEmpty())
        assertTrue(provider.calls.isEmpty())
    }

    /** An event made offline can be changed again before it reaches the provider: it already has its id. */
    @Test fun anEventMadeOfflineCanBeChangedOffline() {
        val provider = RecordingProvider()
        provider.refuse = { CalendarSyncError.Offline }
        val writer = EventWriter(tempFile())
        writer.create(draft("점심"), google, account)
        val made = writer.overlay(emptyList(), seoul)[0]
        writer.update(made, draft("저녁", made), EditScope.AllOccurrences, google, account)
        provider.refuse = { null }
        writer.flushNow(provider)
        assertEquals(listOf("create ${made.remoteID} 점심", "update ${made.remoteID} 저녁"), provider.calls)
    }

    /** Deleting an event while its create is on its way deletes it for real once it gets there. */
    @Test fun aDeleteDuringTheSendIsNotLost() {
        val provider = RecordingProvider()
        provider.refuse = { CalendarSyncError.Offline }
        val writer = EventWriter(tempFile())
        writer.create(draft("점심"), google, account)
        val made = writer.overlay(emptyList(), seoul)[0]
        provider.refuse = { null }
        provider.holdCreates = true

        val flushing = Started { writer.flush(seoul) { provider } }
        writer.delete(made, EditScope.AllOccurrences, google, account)
        provider.release()
        flushing.value
        assertEquals(listOf("create ${made.remoteID} 점심", "delete ${made.remoteID}"), provider.calls)
    }

    /** Refused on its way after it was deleted here: nothing is left to tell about. */
    @Test fun aRefusedEventDeletedOnItsWayIsForgotten() {
        val provider = RecordingProvider()
        provider.holdCreates = true
        provider.refuse = { if (it.startsWith("create")) CalendarSyncError.ReadOnly else null }
        val writer = EventWriter(tempFile())
        writer.create(draft("점심"), google, account)
        val made = writer.overlay(emptyList(), seoul)[0]
        val flushing = Started { writer.flush(seoul) { provider } }
        writer.delete(made, EditScope.AllOccurrences, google, account)
        // Not given up while it is on its way.
        writer.discard(writer.pending[0].id)
        assertEquals(2, writer.pending.size)
        provider.release()
        flushing.value
        assertTrue(writer.pending.isEmpty())
        assertTrue(provider.calls.isEmpty())
    }

    @Test fun anUnreadableQueueIsSetAside() {
        val file = tempFile()
        file.writeText("not json")
        val writer = EventWriter(file)
        assertTrue(writer.pending.isEmpty())
        assertTrue(File(file.path + ".unreadable").apply { deleteOnExit() }.exists())
    }

    @Test fun aRefusalHoldsOnlyItsOwnEvent() {
        val provider = RecordingProvider()
        provider.refuse = { CalendarSyncError.Offline }
        val writer = EventWriter(tempFile())
        for ((id, title) in listOf("A" to "A1", "A" to "A2", "B" to "B1")) {
            writer.update(event(id, id), draft(title, event(id, id)), EditScope.AllOccurrences, google, account)
        }
        provider.refuse = { if (it.startsWith("update A")) CalendarSyncError.Conflict else null }
        assertEquals(listOf(account), writer.flushNow(provider))
        assertEquals(listOf("update B B1"), provider.calls)
        val statuses = writer.pending.map { it.status }
        assertEquals(PendingWrite.Status.Failed(CalendarSyncError.Conflict), statuses[0])
        assertEquals(PendingWrite.Status.Waiting, statuses[1])
        assertEquals(listOf("A2"), writer.overlay(listOf(event("A", "A")), seoul).map { it.title }, "the failed change is not shown")

        // Giving up the failed change gives up the one that built on it.
        writer.discard(writer.pending[0].id)
        val left = writer.pending
        assertEquals(1, left.size)
        assertTrue(left.all { it.isSent })
    }

    @Test fun serverHiccupsWaitForTheNextRound() {
        val provider = RecordingProvider()
        provider.refuse = { CalendarSyncError.Offline }
        val writer = EventWriter(tempFile())
        writer.create(draft("점심"), google, account)
        provider.refuse = { CalendarSyncError.Http(503) }
        assertTrue(writer.flushNow(provider).isEmpty())
        assertEquals(listOf<PendingWrite.Status>(PendingWrite.Status.Waiting), writer.pending.map { it.status })
    }

    /** Offline holds only the network account: a write to another still goes, and the held account keeps its order. */
    @Test fun offlineHoldsOnlyItsAccount() {
        val provider = RecordingProvider()
        provider.refuse = { if (it.startsWith("update A")) CalendarSyncError.Offline else null }
        val writer = EventWriter(tempFile())
        writer.update(event("A", "a"), draft("A1", event("A", "a")), EditScope.AllOccurrences, google, account)
        writer.update(event("B", "b"), draft("B1", event("B", "b")), EditScope.AllOccurrences, google, account)
        writer.update(event("C", "c"), draft("C1", event("C", "c")), EditScope.AllOccurrences, google, "icloud:eventkit")
        assertEquals(listOf("icloud:eventkit"), writer.flushNow(provider))
        assertEquals(listOf("update C C1"), provider.calls, "B waits behind A")
        provider.refuse = { null }
        assertEquals(listOf(account), writer.flushNow(provider))
        assertEquals(listOf("update C C1", "update A A1", "update B B1"), provider.calls)
    }

    /** The queue file reads back as written, in Swift's JSON shape. */
    @Test fun queueKeepsSwiftsJSONShape() {
        val file = tempFile()
        val writer = EventWriter(file)
        writer.update(weekly, draft("x", weekly), EditScope.ThisOccurrence(kst(10, 8, 9)), google, account)
        val text = file.readText()
        assertTrue(text.contains("\"kind\":{\"update\":{\"_0\":{\"thisOccurrence\":{\"originalStart\":"), text)
        assertTrue(text.contains("\"status\":{\"waiting\":{}}"), text)
        assertTrue(text.contains("\"repeatEnd\":{\"never\":{}}"), text)
        // `createdAt` comes back to the microsecond or so, as Swift's `Date` (a Double) does.
        fun comparable(writes: List<PendingWrite>) = writes.map { it.copy(createdAt = Instant.EPOCH) }
        assertEquals(comparable(writer.pending), comparable(EventWriter(file).pending))
    }

    // Overlay

    private val october = DateInterval(kst(10, 1), kst(11, 1))

    private fun shown(writes: List<Pair<EditScope, Boolean>>): List<Instant> {
        val series = weekly
        val pending = writes.map { (scope, isDelete) ->
            val draft = EventDraft.editing(series, kst(10, 22, 9), seoul).apply {
                start = kst(10, 22, 14)
                end = kst(10, 22, 15)
            }
            PendingWrite(
                UUID.randomUUID(), account, google, if (isDelete) PendingWrite.Kind.Delete(scope) else PendingWrite.Kind.Update(scope),
                series, if (isDelete) null else draft, Instant.now(),
            )
        }
        return OccurrenceBuilder.occurrences(PendingOverlay.apply(pending, listOf(series), seoul), october, seoul).map { it.start }
    }

    @Test fun overlayShowsScopedChanges() {
        val on22 = kst(10, 22, 9)
        assertEquals(listOf(kst(10, 1, 9), kst(10, 8, 9), kst(10, 15, 9), kst(10, 22, 9), kst(10, 29, 9)), shown(emptyList()))
        assertEquals(
            listOf(kst(10, 1, 9), kst(10, 8, 9), kst(10, 15, 9), kst(10, 22, 14), kst(10, 29, 9)),
            shown(listOf(EditScope.ThisOccurrence(on22) to false)),
        )
        assertEquals(listOf(kst(10, 1, 9), kst(10, 8, 9), kst(10, 15, 9), kst(10, 29, 9)), shown(listOf(EditScope.ThisOccurrence(on22) to true)))
        assertEquals(
            listOf(kst(10, 1, 14), kst(10, 8, 14), kst(10, 15, 14), kst(10, 22, 14), kst(10, 29, 14)),
            shown(listOf(EditScope.AllOccurrences to false)),
        )
        assertEquals(
            listOf(kst(10, 1, 9), kst(10, 8, 9), kst(10, 15, 9), kst(10, 22, 14), kst(10, 29, 14)),
            shown(listOf(EditScope.ThisAndFollowing(on22) to false)),
        )
        assertEquals(listOf(kst(10, 1, 9), kst(10, 8, 9), kst(10, 15, 9)), shown(listOf(EditScope.ThisAndFollowing(on22) to true)))
        assertTrue(shown(listOf(EditScope.AllOccurrences to true)).isEmpty())
    }

    @Test fun overlaidCalDAVEventsKnowTheirResource() {
        val icloud = RemoteCalendar.Reference("i|w", "https://p01-caldav.icloud.com/123/calendars/work/", null)
        val made = PendingOverlay.snapshot(draft("치과"), "u1", icloud, seoul)
        assertEquals("/123/calendars/work/u1.ics", made.resourceHref)
        assertEquals("i|w:u1", made.id)
        assertFalse(made.isAllDay)
    }
}

/** The words of `UnsentWrites.swift`'s list (no Swift tests; its views read them). */
class UnsentWritesTest {
    @Test fun unsentWritesAreDescribed() {
        val waiting = PendingWrite(UUID.randomUUID(), EventWriterTest.ACCOUNT, EventWriterTest.google, PendingWrite.Kind.Delete(EditScope.AllOccurrences),
            EventWriterTest.event("A", "운동"), null, Instant.now())
        val failed = waiting.copy(kind = PendingWrite.Kind.Update(EditScope.AllOccurrences), status = PendingWrite.Status.Failed(CalendarSyncError.ReadOnly))
        assertEquals("보내기 대기 1건", UnsentWrites.label(listOf(waiting)))
        assertEquals("보내지 못한 일정 1건", UnsentWrites.label(listOf(waiting, failed)))
        assertEquals("운동", UnsentWrites.title(waiting))
        assertEquals("지움 · 업무 · 연결되면 보내요", UnsentWrites.detail(waiting, "업무", isOffline = true))
        assertEquals("고침 · 보내지 못했어요: 읽기 전용 캘린더라 고칠 수 없어요.", UnsentWrites.detail(failed, null, isOffline = false))
        val now = Instant.parse("2026-11-05T06:42:30Z")
        assertEquals("방금 맞춤", UnsentWrites.syncedText(now.minusSeconds(30), now))
        assertEquals("오후 3:42에 맞춤", UnsentWrites.syncedText(now.minusSeconds(30), now.plusSeconds(120), seoul.zone))
    }
}
