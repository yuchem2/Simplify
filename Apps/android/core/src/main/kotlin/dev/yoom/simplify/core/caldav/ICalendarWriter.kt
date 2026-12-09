package dev.yoom.simplify.core.caldav

import dev.yoom.simplify.core.caldav.ICalendar.Component
import dev.yoom.simplify.core.caldav.ICalendar.Property
import dev.yoom.simplify.core.calendar.DayKey
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Writes iCalendar text (RFC 5545), the counterpart of [ICalendar]'s reader. Properties read from a
 * resource are written back as they came; only new or changed ones are spelled out here.
 */
object ICalendarWriter {
    /** Components as text: CRLF line ends, long lines folded. */
    fun text(components: List<Component>): String {
        val lines = mutableListOf<String>()
        fun write(component: Component) {
            lines += "BEGIN:" + component.name
            component.properties.mapTo(lines, ::line)
            component.children.forEach(::write)
            lines += "END:" + component.name
        }
        components.forEach(::write)
        return lines.joinToString("\r\n", transform = ::fold) + "\r\n"
    }

    /** One property, unfolded. */
    fun line(property: Property): String {
        property.raw?.let { return it }
        val params = property.params.toSortedMap().entries.joinToString("") { (key, value) ->
            ";" + key + "=" + (if (value.any { it in ":;," }) "\"$value\"" else value)
        }
        return property.name + params + ":" + property.value
    }

    /** Splits a line into pieces of at most 75 octets, each continuation starting with a space; never inside a UTF-8 character. */
    fun fold(line: String): String {
        if (line.toByteArray().size <= 75) return line
        val pieces = mutableListOf<String>()
        val current = StringBuilder()
        var size = 0
        line.codePoints().forEach { scalar ->
            val width = String(Character.toChars(scalar)).toByteArray().size
            // The first piece holds 75 octets; later ones 74 after their leading space.
            if (size + width > (if (pieces.isEmpty()) 75 else 74)) {
                pieces += current.toString()
                current.clear()
                size = 0
            }
            current.appendCodePoint(scalar)
            size += width
        }
        pieces += current.toString()
        return pieces.joinToString("\r\n ")
    }

    /** TEXT values: `\`, `;`, `,` and line breaks escaped. */
    fun escape(text: String): String {
        val result = StringBuilder()
        for (char in text) {
            when (char) {
                '\\' -> result.append("\\\\")
                ';' -> result.append("\\;")
                ',' -> result.append("\\,")
                '\n' -> result.append("\\n")
                '\r' -> continue
                else -> result.append(char)
            }
        }
        return result.toString()
    }

    fun textProperty(name: String, value: String) = Property(name, emptyMap(), escape(value))

    // Times

    private val stampFormat = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.ROOT)

    /** `20261105T010000Z`. */
    fun utcStamp(date: Instant): String = stamp(date, ZoneOffset.UTC) + "Z"

    /** `20261105T100000` on the wall clock of [zone]. */
    fun stamp(date: Instant, zone: ZoneId): String = stampFormat.format(date.atZone(zone))

    /** `20261105` for the day [date] falls on in [calendar]. */
    fun dayStamp(date: Instant, calendar: SimplifyCalendar): String = DayKey.key(date, calendar).replace("-", "")

    /**
     * `DTSTART;VALUE=DATE:20261105`, `DTSTART;TZID=Asia/Seoul:20261105T100000` or `DTSTART:20261105T010000Z`
     * for zone UTC. All-day dates are read in [calendar].
     */
    fun time(name: String, date: Instant, isAllDay: Boolean, zone: String, calendar: SimplifyCalendar): Property {
        if (isAllDay) return Property(name, mapOf("VALUE" to "DATE"), dayStamp(date, calendar))
        if (zone == "UTC" || zone == "GMT") return Property(name, emptyMap(), utcStamp(date))
        val tz = SimplifyCalendar.zoneOrNull(zone) ?: calendar.zone
        return Property(name, mapOf("TZID" to tz.id), stamp(date, tz))
    }

    /**
     * A VTIMEZONE for an IANA zone, so a TZID written into a resource is defined in it. Zones with daylight
     * time get yearly rules from this year's two changes; zones whose changes do not follow a weekday rule
     * (Iran, Israel) come out right for this year only.
     */
    fun timeZone(id: String, around: Instant = Instant.now()): Component? {
        val zone = SimplifyCalendar.zoneOrNull(id)?.takeIf { id != "UTC" } ?: return null
        val rules = zone.rules
        val component = Component("VTIMEZONE", mutableListOf(Property("TZID", emptyMap(), id)))
        val year = LocalDate.of(around.atZone(ZoneOffset.UTC).year, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant()
        val first = rules.nextTransition(year)?.instant
        val second = first?.let { rules.nextTransition(it)?.instant }
        if (first == null || second == null) {
            val offset = rules.getOffset(around).totalSeconds
            component.children += observance("STANDARD", year, offset, offset, zone, yearly = false)
            return component
        }
        for (transition in listOf(first, second)) {
            val from = rules.getOffset(transition.minusSeconds(1)).totalSeconds
            val to = rules.getOffset(transition).totalSeconds
            component.children += observance(
                if (rules.isDaylightSavings(transition)) "DAYLIGHT" else "STANDARD", transition, from, to, zone, yearly = true,
            )
        }
        return component
    }

    /**
     * One observance, starting in 1970 so every event falls after its start. Daylight zones repeat this
     * year's change yearly, as "the nth (or last) weekday of the month".
     */
    private fun observance(name: String, transition: Instant, from: Int, to: Int, zone: ZoneId, yearly: Boolean): Component {
        var start = "19700101T000000"
        var rule: Property? = null
        if (yearly) {
            // The wall-clock time the change happens at, before it happens.
            val local = transition.atOffset(ZoneOffset.ofTotalSeconds(from)).toLocalDateTime()
            val weekday = SimplifyCalendar.weekday(local.toLocalDate())
            val days = local.toLocalDate().lengthOfMonth()
            val ordinal = if (local.dayOfMonth + 7 > days) -1 else (local.dayOfMonth - 1) / 7 + 1
            val code = listOf("SU", "MO", "TU", "WE", "TH", "FR", "SA")[weekday - 1]
            rule = Property("RRULE", emptyMap(), "FREQ=YEARLY;BYMONTH=${local.monthValue};BYDAY=$ordinal$code")

            val first = LocalDate.of(1970, local.monthValue, 1)
            var day = 1 + (weekday - SimplifyCalendar.weekday(first) + 7) % 7
            if (ordinal > 0) {
                day += (ordinal - 1) * 7
            } else {
                while (day + 7 <= first.lengthOfMonth()) day += 7
            }
            start = String.format(Locale.ROOT, "1970%02d%02dT%02d%02d%02d", local.monthValue, day, local.hour, local.minute, local.second)
        }
        val properties = mutableListOf(
            Property("DTSTART", emptyMap(), start),
            Property("TZOFFSETFROM", emptyMap(), offset(from)),
            Property("TZOFFSETTO", emptyMap(), offset(to)),
        )
        rule?.let { properties += it }
        // Foundation names some zones by offset (`GMT+9`); Java by its short names (`KST`).
        properties += Property("TZNAME", emptyMap(), DateTimeFormatter.ofPattern("zzz", Locale.US).format(ZonedDateTime.ofInstant(transition, zone)))
        return Component(name, properties)
    }

    /** `+0900`, `-0430`. */
    private fun offset(seconds: Int): String =
        String.format(Locale.ROOT, "%s%02d%02d", if (seconds < 0) "-" else "+", Math.abs(seconds) / 3600, Math.abs(seconds) % 3600 / 60)
}
