package dev.yoom.simplify.core

import dev.yoom.simplify.core.caldav.CalDAVClient
import dev.yoom.simplify.core.caldav.CalDAVCredentials
import dev.yoom.simplify.core.caldav.ICSResource
import dev.yoom.simplify.core.caldav.createEvent
import dev.yoom.simplify.core.caldav.deleteEvent
import dev.yoom.simplify.core.caldav.updateEvent
import dev.yoom.simplify.core.caldav.ICalendar
import dev.yoom.simplify.core.caldav.ICalendarWriter
import dev.yoom.simplify.core.calendar.EditScope
import dev.yoom.simplify.core.calendar.EventDraft
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.RemoteCalendar
import dev.yoom.simplify.core.calendar.RepeatPreset
import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.google.GoogleCalendarAPI
import dev.yoom.simplify.core.google.GoogleEvent
import dev.yoom.simplify.core.google.HttpRequest
import dev.yoom.simplify.core.google.createEvent
import dev.yoom.simplify.core.google.deleteEvent
import dev.yoom.simplify.core.google.instanceID
import dev.yoom.simplify.core.google.snapshot
import dev.yoom.simplify.core.google.updateEvent
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A CalDAV server that only stores resources, with ETags that go up on every write. */
class FakeDAVStore {
    /** Path → (ICS, ETag). */
    val files = mutableMapOf<String, Pair<String, Int>>()
    /** Someone else writes the resource right after it was read. */
    var changedElsewhere = false
    /** A server that sends no ETags. */
    var sendsETags = true

    val http = FakeHTTP { answer(it) }

    private fun answer(request: HttpRequest): Triple<Int, String, Map<String, String>> {
        val none = emptyMap<String, String>()
        val path = URI(request.url).path
        val current = files[path]
        val ifMatch = request.header("If-Match")
        if (ifMatch != null && ifMatch != current?.let { "\"${it.second}\"" }) return Triple(412, "", none)
        return when (request.method) {
            "GET" -> {
                if (current == null) return Triple(404, "", none)
                if (changedElsewhere) files[path] = current.copy(second = current.second + 1)
                Triple(200, current.first, if (sendsETags) mapOf("ETag" to "\"${current.second}\"") else none)
            }
            "PUT" -> {
                if (request.header("If-None-Match") == "*" && current != null) return Triple(412, "", none)
                files[path] = request.body!!.toString(Charsets.UTF_8) to (current?.second ?: 0) + 1
                Triple(if (current == null) 201 else 204, "", none)
            }
            "DELETE" -> {
                if (current == null) return Triple(404, "", none)
                files.remove(path)
                Triple(204, "", none)
            }
            else -> Triple(400, "", none)
        }
    }

    companion object {
        const val COLLECTION = "https://p01-caldav.icloud.com/123/calendars/work/"
        const val PATH = "/123/calendars/work/S1.ics"
    }
}

/** The person's calendar in these tests. */
val seoul = SimplifyCalendar(1, ZoneId.of("Asia/Seoul"))

/** A moment in 2026 on Seoul's wall clock. */
fun kst(month: Int, day: Int, hour: Int = 0, minute: Int = 0): Instant = seoul.instant(2026, month, day, hour, minute)

/** The CalDAV resource the Swift write tests start from (`FakeDAVStore.series`). */
val seriesICS = """
    BEGIN:VCALENDAR
    VERSION:2.0
    PRODID:-//Apple Inc.//macOS 26//EN
    BEGIN:VTIMEZONE
    TZID:Asia/Seoul
    BEGIN:STANDARD
    DTSTART:19700101T000000
    TZOFFSETFROM:+0900
    TZOFFSETTO:+0900
    END:STANDARD
    END:VTIMEZONE
    BEGIN:VEVENT
    UID:S1
    DTSTART;TZID=Asia/Seoul:20261001T090000
    DTEND;TZID=Asia/Seoul:20261001T100000
    SUMMARY:주간 회의
    RRULE:FREQ=WEEKLY;COUNT=10
    EXDATE;TZID=Asia/Seoul:20261015T090000
    ATTENDEE;CN=Kim:mailto:kim@example.com
    X-APPLE-TRAVEL-ADVISORY-BEHAVIOR:AUTOMATIC
    SEQUENCE:2
    BEGIN:VALARM
    ACTION:DISPLAY
    TRIGGER:-PT10M
    END:VALARM
    END:VEVENT
    BEGIN:VEVENT
    UID:S1
    RECURRENCE-ID;TZID=Asia/Seoul:20261008T090000
    DTSTART;TZID=Asia/Seoul:20261008T110000
    DTEND;TZID=Asia/Seoul:20261008T120000
    SUMMARY:주간 회의 (늦게)
    END:VEVENT
    BEGIN:VEVENT
    UID:S1
    RECURRENCE-ID;TZID=Asia/Seoul:20261112T090000
    DTSTART;TZID=Asia/Seoul:20261112T090000
    DTEND;TZID=Asia/Seoul:20261112T100000
    SUMMARY:주간 회의 (외부)
    END:VEVENT
    END:VCALENDAR
""".trimIndent().replace("\n", "\r\n")

/**
 * Port of EventWriteTests.swift: `EventDraftTests` and `ICalendarWriterTests`. Skipped here:
 * `notesAreCached` (no `EventRecord`: the cache keeps [EventSnapshot]s as they are) and `remindersAreReadOnly`
 * (EventKit reminders provider). `GoogleWriteTests` and `CalDAVWriteTests` follow as [GoogleWriteTest] and
 * [CalDAVWriteTest], calling the blocking writes the providers hand on to.
 */
class EventWriteTest {
    private val master = EventSnapshot("s:S1", "s", "S1", "주간 회의", false).apply {
        start = kst(10, 1, 9)
        end = kst(10, 1, 10)
        timeZone = "Asia/Seoul"
        recurrence = Recurrence.parse("RRULE:FREQ=WEEKLY;INTERVAL=2;BYDAY=TH", seoul)
        notes = "안건 정리"
    }

    // EventDraftTests

    @Test fun editingATimedOccurrence() {
        val draft = EventDraft.editing(master, kst(11, 12, 9), seoul)
        assertEquals("주간 회의", draft.title)
        assertEquals(kst(11, 12, 9), draft.start)
        assertEquals(kst(11, 12, 10), draft.end)
        assertEquals("Asia/Seoul", draft.timeZone)
        assertEquals("안건 정리", draft.notes)
        // Every other Thursday shows as weekly, and is kept unless another preset is picked.
        assertEquals(RepeatPreset.WEEKLY, draft.repeatRule)
        assertFalse(draft.changesRule(master, seoul))
        val daily = draft.copy(repeatRule = RepeatPreset.DAILY)
        assertTrue(daily.changesRule(master, seoul))
        assertEquals(kst(11, 12, 9), draft.occurrenceStart)
    }

    @Test fun editingAnAllDayOccurrence() {
        val event = EventSnapshot("s:A", "s", "A", "(제목 없음)", true).apply {
            startDay = "2026-11-02"
            endDay = "2026-11-05"
        }
        val draft = EventDraft.editing(event, kst(11, 9, 0), seoul)
        assertEquals("", draft.title)
        assertEquals(kst(11, 9), draft.start)
        assertEquals(kst(11, 12), draft.end)
        assertNull(draft.timeZone)
        assertEquals(RepeatPreset.NONE, draft.repeatRule)
    }

    @Test fun aChangedOccurrenceHasNoRuleOfItsOwn() {
        val event = master.copy(recurringEventID = "S1", originalStart = kst(10, 15, 9))
        val draft = EventDraft.editing(event, kst(10, 15, 9), seoul)
        assertEquals(RepeatPreset.NONE, draft.repeatRule)
        assertFalse(draft.changesRule(event, seoul))
    }

    /** Changing every occurrence moves the series' first day by as many days as the occurrence moved. */
    @Test fun seriesMoveByTheDaysTheOccurrenceMoved() {
        val draft = EventDraft.editing(master, kst(11, 12, 9), seoul).apply {
            start = kst(11, 13, 10, 30)
            end = kst(11, 13, 12)
        }
        val span = draft.seriesSpan(LocalDate.of(2026, 10, 1), seoul)
        assertEquals(kst(10, 2, 10, 30), span.first)
        assertEquals(kst(10, 2, 12), span.second)

        val allDay = draft.copy(isAllDay = true, start = kst(11, 14), end = kst(11, 16))
        val days = allDay.seriesSpan(LocalDate.of(2026, 10, 1), seoul)
        assertEquals(kst(10, 3), days.first)
        assertEquals(kst(10, 5), days.second)
    }

    // ICalendarWriterTests

    @Test fun longTextIsFoldedAndEscapedAndReadsBack() {
        val title = "가나다, 라;마\\바\n".repeat(8)
        val draft = EventDraft(title, false, kst(11, 5, 9), kst(11, 5, 10), notes = "첫 줄\n둘째 줄")
        val resource = ICSResource(ICSResource.newCalendar(), seoul, null)
        val event = ICalendar.Component("VEVENT", mutableListOf(ICalendar.Property("UID", emptyMap(), "U1")))
        resource.apply(draft, draft.start, draft.end, event)
        resource.calendar.children += event
        resource.defineZone(draft)
        val text = resource.text

        assertTrue(text.split("\r\n").all { it.toByteArray().size <= 75 })
        assertTrue(text.contains("DTSTART;TZID=Asia/Seoul:20261105T090000"))
        assertTrue(text.contains("BEGIN:VTIMEZONE\r\nTZID:Asia/Seoul"))
        val read = ICalendar.events(text, "s", "/x.ics", seoul)
        assertEquals(1, read.size)
        assertEquals(title, read[0].title)
        assertEquals("첫 줄\n둘째 줄", read[0].notes)
        assertEquals(kst(11, 5, 9), read[0].start)
        assertEquals(kst(11, 5, 10), read[0].end)
        assertEquals("Asia/Seoul", read[0].timeZone)
    }

    @Test fun allDayAndUTCTimes() {
        assertEquals(
            "DTSTART;VALUE=DATE:20261105",
            ICalendarWriter.line(ICalendarWriter.time("DTSTART", kst(11, 5), true, "Asia/Seoul", seoul)),
        )
        assertEquals(
            "DTSTART:20261105T000000Z",
            ICalendarWriter.line(ICalendarWriter.time("DTSTART", kst(11, 5, 9), false, "UTC", seoul)),
        )
    }

    @Test fun daylightZonesGetYearlyRules() {
        val zone = ICalendarWriter.timeZone("America/New_York", kst(6, 1))!!
        val text = ICalendarWriter.text(listOf(zone))
        // Rules from this year, starting on the day they pick in 1970.
        assertTrue(text.contains("BEGIN:DAYLIGHT\r\nDTSTART:19700308T020000\r\nTZOFFSETFROM:-0500\r\nTZOFFSETTO:-0400\r\nRRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=2SU"), text)
        assertTrue(text.contains("BEGIN:STANDARD\r\nDTSTART:19701101T020000\r\nTZOFFSETFROM:-0400\r\nTZOFFSETTO:-0500\r\nRRULE:FREQ=YEARLY;BYMONTH=11;BYDAY=1SU"), text)
        val london = ICalendarWriter.text(listOf(ICalendarWriter.timeZone("Europe/London", kst(6, 1))!!))
        assertTrue(london.contains("DTSTART:19700329T010000\r\nTZOFFSETFROM:+0000\r\nTZOFFSETTO:+0100\r\nRRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU"), london)
        val fixed = ICalendarWriter.text(listOf(ICalendarWriter.timeZone("Asia/Seoul")!!))
        assertTrue(fixed.contains("DTSTART:19700101T000000\r\nTZOFFSETFROM:+0900\r\nTZOFFSETTO:+0900"), fixed)
    }

    @Test fun untouchedLinesAreWrittenBackAsTheyCame() {
        val parsed = ICalendar.parse(seriesICS)
        assertEquals(seriesICS + "\r\n", ICalendarWriter.text(parsed))
    }
}

class GoogleWriteTest {
    companion object {
        val reference = RemoteCalendar.Reference("s", "c", "Asia/Seoul")

        const val MASTER = """{"id":"s1","summary":"주간 회의","start":{"dateTime":"2026-10-01T09:00:00+09:00","timeZone":"Asia/Seoul"},""" +
            """"end":{"dateTime":"2026-10-01T10:00:00+09:00","timeZone":"Asia/Seoul"},"recurrence":["RRULE:FREQ=WEEKLY;COUNT=10"]}"""

        fun api(handler: (HttpRequest) -> Pair<Int, String>): Pair<GoogleCalendarAPI, FakeHTTP> {
            val http = fakeHTTP(handler)
            return GoogleCalendarAPI(http, FakeSession()) to http
        }

        /** Answers [master] on GET and succeeds at everything else. */
        fun server(master: String = MASTER) = api { request -> if (request.method == "GET") 200 to master else (if (request.method == "DELETE") 204 else 200) to "{}" }

        fun series(master: String = MASTER) = SwiftJson.decodeFromString(GoogleEvent.serializer(), master).snapshot("s", seoul, null)

        fun body(request: HttpRequest): JsonObject = request.body?.let { SwiftJson.parseToJsonElement(it.toString(Charsets.UTF_8)).jsonObject } ?: JsonObject(emptyMap())

        fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun JsonObject.strings(key: String): List<String>? = (this[key] as? JsonArray)?.map { it.jsonPrimitive.content }
        fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

        fun recurrenceOnly(vararg lines: String) = JsonObject(mapOf("recurrence" to JsonArray(lines.map(::JsonPrimitive))))
    }

    @Test fun createSendsTheChosenIDAndRule() {
        val (api, http) = server()
        val draft = EventDraft("점심", false, kst(11, 5, 12), kst(11, 5, 13), location = "을지로", repeatRule = RepeatPreset.WEEKLY)
        api.createEvent(draft, "abc123", reference, seoul)
        assertEquals(listOf("POST /calendar/v3/calendars/c/events"), http.requests.map { it.line })
        val sent = body(http.requests[0])
        assertEquals("abc123", sent.string("id"))
        assertEquals("점심", sent.string("summary"))
        assertEquals("을지로", sent.string("location"))
        assertNull(sent["description"])
        assertEquals(listOf("RRULE:FREQ=WEEKLY"), sent.strings("recurrence"))
        assertEquals(JsonObject(mapOf("dateTime" to JsonPrimitive("2026-11-05T12:00:00+09:00"), "timeZone" to JsonPrimitive("Asia/Seoul"))), sent["start"])
    }

    /** A retry after an answer that never came back finds the event made (409). */
    @Test fun createdTwiceIsCreatedOnce() {
        val (api, http) = api { 409 to """{"error":{"errors":[{"reason":"duplicate"}]}}""" }
        api.createEvent(EventDraft("점심", true, kst(11, 5), kst(11, 6)), "abc123", reference, seoul)
        assertEquals(1, http.requests.size, "a 409 is not retried")
    }

    @Test fun oneOccurrenceIsPatchedByItsInstanceID() {
        val (api, http) = server()
        val series = series()
        val draft = EventDraft.editing(series, kst(11, 5, 9), seoul)
        draft.start = kst(11, 5, 14)
        draft.end = kst(11, 5, 15)
        api.updateEvent(series, draft, EditScope.ThisOccurrence(kst(11, 5, 9)), reference, seoul)
        assertEquals(listOf("PATCH /calendar/v3/calendars/c/events/s1_20261105T000000Z"), http.requests.map { it.line })
        val sent = body(http.requests[0])
        assertNull(sent["recurrence"])
        assertEquals(JsonNull, sent.obj("start")?.get("date"))

        api.deleteEvent(series, EditScope.ThisOccurrence(kst(11, 5, 9)), reference, seoul)
        assertEquals("DELETE /calendar/v3/calendars/c/events/s1_20261105T000000Z", http.requests[1].line)

        val allDay = series.copy(isAllDay = true, startDay = "2026-10-01")
        assertEquals("s1_20261105", GoogleCalendarAPI.instanceID(allDay, kst(11, 5), seoul))
    }

    @Test fun everyOccurrenceMovesTheSeries() {
        val (api, http) = server()
        val series = series()
        val draft = EventDraft.editing(series, kst(11, 5, 9), seoul)
        draft.start = kst(11, 6, 10)
        draft.end = kst(11, 6, 11)
        api.updateEvent(series, draft, EditScope.AllOccurrences, reference, seoul)
        assertEquals(listOf("GET /calendar/v3/calendars/c/events/s1", "PATCH /calendar/v3/calendars/c/events/s1"), http.requests.map { it.line })
        val sent = body(http.requests[1])
        assertEquals("2026-10-02T10:00:00+09:00", sent.obj("start")?.string("dateTime"))
        assertEquals("2026-10-02T11:00:00+09:00", sent.obj("end")?.string("dateTime"))
        assertNull(sent["recurrence"], "the rule stays as it was")

        draft.repeatRule = RepeatPreset.NONE
        api.updateEvent(series, draft, EditScope.AllOccurrences, reference, seoul)
        assertEquals(emptyList(), body(http.requests[3]).strings("recurrence"))
    }

    @Test fun thisAndFollowingSplitsTheSeries() {
        val (api, http) = server()
        val series = series()
        val draft = EventDraft.editing(series, kst(11, 5, 9), seoul)
        draft.title = "새 주간 회의"
        api.updateEvent(series, draft, EditScope.ThisAndFollowing(kst(11, 5, 9)), reference, seoul)
        assertEquals(
            listOf("GET /calendar/v3/calendars/c/events/s1", "POST /calendar/v3/calendars/c/events", "PATCH /calendar/v3/calendars/c/events/s1"),
            http.requests.map { it.line },
        )
        val new = body(http.requests[1])
        assertEquals("새 주간 회의", new.string("summary"))
        // Five of the ten occurrences came before 11/5.
        assertEquals(listOf("RRULE:FREQ=WEEKLY;COUNT=5"), new.strings("recurrence"))
        assertEquals("2026-11-05T09:00:00+09:00", new.obj("start")?.string("dateTime"))
        assertEquals(recurrenceOnly("RRULE:FREQ=WEEKLY;UNTIL=20261104T235959Z"), body(http.requests[2]))

        // Sent again (the patch never got its answer): the new part keeps its id, so Google answers 409 rather
        // than making a second one.
        api.updateEvent(series, draft, EditScope.ThisAndFollowing(kst(11, 5, 9)), reference, seoul)
        assertEquals(new.string("id"), body(http.requests[4]).string("id"))

        api.deleteEvent(series, EditScope.ThisAndFollowing(kst(11, 5, 9)), reference, seoul)
        assertEquals(recurrenceOnly("RRULE:FREQ=WEEKLY;UNTIL=20261104T235959Z"), body(http.requests[7]))

        // From the first occurrence on is the whole series.
        api.deleteEvent(series, EditScope.ThisAndFollowing(kst(10, 1, 9)), reference, seoul)
        assertEquals("DELETE /calendar/v3/calendars/c/events/s1", http.requests.last().line)
    }

    @Test fun singleEventsTurnAllDay() {
        val (api, http) = server()
        val event = EventSnapshot("s:e1", "s", "e1", "출장", false, location = "부산", start = kst(11, 5, 9), end = kst(11, 5, 18))
        val draft = EventDraft.editing(event, kst(11, 5, 9), seoul)
        draft.isAllDay = true
        draft.start = kst(11, 5)
        draft.end = kst(11, 7)
        draft.location = null
        api.updateEvent(event, draft, EditScope.AllOccurrences, reference, seoul)
        assertEquals(listOf("PATCH /calendar/v3/calendars/c/events/e1"), http.requests.map { it.line })
        val sent = body(http.requests[0])
        assertEquals("2026-11-05", sent.obj("start")?.string("date"))
        assertEquals(JsonNull, sent.obj("start")?.get("dateTime"))
        assertEquals("2026-11-07", sent.obj("end")?.string("date"))
        assertEquals(JsonNull, sent["location"])
    }

    @Test fun writeErrors() {
        val event = EventSnapshot("s:e1", "s", "e1", "x", true)
        val draft = EventDraft("x", true, kst(11, 5), kst(11, 6))
        val (gone, _) = api { 404 to "" }
        assertEquals(CalendarSyncError.Conflict, assertFailsWith<CalendarSyncError> { gone.updateEvent(event, draft, EditScope.AllOccurrences, reference, seoul) })
        gone.deleteEvent(event, EditScope.AllOccurrences, reference, seoul)

        val (refused, _) = api { 403 to """{"error":{"errors":[{"reason":"requiredAccessLevel"}]}}""" }
        assertEquals(CalendarSyncError.ReadOnly, assertFailsWith<CalendarSyncError> { refused.deleteEvent(event, EditScope.AllOccurrences, reference, seoul) })
    }

    /** Writes refresh an expired token once, as reads do. */
    @Test fun writesRefreshTheTokenOnce() {
        var calls = 0
        val http = fakeHTTP {
            calls += 1
            (if (calls == 1) 401 else 204) to ""
        }
        val session = FakeSession("t", "t2")
        GoogleCalendarAPI(http, session).deleteEvent(EventSnapshot("s:e1", "s", "e1", "x", true), EditScope.AllOccurrences, reference, seoul)
        // Swift counts the token request too (3); here the session refreshes without one.
        assertEquals(2, http.requests.size)
        assertEquals(1, session.refreshes)
        assertEquals("Bearer t2", http.requests.last().header("Authorization"))
    }

    /** Refusals that mean "read-only" or "conflict" are about writes; a sync keeps reading them as before. */
    @Test fun readsKeepTheirErrors() {
        val (api, _) = api { 403 to """{"error":{"errors":[{"reason":"requiredAccessLevel"}]}}""" }
        assertEquals(CalendarSyncError.Http(403, "requiredAccessLevel"), assertFailsWith<CalendarSyncError> { api.calendarList() })
    }
}

class CalDAVWriteTest {
    companion object {
        val reference = RemoteCalendar.Reference("s", FakeDAVStore.COLLECTION, null)

        fun setup(): Pair<CalDAVClient, FakeDAVStore> {
            val store = FakeDAVStore()
            store.files[FakeDAVStore.PATH] = seriesICS to 1
            return CalDAVClient(store.http, CalDAVCredentials("me@icloud.com", "pw")) to store
        }

        fun events(store: FakeDAVStore, path: String = FakeDAVStore.PATH): List<EventSnapshot> =
            ICalendar.events(store.files[path]?.first ?: "", "s", path, seoul)

        fun master(store: FakeDAVStore): EventSnapshot = events(store).first { it.recurringEventID == null }

        fun headers(request: HttpRequest): String = request.method + " " + (request.header("If-Match") ?: "") + (request.header("If-None-Match") ?: "")

        fun series(): EventSnapshot = ICalendar.events(seriesICS, "s", FakeDAVStore.PATH, seoul).first { it.recurringEventID == null }
    }

    @Test fun everyOccurrenceKeepsWhatTheAppDoesNotKnow() {
        val (client, store) = setup()
        val series = master(store)
        val draft = EventDraft.editing(series, kst(11, 5, 9), seoul)
        draft.start = kst(11, 5, 10)
        draft.end = kst(11, 5, 11)
        draft.title = "주간 회의 (10시)"
        client.updateEvent(series, draft, EditScope.AllOccurrences, reference, seoul)

        assertEquals(listOf("GET ", "PUT \"1\""), store.http.requests.map(::headers))
        val ics = store.files.getValue(FakeDAVStore.PATH).first
        assertTrue(ics.contains("ATTENDEE;CN=Kim:mailto:kim@example.com"))
        assertTrue(ics.contains("X-APPLE-TRAVEL-ADVISORY-BEHAVIOR:AUTOMATIC"))
        assertTrue(ics.contains("BEGIN:VALARM\r\nACTION:DISPLAY\r\nTRIGGER:-PT10M\r\nEND:VALARM"))
        assertTrue(ics.contains("SEQUENCE:3"))
        assertTrue(ics.contains("RRULE:FREQ=WEEKLY;COUNT=10"))
        // The skipped and changed occurrences move to 10:00 with the series.
        assertTrue(ics.contains("EXDATE;TZID=Asia/Seoul:20261015T100000"))
        assertTrue(ics.contains("RECURRENCE-ID;TZID=Asia/Seoul:20261008T100000"))
        assertTrue(ics.contains("RECURRENCE-ID;TZID=Asia/Seoul:20261112T100000"))

        val read = master(store)
        assertEquals("주간 회의 (10시)", read.title)
        assertEquals(kst(10, 1, 10), read.start)
        assertEquals(kst(10, 1, 11), read.end)
        // The changed occurrence keeps its own time.
        assertEquals(kst(10, 8, 11), events(store).first { it.originalStart == kst(10, 8, 10) }.start)
    }

    @Test fun oneOccurrenceGetsAChangedCopy() {
        val (client, store) = setup()
        val series = master(store)
        var draft = EventDraft.editing(series, kst(10, 22, 9), seoul)
        draft.title = "특별 회의"
        draft.start = kst(10, 22, 14)
        draft.end = kst(10, 22, 15)
        client.updateEvent(series, draft, EditScope.ThisOccurrence(kst(10, 22, 9)), reference, seoul)

        val ics = store.files.getValue(FakeDAVStore.PATH).first
        assertTrue(ics.contains("RECURRENCE-ID;TZID=Asia/Seoul:20261022T090000"))
        var copy = events(store).first { it.originalStart == kst(10, 22, 9) }
        assertEquals("특별 회의", copy.title)
        assertEquals(kst(10, 22, 14), copy.start)
        assertNull(copy.recurrence)
        assertEquals(3, ics.split("BEGIN:VALARM").size, "the copy keeps the series' alarm")

        // Changing it again changes the copy, not adds another.
        draft = EventDraft.editing(copy, copy.start!!, seoul)
        draft.title = "특별 회의 (변경)"
        client.updateEvent(copy, draft, EditScope.ThisOccurrence(copy.start!!), reference, seoul)
        assertEquals(4, events(store).size)
        copy = events(store).first { it.originalStart == kst(10, 22, 9) }
        assertEquals("특별 회의 (변경)", copy.title)
    }

    @Test fun oneOccurrenceIsLeftOut() {
        val (client, store) = setup()
        client.deleteEvent(master(store), EditScope.ThisOccurrence(kst(10, 29, 9)), reference, seoul)
        val changed = events(store).first { it.originalStart == kst(11, 12, 9) }
        client.deleteEvent(changed, EditScope.ThisOccurrence(changed.start!!), reference, seoul)

        assertEquals(setOf(kst(10, 15, 9), kst(10, 29, 9), kst(11, 12, 9)), master(store).exceptionDates.toSet())
        assertEquals(2, events(store).size)
    }

    @Test fun thisAndFollowingSplitsTheResource() {
        val (client, store) = setup()
        val series = master(store)
        val draft = EventDraft.editing(series, kst(11, 5, 9), seoul)
        draft.start = kst(11, 5, 10)
        draft.end = kst(11, 5, 11)
        client.updateEvent(series, draft, EditScope.ThisAndFollowing(kst(11, 5, 9)), reference, seoul)

        assertEquals(listOf("GET ", "PUT *", "PUT \"1\""), store.http.requests.map(::headers))
        val newPath = store.files.keys.first { it != FakeDAVStore.PATH }
        val old = store.files.getValue(FakeDAVStore.PATH).first
        assertTrue(old.contains("RRULE:FREQ=WEEKLY;UNTIL=20261104T235959Z"))
        assertTrue(old.contains("RECURRENCE-ID;TZID=Asia/Seoul:20261008T090000"))
        assertFalse(old.contains("20261112"))
        assertTrue(old.contains("EXDATE;TZID=Asia/Seoul:20261015T090000"))

        val new = store.files.getValue(newPath).first
        assertTrue(new.contains("RRULE:FREQ=WEEKLY;COUNT=5"))
        assertTrue(new.contains("DTSTART;TZID=Asia/Seoul:20261105T100000"))
        assertTrue(new.contains("RECURRENCE-ID;TZID=Asia/Seoul:20261112T100000"))
        assertTrue(new.contains("ATTENDEE;CN=Kim"))
        assertTrue(new.contains("BEGIN:VTIMEZONE\r\nTZID:Asia/Seoul"))
        assertTrue(!new.contains("20261015") && !new.contains("20261008"))
        val newEvents = events(store, newPath)
        assertEquals(1, newEvents.map { it.remoteID }.toSet().size)
        assertTrue(newEvents[0].remoteID != "S1")
        assertEquals("/123/calendars/work/${newEvents[0].remoteID}.ics", newPath)

        // Sent again after the second write's answer was lost: the new part is found, not made twice.
        client.updateEvent(series, draft, EditScope.ThisAndFollowing(kst(11, 5, 9)), reference, seoul)
        assertEquals(2, store.files.size)
    }

    @Test fun serversWithoutETagsStillTakeChanges() {
        val (client, store) = setup()
        store.sendsETags = false
        client.updateEvent(series(), EventDraft.editing(series(), kst(10, 1, 9), seoul), EditScope.AllOccurrences, reference, seoul)
        assertEquals(listOf("GET ", "PUT "), store.http.requests.map(::headers))
    }

    @Test fun deletingFromTheFirstOccurrenceDeletesTheResource() {
        val (client, store) = setup()
        client.deleteEvent(master(store), EditScope.ThisAndFollowing(kst(10, 1, 9)), reference, seoul)
        assertEquals(listOf("GET ", "DELETE \"1\""), store.http.requests.map(::headers))
        assertTrue(store.files.isEmpty())
        // Gone already: nothing left to do.
        client.deleteEvent(series(), EditScope.AllOccurrences, reference, seoul)
    }

    @Test fun aChangeMadeElsewhereIsAConflict() {
        val (client, store) = setup()
        store.changedElsewhere = true
        val draft = EventDraft.editing(series(), kst(10, 1, 9), seoul)
        assertEquals(CalendarSyncError.Conflict, assertFailsWith<CalendarSyncError> { client.updateEvent(series(), draft, EditScope.AllOccurrences, reference, seoul) })
        store.files.clear()
        assertEquals(CalendarSyncError.Conflict, assertFailsWith<CalendarSyncError> { client.updateEvent(series(), draft, EditScope.AllOccurrences, reference, seoul) })
    }

    @Test fun createWritesANewResource() {
        val (client, store) = setup()
        val draft = EventDraft("치과", false, kst(11, 20, 15), kst(11, 20, 16), location = "강남, 2층", notes = "예약 확인", repeatRule = RepeatPreset.MONTHLY)
        client.createEvent(draft, "new1", reference, seoul)
        assertEquals(listOf("PUT *"), store.http.requests.map(::headers))
        val path = "/123/calendars/work/new1.ics"
        val read = events(store, path)
        assertEquals(1, read.size)
        assertEquals("치과", read[0].title)
        assertEquals("강남, 2층", read[0].location)
        assertEquals("예약 확인", read[0].notes)
        assertEquals(kst(11, 20, 15), read[0].start)
        assertEquals(Recurrence.Frequency.MONTHLY, read[0].recurrence?.frequency)
        assertTrue(store.files.getValue(path).first.contains("BEGIN:VTIMEZONE"))

        // Sent again after an answer that never came: already there, so done.
        client.createEvent(draft, "new1", reference, seoul)
        assertEquals(2, store.files.size)
    }
}
