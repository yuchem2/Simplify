package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.google.GoogleCalendarAPI
import dev.yoom.simplify.core.google.GoogleCalendarEntry
import dev.yoom.simplify.core.google.GoogleEvent
import dev.yoom.simplify.core.google.GoogleSession
import dev.yoom.simplify.core.google.HTTPTransport
import dev.yoom.simplify.core.google.HttpRequest
import dev.yoom.simplify.core.google.HttpResponse
import dev.yoom.simplify.core.google.snapshot
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import kotlinx.serialization.builtins.ListSerializer
import java.net.URI
import java.time.Duration
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Answers requests from a script (status, body, response headers) and records them. */
class FakeHTTP(private val handler: (HttpRequest) -> Triple<Int, String, Map<String, String>>) : HTTPTransport {
    val requests = mutableListOf<HttpRequest>()

    @Synchronized
    override fun send(request: HttpRequest): HttpResponse {
        requests += request
        val (status, body, headers) = handler(request)
        return HttpResponse(status, body.toByteArray(), headers.mapKeys { it.key.lowercase() })
    }
}

/** A [FakeHTTP] that answers without headers. */
fun fakeHTTP(handler: (HttpRequest) -> Pair<Int, String>) = FakeHTTP { handler(it).let { (status, body) -> Triple(status, body, emptyMap()) } }

fun HttpRequest.header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

/** `GET /calendar/v3/…`, the path as sent. */
val HttpRequest.line: String get() = method + " " + URI(url).rawPath

/**
 * Stands in for Swift's `GoogleSession` over `MemoryTokenStore`: hands out [token], and [fresh] from the first
 * forced refresh on.
 */
class FakeSession(private var token: String = "t", private val fresh: String = "new") : GoogleSession {
    var refreshes = 0

    override fun accessToken(forceRefresh: Boolean): String {
        if (forceRefresh) {
            refreshes++
            token = fresh
        }
        return token
    }
}

/**
 * Port of GoogleTests.swift. Skipped, as Android signs in through Play services in the app (no OAuth, PKCE or
 * token store in core): `redirectUsesTheReversedClientID`, `pkceChallengeIsTheVerifierHash`,
 * `identityComesFromTheIDToken`, `revokedRefreshTokenAsksToSignInAgain`, `signInWithoutCalendarPermissionIsRefused`,
 * `driveSignInAsksForTheAppFolderOnTopOfTheCalendar`, `driveTokensNeedOnlyTheAppFolder`. The token cases run
 * against [FakeSession] in place of the OAuth server.
 */
class GoogleTest {
    private val cal = SimplifyCalendar(1, ZoneId.of("Asia/Seoul"))

    private fun decode(json: String) = SwiftJson.decodeFromString(GoogleEvent.serializer(), json)

    @Test fun timedSeriesWithExceptions() {
        val event = decode(
            """
            {"id":"standup","summary":"주간 스탠드업","start":{"dateTime":"2026-10-05T09:30:00+09:00","timeZone":"Asia/Seoul"},
             "end":{"dateTime":"2026-10-05T10:00:00+09:00","timeZone":"Asia/Seoul"},
             "recurrence":["EXDATE;TZID=Asia/Seoul:20261012T093000","RRULE:FREQ=WEEKLY;BYDAY=MO"]}
            """,
        ).snapshot("g:me:primary", cal, null)
        assertEquals("g:me:primary:standup", event.id)
        assertEquals(Recurrence.Frequency.WEEKLY, event.recurrence?.frequency)
        assertEquals(listOf(cal.instant(2026, 10, 12, 9, 30)), event.exceptionDates)
        assertEquals(Duration.ofSeconds(1800), Duration.between(event.start, event.end))
    }

    @Test fun allDayAndChangedOccurrence() {
        val allDay = decode("""{"id":"w","summary":"제주 워크숍","start":{"date":"2026-10-29"},"end":{"date":"2026-10-31"}}""")
            .snapshot("s", cal, "Asia/Seoul")
        assertTrue(allDay.isAllDay)
        assertEquals("2026-10-29", allDay.startDay)
        assertEquals("2026-10-31", allDay.endDay)

        val moved = decode(
            """
            {"id":"standup_20261019T003000Z","status":"confirmed","recurringEventId":"standup",
             "originalStartTime":{"dateTime":"2026-10-19T09:30:00+09:00"},
             "start":{"dateTime":"2026-10-20T10:00:00+09:00"},"end":{"dateTime":"2026-10-20T10:30:00+09:00"}}
            """,
        ).snapshot("s", cal, "Asia/Seoul")
        assertEquals("standup", moved.recurringEventID)
        assertEquals(cal.instant(2026, 10, 19, 9, 30), moved.originalStart)
        assertEquals("(제목 없음)", moved.title)
    }

    @Test fun unsupportedRuleIsMarked() {
        val event = decode(
            """
            {"id":"x","summary":"x","start":{"dateTime":"2026-10-01T09:00:00Z"},"end":{"dateTime":"2026-10-01T10:00:00Z"},
             "recurrence":["RRULE:FREQ=YEARLY;BYWEEKNO=20"]}
            """,
        ).snapshot("s", cal, null)
        assertTrue(event.recurrenceUnsupported)
        assertNull(event.recurrence)
    }

    @Test fun cancelledEventsAreMarked() {
        assertTrue(decode("""{"id":"gone","status":"cancelled"}""").snapshot("s", cal, null).isCancelled)
    }

    @Test fun calendarEntryFlags() {
        val entries = SwiftJson.decodeFromString(
            ListSerializer(GoogleCalendarEntry.serializer()),
            """
            [{"id":"ko.south_korea#holiday@group.v.calendar.google.com","summary":"대한민국의 휴일","accessRole":"reader"},
             {"id":"me@example.com","summary":"me@example.com","summaryOverride":"업무","accessRole":"owner"}]
            """,
        )
        assertTrue(entries[0].isHoliday && entries[0].isReadOnly)
        assertFalse(entries[1].isHoliday || entries[1].isReadOnly)
        assertEquals("업무", entries[1].displayName)
    }

    // Requests

    /** A 401 refreshes the token once and retries with the new one. */
    @Test fun expiredAccessTokenIsRefreshed() {
        val session = FakeSession("old")
        val http = fakeHTTP { request ->
            if (request.header("Authorization") == "Bearer new") {
                200 to """{"items":[{"id":"primary@example.com","summary":"내 캘린더","accessRole":"owner","backgroundColor":"#4986e7"}]}"""
            } else {
                401 to "{}"
            }
        }
        assertEquals(listOf("내 캘린더"), GoogleCalendarAPI(http, session).calendarList().map { it.displayName })
        assertEquals(1, session.refreshes)
    }

    @Test fun eventPagesAndSyncToken() {
        val http = fakeHTTP { request ->
            val url = URI(request.url)
            assertTrue(url.rawPath.contains("ko.south_korea%23holiday%40group.v.calendar.google.com"))
            if (url.rawQuery.split("&").any { it.startsWith("pageToken=") }) {
                200 to """{"items":[{"id":"b","summary":"B"}],"nextSyncToken":"sync-2"}"""
            } else {
                200 to """{"items":[{"id":"a","summary":"A"}],"nextPageToken":"p2","timeZone":"Asia/Seoul"}"""
            }
        }
        val result = GoogleCalendarAPI(http, FakeSession()).events("ko.south_korea#holiday@group.v.calendar.google.com", null)
        assertEquals(listOf("a", "b"), result.events.map { it.id })
        assertEquals("sync-2", result.nextSyncToken)
        assertEquals("Asia/Seoul", result.timeZone)
    }

    @Test fun goneSyncTokenIsReported() {
        val api = GoogleCalendarAPI(fakeHTTP { 410 to "{}" }, FakeSession())
        assertEquals(CalendarSyncError.SyncTokenExpired, assertFailsWith<CalendarSyncError> { api.events("c", "old") })
    }

    /** Google's 403s mean different things: a missing scope, a disabled API, or a rate limit. */
    @Test fun forbiddenReasonsAreTold() {
        for ((body, expected) in listOf(
            """{"error":{"code":403,"errors":[{"reason":"insufficientPermissions"}],"status":"PERMISSION_DENIED","details":[{"reason":"ACCESS_TOKEN_SCOPE_INSUFFICIENT"}]}}""" to
                CalendarSyncError.MissingCalendarPermission,
            """{"error":{"code":403,"errors":[{"reason":"accessNotConfigured"}],"status":"PERMISSION_DENIED","details":[{"reason":"SERVICE_DISABLED"}]}}""" to
                CalendarSyncError.ApiDisabled,
            """{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}""" to CalendarSyncError.Http(403, "forbidden"),
        )) {
            val http = fakeHTTP { 403 to body }
            assertEquals(expected, assertFailsWith<CalendarSyncError> { GoogleCalendarAPI(http, FakeSession()).calendarList() })
            assertEquals(1, http.requests.size, "a 403 that is not a rate limit is not retried")
        }
    }

    /** After a 401 the token is refreshed once; a later 5xx retry reuses it. */
    @Test fun tokenIsRefreshedOnlyOnce() {
        var calls = 0
        val http = fakeHTTP {
            calls += 1
            when (calls) {
                1 -> 401 to "{}"
                2 -> 503 to "{}"
                else -> 200 to """{"items":[]}"""
            }
        }
        val session = FakeSession("old")
        GoogleCalendarAPI(http, session).calendarList()
        assertEquals(1, session.refreshes)
    }
}
