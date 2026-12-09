package dev.yoom.simplify.core.google

import kotlinx.serialization.Serializable

// The value types of Google Calendar API v3 the app reads. The requests come with A2. Decode with `SwiftJson`
// (it skips the many fields not listed here).

@Serializable
data class GoogleCalendarEntry(
    val id: String,
    val summary: String? = null,
    val summaryOverride: String? = null,
    val backgroundColor: String? = null,
    val accessRole: String? = null,
    val primary: Boolean? = null,
    val timeZone: String? = null,
) {
    val displayName: String get() = summaryOverride ?: summary ?: id
    val isReadOnly: Boolean get() = !(accessRole == "owner" || accessRole == "writer")
    /** Google's public-holiday calendars, e.g. `ko.south_korea#holiday@group.v.calendar.google.com`. */
    val isHoliday: Boolean get() = id.contains("#holiday@group.v.calendar.google.com")
}

@Serializable
data class GoogleEvent(
    val id: String,
    val status: String? = null,
    val summary: String? = null,
    val location: String? = null,
    val description: String? = null,
    val start: Time? = null,
    val end: Time? = null,
    val recurrence: List<String>? = null,
    val recurringEventId: String? = null,
    val originalStartTime: Time? = null,
) {
    @Serializable
    data class Time(val date: String? = null, val dateTime: String? = null, val timeZone: String? = null)
}
