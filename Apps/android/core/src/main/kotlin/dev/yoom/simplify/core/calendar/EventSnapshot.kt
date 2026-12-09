package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * One stored event as plain values: a single event, a repeating series (its master), or one changed or
 * cancelled occurrence of a series. Providers fill it in; the views never see it. JSON matches Swift's.
 *
 * Fields are `var` as in the Swift struct, but every field type is immutable: take a [copy] where Swift
 * would copy the value before changing it.
 */
@Serializable
data class EventSnapshot(
    var id: String,
    var sourceID: String,
    /** The provider's event id; a series and its changed occurrences share a master id. */
    var remoteID: String,
    var title: String,
    var isAllDay: Boolean,
    var location: String? = null,
    /** Google's `description`, iCalendar's `DESCRIPTION`. */
    var notes: String? = null,
    /** Timed events: the instants. All-day events: unused. */
    @Serializable(with = SwiftDateSerializer::class) var start: Instant? = null,
    @Serializable(with = SwiftDateSerializer::class) var end: Instant? = null,
    /** All-day events: `2026-10-29` and the day after the last day (exclusive), as the provider sends them. */
    var startDay: String? = null,
    var endDay: String? = null,
    /** The zone a timed series repeats in, so 9:00 stays 9:00 across DST. */
    var timeZone: String? = null,
    var recurrence: Recurrence? = null,
    /** The series repeats by a rule the engine cannot expand; its occurrences are stored one by one. */
    var recurrenceUnsupported: Boolean = false,
    var exceptionDates: List<@Serializable(with = SwiftDateSerializer::class) Instant> = emptyList(),
    /** For a changed or cancelled occurrence: the series it belongs to, and where it was meant to start. */
    var recurringEventID: String? = null,
    @Serializable(with = SwiftDateSerializer::class) var originalStart: Instant? = null,
    var originalStartDay: String? = null,
    var isCancelled: Boolean = false,
    /** One occurrence fetched from the provider because the engine cannot expand its rule. */
    var isExpandedInstance: Boolean = false,
    /** The CalDAV resource (`…/home/ABC.ics`) the event came in; a series and its changed occurrences share one. */
    var resourceHref: String? = null,
    /** A reminder that was ticked off. Events are never completed. */
    var isCompleted: Boolean = false,
)

/** An event as it appears on a given day: one occurrence of a series, or a single event. */
data class EventOccurrence(
    val id: String,
    val eventID: String,
    val sourceID: String,
    val title: String,
    val location: String?,
    val isAllDay: Boolean,
    val start: Instant,
    /** Exclusive. */
    val end: Instant,
    val isCompleted: Boolean = false,
) {
    /** All-day events and anything lasting a day or more run across cells as a band. */
    val isBand: Boolean get() = isAllDay || Duration.between(start, end) >= Duration.ofHours(24)
}

object DayKey {
    /** `yyyy-MM-dd` → the start of that day in [calendar]. */
    fun date(key: String, calendar: SimplifyCalendar): Instant? {
        val parts = key.split("-").mapNotNull { it.toIntOrNull() }
        if (parts.size != 3) return null
        // shortcut: Foundation rolls an impossible date over; null here. Keys are always written valid.
        return runCatching { calendar.instant(parts[0], parts[1], parts[2]) }.getOrNull()
    }

    /** The `yyyy-MM-dd` of [date] in [calendar]. */
    fun key(date: Instant, calendar: SimplifyCalendar): String = calendar.date(date).let {
        String.format(Locale.ROOT, "%04d-%02d-%02d", it.year, it.monthValue, it.dayOfMonth)
    }

    /**
     * All-day rule dates (EXDATE, a date-only UNTIL) are read in UTC so they stay on the same calendar
     * day whatever zone the person is in; compare them by `key(_, utc)`.
     */
    val utc = SimplifyCalendar(1, ZoneId.of("UTC"))
}
