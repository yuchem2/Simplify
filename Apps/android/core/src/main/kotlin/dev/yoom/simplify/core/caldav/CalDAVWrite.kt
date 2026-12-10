package dev.yoom.simplify.core.caldav

import dev.yoom.simplify.core.caldav.ICalendar.Component
import dev.yoom.simplify.core.caldav.ICalendar.Moment
import dev.yoom.simplify.core.caldav.ICalendar.Property
import dev.yoom.simplify.core.calendar.DayKey
import dev.yoom.simplify.core.calendar.EditScope
import dev.yoom.simplify.core.calendar.EventDraft
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.OccurrenceKey
import dev.yoom.simplify.core.calendar.RemoteCalendar
import dev.yoom.simplify.core.calendar.RepeatPreset
import dev.yoom.simplify.core.calendar.RuleText
import dev.yoom.simplify.core.calendar.isSeriesMember
import dev.yoom.simplify.core.calendar.seriesRemoteID
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

// Creating, changing and deleting events on a CalDAV server. A change reads the resource first, edits only the
// properties it is about (alarms, attendees and anything else unknown stay as they were), and writes it back over
// the version it read (If-Match), so a change made elsewhere in between is a conflict rather than lost. Blocking.

fun CalDAVClient.createEvent(draft: EventDraft, id: String, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) {
    val collection = uri(remote.remoteID) ?: throw CalendarSyncError.InvalidResponse
    val url = CalDAVClient.appending(collection, "$id.ics")
    val file = ICSResource(ICSResource.newCalendar(), calendar, remote.timeZone)
    val event = Component("VEVENT", mutableListOf(Property("UID", emptyMap(), id)))
    file.apply(draft, draft.start, draft.end, event)
    draft.rrule(calendar)?.let { event.set("RRULE", ICSResource.rrule(it)) }
    file.calendar.children += event
    file.defineZone(draft)
    try {
        put(url, file.text, null, isNew = true)
    } catch (e: CalendarSyncError.Conflict) {
        // A retry after a lost answer finds the event already there.
        if (!resource(url).ics.contains("UID:$id")) throw e
    }
}

fun CalDAVClient.updateEvent(event: EventSnapshot, draft: EventDraft, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) {
    val (url, etag, file) = load(event, remote, calendar)
    val uid = event.seriesRemoteID
    when (val scoped = if (event.isSeriesMember) scope else EditScope.AllOccurrences) {
        EditScope.AllOccurrences -> file.editAll(uid, event, draft)
        is EditScope.ThisOccurrence -> file.editOccurrence(uid, OccurrenceKey.of(event, scoped.originalStart, calendar), draft)
        is EditScope.ThisAndFollowing -> {
            val key = OccurrenceKey.of(event, scoped.originalStart, calendar)
            val newUID = EventDraft.splitID(uid, key)
            // A COUNT the person picks is the whole series'; the part before the split keeps its share.
            val before = file.occurrences(uid, key)
            val tail = file.split(uid, key, newUID)
            val collection = uri(remote.remoteID)
            if (tail == null || collection == null) {
                file.editAll(uid, event, draft)
            } else {
                tail.editAll(newUID, event, draft, before)
                tail.defineZone(draft)
                // The new part first: should the second write fail, occurrences show twice rather than not at all.
                val tailURL = CalDAVClient.appending(collection, "$newUID.ics")
                try {
                    put(tailURL, tail.text, null, isNew = true)
                } catch (e: CalendarSyncError.Conflict) {
                    // Written by an earlier try of this same change.
                    if (!resource(tailURL).ics.contains("UID:$newUID")) throw e
                }
            }
        }
    }
    file.defineZone(draft)
    put(url, file.text, etag)
}

fun CalDAVClient.deleteEvent(event: EventSnapshot, scope: EditScope, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar) {
    val (url, etag, file) = try {
        load(event, remote, calendar)
    } catch (_: CalendarSyncError.Conflict) {
        return // Already gone.
    }
    val uid = event.seriesRemoteID
    when (val scoped = if (event.isSeriesMember) scope else EditScope.AllOccurrences) {
        EditScope.AllOccurrences -> return delete(url, etag)
        is EditScope.ThisOccurrence -> file.removeOccurrence(uid, OccurrenceKey.of(event, scoped.originalStart, calendar))
        is EditScope.ThisAndFollowing ->
            if (file.split(uid, OccurrenceKey.of(event, scoped.originalStart, calendar), null) == null) return delete(url, etag)
    }
    if (file.calendar.children.none { it.name == "VEVENT" }) return delete(url, etag)
    put(url, file.text, etag)
}

/** The resource [event] came in, as it is on the server now. */
private fun CalDAVClient.load(event: EventSnapshot, remote: RemoteCalendar.Reference, calendar: SimplifyCalendar): Triple<URI, String?, ICSResource> {
    val collection = uri(remote.remoteID)
    val href = event.resourceHref
    val url = (if (collection != null && href != null) CalDAVClient.url(href, collection) else null) ?: throw CalendarSyncError.InvalidResponse
    val (ics, etag) = resource(url)
    val vcalendar = ICalendar.parse(ics).firstOrNull { it.name == "VCALENDAR" } ?: throw CalendarSyncError.InvalidResponse
    return Triple(url, etag, ICSResource(vcalendar, calendar, remote.timeZone))
}

private fun uri(text: String): URI? = runCatching { URI(text) }.getOrNull()

/**
 * One CalDAV resource being edited: a VCALENDAR with a series (or single event) and its changed occurrences.
 * [person] is the person's calendar: all-day dates are its midnights. Swift's is a value type; this one is
 * changed in place.
 */
class ICSResource(var calendar: Component, val person: SimplifyCalendar, defaultZone: String?) {
    val floating: ICalendar.Floating = ICalendar.floating(person, defaultZone)

    val text: String get() = ICalendarWriter.text(listOf(calendar))

    // Edits

    /**
     * Changes the series (or single event) as a whole. Changed occurrences and EXDATEs move with it; a new rule
     * drops them, as they belonged to the old one. A new end keeps them. [before] is how many occurrences an
     * earlier part of a split series kept, for a COUNT the person picked.
     */
    fun editAll(uid: String, event: EventSnapshot, draft: EventDraft, before: Int = 0) {
        val master = masterIndex(uid)?.let { calendar.children[it] } ?: throw CalendarSyncError.InvalidResponse
        val oldStart = master.first("DTSTART")?.let(::moment) ?: throw CalendarSyncError.InvalidResponse
        val (spanStart, spanEnd) = draft.seriesSpan(day(oldStart, draft.zoned(person)), person)
        apply(draft, spanStart, spanEnd, master)
        val isSeries = master.all("RRULE").isNotEmpty() || master.all("RDATE").isNotEmpty()
        val changesRule = if (isSeries) draft.changesPreset(event) else draft.repeatRule != RepeatPreset.NONE

        if (changesRule) {
            listOf("RRULE", "RDATE", "EXDATE").forEach(master::remove)
            draft.repeatRule.rrule?.let { master.set("RRULE", rrule(draft.ending(it, person, before))) }
            calendar.children.removeAll { isOverride(it, uid) }
            return
        }
        if (!isSeries) return

        // Occurrence ids move as many days as the series start did, to its new time of day.
        fun moved(name: String, old: Moment): Property {
            val days = dayCount(oldStart, old).toLong()
            val date = if (draft.isAllDay) person.addDays(spanStart, days) else draft.zoned(person).addDays(spanStart, days)
            return ICalendarWriter.time(name, date, draft.isAllDay, draft.zoneID(person), person)
        }
        val exdates = master.all("EXDATE").flatMap(::values).map { moved("EXDATE", it) }
        master.remove("EXDATE")
        master.properties += exdates
        if (oldStart.isDay != draft.isAllDay) {
            master.set("RRULE", master.first("RRULE")?.let { retyped(it, draft.isAllDay, draft.zoned(person)) })
        }
        if (draft.changesEnd(event, person)) {
            master.set("RRULE", master.first("RRULE")?.let { rrule(draft.ending(it.value, person, before)) })
        }
        for (component in calendar.children) {
            if (!isOverride(component, uid)) continue
            val id = component.first("RECURRENCE-ID")?.let(::moment) ?: continue
            component.set("RECURRENCE-ID", moved("RECURRENCE-ID", id))
        }
    }

    /** Changes one occurrence: its changed copy when there is one, otherwise a new one made from the series (alarms included). */
    fun editOccurrence(uid: String, key: OccurrenceKey, draft: EventDraft) {
        overrideIndex(uid, key)?.let { return apply(draft, draft.start, draft.end, calendar.children[it]) }
        val index = masterIndex(uid) ?: throw CalendarSyncError.InvalidResponse
        val start = calendar.children[index].first("DTSTART") ?: throw CalendarSyncError.InvalidResponse
        val copy = calendar.children[index].deepCopy()
        listOf("RRULE", "RDATE", "EXDATE").forEach(copy::remove)
        copy.set("RECURRENCE-ID", like(start, "RECURRENCE-ID", key))
        apply(draft, draft.start, draft.end, copy)
        calendar.children.add(index + 1, copy)
    }

    /** Leaves one occurrence out: an EXDATE on the series, and its changed copy gone. */
    fun removeOccurrence(uid: String, key: OccurrenceKey) {
        overrideIndex(uid, key)?.let { calendar.children.removeAt(it) }
        val master = masterIndex(uid)?.let { calendar.children[it] } ?: return
        val start = master.first("DTSTART") ?: return
        master.properties += like(start, "EXDATE", key)
        stamp(master)
    }

    /**
     * Ends the series before [key]. With [newUID], returns the part from [key] on as a resource of its own (its
     * changed occurrences and EXDATEs with it, a COUNT cut down to what is left). Null when [key] is the series'
     * first occurrence, which leaves nothing to split.
     */
    fun split(uid: String, key: OccurrenceKey, newUID: String?): ICSResource? {
        val index = masterIndex(uid) ?: throw CalendarSyncError.InvalidResponse
        val master = calendar.children[index]
        val startProperty = master.first("DTSTART") ?: throw CalendarSyncError.InvalidResponse
        val start = moment(startProperty) ?: throw CalendarSyncError.InvalidResponse
        if (!isBefore(start, key)) return null
        val tail = ICSResource(calendar.deepCopy(), person, floating.zone)

        // Up to the split.
        val head = master.deepCopy()
        val until = RuleText.until(if (start.isDay) dayKeyed(key) else key, person)
        head.set("RRULE", head.first("RRULE")?.let { rrule(RuleText.rrule(it.value, until = until)) })
        keepExdates(head) { isBefore(it, key) }
        stamp(head)
        calendar.children[index] = head
        calendar.children.removeAll { isOverride(it, uid) && !(it.first("RECURRENCE-ID")?.let(::moment)?.let { m -> isBefore(m, key) } ?: false) }

        if (newUID == null) return tail
        // From the split on.
        val first = master.deepCopy()
        val end = master.first("DTEND")
        val endMoment = end?.let(::moment)
        val lengthDays: Int
        val lengthTime: Duration
        when {
            endMoment == null -> { lengthDays = if (start.isDay) 1 else 0; lengthTime = Duration.ZERO }
            start is Moment.Day && endMoment is Moment.Day -> { lengthDays = dayCount(start, endMoment); lengthTime = Duration.ZERO }
            start is Moment.At && endMoment is Moment.At -> { lengthDays = 0; lengthTime = Duration.between(start.date, endMoment.date) }
            else -> { lengthDays = 0; lengthTime = Duration.ZERO }
        }
        first.set("DTSTART", like(startProperty, "DTSTART", key))
        if (end != null) {
            val endKey = if (start.isDay) {
                dayKeyed(OccurrenceKey(person.addDays(dayKeyed(key).date, lengthDays.toLong())))
            } else {
                OccurrenceKey(key.date + lengthTime)
            }
            first.set("DTEND", like(if (start.isDay) startProperty else end, "DTEND", endKey))
        }
        first.first("RRULE")?.let { rule ->
            RuleText.count(rule.value)?.let { count ->
                first.set("RRULE", rrule(RuleText.rrule(rule.value, count = maxOf(1, count - occurrences(master, key)))))
            }
        }
        keepExdates(first) { !isBefore(it, key) }
        tail.calendar.children[index] = first
        tail.calendar.children.removeAll { isOverride(it, uid) && (it.first("RECURRENCE-ID")?.let(::moment)?.let { m -> isBefore(m, key) } ?: true) }
        for (component in tail.calendar.children) {
            if (component.name == "VEVENT" && component.first("UID")?.value == uid) component.set("UID", Property("UID", emptyMap(), newUID))
        }
        // Other events the resource may hold stay with the original.
        tail.calendar.children.removeAll { it.name == "VEVENT" && it.first("UID")?.value != newUID }
        return tail
    }

    /** How many occurrences the series' rule makes before the occurrence [key]. */
    fun occurrences(uid: String, key: OccurrenceKey): Int = masterIndex(uid)?.let { occurrences(calendar.children[it], key) } ?: 0

    private fun occurrences(master: Component, key: OccurrenceKey): Int {
        val rule = master.first("RRULE") ?: return 0
        return when (val start = master.first("DTSTART")?.let(::moment) ?: return 0) {
            is Moment.At -> RuleText.occurrences(rule.value, start.date, key.date, floating.calendar.inZone(start.zone)) ?: 0
            is Moment.Day -> {
                val splitDay = DayKey.date(dayKeyed(key).day!!, DayKey.utc) ?: return 0
                RuleText.occurrences(rule.value, start.date, splitDay, DayKey.utc) ?: 0
            }
        }
    }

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

    // Finding things

    private fun masterIndex(uid: String): Int? =
        calendar.children.indexOfFirst { it.name == "VEVENT" && it.first("UID")?.value == uid && it.first("RECURRENCE-ID") == null }.takeIf { it >= 0 }

    private fun overrideIndex(uid: String, key: OccurrenceKey): Int? = calendar.children.indexOfFirst { component ->
        isOverride(component, uid) && component.first("RECURRENCE-ID")?.let(::moment)?.let { matches(it, key) } == true
    }.takeIf { it >= 0 }

    private fun isOverride(component: Component, uid: String): Boolean =
        component.name == "VEVENT" && component.first("UID")?.value == uid && component.first("RECURRENCE-ID") != null

    private fun moment(property: Property): Moment? = ICalendar.moment(property, floating)

    /** Each value of a property that may hold several (`EXDATE:20261105T090000,20261112T090000`). */
    private fun values(property: Property): List<Moment> =
        property.value.split(",").filter { it.isNotEmpty() }.mapNotNull { moment(Property(property.name, property.params, it)) }

    private fun keepExdates(event: Component, keep: (Moment) -> Boolean) {
        val kept = event.all("EXDATE").mapNotNull { property ->
            val parts = property.value.split(",").filter { it.isNotEmpty() }
            val keptParts = parts.filter { part -> moment(Property("EXDATE", property.params, part))?.let(keep) ?: true }
            when {
                keptParts.size == parts.size -> property
                keptParts.isEmpty() -> null
                else -> Property("EXDATE", property.params, keptParts.joinToString(","))
            }
        }
        event.remove("EXDATE")
        event.properties += kept
    }

    private fun matches(moment: Moment, key: OccurrenceKey): Boolean = when (moment) {
        is Moment.Day -> moment.key == dayKeyed(key).day
        is Moment.At -> key.day == null && Duration.between(moment.date, key.date).abs() < Duration.ofSeconds(1)
    }

    /** Whether [moment] comes before the occurrence [key]. */
    fun isBefore(moment: Moment, key: OccurrenceKey): Boolean = when (moment) {
        is Moment.Day -> moment.key < dayKeyed(key).day!!
        is Moment.At -> moment.date < key.date && Duration.between(moment.date, key.date).abs() >= Duration.ofSeconds(1)
    }

    /** [key] with its day filled in (from the person's calendar for a timed one). */
    private fun dayKeyed(key: OccurrenceKey): OccurrenceKey = if (key.day != null) key else OccurrenceKey(key.date, DayKey.key(key.date, person))

    /**
     * A property naming [key] the way [start] (the series' DTSTART) names its times: a date, a UTC time, a time
     * in the same TZID, or a floating time.
     */
    private fun like(start: Property, name: String, key: OccurrenceKey): Property = when (val moment = moment(start)) {
        is Moment.Day -> Property(name, mapOf("VALUE" to "DATE"), dayKeyed(key).day!!.replace("-", ""))
        is Moment.At -> {
            val tzid = start.params["TZID"]
            val tz = tzid?.let(ICalendar::timeZoneID)?.let { SimplifyCalendar.zoneOrNull(it) }
            when {
                start.value.endsWith("Z") -> Property(name, emptyMap(), ICalendarWriter.utcStamp(key.date))
                tzid != null && tz != null -> Property(name, mapOf("TZID" to tzid), ICalendarWriter.stamp(key.date, tz))
                else -> Property(name, emptyMap(), ICalendarWriter.stamp(key.date, SimplifyCalendar.zoneOrNull(moment.zone) ?: floating.calendar.zone))
            }
        }
        null -> Property(name, emptyMap(), ICalendarWriter.utcStamp(key.date))
    }

    /** The day a moment falls on: an all-day one as written, a timed one in [zoned]. */
    private fun day(moment: Moment, zoned: SimplifyCalendar): LocalDate = when (moment) {
        is Moment.Day -> DayKey.utc.date(moment.date)
        is Moment.At -> zoned.date(moment.date)
    }

    /** Calendar days from one moment's day to another's, each read where it was written. */
    private fun dayCount(a: Moment, b: Moment): Int {
        fun day(moment: Moment): LocalDate = when (moment) {
            is Moment.Day -> DayKey.utc.date(moment.date)
            is Moment.At -> floating.calendar.inZone(moment.zone).date(moment.date)
        }
        return ChronoUnit.DAYS.between(day(a), day(b)).toInt()
    }

    /** The rule with its UNTIL written as a date (all-day series) or a UTC time (timed ones). */
    private fun retyped(rule: Property, allDay: Boolean, zone: SimplifyCalendar): Property {
        val until = rule.value.split(";").firstOrNull { it.uppercase().startsWith("UNTIL=") }?.drop(6) ?: return rule
        val value = if (allDay) {
            ICalendarWriter.dayStamp(Recurrence.parseDateTime(until, zone) ?: return rule, zone)
        } else {
            ICalendarWriter.utcStamp(Recurrence.parseDateTime(until, zone, dateOnlyMeansEndOfDay = true) ?: return rule)
        }
        return rrule(RuleText.rrule(rule.value, until = value, count = RuleText.count(rule.value)))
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
