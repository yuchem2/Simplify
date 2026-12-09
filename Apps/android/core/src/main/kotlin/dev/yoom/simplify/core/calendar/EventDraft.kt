package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.caldav.ICalendarWriter
import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import dev.yoom.simplify.core.recurrence.Recurrence.Frequency
import dev.yoom.simplify.core.recurrence.RecurrenceExpander
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.SerializationException
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID

/**
 * The repeat choices the editor offers. Richer rules made elsewhere ("격주 월·수") show as their frequency,
 * and are kept as they are unless the person picks another preset.
 */
@Serializable
enum class RepeatPreset {
    @SerialName("none") NONE,
    @SerialName("daily") DAILY,
    @SerialName("weekly") WEEKLY,
    @SerialName("monthly") MONTHLY,
    @SerialName("yearly") YEARLY;

    /** `RRULE:FREQ=WEEKLY`, or null for [NONE]. */
    val rrule: String? get() = if (this == NONE) null else "RRULE:FREQ=$name"

    companion object {
        /** The preset a stored rule shows as; rules the engine cannot read show as [NONE]. */
        fun of(recurrence: Recurrence?): RepeatPreset = when (recurrence?.frequency) {
            Frequency.DAILY -> DAILY
            Frequency.WEEKLY -> WEEKLY
            Frequency.MONTHLY -> MONTHLY
            Frequency.YEARLY -> YEARLY
            null -> NONE
        }

        /**
         * The preset [recurrence] is shaped like: every period on [start]'s own day, however it ends (COUNT
         * and UNTIL are the series' end, not its shape). Null for a richer rule ("격주 월·수").
         */
        fun matching(recurrence: Recurrence, start: Instant, calendar: SimplifyCalendar): RepeatPreset? {
            val day = calendar.date(start)
            if (recurrence.interval != 1 || !(recurrence.byMonth.isEmpty() || recurrence.byMonth == listOf(day.monthValue)) ||
                recurrence.bySetPosition.isNotEmpty()
            ) return null
            val onDay = recurrence.byMonthDay.isEmpty() || recurrence.byMonthDay == listOf(day.dayOfMonth)
            return when (recurrence.frequency) {
                Frequency.DAILY -> if (recurrence.byWeekday.isEmpty() && recurrence.byMonthDay.isEmpty()) DAILY else null
                Frequency.WEEKLY -> if (recurrence.byWeekday.isEmpty() ||
                    recurrence.byWeekday == listOf(Recurrence.WeekdayRule(SimplifyCalendar.weekday(day)))
                ) WEEKLY else null
                Frequency.MONTHLY -> if (recurrence.byWeekday.isEmpty() && onDay) MONTHLY else null
                Frequency.YEARLY -> if (recurrence.byWeekday.isEmpty() && onDay) YEARLY else null
            }
        }
    }
}

/** When a repeating event stops: never, after a day, or after so many occurrences. */
@Serializable(with = RepeatEnd.Serializer::class)
sealed class RepeatEnd {
    data object Never : RepeatEnd()
    /** The last day an occurrence may fall on: that day's midnight in the person's calendar. */
    data class Until(val day: Instant) : RepeatEnd()
    /** How many occurrences the whole series has, counted from its first (RRULE `COUNT`). */
    data class Count(val count: Int) : RepeatEnd()

    companion object {
        val counts = 1..999

        /**
         * How a stored rule ends. A timed UNTIL reads as the day it falls on in the series' zone ([timeZone],
         * else the person's), where the editor wrote it; an all-day one as the date written (rule dates of
         * all-day series are read in UTC). The day is kept as that date's midnight in the person's calendar.
         */
        fun of(recurrence: Recurrence?, isAllDay: Boolean, timeZone: String? = null, calendar: SimplifyCalendar): RepeatEnd {
            recurrence?.count?.let { return Count(it) }
            val until = recurrence?.until ?: return Never
            val zoned = if (isAllDay) DayKey.utc else calendar.inZone(timeZone)
            return Until(calendar.startOfDay(zoned.date(until)))
        }

        /** How [event]'s rule ends. */
        fun of(event: EventSnapshot, calendar: SimplifyCalendar): RepeatEnd =
            of(event.recurrence, event.isAllDay, event.timeZone, calendar)
    }

    object Serializer : SwiftEnumSerializer<RepeatEnd>("RepeatEnd") {
        override fun encode(value: RepeatEnd) = when (value) {
            Never -> "never" to emptyMap()
            is Until -> "until" to mapOf("_0" to date(value.day))
            is Count -> "count" to mapOf("_0" to JsonPrimitive(value.count))
        }

        override fun decode(case: String, body: JsonObject): RepeatEnd = when (case) {
            "never" -> Never
            "until" -> Until(date(body, "_0"))
            "count" -> Count(body.getValue("_0").jsonPrimitive.int)
            else -> throw SerializationException("unknown case $case")
        }
    }
}

/** What the editor sends: a new event, or the new values for one being changed. JSON matches Swift's. */
@Serializable
data class EventDraft(
    var title: String,
    var isAllDay: Boolean,
    /** All-day: the first day's midnight in the person's calendar. */
    @Serializable(with = SwiftDateSerializer::class) var start: Instant,
    /** Exclusive. All-day: midnight of the day after the last day. */
    @Serializable(with = SwiftDateSerializer::class) var end: Instant,
    /** Timed events: the IANA zone; null means the person's own. */
    var timeZone: String? = null,
    var location: String? = null,
    var notes: String? = null,
    var repeatRule: RepeatPreset = RepeatPreset.NONE,
    /** When the rule stops; only written when the rule is. Drafts queued before it existed have none: they repeat forever. */
    var repeatEnd: RepeatEnd = RepeatEnd.Never,
    /**
     * Where the occurrence the editor was opened on started, as shown. Changing every occurrence moves the
     * series by the difference (in days, plus the new time of day) rather than to this date. Null for a new event.
     */
    @Serializable(with = SwiftDateSerializer::class) var occurrenceStart: Instant? = null,
) {
    /** The person's calendar in the draft's zone: where a timed draft's days and times are read. */
    fun zoned(calendar: SimplifyCalendar): SimplifyCalendar = if (isAllDay) calendar else calendar.inZone(timeZone)

    /** The zone a timed draft is written in. */
    fun zoneID(calendar: SimplifyCalendar): String = timeZone ?: calendar.zone.id

    /**
     * Start and end for the first occurrence of a series being changed as a whole, whose first occurrence
     * falls on [masterDay]: moved by as many days as the draft moved its occurrence, at the draft's time of day.
     */
    fun seriesSpan(masterDay: LocalDate, calendar: SimplifyCalendar): Pair<Instant, Instant> {
        val occurrenceStart = occurrenceStart ?: return start to end
        val cal = zoned(calendar)
        val moved = ChronoUnit.DAYS.between(cal.date(occurrenceStart), cal.date(start))
        val day = masterDay.plusDays(moved)
        if (isAllDay) {
            val days = maxOf(1, calendar.daysBetween(start, end))
            val first = calendar.startOfDay(day)
            return first to calendar.addDays(first, days.toLong())
        }
        val time = cal.zoned(start).toLocalTime().withNano(0)
        val first = ZonedDateTime.of(day, time, cal.zone).toInstant()
        return first to first + Duration.between(start, end)
    }

    /** Whether saving over [event] replaces the series' rule: only when another preset was picked, so a richer rule survives. */
    fun changesPreset(event: EventSnapshot): Boolean =
        event.recurringEventID == null && repeatRule != RepeatPreset.of(event.recurrence)

    /** Whether the series keeps its preset but stops elsewhere: only its COUNT or UNTIL is rewritten. */
    fun changesEnd(event: EventSnapshot, calendar: SimplifyCalendar): Boolean =
        event.recurringEventID == null && repeatRule != RepeatPreset.NONE && !changesPreset(event) &&
            repeatEnd != RepeatEnd.of(event, calendar)

    /** Whether saving writes a rule other than the stored one. */
    fun changesRule(event: EventSnapshot, calendar: SimplifyCalendar): Boolean = changesPreset(event) || changesEnd(event, calendar)

    /** The preset's rule with the draft's end, or null for no repeat. */
    fun rrule(calendar: SimplifyCalendar): String? = repeatRule.rrule?.let { ending(it, calendar) }

    /**
     * [line] (the preset's rule or a stored one) ending where the draft says. A COUNT counts from the
     * series' first occurrence, so the part after a split gets the [before] it left behind.
     */
    fun ending(line: String, calendar: SimplifyCalendar, before: Int = 0): String = when (val end = repeatEnd) {
        RepeatEnd.Never -> RuleText.rrule(line)
        is RepeatEnd.Until -> RuleText.rrule(line, until = until(end.day, calendar))
        is RepeatEnd.Count -> RuleText.rrule(line, count = maxOf(1, end.count - before))
    }

    /**
     * `20261216` for an all-day series; for a timed one the last second of that day in the draft's zone,
     * in UTC (`20261216T145959Z`), as RFC 5545 asks of a zoned DTSTART.
     */
    fun until(day: Instant, calendar: SimplifyCalendar): String {
        val date = calendar.date(day)
        if (isAllDay) return String.format(Locale.ROOT, "%04d%02d%02d", date.year, date.monthValue, date.dayOfMonth)
        return ICalendarWriter.utcStamp(zoned(calendar).instant(date.year, date.monthValue, date.dayOfMonth, 23, 59, 59))
    }

    /** The rule as the engine reads it once written: all-day rule dates in UTC, timed ones in the draft's zone. */
    fun recurrence(calendar: SimplifyCalendar): Recurrence? =
        rrule(calendar)?.let { Recurrence.parse(it, if (isAllDay) DayKey.utc else zoned(calendar)) }

    companion object {
        /** The values to fill the editor with: [event] as stored and the start of the occurrence picked. */
        fun editing(event: EventSnapshot, occurrenceStart: Instant, calendar: SimplifyCalendar): EventDraft {
            // A changed occurrence cannot carry a rule of its own.
            val isOccurrence = event.recurringEventID != null
            val draft = EventDraft(
                title = if (event.title == "(제목 없음)") "" else event.title,
                isAllDay = event.isAllDay,
                start = occurrenceStart,
                end = occurrenceStart,
                location = event.location,
                notes = event.notes,
                repeatRule = if (isOccurrence) RepeatPreset.NONE else RepeatPreset.of(event.recurrence),
                repeatEnd = if (isOccurrence) RepeatEnd.Never else RepeatEnd.of(event, calendar),
                occurrenceStart = occurrenceStart,
            )
            if (event.isAllDay) {
                draft.start = calendar.startOfDay(occurrenceStart)
                val first = event.startDay?.let { DayKey.date(it, DayKey.utc) }
                val last = event.endDay?.let { DayKey.date(it, DayKey.utc) }
                val days = if (first != null && last != null) DayKey.utc.daysBetween(first, last) else 1
                draft.end = calendar.addDays(draft.start, maxOf(1, days).toLong())
            } else {
                draft.timeZone = event.timeZone
                val duration = Duration.between(event.start ?: occurrenceStart, event.end ?: occurrenceStart)
                draft.end = occurrenceStart + maxOf(Duration.ZERO, duration)
            }
            return draft
        }

        /** A fresh event id that both Google (base32hex, 5–1024 characters) and CalDAV (UID) accept. */
        fun newID(): String = UUID.randomUUID().toString().replace("-", "").lowercase()

        /**
         * The id of the series that splitting [series] at [key] starts. The same split always gets the same
         * id, so a retry finds the part it already wrote instead of writing a second one.
         */
        fun splitID(series: String, key: OccurrenceKey): String {
            val point = key.day ?: ICalendarWriter.utcStamp(key.date)
            val digest = MessageDigest.getInstance("SHA-256").digest("$series|$point".toByteArray())
            return digest.take(16).joinToString("") { "%02x".format(it) }
        }
    }
}

/** Which occurrences of a repeating event a change covers. Single events take [AllOccurrences]. */
@Serializable(with = EditScope.Serializer::class)
sealed class EditScope {
    /** Just the occurrence meant to start at [originalStart] (all-day: that day's midnight in the person's calendar). */
    data class ThisOccurrence(val originalStart: Instant) : EditScope()
    /** That occurrence and every later one: the series is split there. */
    data class ThisAndFollowing(val originalStart: Instant) : EditScope()
    data object AllOccurrences : EditScope()

    object Serializer : SwiftEnumSerializer<EditScope>("EditScope") {
        override fun encode(value: EditScope) = when (value) {
            is ThisOccurrence -> "thisOccurrence" to mapOf("originalStart" to date(value.originalStart))
            is ThisAndFollowing -> "thisAndFollowing" to mapOf("originalStart" to date(value.originalStart))
            AllOccurrences -> "allOccurrences" to emptyMap()
        }

        override fun decode(case: String, body: JsonObject): EditScope = when (case) {
            "thisOccurrence" -> ThisOccurrence(date(body, "originalStart"))
            "thisAndFollowing" -> ThisAndFollowing(date(body, "originalStart"))
            "allOccurrences" -> AllOccurrences
            else -> throw SerializationException("unknown case $case")
        }
    }
}

/** The one occurrence of a series a scoped change is about, keyed as the provider keys it. */
data class OccurrenceKey(
    /** Timed: the original start. All-day: that day's midnight in the person's calendar. */
    val date: Instant,
    /** All-day: `2026-11-05`. */
    val day: String? = null,
) {
    companion object {
        /** A changed occurrence knows its own original start; otherwise the scope says. */
        fun of(event: EventSnapshot, originalStart: Instant, calendar: SimplifyCalendar): OccurrenceKey {
            val day = event.originalStartDay
            val dayDate = day?.let { DayKey.date(it, calendar) }
            if (event.recurringEventID != null && dayDate != null) return OccurrenceKey(dayDate, day)
            val original = event.originalStart
            if (event.recurringEventID != null && original != null) return OccurrenceKey(original)
            return OccurrenceKey(originalStart, if (event.isAllDay) DayKey.key(originalStart, calendar) else null)
        }
    }
}

/** A repeating series, or one occurrence of one. */
val EventSnapshot.isSeriesMember: Boolean get() = recurringEventID != null || recurrence != null || recurrenceUnsupported

/** The series' id: its own, or the one a changed occurrence belongs to. */
val EventSnapshot.seriesRemoteID: String get() = recurringEventID ?: remoteID

object RuleText {
    /** An `RRULE:` line without its COUNT and UNTIL, and with the given ones. */
    fun rrule(line: String, until: String? = null, count: Int? = null): String {
        val body = if (line.uppercase().startsWith("RRULE:")) line.drop(6) else line
        val parts = body.split(";").filter { it.isNotEmpty() }.filter {
            val key = it.split("=").first().uppercase()
            key != "UNTIL" && key != "COUNT"
        }.toMutableList()
        if (until != null) parts += "UNTIL=$until"
        if (count != null) parts += "COUNT=$count"
        return "RRULE:" + parts.joinToString(";")
    }

    fun count(line: String): Int? =
        line.split(";").firstOrNull { it.uppercase().startsWith("COUNT=") }?.drop(6)?.toIntOrNull()

    /**
     * How many occurrences a rule makes before [split], for carrying COUNT over to the part after a split.
     * [calendar] is in the series' zone (UTC for all-day series).
     */
    fun occurrences(line: String, start: Instant, split: Instant, calendar: SimplifyCalendar): Int? {
        val rule = Recurrence.parse(line, calendar) ?: return null
        if (split <= start) return null
        return RecurrenceExpander.occurrences(rule, start, calendar = calendar, range = DateInterval(start, split)).count { it < split }
    }

    /** `20261104T235959Z`, or `20261104` for all-day series: the last moment before [split]. */
    fun until(split: OccurrenceKey, calendar: SimplifyCalendar): String {
        if (split.day != null) return DayKey.key(calendar.addDays(split.date, -1), calendar).replace("-", "")
        return ICalendarWriter.utcStamp(split.date.minusSeconds(1))
    }
}
