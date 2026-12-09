package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.caldav.CalDAVClient
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import dev.yoom.simplify.core.recurrence.RecurrenceExpander
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** A change saved while offline (or behind other such changes), waiting to reach the provider. JSON matches Swift's. */
@Serializable
data class PendingWrite(
    @Serializable(with = SwiftUUIDSerializer::class) val id: UUID,
    val accountID: String,
    val calendar: RemoteCalendar.Reference,
    val kind: Kind,
    /** The event as it was shown when it was changed or deleted; null for a new one. */
    val event: EventSnapshot? = null,
    /** The new values; null for a deletion. */
    val draft: EventDraft? = null,
    @Serializable(with = SwiftDateSerializer::class) val createdAt: Instant,
    var status: Status = Status.Waiting,
) {
    @Serializable(with = Kind.Serializer::class)
    sealed class Kind {
        /** A new event, under the id chosen when it was saved. */
        data class Create(val id: String) : Kind()
        data class Update(val scope: EditScope) : Kind()
        data class Delete(val scope: EditScope) : Kind()

        object Serializer : SwiftEnumSerializer<Kind>("PendingWrite.Kind") {
            override fun encode(value: Kind) = when (value) {
                is Create -> "create" to mapOf("id" to JsonPrimitive(value.id))
                is Update -> "update" to mapOf("_0" to SwiftJson.encodeToJsonElement(EditScope.serializer(), value.scope))
                is Delete -> "delete" to mapOf("_0" to SwiftJson.encodeToJsonElement(EditScope.serializer(), value.scope))
            }

            override fun decode(case: String, body: JsonObject): Kind = when (case) {
                "create" -> Create(body.getValue("id").jsonPrimitive.content)
                "update" -> Update(SwiftJson.decodeFromJsonElement(EditScope.serializer(), body.getValue("_0")))
                "delete" -> Delete(SwiftJson.decodeFromJsonElement(EditScope.serializer(), body.getValue("_0")))
                else -> throw SerializationException("unknown case $case")
            }
        }
    }

    @Serializable(with = Status.Serializer::class)
    sealed class Status {
        data object Waiting : Status()
        /**
         * The provider refused it (a conflict, a read-only calendar); it waits for the person to retry or
         * discard it, and later changes to the same event wait behind it.
         */
        data class Failed(val error: CalendarSyncError) : Status()
        /** Written; still shown on top of the cache until the account's next sync brings it in. */
        data class Sent(val at: Instant) : Status()

        object Serializer : SwiftEnumSerializer<Status>("PendingWrite.Status") {
            override fun encode(value: Status) = when (value) {
                Waiting -> "waiting" to emptyMap()
                is Failed -> "failed" to mapOf("_0" to SwiftJson.encodeToJsonElement(CalendarSyncError.serializer(), value.error))
                is Sent -> "sent" to mapOf("at" to date(value.at))
            }

            override fun decode(case: String, body: JsonObject): Status = when (case) {
                "waiting" -> Waiting
                "failed" -> Failed(SwiftJson.decodeFromJsonElement(CalendarSyncError.serializer(), body.getValue("_0")))
                "sent" -> Sent(date(body, "at"))
                else -> throw SerializationException("unknown case $case")
            }
        }
    }

    /** The series (or single event) this write is about, so later writes to it keep their order. */
    val eventKey: String
        get() = calendar.sourceID + ":" + ((kind as? Kind.Create)?.id ?: event?.seriesRemoteID ?: "")

    val isWaiting: Boolean get() = status == Status.Waiting
    val isSent: Boolean get() = status is Status.Sent
}

// Showing pending writes

/**
 * What the cache would hold once the pending writes reach the provider, so a change saved offline shows
 * at once. It follows the providers' rules closely enough to look right until the next sync replaces it.
 */
object PendingOverlay {
    /** Foundation's `Date.distantPast` (year 1); unlike `Instant.MIN` it still converts to a date. */
    private val DISTANT_PAST: Instant = Instant.parse("0001-01-01T00:00:00Z")

    fun apply(writes: List<PendingWrite>, snapshots: List<EventSnapshot>, calendar: SimplifyCalendar): List<EventSnapshot> =
        writes.fold(snapshots) { acc, write -> apply(write, acc, calendar) }

    fun apply(write: PendingWrite, input: List<EventSnapshot>, calendar: SimplifyCalendar): List<EventSnapshot> {
        // Copies, so changing them in place leaves the caller's values alone, as Swift's value types do.
        val snapshots = input.map { it.copy() }.toMutableList()
        val source = write.calendar.sourceID
        when (val kind = write.kind) {
            is PendingWrite.Kind.Create -> {
                val draft = write.draft ?: return snapshots
                if (snapshots.any { it.id == source + ":" + kind.id }) return snapshots
                snapshots += snapshot(draft, kind.id, write.calendar, calendar)
            }

            is PendingWrite.Kind.Update -> {
                val event = write.event ?: return snapshots
                val draft = write.draft ?: return snapshots
                val series = event.seriesRemoteID
                when (val scope = if (event.isSeriesMember) kind.scope else EditScope.AllOccurrences) {
                    EditScope.AllOccurrences -> updateAll(snapshots, source, series, event, draft, calendar)
                    is EditScope.ThisOccurrence -> {
                        val key = OccurrenceKey.of(event, scope.originalStart, calendar)
                        val changed = snapshots.firstOrNull { isException(it, source, series, key) }
                            ?: exception(series, key, write.calendar, write.id)
                        fill(changed, draft, draft.start, draft.end, calendar)
                        snapshots.removeAll { it.id == changed.id }
                        snapshots += changed
                    }
                    is EditScope.ThisAndFollowing -> {
                        val key = OccurrenceKey.of(event, scope.originalStart, calendar)
                        val index = masterIndex(snapshots, source, series)
                        if (index == null || !isAfterFirst(key, snapshots[index], calendar)) {
                            updateAll(snapshots, source, series, event, draft, calendar)
                            return snapshots
                        }
                        val master = snapshots[index].copy()
                        end(snapshots[index], key, calendar)
                        // The id the provider gives the new part, so it can be changed again before a sync.
                        val following = snapshot(draft, EventDraft.splitID(series, key), write.calendar, calendar)
                        val before = master.recurrence?.let { occurrences(it, master, key, calendar) } ?: 0
                        if (draft.changesPreset(event)) {
                            // A picked COUNT is the whole series': the part before the split keeps its share.
                            draft.repeatRule.rrule?.let { following.recurrence = recurrence(draft.ending(it, calendar, before), draft, calendar) }
                        } else {
                            following.recurrence = master.recurrence?.let { remaining(it, master, key, calendar) }
                            if (draft.changesEnd(event, calendar)) following.recurrence = ended(following.recurrence, draft, before, calendar)
                        }
                        following.exceptionDates = master.exceptionDates.filter { !isBefore(it, key, master.isAllDay) }
                        // Changed occurrences from the split on now belong to the new part.
                        for (s in snapshots) if (isException(s, source, series) && !isBefore(s, key)) s.recurringEventID = following.remoteID
                        // A sync may already have brought the new part in.
                        if (snapshots.none { it.id == following.id }) snapshots += following
                    }
                }
            }

            is PendingWrite.Kind.Delete -> {
                val event = write.event ?: return snapshots
                val series = event.seriesRemoteID
                when (val scope = if (event.isSeriesMember) kind.scope else EditScope.AllOccurrences) {
                    EditScope.AllOccurrences ->
                        snapshots.removeAll { it.sourceID == source && (it.remoteID == series || it.recurringEventID == series) }
                    is EditScope.ThisOccurrence -> {
                        val key = OccurrenceKey.of(event, scope.originalStart, calendar)
                        snapshots.removeAll { isException(it, source, series, key) }
                        masterIndex(snapshots, source, series)?.let { index ->
                            val skipped = key.day?.let { DayKey.date(it, DayKey.utc) } ?: key.date
                            snapshots[index].exceptionDates += skipped
                        }
                    }
                    is EditScope.ThisAndFollowing -> {
                        val key = OccurrenceKey.of(event, scope.originalStart, calendar)
                        val index = masterIndex(snapshots, source, series)
                        if (index == null || !isAfterFirst(key, snapshots[index], calendar)) {
                            snapshots.removeAll { it.sourceID == source && (it.remoteID == series || it.recurringEventID == series) }
                            return snapshots
                        }
                        end(snapshots[index], key, calendar)
                        snapshots.removeAll { isException(it, source, series) && !isBefore(it, key) }
                    }
                }
            }
        }
        return snapshots
    }

    /** A new event as the provider would store it. */
    fun snapshot(draft: EventDraft, remoteID: String, reference: RemoteCalendar.Reference, calendar: SimplifyCalendar): EventSnapshot {
        val event = EventSnapshot(reference.sourceID + ":" + remoteID, reference.sourceID, remoteID, "", draft.isAllDay)
        fill(event, draft, draft.start, draft.end, calendar)
        event.recurrence = draft.recurrence(calendar)
        // CalDAV events live in `<collection>/<uid>.ics`.
        val url = runCatching { URI(reference.remoteID) }.getOrNull()
        if (url?.scheme?.startsWith("http") == true) {
            val collection = url.path.orEmpty().let { if (it.endsWith("/")) it else "$it/" }
            event.resourceHref = CalDAVClient.normalize("$collection$remoteID.ics")
        }
        return event
    }

    private fun updateAll(
        snapshots: MutableList<EventSnapshot>, source: String, series: String, event: EventSnapshot, draft: EventDraft, calendar: SimplifyCalendar,
    ) {
        val index = masterIndex(snapshots, source, series) ?: return
        val master = snapshots[index]
        val wasAllDay = master.isAllDay
        val oldFirst = first(master, calendar)
        val zoned = draft.zoned(calendar)
        val (spanStart, spanEnd) = draft.seriesSpan(zoned.date(oldFirst), calendar)
        fill(master, draft, spanStart, spanEnd, calendar)
        val isSeries = master.recurrence != null || master.recurrenceUnsupported
        if (if (isSeries) draft.changesPreset(event) else draft.repeatRule != RepeatPreset.NONE) {
            master.recurrence = draft.recurrence(calendar)
            master.recurrenceUnsupported = false
            master.exceptionDates = emptyList()
            snapshots.removeAll { isException(it, source, series) }
        } else if (isSeries) {
            // A new end keeps the rule's shape, its skipped days and changed occurrences.
            if (draft.changesEnd(event, calendar)) master.recurrence = ended(master.recurrence, draft, 0, calendar)
            // Skipped and changed occurrences move with the series.
            fun moved(date: Instant): Instant =
                zoned.addDays(spanStart, ChronoUnit.DAYS.between(zoned.date(oldFirst), zoned.date(date)))
            // All-day EXDATEs are kept as UTC midnights, the rest as instants.
            fun local(date: Instant): Instant = if (wasAllDay) DayKey.date(DayKey.key(date, DayKey.utc), calendar)!! else date
            fun stored(date: Instant): Instant = if (draft.isAllDay) DayKey.date(DayKey.key(date, calendar), DayKey.utc)!! else date
            master.exceptionDates = master.exceptionDates.map { stored(moved(local(it))) }
            for (s in snapshots) {
                if (!isException(s, source, series)) continue
                if (s.originalStartDay != null && draft.isAllDay) {
                    s.originalStartDay = DayKey.key(moved(original(s, calendar)), calendar)
                } else {
                    s.originalStart = moved(original(s, calendar))
                    s.originalStartDay = null
                }
            }
        }
    }

    private fun fill(event: EventSnapshot, draft: EventDraft, start: Instant, end: Instant, calendar: SimplifyCalendar) {
        event.title = draft.title.ifEmpty { "(제목 없음)" }
        event.location = draft.location?.ifEmpty { null }
        event.notes = draft.notes?.ifEmpty { null }
        event.isAllDay = draft.isAllDay
        if (draft.isAllDay) {
            event.startDay = DayKey.key(start, calendar)
            event.endDay = DayKey.key(end, calendar)
            event.start = null
            event.end = null
        } else {
            event.start = start
            event.end = end
            event.timeZone = draft.zoneID(calendar)
            event.startDay = null
            event.endDay = null
        }
    }

    /** A rule line read as the provider will: all-day rule dates in UTC, timed ones in the draft's zone. */
    private fun recurrence(line: String, draft: EventDraft, calendar: SimplifyCalendar): Recurrence? =
        Recurrence.parse(line, if (draft.isAllDay) DayKey.utc else draft.zoned(calendar))

    /**
     * The draft's end on a stored rule, its shape left as it was: the draft writes its end into a bare rule
     * line, which reads back with the same UNTIL or COUNT the provider will get.
     */
    private fun ended(rule: Recurrence?, draft: EventDraft, before: Int, calendar: SimplifyCalendar): Recurrence? {
        val end = recurrence(draft.ending("RRULE:FREQ=DAILY", calendar, before), draft, calendar) ?: return rule
        return rule?.copy(until = end.until, count = end.count)
    }

    private fun exception(series: String, key: OccurrenceKey, reference: RemoteCalendar.Reference, pending: UUID): EventSnapshot {
        val id = reference.sourceID + ":" + series + "@pending-" + pending.toString().uppercase()
        return EventSnapshot(id, reference.sourceID, series, "", false, recurringEventID = series).apply {
            if (key.day != null) originalStartDay = key.day else originalStart = key.date
        }
    }

    /** Ends a series' rule before [key]. */
    private fun end(master: EventSnapshot, key: OccurrenceKey, calendar: SimplifyCalendar) {
        val until = if (master.isAllDay) {
            // All-day rule dates are read in UTC (see `DayKey.utc`).
            DayKey.date(key.day ?: DayKey.key(key.date, calendar), DayKey.utc)?.minusSeconds(1)
        } else {
            key.date.minusSeconds(1)
        }
        master.recurrence = master.recurrence?.copy(until = until, count = null)
    }

    /** The rule for the part of a series from [key] on: a COUNT cut down to what is left. */
    private fun remaining(rule: Recurrence, master: EventSnapshot, key: OccurrenceKey, calendar: SimplifyCalendar): Recurrence {
        val count = rule.count ?: return rule
        return rule.copy(count = maxOf(1, count - occurrences(rule, master, key, calendar)))
    }

    /** How many occurrences [rule] makes before [key]. */
    private fun occurrences(rule: Recurrence, master: EventSnapshot, key: OccurrenceKey, calendar: SimplifyCalendar): Int {
        val zoned = if (master.isAllDay) calendar else calendar.inZone(master.timeZone)
        val start = first(master, calendar)
        if (key.date <= start) return 0
        return RecurrenceExpander.occurrences(rule, start, calendar = zoned, range = DateInterval(start, key.date)).count { it < key.date }
    }

    private fun masterIndex(snapshots: List<EventSnapshot>, source: String, series: String): Int? =
        snapshots.indexOfFirst { it.sourceID == source && it.remoteID == series && it.recurringEventID == null }.takeIf { it >= 0 }

    private fun isException(event: EventSnapshot, source: String, series: String): Boolean =
        event.sourceID == source && event.recurringEventID == series

    private fun isException(event: EventSnapshot, source: String, series: String, key: OccurrenceKey): Boolean {
        if (!isException(event, source, series)) return false
        if (key.day != null) return event.originalStartDay == key.day
        return event.originalStart?.let { Duration.between(it, key.date).abs() < Duration.ofSeconds(1) } ?: false
    }

    /** Where a series starts: its first day's midnight, or its first start. */
    private fun first(event: EventSnapshot, calendar: SimplifyCalendar): Instant =
        event.startDay?.let { DayKey.date(it, calendar) } ?: event.start ?: DISTANT_PAST

    private fun original(event: EventSnapshot, calendar: SimplifyCalendar): Instant =
        event.originalStartDay?.let { DayKey.date(it, calendar) } ?: event.originalStart ?: DISTANT_PAST

    private fun isAfterFirst(key: OccurrenceKey, master: EventSnapshot, calendar: SimplifyCalendar): Boolean = key.date > first(master, calendar)

    /** Whether a changed occurrence was meant to start before the occurrence [key]. */
    private fun isBefore(exception: EventSnapshot, key: OccurrenceKey): Boolean {
        exception.originalStartDay?.let { return it < (key.day ?: "") }
        return (exception.originalStart ?: DISTANT_PAST) < key.date
    }

    /** Whether [date] comes before the occurrence [key]; all-day EXDATEs are UTC midnights. */
    private fun isBefore(date: Instant, key: OccurrenceKey, allDay: Boolean): Boolean {
        val split = key.day?.let { DayKey.date(it, DayKey.utc) }
        if (allDay && split != null) return DayKey.key(date, DayKey.utc) < DayKey.key(split, DayKey.utc)
        return date < key.date
    }
}
