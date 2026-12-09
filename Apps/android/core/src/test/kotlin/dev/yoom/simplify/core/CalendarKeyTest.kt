package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.CalendarAccount
import dev.yoom.simplify.core.calendar.CalendarKey
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.CalendarSource
import dev.yoom.simplify.core.calendar.NewEventCalendar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Port of CalendarKeyTests.swift (pure parts). Skipped: `oldStylesMoveToTheKeyOnce`,
 * `aStyleSetByKeyDropsTheOldOne`, `disconnectingKeepsKeysAnotherAccountStillHas` and `writesAndReadsKeyedSettings`
 * (calendar styles in UserDefaults, synced settings and the sync file), and the `NewEventCalendar.migrate`
 * half of `theNewEventCalendarIsKeptByKey` (synced settings).
 */
class CalendarKeyTest {
    companion object {
        const val CALDAV = "icloud:/123456789/principal/"
        const val HOME = "$CALDAV|https://p01-caldav.icloud.com/123456789/calendars/home/"
        /** `EventKitProvider.accountID`. */
        const val EVENTKIT = "apple:icloud"

        val accounts = listOf(
            CalendarAccount(CALDAV, CalendarProviderKind.ICLOUD, "me@icloud.com"),
            CalendarAccount(EVENTKIT, CalendarProviderKind.ICLOUD, "iCloud"),
            CalendarAccount("google:1", CalendarProviderKind.GOOGLE, "Me@Example.com"),
            CalendarAccount("reminders:local", CalendarProviderKind.REMINDERS, ""),
        )
        val sources = listOf(
            // "집" decomposed (NFD) and with spaces around it, as a server may send it.
            CalendarSource(CALDAV, "https://p01-caldav.icloud.com/123456789/calendars/home/", " 집\n", 0),
            CalendarSource(CALDAV, "https://p01-caldav.icloud.com/123456789/calendars/work/", "업무", 1),
            CalendarSource(CALDAV, "https://p01-caldav.icloud.com/123456789/calendars/work2/", "업무", 2),
            CalendarSource(EVENTKIT, "EK-WORK-2", "업무", 2),
            CalendarSource(EVENTKIT, "EK-HOME", "집", 0),
            CalendarSource(EVENTKIT, "EK-WORK", "업무", 1),
            CalendarSource("google:1", "primary", "Me@Example.com", -1),
            CalendarSource("reminders:local", "LIST", "장보기", 0),
            CalendarSource("gone:1", "x", "주인 없음", 0),
        )
    }

    @Test fun keysNameCalendarsAlikeEverywhere() {
        val keys = CalendarKey.keys(sources, accounts)
        assertEquals("apple:icloud:집", keys[HOME])
        assertEquals("apple:icloud:집", keys["$EVENTKIT|EK-HOME"])
        // Twins within one account are numbered in the provider's order, per account.
        assertEquals("apple:icloud:업무", keys["$CALDAV|https://p01-caldav.icloud.com/123456789/calendars/work/"])
        assertEquals("apple:icloud:업무#2", keys["$CALDAV|https://p01-caldav.icloud.com/123456789/calendars/work2/"])
        assertEquals("apple:icloud:업무", keys["$EVENTKIT|EK-WORK"])
        assertEquals("apple:icloud:업무#2", keys["$EVENTKIT|EK-WORK-2"])
        assertEquals("google:me@example.com:Me@Example.com", keys["google:1|primary"])
        assertEquals("apple:reminders:장보기", keys["reminders:local|LIST"])
        // A calendar whose account is unknown has no key.
        assertNull(keys["gone:1|x"])
    }

    /** The `sourceID` half of Swift's `theNewEventCalendarIsKeptByKey`. */
    @Test fun theNewEventCalendarIsKeptByKey() {
        val keys = CalendarKey.keys(sources, accounts)
        // Both engines have 집: the writable one is meant.
        val ek = "$EVENTKIT|EK-HOME"
        assertEquals(ek, NewEventCalendar.sourceID("apple:icloud:집", keys, listOf(ek)))
        assertEquals(HOME, NewEventCalendar.sourceID("apple:icloud:집", keys, listOf(HOME)))
        // An id from an older app, and nothing chosen.
        assertEquals("google:1|primary", NewEventCalendar.sourceID("google:1|primary", emptyMap(), emptyList()))
        assertNull(NewEventCalendar.sourceID(null, keys, listOf(ek)))
    }
}
