package dev.yoom.simplify.core.caldav

import dev.yoom.simplify.core.caldav.ICalendar.Component
import dev.yoom.simplify.core.caldav.ICalendar.Property
import dev.yoom.simplify.core.calendar.EventDraft
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Instant

/**
 * One CalDAV resource being edited: a VCALENDAR with a series (or single event) and its changed occurrences.
 * [person] is the person's calendar: all-day dates are its midnights.
 *
 * Only what writing a new event needs so far. The scoped edits (`editAll`, `editOccurrence`,
 * `removeOccurrence`, `split`) come with the CalDAV provider and its tests (A2).
 */
class ICSResource(var calendar: Component, val person: SimplifyCalendar, defaultZone: String?) {
    val floating: ICalendar.Floating = ICalendar.floating(person, defaultZone)

    val text: String get() = ICalendarWriter.text(listOf(calendar))

    /** Writes the draft's title, place, notes and times into one VEVENT. */
    fun apply(draft: EventDraft, start: Instant, end: Instant, event: Component) {
        event.set("SUMMARY", ICalendarWriter.textProperty("SUMMARY", draft.title))
        event.set("LOCATION", draft.location?.takeIf { it.isNotEmpty() }?.let { ICalendarWriter.textProperty("LOCATION", it) })
        event.set("DESCRIPTION", draft.notes?.takeIf { it.isNotEmpty() }?.let { ICalendarWriter.textProperty("DESCRIPTION", it) })
        val zone = draft.zoneID(person)
        event.set("DTSTART", ICalendarWriter.time("DTSTART", start, draft.isAllDay, zone, person))
        event.set("DTEND", ICalendarWriter.time("DTEND", end, draft.isAllDay, zone, person))
        event.remove("DURATION")
        stamp(event)
    }

    /** Adds a VTIMEZONE for the draft's zone when the resource does not define it yet. */
    fun defineZone(draft: EventDraft) {
        if (draft.isAllDay) return
        val id = draft.zoneID(person)
        // By the literal TZID: an alias (`Korea Standard Time`) does not define `Asia/Seoul`.
        val defined = calendar.children.any { it.name == "VTIMEZONE" && it.first("TZID")?.value == id }
        if (!defined) ICalendarWriter.timeZone(id)?.let { calendar.children.add(0, it) }
    }

    companion object {
        fun newCalendar(): Component = Component(
            "VCALENDAR",
            mutableListOf(
                Property("VERSION", emptyMap(), "2.0"),
                Property("PRODID", emptyMap(), "-//Simplify//Simplify//KO"),
                Property("CALSCALE", emptyMap(), "GREGORIAN"),
            ),
        )

        fun rrule(line: String): Property = Property("RRULE", emptyMap(), line.removePrefix("RRULE:"))

        /** DTSTAMP and LAST-MODIFIED now, SEQUENCE one up, as RFC 5546 asks of a changed event. */
        fun stamp(event: Component) {
            val now = ICalendarWriter.utcStamp(Instant.now())
            event.set("DTSTAMP", Property("DTSTAMP", emptyMap(), now))
            event.set("LAST-MODIFIED", Property("LAST-MODIFIED", emptyMap(), now))
            val sequence = event.first("SEQUENCE")?.value?.toIntOrNull() ?: 0
            event.set("SEQUENCE", Property("SEQUENCE", emptyMap(), (sequence + 1).toString()))
        }
    }
}
