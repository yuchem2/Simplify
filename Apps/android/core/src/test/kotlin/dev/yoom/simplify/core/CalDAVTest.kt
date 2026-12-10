package dev.yoom.simplify.core

import dev.yoom.simplify.core.caldav.CalDAVClient
import dev.yoom.simplify.core.caldav.CalDAVCredentials
import dev.yoom.simplify.core.caldav.CalDAVProvider
import dev.yoom.simplify.core.caldav.DAVResponse
import dev.yoom.simplify.core.calendar.CalendarAccount
import dev.yoom.simplify.core.calendar.CalendarCache
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.CalendarSyncEngine
import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.nearest
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.google.HttpRequest
import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.net.URI
import java.time.ZoneId
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A tiny stand-in for iCloud's CalDAV server: one home with a calendar and a reminders list. */
class FakeCalDAV {
    /** Href → ICS of the resources the "work" calendar holds now. */
    val resources = mutableMapOf<String, String>()
    /** Sync token → (changed hrefs, deleted hrefs, next token). Unknown tokens are rejected. */
    val deltas = mutableMapOf<String, Triple<List<String>, List<String>, String>>()
    var currentToken = "t1"
    var password = "abcd-efgh-ijkl-mnop"
    /** What a multiget with `<c:expand>` answers: the written-out occurrences, or null to refuse (403). */
    var expanded: String? = null

    val http = fakeHTTP { answer(it) }

    private fun answer(request: HttpRequest): Pair<Int, String> {
        val login = Base64.getEncoder().encodeToString("me@icloud.com:$password".toByteArray())
        if (request.header("Authorization") != "Basic $login") return 401 to ""
        val body = request.body?.toString(Charsets.UTF_8).orEmpty()
        val url = request.url
        if (url == "https://caldav.icloud.com/") {
            return 207 to multistatus("<d:response><d:href>/</d:href>${ok("<d:current-user-principal><d:href>/123/principal/</d:href></d:current-user-principal>")}</d:response>")
        }
        if (url == "https://caldav.icloud.com/123/principal/") {
            return 207 to multistatus("<d:response><d:href>/123/principal/</d:href>${ok("<c:calendar-home-set><d:href>$HOME</d:href></c:calendar-home-set>")}</d:response>")
        }
        if (url == HOME) {
            return 207 to multistatus(
                """
                <d:response><d:href>/123/calendars/</d:href>${ok("<d:resourcetype><d:collection/></d:resourcetype>")}</d:response>
                <d:response><d:href>/123/calendars/inbox/</d:href>${ok("<d:resourcetype><d:collection/><c:schedule-inbox/></d:resourcetype>")}</d:response>
                <d:response><d:href>/123/calendars/work/</d:href>${ok("""
                    <d:resourcetype><d:collection/><c:calendar/></d:resourcetype><d:displayname>업무</d:displayname>
                    <a:calendar-color>#FF2968FF</a:calendar-color><a:calendar-order>2</a:calendar-order>
                    <c:supported-calendar-component-set><c:comp name="VEVENT"/></c:supported-calendar-component-set>
                    <d:current-user-privilege-set><d:privilege><d:read/></d:privilege><d:privilege><d:write/></d:privilege></d:current-user-privilege-set>
                    """)}</d:response>
                <d:response><d:href>/123/calendars/shared/</d:href>${ok("""
                    <d:resourcetype><d:collection/><c:calendar/></d:resourcetype><d:displayname>가족</d:displayname>
                    <a:calendar-color>#1BADF8</a:calendar-color><a:calendar-order>1</a:calendar-order>
                    <d:current-user-privilege-set><d:privilege><d:read/></d:privilege></d:current-user-privilege-set>
                    """)}</d:response>
                <d:response><d:href>/123/calendars/tasks/</d:href>${ok("""
                    <d:resourcetype><d:collection/><c:calendar/></d:resourcetype><d:displayname>미리알림</d:displayname>
                    <c:supported-calendar-component-set><c:comp name="VTODO"/></c:supported-calendar-component-set>
                    """)}</d:response>
                """,
            )
        }
        if (url.endsWith("/shared/")) return 207 to multistatus("<d:sync-token>s1</d:sync-token>")
        if (!url.endsWith(WORK)) return 404 to ""
        if (body.contains("sync-collection")) {
            val token = body.split("<d:sync-token>")[1].split("</d:sync-token>")[0]
            val delta = when {
                token.isEmpty() -> Triple(resources.keys.sorted(), emptyList(), currentToken)
                else -> deltas[token] ?: return 403 to """<d:error xmlns:d="DAV:"><d:valid-sync-token/></d:error>"""
            }
            val rows = delta.first.map { "<d:response><d:href>$it</d:href>${ok("<d:getetag>\"1\"</d:getetag>")}</d:response>" } +
                delta.second.map { "<d:response><d:href>$it</d:href><d:status>HTTP/1.1 404 Not Found</d:status></d:response>" }
            return 207 to multistatus(rows.joinToString("") + "<d:sync-token>${delta.third}</d:sync-token>")
        }
        if (body.contains("calendar-multiget") && body.contains("<c:expand")) {
            val expanded = expanded ?: return 403 to ""
            val href = body.split("<d:href>")[1].split("</d:href>")[0]
            return 207 to multistatus("<d:response><d:href>$href</d:href>${ok("<c:calendar-data><![CDATA[$expanded]]></c:calendar-data>")}</d:response>")
        }
        if (body.contains("calendar-multiget")) {
            val hrefs = body.split("<d:href>").drop(1).map { it.split("</d:href>")[0] }
            val rows = hrefs.mapNotNull { href ->
                resources[href]?.let { "<d:response><d:href>$href</d:href>${ok("<c:calendar-data><![CDATA[$it]]></c:calendar-data>")}</d:response>" }
            }
            return 207 to multistatus(rows.joinToString(""))
        }
        return 400 to ""
    }

    companion object {
        const val HOME = "https://p01-caldav.icloud.com/123/calendars/"
        const val WORK = "/123/calendars/work/"

        fun ok(props: String) = "<d:propstat><d:prop>$props</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>"

        fun multistatus(inner: String) =
            """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav" xmlns:a="http://apple.com/ns/ical/">""" +
                inner + "</d:multistatus>"

        fun event(uid: String, title: String, day: String) =
            "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:$uid\r\nDTSTART;VALUE=DATE:$day\r\nSUMMARY:$title\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
    }
}

/** Port of CalDAVTests.swift, with the cache in memory. */
class CalDAVTest {
    private val cal = SimplifyCalendar(1, ZoneId.of("Asia/Seoul"))
    private val account = "icloud:/123/principal/"
    private val credentials = CalDAVCredentials("me@icloud.com", "abcd-efgh-ijkl-mnop")
    private val october = DateInterval(cal.instant(2026, 10, 1), cal.instant(2026, 11, 1))

    private fun provider(server: FakeCalDAV) = CalDAVProvider(CalDAVClient(server.http, credentials), URI(FakeCalDAV.HOME))

    @Test fun discoversHomeAndEventCalendars() {
        val server = FakeCalDAV()
        val client = CalDAVClient(server.http, credentials)
        val (principal, home) = client.discover()
        assertEquals("/123/principal/", principal)
        assertEquals(FakeCalDAV.HOME, home.toString())

        val calendars = runSuspend { CalDAVProvider(client, home).calendars() }
        // The inbox and the VTODO-only reminders list are left out; calendar-order sorts the rest.
        assertEquals(listOf("가족", "업무"), calendars.map { it.name })
        assertEquals(listOf(true, false), calendars.map { it.isReadOnly })
        assertEquals(listOf(Palette.BLUE, Palette.PINK), calendars.map { Palette.nearest(it.colorHex) })
        assertEquals("https://p01-caldav.icloud.com/123/calendars/work/", calendars[1].id)
    }

    @Test fun wrongPasswordNeedsReauth() {
        val client = CalDAVClient(FakeCalDAV().http, CalDAVCredentials("me@icloud.com", "wrong"))
        assertEquals(CalendarSyncError.NeedsReauth, assertFailsWith<CalendarSyncError> { client.discover() })
    }

    @Test fun fullThenIncrementalSync() {
        val server = FakeCalDAV()
        server.resources["/123/calendars/work/a.ics"] = FakeCalDAV.event("a", "디자인 리뷰", "20261020")
        server.resources["/123/calendars/work/b%20c.ics"] = FakeCalDAV.event("b", "치과", "20261022")
        val store = MemoryCalendarCache()
        val engine = CalendarSyncEngine(store)
        val provider = provider(server)
        engine.upsertAccount(account, CalendarProviderKind.ICLOUD, "me@icloud.com")

        runSuspend { engine.sync(account, provider, cal) }
        assertEquals(listOf("디자인 리뷰", "치과"), CalendarCache.occurrences(october, store, cal).map { it.title })
        assertEquals(listOf("/123/calendars/work/a.ics", "/123/calendars/work/b c.ics"), store.allEvents().mapNotNull { it.resourceHref }.sorted())

        // a.ics changed, b c.ics was deleted.
        server.resources["/123/calendars/work/a.ics"] = FakeCalDAV.event("a", "디자인 리뷰(변경)", "20261021")
        server.deltas["t1"] = Triple(listOf("/123/calendars/work/a.ics"), listOf("/123/calendars/work/b%20c.ics"), "t2")
        runSuspend { engine.sync(account, provider, cal) }
        assertEquals(listOf("디자인 리뷰(변경)"), CalendarCache.occurrences(october, store, cal).map { it.title })
        assertEquals("t2", store.sources().first { it.name == "업무" }.syncToken)
    }

    @Test fun rejectedTokenStartsOver() {
        val server = FakeCalDAV()
        server.resources["/123/calendars/work/a.ics"] = FakeCalDAV.event("a", "새 일정", "20261020")
        server.currentToken = "fresh"
        val store = MemoryCalendarCache()
        val engine = CalendarSyncEngine(store)
        val provider = provider(server)
        engine.upsertAccount(account, CalendarProviderKind.ICLOUD, "me@icloud.com")
        runSuspend { engine.sync(account, provider, cal) }

        val work = store.sources().first { it.name == "업무" }
        store.putSource(work.copy(syncToken = "stale"))
        store.putEvent(EventSnapshot(work.id + ":old", work.id, "old", "오래된 일정", false))

        runSuspend { engine.sync(account, provider, cal) }
        assertEquals(listOf("새 일정"), store.allEvents().map { it.title })
        assertEquals("fresh", store.sources().first { it.name == "업무" }.syncToken)
    }

    @Test fun revokedPasswordMarksTheAccount() {
        val server = FakeCalDAV()
        val store = MemoryCalendarCache()
        val engine = CalendarSyncEngine(store)
        engine.upsertAccount(account, CalendarProviderKind.ICLOUD, "me@icloud.com")
        server.password = "revoked"
        assertEquals(CalendarSyncError.NeedsReauth, assertFailsWith<CalendarSyncError> { runSuspend { engine.sync(account, provider(server), cal) } })
        assertEquals(CalendarAccount.Status.NEEDS_REAUTH, store.accounts().first().status)
    }

    private val rdateSeries = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:club\r\nDTSTART:20261005T100000Z\r\nDTEND:20261005T110000Z\r\n" +
        "RRULE:FREQ=MONTHLY;COUNT=2\r\nRDATE:20261020T100000Z\r\nSUMMARY:독서 모임\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"

    private fun syncSeries(expanded: String?): List<EventOccurrence> {
        val server = FakeCalDAV()
        server.resources["/123/calendars/work/club.ics"] = rdateSeries
        server.expanded = expanded
        val store = MemoryCalendarCache()
        val engine = CalendarSyncEngine(store)
        engine.upsertAccount(account, CalendarProviderKind.ICLOUD, "me@icloud.com")
        runSuspend { engine.sync(account, provider(server), cal) }
        return CalendarCache.occurrences(october, store, cal)
    }

    @Test fun unsupportedSeriesIsExpandedByTheServer() {
        val expanded = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:club\r\nRECURRENCE-ID:20261005T100000Z\r\nDTSTART:20261005T100000Z\r\n" +
            "DTEND:20261005T110000Z\r\nSUMMARY:독서 모임\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:club\r\nRECURRENCE-ID:20261020T100000Z\r\n" +
            "DTSTART:20261020T100000Z\r\nDTEND:20261020T110000Z\r\nSUMMARY:독서 모임\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
        assertEquals(listOf(5, 20), syncSeries(expanded).map { cal.date(it.start).dayOfMonth })
    }

    @Test fun refusedExpansionShowsTheFirstOccurrence() {
        assertEquals(listOf(5), syncSeries(null).map { cal.date(it.start).dayOfMonth })
    }

    private fun multistatus(inner: String) =
        """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav" xmlns:a="http://apple.com/ns/ical/">""" +
            inner + "</d:multistatus>"

    @Test fun multistatusParsing() {
        val body = multistatus(
            """
            <d:response><d:href>/x/</d:href><d:status>HTTP/1.1 507 Insufficient Storage</d:status></d:response>
            <d:response><d:href>/x/a.ics</d:href>
              <d:propstat><d:prop><d:getetag>"1"</d:getetag></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              <d:propstat><d:prop><d:displayname/></d:prop><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat>
            </d:response>
            <d:sync-token>http://example.com/sync/9</d:sync-token>
            """,
        )
        val (responses, token) = DAVResponse.multistatus(body.toByteArray())
        assertEquals(listOf("/x/", "/x/a.ics"), responses.map { it.href })
        assertEquals(507, responses[0].status)
        assertEquals(listOf("getetag"), responses[1].properties.map { it.name })
        assertEquals("http://example.com/sync/9", token)
        assertTrue(CalDAVClient.isSameResource("/x/", URI("https://h/x/")))
        assertEquals("/x/a b.ics", CalDAVClient.normalize("https://h/x/a%20b.ics"))
    }
}
