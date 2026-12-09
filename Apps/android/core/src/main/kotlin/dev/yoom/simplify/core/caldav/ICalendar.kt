package dev.yoom.simplify.core.caldav

import dev.yoom.simplify.core.calendar.DayKey
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import java.time.Instant

/** Reads iCalendar text (RFC 5545): the VEVENTs of one CalDAV resource. */
object ICalendar {
    data class Property(
        val name: String,
        val params: Map<String, String>,
        val value: String,
        /** The line as it was read (unfolded), written back unchanged when the property is kept. */
        val raw: String? = null,
    )

    /**
     * Swift's is a value type; this one changes in place. Take a [deepCopy] where Swift copies a component
     * and still uses the original.
     */
    data class Component(
        val name: String,
        val properties: MutableList<Property> = mutableListOf(),
        val children: MutableList<Component> = mutableListOf(),
    ) {
        fun first(name: String): Property? = properties.firstOrNull { it.name == name }
        fun all(name: String): List<Property> = properties.filter { it.name == name }

        fun deepCopy(): Component = Component(name, properties.toMutableList(), children.mapTo(mutableListOf()) { it.deepCopy() })

        /** Puts [property] where the first one of its name was (or at the end), dropping the others; null removes them all. */
        fun set(name: String, property: Property?) {
            val index = properties.indexOfFirst { it.name == name }
            properties.removeAll { it.name == name }
            if (property == null) return
            properties.add(if (index < 0) properties.size else minOf(index, properties.size), property)
        }

        fun remove(name: String) {
            properties.removeAll { it.name == name }
        }
    }

    /**
     * The events of one resource: a single event, or a series with its changed occurrences. [href] is the
     * resource they came in; [calendar] is the person's, for times that name no zone when the collection
     * has none; [defaultZone] is the collection's zone, for floating times.
     */
    fun events(text: String, sourceID: String, href: String, calendar: SimplifyCalendar, defaultZone: String? = null): List<EventSnapshot> {
        val floating = floating(calendar, defaultZone)
        return parse(text)
            .flatMap { if (it.name == "VCALENDAR") it.children else listOf(it) }
            .filter { it.name == "VEVENT" }
            .mapNotNull { event(it, sourceID, href, floating) }
    }

    /**
     * How times without a zone are read: in the collection's zone when it has one (and then the event
     * repeats in that zone), otherwise in the person's own.
     */
    data class Floating(val calendar: SimplifyCalendar, val zone: String?)

    fun floating(calendar: SimplifyCalendar, defaultZone: String?): Floating {
        val zone = SimplifyCalendar.zoneOrNull(defaultZone) ?: return Floating(calendar, null)
        return Floating(calendar.copy(zone = zone), defaultZone)
    }

    private fun event(component: Component, sourceID: String, href: String, floating: Floating): EventSnapshot? {
        val uid = component.first("UID")?.value?.takeIf { it.isNotEmpty() } ?: return null
        val start = component.first("DTSTART")?.let { moment(it, floating) } ?: return null
        val summary = component.first("SUMMARY")?.let { unescape(it.value) } ?: ""
        val event = EventSnapshot(sourceID + ":" + uid, sourceID, uid, summary.ifEmpty { "(제목 없음)" }, start.isDay)
        event.resourceHref = href
        event.location = component.first("LOCATION")?.let { unescape(it.value) }?.ifEmpty { null }
        event.notes = component.first("DESCRIPTION")?.let { unescape(it.value) }?.ifEmpty { null }
        event.isCancelled = component.first("STATUS")?.value?.uppercase() == "CANCELLED"

        val end = component.first("DTEND")?.let { moment(it, floating) }
        val duration = component.first("DURATION")?.let { parseDuration(it.value) }
        when (start) {
            is Moment.Day -> {
                event.startDay = start.key
                if (end is Moment.Day) {
                    event.endDay = end.key
                } else if (duration != null && duration.days > 0) {
                    event.endDay = DayKey.key(DayKey.utc.addDays(start.date, duration.days.toLong()), DayKey.utc)
                }
            }
            is Moment.At -> {
                event.start = start.date
                event.timeZone = start.zone
                event.end = when {
                    end is Moment.At -> end.date
                    duration != null -> {
                        val zoned = floating.calendar.inZone(start.zone)
                        zoned.addDays(start.date, duration.days.toLong()).plusMillis((duration.seconds * 1000).toLong())
                    }
                    else -> start.date
                }
            }
        }

        component.first("RECURRENCE-ID")?.let { recurrenceID ->
            // A changed (or cancelled) occurrence of the series with the same UID.
            event.id += "@" + recurrenceID.value
            event.recurringEventID = uid
            when (val original = moment(recurrenceID, floating)) {
                is Moment.Day -> event.originalStartDay = original.key
                is Moment.At -> event.originalStart = original.date
                null -> return null
            }
            return event
        }

        val rules = component.all("RRULE")
        val extraDates = component.all("RDATE")
        if (rules.isEmpty() && extraDates.isEmpty()) return event
        // Timed series repeat in their own zone; all-day ones by calendar day, read in UTC.
        val zoned = if (start is Moment.At) floating.calendar.inZone(start.zone) else DayKey.utc
        // Several rules, extra dates, or a rule the engine does not cover: the server expands it instead.
        val rule = if (rules.size == 1 && extraDates.isEmpty()) Recurrence.parse(rules[0].value, zoned) else null
        if (rule != null) event.recurrence = rule else event.recurrenceUnsupported = true
        val exdates = component.all("EXDATE").map { property ->
            val zone = property.params["TZID"]?.let(::timeZoneID)
            "EXDATE" + (zone?.let { ";TZID=$it" } ?: "") + ":" + property.value
        }
        event.exceptionDates = Recurrence.exceptionDates(exdates, zoned)
        return event
    }

    // Times

    sealed class Moment {
        /** A date-only value: `2026-10-26`, and that day's start in UTC. */
        data class Day(val key: String, val date: Instant) : Moment()
        /** A date-time, with the IANA zone it was given in (`UTC` for `Z`; floating times get the collection's zone, or null). */
        data class At(val date: Instant, val zone: String?) : Moment()

        val isDay: Boolean get() = this is Day
    }

    fun moment(property: Property, floating: Floating): Moment? {
        val value = property.value.trim(' ', '\t')
        if (property.params["VALUE"]?.uppercase() == "DATE" || value.length == 8) {
            if (value.length != 8) return null
            val date = Recurrence.parseDateTime(value, DayKey.utc) ?: return null
            return Moment.Day(DayKey.key(date, DayKey.utc), date)
        }
        var calendar = floating.calendar
        var zone = floating.zone
        val tzid = property.params["TZID"]?.let(::timeZoneID)
        if (value.endsWith("Z")) {
            zone = "UTC"
        } else if (tzid != null) {
            calendar = calendar.inZone(tzid)
            zone = tzid
        }
        val date = Recurrence.parseDateTime(value, calendar) ?: return null
        return Moment.At(date, zone)
    }

    /**
     * An IANA zone id for a TZID: IANA ids as they are, Outlook's Windows names (`Korea Standard Time`),
     * and prefixed ids (`/mozilla.org/20050126_1/Asia/Seoul`).
     */
    fun timeZoneID(tzid: String): String? {
        val id = tzid.trim('"', ' ')
        if (SimplifyCalendar.zoneOrNull(id) != null) return id
        windowsZones[id]?.let { return it }
        val parts = id.split("/").filter { it.isNotEmpty() }
        for (count in listOf(3, 2)) {
            if (parts.size <= count) continue
            val tail = parts.takeLast(count).joinToString("/")
            if (SimplifyCalendar.zoneOrNull(tail) != null) return tail
        }
        return null
    }

    private val windowsZones = mapOf(
        "Korea Standard Time" to "Asia/Seoul", "Tokyo Standard Time" to "Asia/Tokyo",
        "China Standard Time" to "Asia/Shanghai", "Taipei Standard Time" to "Asia/Taipei",
        "Singapore Standard Time" to "Asia/Singapore", "India Standard Time" to "Asia/Kolkata",
        "AUS Eastern Standard Time" to "Australia/Sydney", "Hawaiian Standard Time" to "Pacific/Honolulu",
        "Alaskan Standard Time" to "America/Anchorage", "Pacific Standard Time" to "America/Los_Angeles",
        "Mountain Standard Time" to "America/Denver", "Central Standard Time" to "America/Chicago",
        "Eastern Standard Time" to "America/New_York", "GMT Standard Time" to "Europe/London",
        "W. Europe Standard Time" to "Europe/Berlin", "Romance Standard Time" to "Europe/Paris",
        "Central European Standard Time" to "Europe/Warsaw", "UTC" to "UTC",
    )

    /** `P1D`, `PT1H30M`, `P2W`: whole days apart from the rest, so a day stays a calendar day across DST. */
    data class ParsedDuration(val days: Int, val seconds: Double)

    fun parseDuration(text: String): ParsedDuration? {
        var rest = text.uppercase()
        val sign = if (rest.startsWith("-")) -1 else 1
        if (rest.startsWith("-") || rest.startsWith("+")) rest = rest.drop(1)
        if (!rest.startsWith("P")) return null
        rest = rest.drop(1)
        var days = 0
        var seconds = 0.0
        var number = ""
        var inTime = false
        for (char in rest) {
            when (char) {
                in '0'..'9' -> number += char
                'T' -> inTime = true
                'W', 'D', 'H', 'M', 'S' -> {
                    val n = number.toIntOrNull() ?: return null
                    number = ""
                    when {
                        char == 'W' -> days += n * 7
                        char == 'D' -> days += n
                        char == 'H' && inTime -> seconds += n * 3600.0
                        char == 'M' && inTime -> seconds += n * 60.0
                        char == 'S' && inTime -> seconds += n.toDouble()
                        else -> return null
                    }
                }
                else -> return null
            }
        }
        return ParsedDuration(days * sign, seconds * sign)
    }

    // Text

    /** Components nested as they appear (`VCALENDAR` › `VEVENT` › `VALARM`). */
    fun parse(text: String): List<Component> {
        val stack = mutableListOf<Component>()
        val top = mutableListOf<Component>()
        for (line in unfold(text)) {
            val property = parseLine(line) ?: continue
            when (property.name) {
                "BEGIN" -> stack += Component(property.value.uppercase())
                "END" -> {
                    val done = stack.removeLastOrNull() ?: continue
                    if (stack.isEmpty()) top += done else stack.last().children += done
                }
                else -> stack.lastOrNull()?.properties?.add(property)
            }
        }
        return top
    }

    /** Joins continuation lines (a line starting with a space or tab continues the one before). */
    fun unfold(text: String): List<String> {
        val lines = mutableListOf<String>()
        for (raw in text.replace("\r\n", "\n").split("\n")) {
            if ((raw.startsWith(" ") || raw.startsWith("\t")) && lines.isNotEmpty()) {
                lines[lines.size - 1] += raw.drop(1)
            } else if (raw.isNotEmpty()) {
                lines += raw
            }
        }
        return lines
    }

    /** `DTSTART;TZID=Asia/Seoul:20261026T090000` → name, params, value. Quoted parameter values may hold `;` and `:`. */
    fun parseLine(line: String): Property? {
        var inQuotes = false
        val segments = mutableListOf<String>()
        val current = StringBuilder()
        var value: String? = null
        for ((offset, char) in line.withIndex()) {
            if (char == '"') inQuotes = !inQuotes
            if (!inQuotes && char == ':') {
                segments += current.toString()
                value = line.substring(offset + 1)
                break
            }
            if (!inQuotes && char == ';') {
                segments += current.toString()
                current.clear()
            } else {
                current.append(char)
            }
        }
        val name = segments.firstOrNull()
        if (value == null || name.isNullOrEmpty()) return null
        val params = mutableMapOf<String, String>()
        for (segment in segments.drop(1)) {
            val kv = segment.split("=", limit = 2)
            if (kv.size == 2) params[kv[0].uppercase()] = kv[1].trim('"')
        }
        return Property(name.uppercase(), params, value, raw = line)
    }

    /** `\n`, `\,`, `\;`, `\\` in TEXT values. */
    fun unescape(text: String): String {
        val result = StringBuilder()
        var escaping = false
        for (char in text) {
            if (escaping) {
                result.append(if (char == 'n' || char == 'N') '\n' else char)
                escaping = false
            } else if (char == '\\') {
                escaping = true
            } else {
                result.append(char)
            }
        }
        return result.toString()
    }
}
