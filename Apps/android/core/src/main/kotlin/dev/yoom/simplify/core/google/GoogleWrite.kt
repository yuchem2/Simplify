package dev.yoom.simplify.core.google

import dev.yoom.simplify.core.caldav.ICalendarWriter
import dev.yoom.simplify.core.calendar.DayKey
import dev.yoom.simplify.core.calendar.EditScope
import dev.yoom.simplify.core.calendar.EventDraft
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.OccurrenceKey
import dev.yoom.simplify.core.calendar.RemoteCalendar
import dev.yoom.simplify.core.calendar.RuleText
import dev.yoom.simplify.core.calendar.isSeriesMember
import dev.yoom.simplify.core.calendar.seriesRemoteID
import dev.yoom.simplify.core.period.SimplifyCalendar
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

// Creating, changing and deleting events through `events.insert`, `patch` and `delete`. One occurrence of a
// series is its own instance (`<series id>_<original start>`); "this and following" ends the series before the
// occurrence and starts a new one there. Blocking, as the requests are.

fun GoogleCalendarAPI.createEvent(draft: EventDraft, id: String, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) {
    val body = GoogleCalendarAPI.body(draft, draft.start, draft.end, calendar, clearing = false)
    body["id"] = JsonPrimitive(id)
    draft.rrule(calendar)?.let { body["recurrence"] = lines(listOf(it)) }
    insertEvent(remote.remoteID, body)
}

fun GoogleCalendarAPI.updateEvent(event: EventSnapshot, draft: EventDraft, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) {
    val calendarID = remote.remoteID
    if (!event.isSeriesMember) {
        val body = GoogleCalendarAPI.body(draft, draft.start, draft.end, calendar, clearing = true)
        draft.rrule(calendar)?.let { body["recurrence"] = lines(listOf(it)) }
        return patchEvent(calendarID, event.remoteID, body)
    }
    when (scope) {
        is EditScope.ThisOccurrence -> {
            val body = GoogleCalendarAPI.body(draft, draft.start, draft.end, calendar, clearing = true)
            patchEvent(calendarID, GoogleCalendarAPI.instanceID(event, scope.originalStart, calendar), body)
        }
        EditScope.AllOccurrences -> {
            val master = event(calendarID, event.seriesRemoteID)
            patchEvent(calendarID, master.id, GoogleCalendarAPI.seriesBody(master, event, draft, calendar, remote.timeZone))
        }
        is EditScope.ThisAndFollowing -> {
            val master = event(calendarID, event.seriesRemoteID)
            val split = OccurrenceKey.of(event, scope.originalStart, calendar)
            val ended = GoogleCalendarAPI.ending(master, split, calendar, remote.timeZone)
                // The first occurrence: the whole series changes.
                ?: return patchEvent(calendarID, master.id, GoogleCalendarAPI.seriesBody(master, event, draft, calendar, remote.timeZone))
            // The new part first: should the second request fail, occurrences show twice rather than not at all.
            val body = GoogleCalendarAPI.body(draft, draft.start, draft.end, calendar, clearing = false)
            body["id"] = JsonPrimitive(EventDraft.splitID(master.id, split))
            if (draft.changesPreset(event)) {
                // The new rule's COUNT is still the series' whole: the part before the split keeps its share.
                val before = GoogleCalendarAPI.occurrences(master, split, calendar, remote.timeZone)
                draft.repeatRule.rrule?.let { body["recurrence"] = lines(listOf(draft.ending(it, calendar, before))) }
            } else if (draft.changesEnd(event, calendar)) {
                val before = GoogleCalendarAPI.occurrences(master, split, calendar, remote.timeZone)
                body["recurrence"] = lines(master.recurrence.orEmpty().map { if (isRule(it)) draft.ending(it, calendar, before) else it })
            } else {
                body["recurrence"] = lines(GoogleCalendarAPI.following(master, split, calendar, remote.timeZone))
            }
            insertEvent(calendarID, body)
            patchEvent(calendarID, master.id, mapOf("recurrence" to lines(ended)))
        }
    }
}

fun GoogleCalendarAPI.deleteEvent(event: EventSnapshot, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) {
    val calendarID = remote.remoteID
    if (!event.isSeriesMember) return deleteEvent(calendarID, event.remoteID)
    when (scope) {
        is EditScope.ThisOccurrence -> deleteEvent(calendarID, GoogleCalendarAPI.instanceID(event, scope.originalStart, calendar))
        EditScope.AllOccurrences -> deleteEvent(calendarID, event.seriesRemoteID)
        is EditScope.ThisAndFollowing -> {
            val master = event(calendarID, event.seriesRemoteID)
            val split = OccurrenceKey.of(event, scope.originalStart, calendar)
            val ended = GoogleCalendarAPI.ending(master, split, calendar, remote.timeZone)
            if (ended != null) patchEvent(calendarID, master.id, mapOf("recurrence" to lines(ended))) else deleteEvent(calendarID, master.id)
        }
    }
}

// Bodies

private val dateTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT)

private fun lines(lines: List<String>) = JsonArray(lines.map(::JsonPrimitive))

private fun isRule(line: String) = line.uppercase().startsWith("RRULE")

/**
 * Title, place, notes and times. [clearing] sends the unused time keys and empty fields as null, so a patch
 * turns a timed event into an all-day one (and back) and clears a place.
 */
fun GoogleCalendarAPI.Companion.body(draft: EventDraft, start: Instant, end: Instant, calendar: SimplifyCalendar, clearing: Boolean): MutableMap<String, JsonElement> {
    fun time(date: Instant): JsonObject {
        val time = mutableMapOf<String, JsonElement>()
        if (draft.isAllDay) {
            time["date"] = JsonPrimitive(DayKey.key(date, calendar))
            if (clearing) {
                time["dateTime"] = JsonNull
                time["timeZone"] = JsonNull
            }
        } else {
            val zone = draft.zoneID(calendar)
            time["dateTime"] = JsonPrimitive(dateTimeFormat.format(date.atZone(SimplifyCalendar.zoneOrNull(zone) ?: calendar.zone)))
            time["timeZone"] = JsonPrimitive(zone)
            if (clearing) time["date"] = JsonNull
        }
        return JsonObject(time)
    }
    val body = mutableMapOf<String, JsonElement>("summary" to JsonPrimitive(draft.title), "start" to time(start), "end" to time(end))
    for ((key, value) in listOf("location" to draft.location, "description" to draft.notes)) {
        if (!value.isNullOrEmpty()) body[key] = JsonPrimitive(value) else if (clearing) body[key] = JsonNull
    }
    return body
}

/**
 * The patch for a whole series: moved as the draft moved its occurrence, with a new rule only when the person
 * picked another preset, or the stored one ending elsewhere.
 */
fun GoogleCalendarAPI.Companion.seriesBody(master: GoogleEvent, event: EventSnapshot, draft: EventDraft, calendar: SimplifyCalendar, zone: String?): MutableMap<String, JsonElement> {
    val (start, end) = draft.seriesSpan(firstDay(master, draft, calendar, zone), calendar)
    val body = body(draft, start, end, calendar, clearing = true)
    if (draft.changesPreset(event)) {
        body["recurrence"] = lines(listOfNotNull(draft.rrule(calendar)))
    } else if (draft.changesEnd(event, calendar)) {
        // Skipped days (EXDATE) and the rule's shape stay; only COUNT or UNTIL changes.
        body["recurrence"] = lines(master.recurrence.orEmpty().map { if (isRule(it)) draft.ending(it, calendar) else it })
    }
    return body
}

/** The day the series starts on, in the zone the draft reads days in. */
private fun firstDay(master: GoogleEvent, draft: EventDraft, calendar: SimplifyCalendar, zone: String?): LocalDate {
    val snapshot = master.snapshot("", calendar, zone)
    snapshot.startDay?.let { DayKey.date(it, calendar) }?.let { return calendar.date(it) }
    return draft.zoned(calendar).date(snapshot.start ?: draft.start)
}

/** The series' recurrence lines ending before [split], or null when [split] is its first occurrence. */
fun GoogleCalendarAPI.Companion.ending(master: GoogleEvent, split: OccurrenceKey, calendar: SimplifyCalendar, zone: String?): List<String>? {
    val snapshot = master.snapshot("", calendar, zone)
    if (split.day != null) {
        val first = snapshot.startDay ?: return null
        if (split.day <= first) return null
    } else {
        val first = snapshot.start ?: return null
        if (split.date <= first) return null
    }
    val until = RuleText.until(split, calendar)
    return master.recurrence.orEmpty().map { if (isRule(it)) RuleText.rrule(it, until = until) else it }
}

/** The series' recurrence lines for a new series starting at [split], with a COUNT cut down to the occurrences left. */
fun GoogleCalendarAPI.Companion.following(master: GoogleEvent, split: OccurrenceKey, calendar: SimplifyCalendar, zone: String?): List<String> {
    val before = occurrences(master, split, calendar, zone)
    return master.recurrence.orEmpty().map { line ->
        val count = if (isRule(line)) RuleText.count(line) else null
        if (count == null) line else RuleText.rrule(line, count = maxOf(1, count - before))
    }
}

/** How many occurrences the series' rule makes before [split]. */
fun GoogleCalendarAPI.Companion.occurrences(master: GoogleEvent, split: OccurrenceKey, calendar: SimplifyCalendar, zone: String?): Int {
    val snapshot = master.snapshot("", calendar, zone)
    val zoned = if (snapshot.isAllDay) DayKey.utc else calendar.inZone(snapshot.timeZone)
    val first = snapshot.startDay?.let { DayKey.date(it, DayKey.utc) } ?: snapshot.start
    val splitDate = split.day?.let { DayKey.date(it, DayKey.utc) } ?: split.date
    val line = master.recurrence?.firstOrNull(::isRule)
    if (first == null || line == null) return 0
    return RuleText.occurrences(line, first, splitDate, zoned) ?: 0
}

/**
 * The instance id Google gives one occurrence: `<series>_20261105T010000Z`, or `<series>_20261105` all day.
 * A changed occurrence already carries its own.
 */
fun GoogleCalendarAPI.Companion.instanceID(event: EventSnapshot, originalStart: Instant, calendar: SimplifyCalendar): String {
    if (event.recurringEventID != null) return event.remoteID
    val key = OccurrenceKey.of(event, originalStart, calendar)
    key.day?.let { return event.remoteID + "_" + it.replace("-", "") }
    return event.remoteID + "_" + ICalendarWriter.utcStamp(key.date)
}

