package dev.yoom.simplify.core.google

import dev.yoom.simplify.core.calendar.DayKey
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import java.time.Instant
import java.time.OffsetDateTime

/**
 * The stored form of this event. [calendar] reads all-day EXDATEs on the person's own days; [defaultZone]
 * is the calendar's zone for timed events that do not name one.
 */
fun GoogleEvent.snapshot(sourceID: String, calendar: SimplifyCalendar, defaultZone: String?): EventSnapshot {
    val isAllDay = start?.date != null
    val event = EventSnapshot(sourceID + ":" + id, sourceID, id, summary?.ifEmpty { null } ?: "(제목 없음)", isAllDay)
    event.location = location
    event.notes = description?.ifEmpty { null }
    event.isCancelled = status == "cancelled"
    event.timeZone = start?.timeZone ?: defaultZone

    if (isAllDay) {
        event.startDay = start?.date
        event.endDay = end?.date
    } else {
        event.start = start?.dateTime?.let(::parseGoogleDateTime)
        event.end = end?.dateTime?.let(::parseGoogleDateTime)
    }

    val lines = recurrence
    if (lines != null && recurringEventId == null) {
        // Timed series repeat in their own zone; all-day ones by calendar day, read in UTC.
        val zoned = if (isAllDay) DayKey.utc else calendar.inZone(event.timeZone)
        val rules = lines.filter { it.uppercase().startsWith("RRULE") }
        // Several RRULEs, RDATEs, or a rule the engine does not cover: Google expands it instead.
        val rule = if (rules.size == 1 && lines.none { it.uppercase().startsWith("RDATE") }) Recurrence.parse(rules[0], zoned) else null
        if (rule != null) event.recurrence = rule else event.recurrenceUnsupported = true
        event.exceptionDates = Recurrence.exceptionDates(lines, zoned)
    }

    if (recurringEventId != null) {
        event.recurringEventID = recurringEventId
        event.originalStartDay = originalStartTime?.date
        event.originalStart = originalStartTime?.dateTime?.let(::parseGoogleDateTime)
    }
    return event
}

/** RFC 3339, with or without fractional seconds. */
fun parseGoogleDateTime(text: String): Instant? = runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
