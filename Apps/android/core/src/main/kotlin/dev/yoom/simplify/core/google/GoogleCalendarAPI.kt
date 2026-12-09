package dev.yoom.simplify.core.google

import dev.yoom.simplify.core.calendar.SwiftJson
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

/** The parts of Swift's `GoogleCalendarAPI` that read Google's error answers (Calendar and Drive alike). */
object GoogleCalendarAPI {
    /** Google's machine-readable reason in an error body: `details`, then `errors`, then `status`. */
    fun reason(body: ByteArray): String? {
        val error = runCatching { SwiftJson.decodeFromString(ErrorBody.serializer(), body.toString(Charsets.UTF_8)).error }.getOrNull()
            ?: return null
        return error.details?.firstNotNullOfOrNull { it.reason } ?: error.errors?.firstNotNullOfOrNull { it.reason } ?: error.status
    }

    fun isRateLimit(body: ByteArray): Boolean = reason(body) in setOf("rateLimitExceeded", "userRateLimitExceeded", "RATE_LIMIT_EXCEEDED")

    @Serializable
    private class ErrorBody(val error: Inner) {
        @Serializable
        class Detail(val reason: String? = null)

        @Serializable
        class Inner(val errors: List<Detail>? = null, val details: List<Detail>? = null, val status: String? = null)
    }
}
