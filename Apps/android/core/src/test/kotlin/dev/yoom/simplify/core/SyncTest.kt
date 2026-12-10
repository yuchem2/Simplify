package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.CalendarAccount
import dev.yoom.simplify.core.calendar.CalendarCache
import dev.yoom.simplify.core.calendar.CalendarCacheStore
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.CalendarSource
import dev.yoom.simplify.core.calendar.CalendarSyncEngine
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.nearest
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.google.GoogleCalendarAPI
import dev.yoom.simplify.core.google.GoogleProvider
import dev.yoom.simplify.core.google.GoogleSession
import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.net.URI
import java.net.URLDecoder
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [CalendarCacheStore] in memory, as Swift's `makeCacheContainer(inMemory: true)`. Rows go in and out as copies,
 * and a transaction that throws leaves the store as it was.
 */
class MemoryCalendarCache : CalendarCacheStore {
    private var accounts = linkedMapOf<String, CalendarAccount>()
    private var sources = linkedMapOf<String, CalendarSource>()
    private var events = linkedMapOf<String, EventSnapshot>()

    /** Every stored event, for the tests to look at. */
    @Synchronized fun allEvents(): List<EventSnapshot> = events.values.map { it.copy() }

    @Synchronized override fun accounts() = accounts.values.toList()
    @Synchronized override fun account(id: String) = accounts[id]
    @Synchronized override fun putAccount(account: CalendarAccount) { accounts[account.id] = account }
    @Synchronized override fun deleteAccount(id: String) { accounts.remove(id) }

    @Synchronized override fun sources() = sources.values.sortedBy { it.order }
    @Synchronized override fun sources(accountID: String) = sources().filter { it.accountID == accountID }
    @Synchronized override fun source(id: String) = sources[id]
    @Synchronized override fun putSource(source: CalendarSource) { sources[source.id] = source }
    @Synchronized override fun deleteSource(id: String) { sources.remove(id) }

    @Synchronized override fun event(id: String) = events[id]?.copy()
    @Synchronized override fun events(sourceIDs: Collection<String>) = events.values.filter { it.sourceID in sourceIDs }.map { it.copy() }
    @Synchronized override fun events(sourceID: String, resourceHref: String) =
        events.values.filter { it.sourceID == sourceID && it.resourceHref == resourceHref }.map { it.copy() }
    @Synchronized override fun putEvent(event: EventSnapshot) { events[event.id] = event.copy() }
    @Synchronized override fun deleteEvent(id: String) { events.remove(id) }
    @Synchronized override fun deleteEvents(sourceID: String) { events.values.removeAll { it.sourceID == sourceID } }
    @Synchronized override fun deleteOccurrences(sourceID: String, seriesID: String) {
        events.values.removeAll { it.sourceID == sourceID && it.recurringEventID == seriesID }
    }
    @Synchronized override fun deleteSeries(sourceID: String, remoteID: String) {
        events.values.removeAll { it.sourceID == sourceID && (it.remoteID == remoteID || it.recurringEventID == remoteID) }
    }

    @Synchronized override fun <T> transaction(block: () -> T): T {
        val saved = Triple(LinkedHashMap(accounts), LinkedHashMap(sources), LinkedHashMap(events))
        try {
            return block()
        } catch (e: Throwable) {
            accounts = saved.first
            sources = saved.second
            events = saved.third
            throw e
        }
    }
}

/** A tiny stand-in for Google Calendar: calendars and per-calendar answers by sync token. */
class FakeGoogle(var calendars: String) {
    /** Calendar id → (sync token, or "" for a full fetch) → answer. */
    val events = mutableMapOf<String, MutableMap<String, Pair<Int, String>>>()
    val instances = mutableMapOf<String, String>()

    val http = fakeHTTP { request ->
        val url = URI(request.url)
        val query = url.rawQuery?.split("&")?.associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), Charsets.UTF_8) }.orEmpty()
        val path = url.path
        when {
            path.endsWith("/users/me/calendarList") -> 200 to calendars
            path.contains("/instances") -> 200 to (instances[path] ?: """{"items":[]}""")
            else -> {
                val id = path.split("/calendars/")[1].split("/events")[0]
                events[id]?.get(query["syncToken"] ?: "") ?: (404 to "{}")
            }
        }
    }
}

/** Port of SyncTests.swift: the sync engine over Google, with the cache in memory. */
class SyncTest {
    val cal = SimplifyCalendar(1, ZoneId.of("Asia/Seoul"))
    val account = "google:1"

    fun setup(google: FakeGoogle): Triple<MemoryCalendarCache, CalendarSyncEngine, GoogleProvider> {
        val store = MemoryCalendarCache()
        return Triple(store, CalendarSyncEngine(store), GoogleProvider(GoogleCalendarAPI(google.http, FakeSession())))
    }

    val october = DateInterval(cal.instant(2026, 9, 28), cal.instant(2026, 11, 2))

    companion object {
        val twoCalendars = """
            {"items":[{"id":"me@example.com","summary":"me@example.com","summaryOverride":"업무","accessRole":"owner","backgroundColor":"#4986e7","primary":true},
                      {"id":"ko.south_korea#holiday@group.v.calendar.google.com","summary":"대한민국의 휴일","accessRole":"reader","backgroundColor":"#f83a22"}]}
        """
    }

    @Test fun fullThenIncremental() {
        val google = FakeGoogle(twoCalendars)
        google.events["me@example.com"] = mutableMapOf(
            "" to (200 to """
            {"items":[{"id":"a","summary":"디자인 리뷰","start":{"dateTime":"2026-10-26T14:00:00+09:00"},"end":{"dateTime":"2026-10-26T15:00:00+09:00"}},
                      {"id":"b","summary":"치과","start":{"dateTime":"2026-10-27T18:00:00+09:00"},"end":{"dateTime":"2026-10-27T19:00:00+09:00"}}],
             "nextSyncToken":"s1","timeZone":"Asia/Seoul"}
            """),
            "s1" to (200 to """
            {"items":[{"id":"a","summary":"디자인 리뷰(변경)","start":{"dateTime":"2026-10-26T16:00:00+09:00"},"end":{"dateTime":"2026-10-26T17:00:00+09:00"}},
                      {"id":"b","status":"cancelled"}],"nextSyncToken":"s2"}
            """),
        )
        google.events["ko.south_korea#holiday@group.v.calendar.google.com"] = mutableMapOf(
            "" to (200 to """{"items":[{"id":"h","summary":"한글날","start":{"date":"2026-10-09"},"end":{"date":"2026-10-10"}}],"nextSyncToken":"h1"}"""),
            "h1" to (200 to """{"items":[],"nextSyncToken":"h1"}"""),
        )
        val (store, engine, api) = setup(google)
        engine.upsertAccount(account, CalendarProviderKind.GOOGLE, "me@example.com")

        runSuspend { engine.sync(account, api, cal) }
        assertEquals(listOf("한글날", "디자인 리뷰", "치과"), CalendarCache.occurrences(october, store, cal).map { it.title })

        val sources = store.sources()
        assertEquals(listOf("업무", "대한민국의 휴일"), sources.map { it.name })
        assertEquals(listOf(Palette.BLUE, Palette.RED), sources.map { it.palette })
        assertTrue(sources[1].isHoliday && sources[1].isReadOnly)

        runSuspend { engine.sync(account, api, cal) }
        assertEquals(listOf("한글날", "디자인 리뷰(변경)"), CalendarCache.occurrences(october, store, cal).map { it.title })
        assertEquals("s2", store.source(sources[0].id)?.syncToken)
    }

    @Test fun expiredSyncTokenStartsOver() {
        val google = FakeGoogle("""{"items":[{"id":"c","summary":"개인","accessRole":"owner"}]}""")
        google.events["c"] = mutableMapOf(
            "" to (200 to """{"items":[{"id":"x","summary":"새로 받은 일정","start":{"date":"2026-10-15"},"end":{"date":"2026-10-16"}}],"nextSyncToken":"fresh"}"""),
            "stale" to (410 to "{}"),
        )
        val (store, engine, api) = setup(google)
        engine.upsertAccount(account, CalendarProviderKind.GOOGLE, "me@example.com")
        runSuspend { engine.sync(account, api, cal) }
        val source = store.sources().first()
        store.putSource(source.copy(syncToken = "stale"))
        store.putEvent(EventSnapshot(source.id + ":old", source.id, "old", "오래된 일정", false))

        runSuspend { engine.sync(account, api, cal) }
        assertEquals(listOf("새로 받은 일정"), store.allEvents().map { it.title })
        assertEquals("fresh", store.sources().first().syncToken)
    }

    @Test fun hiddenCalendarsAreLeftOut() {
        val google = FakeGoogle(twoCalendars)
        google.events["me@example.com"] =
            mutableMapOf("" to (200 to """{"items":[{"id":"a","summary":"리뷰","start":{"date":"2026-10-20"},"end":{"date":"2026-10-21"}}],"nextSyncToken":"s"}"""))
        google.events["ko.south_korea#holiday@group.v.calendar.google.com"] =
            mutableMapOf("" to (200 to """{"items":[{"id":"h","summary":"한글날","start":{"date":"2026-10-09"},"end":{"date":"2026-10-10"}}],"nextSyncToken":"h"}"""))
        val (store, engine, api) = setup(google)
        engine.upsertAccount(account, CalendarProviderKind.GOOGLE, "me@example.com")
        runSuspend { engine.sync(account, api, cal) }
        store.putSource(store.sources().first { it.isHoliday }.copy(isVisible = false))
        assertEquals(listOf("리뷰"), CalendarCache.occurrences(october, store, cal).map { it.title })
    }

    @Test fun removedAccountLeavesNothing() {
        val google = FakeGoogle("""{"items":[{"id":"c","summary":"개인","accessRole":"owner"}]}""")
        google.events["c"] =
            mutableMapOf("" to (200 to """{"items":[{"id":"x","summary":"일정","start":{"date":"2026-10-15"},"end":{"date":"2026-10-16"}}],"nextSyncToken":"t"}"""))
        val (store, engine, api) = setup(google)
        engine.upsertAccount(account, CalendarProviderKind.GOOGLE, "me@example.com")
        runSuspend { engine.sync(account, api, cal) }
        engine.removeAccount(account)
        assertEquals(0, store.allEvents().size)
        assertEquals(0, store.sources().size)
        assertEquals(0, store.accounts().size)
    }

    @Test fun revokedTokenMarksTheAccount() {
        val google = FakeGoogle("{}")
        val store = MemoryCalendarCache()
        val api = GoogleProvider(GoogleCalendarAPI(google.http, GoogleSession { throw CalendarSyncError.NeedsReauth }))
        val engine = CalendarSyncEngine(store)
        engine.upsertAccount(account, CalendarProviderKind.GOOGLE, "me@example.com")
        assertEquals(CalendarSyncError.NeedsReauth, assertFailsWith<CalendarSyncError> { runSuspend { engine.sync(account, api, cal) } })
        assertEquals(CalendarAccount.Status.NEEDS_REAUTH, store.accounts().first().status)
    }

    @Test fun paletteMatching() {
        // Google's event colours by name.
        val expected = listOf(
            "#7986cb" to Palette.BLUE, // Lavender
            "#33b679" to Palette.GREEN, // Sage
            "#8e24aa" to Palette.PURPLE, // Grape
            "#e67c73" to Palette.RED, // Flamingo
            "#f6bf26" to Palette.YELLOW, // Banana
            "#f4511e" to Palette.ORANGE, // Tangerine
            "#039be5" to Palette.BLUE, // Peacock
            "#616161" to Palette.GREY, // Graphite
            "#3f51b5" to Palette.BLUE, // Blueberry
            "#0b8043" to Palette.GREEN, // Basil
            "#d50000" to Palette.RED, // Tomato
            "#4986e7" to Palette.BLUE, "#16a765" to Palette.GREEN, "#f83a22" to Palette.RED, "#cabdbf" to Palette.GREY,
        )
        for ((hex, palette) in expected) assertEquals(palette, Palette.nearest(hex), hex)
        assertEquals(Palette.BLUE, Palette.nearest(null))
    }

    /** One calendar failing does not stop the others, and the account is not marked synced. */
    @Test fun oneFailingCalendarDoesNotStopTheRest() {
        val google = FakeGoogle("""{"items":[{"id":"broken","summary":"깨진 캘린더","accessRole":"reader"},{"id":"fine","summary":"개인","accessRole":"owner"}]}""")
        google.events["broken"] = mutableMapOf("" to (404 to """{"error":{"code":404,"errors":[{"reason":"notFound"}]}}"""))
        google.events["fine"] =
            mutableMapOf("" to (200 to """{"items":[{"id":"x","summary":"살아남은 일정","start":{"date":"2026-10-15"},"end":{"date":"2026-10-16"}}],"nextSyncToken":"t"}"""))
        val (store, engine, api) = setup(google)
        engine.upsertAccount(account, CalendarProviderKind.GOOGLE, "me@example.com")
        assertEquals(CalendarSyncError.Http(404, "notFound"), assertFailsWith<CalendarSyncError> { runSuspend { engine.sync(account, api, cal) } })
        assertEquals(listOf("살아남은 일정"), store.allEvents().map { it.title })
        assertNull(store.accounts().first().lastSyncedAt)
    }

    /**
     * When an unsupported rule becomes expandable, the calendar is fetched again in full, so the one-by-one
     * occurrences go and only Google's real exceptions come back.
     */
    @Test fun expandedInstancesAreDroppedWhenTheSeriesBecomesSupported() {
        val google = FakeGoogle("""{"items":[{"id":"c","summary":"개인","accessRole":"owner"}]}""")
        google.events["c"] = mutableMapOf(
            "" to (200 to """
            {"items":[{"id":"odd","summary":"특이 반복","start":{"dateTime":"2026-10-01T09:00:00+09:00"},"end":{"dateTime":"2026-10-01T10:00:00+09:00"},
                       "recurrence":["RRULE:FREQ=YEARLY;BYWEEKNO=40"]}],"nextSyncToken":"t1"}
            """),
            "t1" to (200 to """
            {"items":[{"id":"odd","summary":"특이 반복","start":{"dateTime":"2026-10-01T09:00:00+09:00"},"end":{"dateTime":"2026-10-01T10:00:00+09:00"},
                       "recurrence":["RRULE:FREQ=WEEKLY"]}],"nextSyncToken":"t2"}
            """),
        )
        google.instances["/calendar/v3/calendars/c/events/odd/instances"] = """
        {"items":[{"id":"odd_1","summary":"특이 반복","recurringEventId":"odd","originalStartTime":{"dateTime":"2026-10-01T09:00:00+09:00"},
                   "start":{"dateTime":"2026-10-01T09:00:00+09:00"},"end":{"dateTime":"2026-10-01T10:00:00+09:00"}}]}
        """
        val (store, engine, api) = setup(google)
        engine.upsertAccount(account, CalendarProviderKind.GOOGLE, "me@example.com")
        runSuspend { engine.sync(account, api, cal) }
        assertEquals(1, store.allEvents().count { it.isExpandedInstance })

        // The series is edited into a weekly rule: this round notices, the next refetches everything.
        google.events.getValue("c")[""] = google.events.getValue("c").getValue("t1")
        runSuspend { engine.sync(account, api, cal) }
        assertNull(store.sources().first().syncToken)
        runSuspend { engine.sync(account, api, cal) }
        assertEquals(0, store.allEvents().count { it.isExpandedInstance })
        // The full refetch settles: it does not keep asking for another one.
        assertNotNull(store.sources().first().syncToken)
        assertEquals(5, CalendarCache.occurrences(october, store, cal).size) // Oct 1, 8, 15, 22, 29
    }
}
