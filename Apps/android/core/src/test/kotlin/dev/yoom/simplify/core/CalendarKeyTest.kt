package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.CalendarAccount
import dev.yoom.simplify.core.calendar.CalendarKey
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.CalendarSource
import dev.yoom.simplify.core.calendar.NewEventCalendar
import dev.yoom.simplify.core.calendar.CalendarStyle
import dev.yoom.simplify.core.calendar.CalendarStyles
import dev.yoom.simplify.core.calendar.swiftDate
import dev.yoom.simplify.core.design.MarkShape
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.sync.SettingValue
import dev.yoom.simplify.core.sync.SyncFile
import dev.yoom.simplify.core.sync.SyncSetting
import dev.yoom.simplify.core.sync.SyncSnapshot
import dev.yoom.simplify.core.sync.SyncedSettings
import dev.yoom.simplify.core.widget.MemoryDefaults
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Port of CalendarKeyTests.swift, every case (UserDefaults as [MemoryDefaults]).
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

    // Styles

    @Test fun oldStylesMoveToTheKeyOnce() {
        val defaults = MemoryDefaults()
        val keys = CalendarKey.keys(sources, accounts)
        val teal = CalendarStyle(palette = Palette.TEAL)
        CalendarStyles.set(teal, HOME, defaults = defaults)
        val picked = SyncedSettings.snapshot(defaults)["calendarStyles|$HOME"]!!.changedAt

        CalendarStyles.migrate(keys, defaults)
        assertEquals(teal, CalendarStyles.all(defaults)["apple:icloud:집"])
        // The id's copy stays for older apps; the key's carries the time it was picked.
        assertEquals(teal, CalendarStyles.all(defaults)[HOME])
        val settings = SyncedSettings.snapshot(defaults)
        assertEquals(SyncSetting(SettingValue.Style(teal), picked), settings["calendarStyles|apple:icloud:집"])
        // The EventKit calendar of the same name reads it.
        assertEquals(teal, CalendarStyles.style("$EVENTKIT|EK-HOME", "apple:icloud:집", CalendarStyles.all(defaults)))

        // Again: nothing changes.
        CalendarStyles.migrate(keys, defaults)
        assertEquals(settings, SyncedSettings.snapshot(defaults))

        // A newer choice under the key is not overwritten by the old one.
        CalendarStyles.set(CalendarStyle(palette = Palette.PINK), "$EVENTKIT|EK-HOME", "apple:icloud:집", defaults)
        CalendarStyles.migrate(keys, defaults)
        assertEquals(CalendarStyle(palette = Palette.PINK), CalendarStyles.all(defaults)["apple:icloud:집"])
    }

    @Test fun aStyleSetByKeyDropsTheOldOne() {
        val defaults = MemoryDefaults()
        CalendarStyles.set(CalendarStyle(palette = Palette.TEAL), HOME, defaults = defaults)
        // Not migrated yet: read through the id.
        assertEquals(CalendarStyle(palette = Palette.TEAL), CalendarStyles.style(HOME, "apple:icloud:집", CalendarStyles.all(defaults)))
        CalendarStyles.set(CalendarStyle(palette = Palette.GREEN), HOME, "apple:icloud:집", defaults)
        assertEquals(mapOf("apple:icloud:집" to CalendarStyle(palette = Palette.GREEN)), CalendarStyles.all(defaults))
        // Back to 자동 by key: the old colour does not show through.
        CalendarStyles.set(CalendarStyle(), HOME, "apple:icloud:집", defaults)
        assertNull(CalendarStyles.style(HOME, "apple:icloud:집", CalendarStyles.all(defaults)))
        assertNull(SyncedSettings.snapshot(defaults)["calendarStyles|$HOME"]?.value)
    }

    @Test fun disconnectingKeepsKeysAnotherAccountStillHas() {
        val defaults = MemoryDefaults()
        val keys = CalendarKey.keys(sources, accounts)
        CalendarStyles.set(CalendarStyle(palette = Palette.TEAL), HOME, "apple:icloud:집", defaults)
        CalendarStyles.set(CalendarStyle(palette = Palette.PINK), "google:1|primary", keys["google:1|primary"], defaults)
        CalendarStyles.set(CalendarStyle(palette = Palette.RED), "google:1|old", defaults = defaults)
        // CalDAV goes, EventKit still has 집.
        CalendarStyles.remove(CALDAV, keys, defaults)
        assertEquals(CalendarStyle(palette = Palette.TEAL), CalendarStyles.all(defaults)["apple:icloud:집"])
        CalendarStyles.remove("google:1", keys, defaults)
        assertEquals(listOf("apple:icloud:집"), CalendarStyles.all(defaults).keys.sorted())
    }

    // New event's calendar

    @Test fun theNewEventCalendarIsKeptByKey() {
        val keys = CalendarKey.keys(sources, accounts)
        val defaults = MemoryDefaults()
        SyncedSettings.set(SettingValue.Str(HOME), NewEventCalendar.PREFERRED_KEY, defaults, swiftDate(10.0))
        NewEventCalendar.migrate(keys, defaults)
        val migrated = SyncedSettings.snapshot(defaults)[NewEventCalendar.PREFERRED_KEY]!!
        assertEquals(SettingValue.Str("apple:icloud:집"), migrated.value)
        // Just after the old choice: a device still holding the id loses the tie, a newer choice still wins.
        assertEquals(swiftDate(10.001), migrated.changedAt)
        NewEventCalendar.migrate(keys, defaults)
        assertEquals(migrated, SyncedSettings.snapshot(defaults)[NewEventCalendar.PREFERRED_KEY], "once moved, nothing changes")

        // Both engines have 집: the writable one is meant.
        val ek = "$EVENTKIT|EK-HOME"
        assertEquals(ek, NewEventCalendar.sourceID("apple:icloud:집", keys, listOf(ek)))
        assertEquals(HOME, NewEventCalendar.sourceID("apple:icloud:집", keys, listOf(HOME)))
        // An id from an older app, and nothing chosen.
        assertEquals("google:1|primary", NewEventCalendar.sourceID("google:1|primary", emptyMap(), emptyList()))
        assertNull(NewEventCalendar.sourceID(null, keys, listOf(ek)))
    }

    // Sync format

    @Test fun writesAndReadsKeyedSettings() {
        val date = SyncFormatTest.date
        val keyed = SyncFile(SyncFormatTest.file.device, SyncSnapshot(settings = mapOf(
            NewEventCalendar.PREFERRED_KEY to SyncSetting(SettingValue.Str("google:me@example.com:업무"), date),
            "calendarStyles|apple:icloud:집" to SyncSetting(SettingValue.Style(CalendarStyle(Palette.TEAL, "#3366CC", MarkShape.DIAMOND)), date),
            "calendarStyles|apple:reminders:장보기" to SyncSetting(null, date),
        )))
        val fixture = SyncFormatTest.fixture("sync-format3/settings-keys.json")
        assertEquals(fixture.toString(Charsets.UTF_8), keyed.encoded().toString(Charsets.UTF_8))
        val file = (SyncFile.decode(fixture) as SyncFile.Contents.File).file
        assertEquals(3, file.format)
        assertEquals(keyed.data.sorted, file.data)

        val defaults = MemoryDefaults()
        SyncedSettings.apply(file.data.settings, defaults)
        assertEquals(mapOf("apple:icloud:집" to CalendarStyle(Palette.TEAL, "#3366CC", MarkShape.DIAMOND)), CalendarStyles.all(defaults))
        assertEquals("google:me@example.com:업무", defaults[NewEventCalendar.PREFERRED_KEY])
    }
}
