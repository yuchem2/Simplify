package dev.yoom.simplify.core.google

import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.period.DateInterval
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The parts of Google Calendar API v3 the app reads and writes. Blocking: callers run it off the main thread.
 * Decodes with `SwiftJson`, which skips the many fields not listed in the value types.
 */
class GoogleCalendarAPI(private val http: HTTPTransport, private val session: GoogleSession) {

    fun calendarList(): List<GoogleCalendarEntry> {
        val entries = mutableListOf<GoogleCalendarEntry>()
        var pageToken: String? = null
        do {
            val query = mutableListOf("maxResults" to "250")
            pageToken?.let { query += "pageToken" to it }
            val page = get("users/me/calendarList", query, Page.serializer(GoogleCalendarEntry.serializer()))
            entries += page.items.orEmpty()
            pageToken = page.nextPageToken
        } while (pageToken != null)
        return entries
    }

    data class Events(val events: List<GoogleEvent>, val nextSyncToken: String?, val timeZone: String?)

    /**
     * Everything that changed since [syncToken], or every event when it is null. Series come back as one master
     * with its RRULE; changed or cancelled occurrences come back on their own.
     */
    fun events(calendarID: String, syncToken: String?): Events {
        val events = mutableListOf<GoogleEvent>()
        var pageToken: String? = null
        var nextSync: String? = null
        var zone: String? = null
        do {
            val query = mutableListOf("maxResults" to "2500", "showDeleted" to "true")
            syncToken?.let { query += "syncToken" to it }
            pageToken?.let { query += "pageToken" to it }
            val page = get("calendars/${escape(calendarID)}/events", query, EventPage.serializer())
            events += page.items.orEmpty()
            pageToken = page.nextPageToken
            nextSync = page.nextSyncToken ?: nextSync
            zone = page.timeZone ?: zone
        } while (pageToken != null)
        return Events(events, nextSync, zone)
    }

    /** The occurrences of one series in a window, for rules the local engine cannot expand. */
    fun instances(calendarID: String, eventID: String, range: DateInterval): List<GoogleEvent> {
        val events = mutableListOf<GoogleEvent>()
        var pageToken: String? = null
        do {
            // As `ISO8601DateFormatter`: whole seconds, `Z`.
            val query = mutableListOf(
                "timeMin" to range.start.truncatedTo(ChronoUnit.SECONDS).toString(),
                "timeMax" to range.end.truncatedTo(ChronoUnit.SECONDS).toString(),
                "maxResults" to "2500",
            )
            pageToken?.let { query += "pageToken" to it }
            val page = get("calendars/${escape(calendarID)}/events/${escape(eventID)}/instances", query, EventPage.serializer())
            events += page.items.orEmpty()
            pageToken = page.nextPageToken
        } while (pageToken != null)
        return events
    }

    // Writes

    /** One event as Google holds it now, read before changing it. */
    fun event(calendarID: String, eventID: String): GoogleEvent {
        val response = send("GET", "calendars/${escape(calendarID)}/events/${escape(eventID)}")
        return when (response.status) {
            200 -> decode(response.body, GoogleEvent.serializer())
            404, 410 -> throw CalendarSyncError.Conflict
            else -> throw writeFailure(response.status, response.body)
        }
    }

    /**
     * `events.insert`. The body carries the id the app chose, so a retry after a lost answer finds the event
     * already there (409) instead of making a second one.
     */
    fun insertEvent(calendarID: String, body: Map<String, JsonElement>) {
        val response = send("POST", "calendars/${escape(calendarID)}/events", body = body)
        if (response.status != 200 && response.status != 409) throw writeFailure(response.status, response.body)
    }

    /** `events.patch`: only the fields in [body] change; `JsonNull` clears one. */
    fun patchEvent(calendarID: String, eventID: String, body: Map<String, JsonElement>) {
        val response = send("PATCH", "calendars/${escape(calendarID)}/events/${escape(eventID)}", body = body)
        when (response.status) {
            200 -> return
            404, 410 -> throw CalendarSyncError.Conflict
            else -> throw writeFailure(response.status, response.body)
        }
    }

    /** `events.delete`; an event already gone counts as deleted. */
    fun deleteEvent(calendarID: String, eventID: String) {
        val response = send("DELETE", "calendars/${escape(calendarID)}/events/${escape(eventID)}")
        if (response.status !in setOf(200, 204, 404, 410)) throw writeFailure(response.status, response.body)
    }

    // Requests

    private fun <T> get(path: String, query: List<Pair<String, String>>, serializer: KSerializer<T>): T {
        val response = send("GET", path, query)
        return when (response.status) {
            200 -> decode(response.body, serializer)
            410 -> throw CalendarSyncError.SyncTokenExpired
            else -> throw failure(response.status, response.body)
        }
    }

    private fun <T> decode(data: ByteArray, serializer: KSerializer<T>): T =
        runCatching { SwiftJson.decodeFromString(serializer, data.toString(Charsets.UTF_8)) }.getOrElse { throw CalendarSyncError.InvalidResponse }

    /**
     * Sends one request, refreshing the token once on 401 and waiting out rate limits and server hiccups; any
     * other answer comes back for the caller to read.
     */
    private fun send(method: String, path: String, query: List<Pair<String, String>> = emptyList(), body: Map<String, JsonElement>? = null): HttpResponse {
        val url = BASE + path + if (query.isEmpty()) "" else "?" + query.joinToString("&") { (name, value) -> "$name=${percentEncode(value, "-._~")}" }
        val data = body?.let { JsonObject(it).toString().toByteArray() }
        var refreshed = false
        var refreshNow = false
        for (attempt in 0 until 4) {
            val headers = mutableMapOf("Authorization" to "Bearer " + session.accessToken(refreshNow))
            if (data != null) headers["Content-Type"] = "application/json"
            refreshNow = false
            val response = try {
                http.send(HttpRequest(method, url, headers, data))
            } catch (_: IOException) {
                throw CalendarSyncError.Offline
            }
            when {
                // Refresh once, for the very next try only.
                response.status == 401 && !refreshed -> {
                    refreshed = true
                    refreshNow = true
                }
                // Rate limits and server hiccups: wait 1, 2, 4 seconds, then give up.
                (response.status == 403 && isRateLimit(response.body)) || response.status == 429 || response.status in 500..599 -> {
                    if (attempt >= 3) throw CalendarSyncError.Http(response.status, reason(response.body))
                    Thread.sleep(1000L shl attempt) // callers wrap this in runInterruptible, so leaving stops the wait
                }
                else -> return response
            }
        }
        throw CalendarSyncError.Http(401)
    }

    @Serializable
    private class Page<Item>(val items: List<Item>? = null, val nextPageToken: String? = null)

    @Serializable
    private class EventPage(
        val items: List<GoogleEvent>? = null,
        val nextPageToken: String? = null,
        val nextSyncToken: String? = null,
        val timeZone: String? = null,
    )

    companion object {
        private const val BASE = "https://www.googleapis.com/calendar/v3/"

        /** The error for an answer the caller did not expect. */
        fun failure(status: Int, body: ByteArray): CalendarSyncError {
            val reason = reason(body)
            return when {
                status == 403 && reason in setOf("insufficientPermissions", "ACCESS_TOKEN_SCOPE_INSUFFICIENT") -> CalendarSyncError.MissingCalendarPermission
                status == 403 && reason in setOf("accessNotConfigured", "SERVICE_DISABLED") -> CalendarSyncError.ApiDisabled
                else -> CalendarSyncError.Http(status, reason)
            }
        }

        /** As [failure], plus a calendar that takes no changes and a change made elsewhere first. */
        fun writeFailure(status: Int, body: ByteArray): CalendarSyncError {
            val reason = reason(body)
            return when {
                status == 403 && reason in setOf("requiredAccessLevel", "forbiddenForNonOrganizer") -> CalendarSyncError.ReadOnly
                status == 412 -> CalendarSyncError.Conflict
                else -> failure(status, body)
            }
        }

        /** Google's machine-readable reason in an error body: `details`, then `errors`, then `status`. */
        fun reason(body: ByteArray): String? {
            val error = runCatching { SwiftJson.decodeFromString(ErrorBody.serializer(), body.toString(Charsets.UTF_8)).error }.getOrNull()
                ?: return null
            return error.details?.firstNotNullOfOrNull { it.reason } ?: error.errors?.firstNotNullOfOrNull { it.reason } ?: error.status
        }

        fun isRateLimit(body: ByteArray): Boolean = reason(body) in setOf("rateLimitExceeded", "userRateLimitExceeded", "RATE_LIMIT_EXCEEDED")

        /** A calendar or event id in a path: `CharacterSet.urlPathAllowed` without `/#?@`. */
        fun escape(id: String): String = percentEncode(id, "-._~!$&'()*+,;=:")

        @Serializable
        private class ErrorBody(val error: Inner) {
            @Serializable
            class Detail(val reason: String? = null)

            @Serializable
            class Inner(val errors: List<Detail>? = null, val details: List<Detail>? = null, val status: String? = null)
        }
    }
}

/** UTF-8 percent-encoding, as `addingPercentEncoding`: ASCII letters, digits and [allowed] stay. */
internal fun percentEncode(text: String, allowed: String): String = buildString {
    for (byte in text.toByteArray(Charsets.UTF_8)) {
        val c = (byte.toInt() and 0xff).toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in allowed) append(c) else append(String.format(Locale.ROOT, "%%%02X", c.code))
    }
}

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
