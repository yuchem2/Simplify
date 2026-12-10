package dev.yoom.simplify.core

import dev.yoom.simplify.core.GoogleWriteTest.Companion.obj
import dev.yoom.simplify.core.GoogleWriteTest.Companion.string
import dev.yoom.simplify.core.GoogleWriteTest.Companion.strings
import dev.yoom.simplify.core.caldav.createEvent
import dev.yoom.simplify.core.caldav.updateEvent
import dev.yoom.simplify.core.calendar.DayKey
import dev.yoom.simplify.core.calendar.EditScope
import dev.yoom.simplify.core.calendar.EventDraft
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.OccurrenceBuilder
import dev.yoom.simplify.core.calendar.PendingOverlay
import dev.yoom.simplify.core.calendar.PendingWrite
import dev.yoom.simplify.core.calendar.RepeatEnd
import dev.yoom.simplify.core.calendar.RepeatPreset
import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.google.createEvent
import dev.yoom.simplify.core.google.updateEvent
import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.recurrence.Recurrence
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of RepeatEndTests.swift, with `RepeatEndWriteTests`: when a repeating event stops (안 함 / 날짜 / 횟수,
 * written as UNTIL or COUNT).
 */
class RepeatEndTest {
    private fun timed(end: RepeatEnd, zone: String? = null) =
        EventDraft("주간 회의", false, kst(11, 16, 10), kst(11, 16, 11), timeZone = zone, repeatRule = RepeatPreset.WEEKLY, repeatEnd = end)

    // Writing the rule

    @Test fun untilIsTheLastDay() {
        // All day: the date itself.
        val allDay = EventDraft("당번", true, kst(11, 16), kst(11, 17), repeatRule = RepeatPreset.WEEKLY, repeatEnd = RepeatEnd.Until(kst(12, 16)))
        assertEquals("RRULE:FREQ=WEEKLY;UNTIL=20261216", allDay.rrule(seoul))
        // Timed: the last second of that day in the event's zone, in UTC.
        assertEquals("RRULE:FREQ=WEEKLY;UNTIL=20261216T145959Z", timed(RepeatEnd.Until(kst(12, 16))).rrule(seoul))
        assertEquals("RRULE:FREQ=WEEKLY;UNTIL=20261217T045959Z", timed(RepeatEnd.Until(kst(12, 16)), "America/New_York").rrule(seoul))
    }

    @Test fun countAndNever() {
        assertEquals("RRULE:FREQ=WEEKLY;COUNT=10", timed(RepeatEnd.Count(10)).rrule(seoul))
        assertEquals("RRULE:FREQ=WEEKLY", timed(RepeatEnd.Never).rrule(seoul))
        assertNull(timed(RepeatEnd.Count(10)).copy(repeatRule = RepeatPreset.NONE).rrule(seoul))
    }

    /** What is written reads back as the same end. */
    @Test fun storedEndsReadBack() {
        val rule = timed(RepeatEnd.Until(kst(12, 16))).recurrence(seoul)
        assertEquals(kst(12, 16, 23, 59).plusSeconds(59), rule?.until)
        assertEquals(RepeatEnd.Until(kst(12, 16)), RepeatEnd.of(rule, false, calendar = seoul))
        // An event in another zone reads back the day picked, not the day it is in Seoul then.
        val newYork = timed(RepeatEnd.Until(kst(12, 16)), "America/New_York").recurrence(seoul)
        assertEquals(RepeatEnd.Until(kst(12, 16)), RepeatEnd.of(newYork, false, "America/New_York", seoul))

        val allDay = Recurrence.parse("RRULE:FREQ=WEEKLY;UNTIL=20261216", DayKey.utc)
        assertEquals(RepeatEnd.Until(kst(12, 16)), RepeatEnd.of(allDay, true, calendar = seoul))
        assertEquals(RepeatEnd.Count(7), RepeatEnd.of(Recurrence.parse("RRULE:FREQ=DAILY;COUNT=7", seoul), false, calendar = seoul))
        assertEquals(RepeatEnd.Never, RepeatEnd.of(Recurrence(Recurrence.Frequency.DAILY), false, calendar = seoul))
        assertEquals(RepeatEnd.Never, RepeatEnd.of(null, false, calendar = seoul))
    }

    // What changes

    private val master = EventSnapshot("s:S1", "s", "S1", "주간 회의", false).apply {
        start = kst(10, 1, 9)
        end = kst(10, 1, 10)
        timeZone = "Asia/Seoul"
        recurrence = Recurrence.parse("RRULE:FREQ=WEEKLY;COUNT=10", seoul)
    }

    @Test fun onlyAnotherEndChangesTheRule() {
        val draft = EventDraft.editing(master, kst(11, 5, 9), seoul)
        assertEquals(RepeatEnd.Count(10), draft.repeatEnd)
        assertFalse(draft.changesRule(master, seoul))

        draft.repeatEnd = RepeatEnd.Count(12)
        assertTrue(draft.changesRule(master, seoul))
        assertTrue(draft.changesEnd(master, seoul))
        assertFalse(draft.changesPreset(master))

        draft.repeatEnd = RepeatEnd.Never
        assertTrue(draft.changesEnd(master, seoul))

        // Another preset replaces the rule as a whole, end and all.
        draft.repeatRule = RepeatPreset.DAILY
        assertTrue(draft.changesPreset(master))
        assertFalse(draft.changesEnd(master, seoul))
    }

    /** Unsent writes saved before the end existed still read, and repeat forever. */
    @Test fun oldDraftsReadWithoutAnEnd() {
        val draft = timed(RepeatEnd.Until(kst(12, 16)))
        val data = SwiftJson.encodeToString(EventDraft.serializer(), draft)
        assertEquals(draft, SwiftJson.decodeFromString(EventDraft.serializer(), data))

        val obj = SwiftJson.parseToJsonElement(data).jsonObject
        val old = SwiftJson.decodeFromJsonElement(EventDraft.serializer(), JsonObject(obj - "repeatEnd"))
        assertEquals(RepeatEnd.Never, old.repeatEnd)
        assertEquals(RepeatPreset.WEEKLY, old.repeatRule)
        assertEquals("주간 회의", old.title)
    }

    // Reading presets

    @Test fun presetShapedRulesWithAnEndArePresets() {
        val thursday = kst(10, 1, 9)
        fun preset(line: String) = RepeatPreset.matching(Recurrence.parse(line, seoul)!!, thursday, seoul)
        assertEquals(RepeatPreset.WEEKLY, preset("RRULE:FREQ=WEEKLY;COUNT=10"))
        assertEquals(RepeatPreset.WEEKLY, preset("RRULE:FREQ=WEEKLY;BYDAY=TH;UNTIL=20261216T145959Z"))
        assertEquals(RepeatPreset.MONTHLY, preset("RRULE:FREQ=MONTHLY;BYMONTHDAY=1;COUNT=5"))
        assertEquals(RepeatPreset.DAILY, preset("RRULE:FREQ=DAILY;UNTIL=20261216"))
        assertNull(preset("RRULE:FREQ=WEEKLY;INTERVAL=2;COUNT=10"))
        assertNull(preset("RRULE:FREQ=WEEKLY;BYDAY=MO,WE"))
        assertNull(preset("RRULE:FREQ=MONTHLY;BYDAY=1TH"))
    }

    // RepeatEndWriteTests: Google

    /** The ten-week Google series, with one week skipped. */
    private val googleMaster = """{"id":"s1","summary":"주간 회의","start":{"dateTime":"2026-10-01T09:00:00+09:00","timeZone":"Asia/Seoul"},""" +
        """"end":{"dateTime":"2026-10-01T10:00:00+09:00","timeZone":"Asia/Seoul"},""" +
        """"recurrence":["RRULE:FREQ=WEEKLY;COUNT=10","EXDATE;TZID=Asia/Seoul:20261015T090000"]}"""

    private val reference = GoogleWriteTest.reference

    @Test fun googleCreateSendsTheEnd() {
        val (api, http) = GoogleWriteTest.server(googleMaster)
        val draft = EventDraft("점심", false, kst(11, 5, 12), kst(11, 5, 13), repeatRule = RepeatPreset.WEEKLY, repeatEnd = RepeatEnd.Count(4))
        api.createEvent(draft, "abc123", reference, seoul)
        assertEquals(listOf("RRULE:FREQ=WEEKLY;COUNT=4"), GoogleWriteTest.body(http.requests[0]).strings("recurrence"))
    }

    /** A new end on every occurrence keeps the skipped week. */
    @Test fun googleEndOnlyKeepsTheRest() {
        val (api, http) = GoogleWriteTest.server(googleMaster)
        val series = GoogleWriteTest.series(googleMaster)
        val draft = EventDraft.editing(series, kst(11, 5, 9), seoul)
        assertEquals(RepeatEnd.Count(10), draft.repeatEnd)
        draft.repeatEnd = RepeatEnd.Until(kst(12, 16))
        api.updateEvent(series, draft, EditScope.AllOccurrences, reference, seoul)
        val sent = GoogleWriteTest.body(http.requests[1])
        assertEquals(listOf("RRULE:FREQ=WEEKLY;UNTIL=20261216T145959Z", "EXDATE;TZID=Asia/Seoul:20261015T090000"), sent.strings("recurrence"))
        // The series does not move.
        assertEquals("2026-10-01T09:00:00+09:00", sent.obj("start")?.string("dateTime"))

        // The same end sends no rule.
        api.updateEvent(series, EventDraft.editing(series, kst(11, 5, 9), seoul), EditScope.AllOccurrences, reference, seoul)
        assertNull(GoogleWriteTest.body(http.requests[3])["recurrence"])
    }

    /** The count picked is the whole series': after a split at the sixth week, the new part makes the rest. */
    @Test fun googleSplitCountsFromTheFirst() {
        val (api, http) = GoogleWriteTest.server(googleMaster)
        val series = GoogleWriteTest.series(googleMaster)
        val draft = EventDraft.editing(series, kst(11, 5, 9), seoul)
        draft.title = "새 주간 회의"
        draft.repeatEnd = RepeatEnd.Count(12)
        api.updateEvent(series, draft, EditScope.ThisAndFollowing(kst(11, 5, 9)), reference, seoul)
        // Five occurrences came before 11/5 (10/15 skipped still counts, as COUNT does).
        assertEquals(listOf("RRULE:FREQ=WEEKLY;COUNT=7", "EXDATE;TZID=Asia/Seoul:20261015T090000"), GoogleWriteTest.body(http.requests[1]).strings("recurrence"))
        assertEquals(
            GoogleWriteTest.recurrenceOnly("RRULE:FREQ=WEEKLY;UNTIL=20261104T235959Z", "EXDATE;TZID=Asia/Seoul:20261015T090000"),
            GoogleWriteTest.body(http.requests[2]),
        )

        // Another preset with a count: the new rule alone, its count less what came before.
        draft.repeatRule = RepeatPreset.DAILY
        api.updateEvent(series, draft, EditScope.ThisAndFollowing(kst(11, 5, 9)), reference, seoul)
        assertEquals(listOf("RRULE:FREQ=DAILY;COUNT=7"), GoogleWriteTest.body(http.requests[4]).strings("recurrence"))

        // A date end is the same date in both.
        draft.repeatRule = RepeatPreset.WEEKLY
        draft.repeatEnd = RepeatEnd.Until(kst(12, 16))
        api.updateEvent(series, draft, EditScope.ThisAndFollowing(kst(11, 5, 9)), reference, seoul)
        assertEquals(
            listOf("RRULE:FREQ=WEEKLY;UNTIL=20261216T145959Z", "EXDATE;TZID=Asia/Seoul:20261015T090000"),
            GoogleWriteTest.body(http.requests[7]).strings("recurrence"),
        )
    }

    // RepeatEndWriteTests: CalDAV

    @Test fun calDAVEndOnlyKeepsSkippedAndChangedOccurrences() {
        val (client, store) = CalDAVWriteTest.setup()
        val series = CalDAVWriteTest.master(store)
        var draft = EventDraft.editing(series, kst(11, 5, 9), seoul)
        assertEquals(RepeatEnd.Count(10), draft.repeatEnd)
        draft.repeatEnd = RepeatEnd.Until(kst(12, 16))
        client.updateEvent(series, draft, EditScope.AllOccurrences, CalDAVWriteTest.reference, seoul)
        val ics = store.files.getValue(FakeDAVStore.PATH).first
        assertTrue(ics.contains("RRULE:FREQ=WEEKLY;UNTIL=20261216T145959Z\r\n"))
        assertTrue(ics.contains("EXDATE;TZID=Asia/Seoul:20261015T090000"))
        assertTrue(ics.contains("RECURRENCE-ID;TZID=Asia/Seoul:20261008T090000"))
        assertTrue(ics.contains("RECURRENCE-ID;TZID=Asia/Seoul:20261112T090000"))
        assertEquals(kst(12, 16, 23, 59).plusSeconds(59), CalDAVWriteTest.master(store).recurrence?.until)

        draft = EventDraft.editing(CalDAVWriteTest.master(store), kst(11, 5, 9), seoul)
        assertEquals(RepeatEnd.Until(kst(12, 16)), draft.repeatEnd)
        draft.repeatEnd = RepeatEnd.Never
        client.updateEvent(CalDAVWriteTest.master(store), draft, EditScope.AllOccurrences, CalDAVWriteTest.reference, seoul)
        assertTrue(store.files.getValue(FakeDAVStore.PATH).first.contains("RRULE:FREQ=WEEKLY\r\n"))
    }

    @Test fun calDAVSplitCountsFromTheFirst() {
        val (client, store) = CalDAVWriteTest.setup()
        val series = CalDAVWriteTest.master(store)
        val draft = EventDraft.editing(series, kst(11, 5, 9), seoul)
        draft.start = kst(11, 5, 10)
        draft.end = kst(11, 5, 11)
        draft.repeatEnd = RepeatEnd.Count(12)
        client.updateEvent(series, draft, EditScope.ThisAndFollowing(kst(11, 5, 9)), CalDAVWriteTest.reference, seoul)
        val newPath = store.files.keys.first { it != FakeDAVStore.PATH }
        assertTrue(store.files.getValue(FakeDAVStore.PATH).first.contains("RRULE:FREQ=WEEKLY;UNTIL=20261104T235959Z"))
        val new = store.files.getValue(newPath).first
        assertTrue(new.contains("RRULE:FREQ=WEEKLY;COUNT=7"))
        // The changed occurrence after the split goes with the new part.
        assertTrue(new.contains("RECURRENCE-ID;TZID=Asia/Seoul:20261112T100000"))
    }

    @Test fun calDAVCreateWritesTheEnd() {
        val (client, store) = CalDAVWriteTest.setup()
        val draft = EventDraft("당번", true, kst(11, 16), kst(11, 17), repeatRule = RepeatPreset.WEEKLY, repeatEnd = RepeatEnd.Until(kst(12, 14)))
        client.createEvent(draft, "new1", CalDAVWriteTest.reference, seoul)
        val ics = store.files.getValue("/123/calendars/work/new1.ics").first
        assertTrue(ics.contains("RRULE:FREQ=WEEKLY;UNTIL=20261214\r\n"))
        val read = CalDAVWriteTest.events(store, "/123/calendars/work/new1.ics")[0]
        assertEquals(RepeatEnd.Until(kst(12, 14)), RepeatEnd.of(read.recurrence, true, calendar = seoul))
    }

    // RepeatEndWriteTests: shown before the provider answers

    private fun shown(draft: EventDraft, scope: EditScope, series: EventSnapshot): List<Instant> {
        val write = PendingWrite(UUID.randomUUID(), EventWriterTest.ACCOUNT, EventWriterTest.google, PendingWrite.Kind.Update(scope), series, draft, Instant.now())
        val range = DateInterval(kst(10, 1), kst(12, 31))
        return OccurrenceBuilder.occurrences(PendingOverlay.apply(listOf(write), listOf(series), seoul), range, seoul).map { it.start }
    }

    @Test fun overlayEndsWhereTheDraftSays() {
        val series = EventWriterTest.weekly.copy(exceptionDates = listOf(kst(10, 8, 9)))
        val draft = EventDraft.editing(series, kst(10, 22, 9), seoul)
        draft.repeatEnd = RepeatEnd.Count(4)
        // Four from the first, the skipped week still skipped.
        assertEquals(listOf(kst(10, 1, 9), kst(10, 15, 9), kst(10, 22, 9)), shown(draft, EditScope.AllOccurrences, series))

        draft.repeatEnd = RepeatEnd.Until(kst(10, 29))
        assertEquals(listOf(kst(10, 1, 9), kst(10, 15, 9), kst(10, 22, 9), kst(10, 29, 9)), shown(draft, EditScope.AllOccurrences, series))

        // Split at 10/22 with a count of 5: three before (10/8 skipped but counted), two after.
        draft.title = "새 주간 회의"
        draft.repeatEnd = RepeatEnd.Count(5)
        assertEquals(
            listOf(kst(10, 1, 9), kst(10, 15, 9), kst(10, 22, 9), kst(10, 29, 9)),
            shown(draft, EditScope.ThisAndFollowing(kst(10, 22, 9)), series),
        )

        // A new event with an end.
        val made = PendingOverlay.snapshot(timedNew(RepeatEnd.Count(3)), "n1", EventWriterTest.google, seoul)
        assertEquals(3, made.recurrence?.count)
    }

    private fun timedNew(end: RepeatEnd) =
        EventDraft("점심", false, kst(11, 5, 12), kst(11, 5, 13), repeatRule = RepeatPreset.WEEKLY, repeatEnd = end)
}
