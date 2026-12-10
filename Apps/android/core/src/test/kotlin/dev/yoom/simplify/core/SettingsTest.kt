package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.CalendarColor
import dev.yoom.simplify.core.calendar.CalendarLook
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.CalendarStyle
import dev.yoom.simplify.core.calendar.CalendarStyles
import dev.yoom.simplify.core.calendar.NewEventCalendar
import dev.yoom.simplify.core.design.MarkShape
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.design.markShape
import dev.yoom.simplify.core.period.MonthGrid
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.widget.MemoryDefaults
import dev.yoom.simplify.core.widget.SharedSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of SettingsTests.swift. Skipped (the widget store in SwiftData): widgetsDrawThePickedStyle;
 * patternsAreOffUntilTurnedOnAndReachTheWidgets keeps its SharedSettings half.
 */
class SettingsTest {
    private val sunday = PeriodTest.calendar()
    private val monday = PeriodTest.calendar(firstWeekday = 2)

    // Picked colours and shapes

    @Test fun pickedStyleOverridesTheProviderColour() {
        assertEquals(CalendarLook(Palette.BLUE), CalendarStyle().look(Palette.BLUE))
        assertEquals(CalendarLook(Palette.GREEN), CalendarStyle(palette = Palette.GREEN).look(Palette.BLUE))
        // A shape left on 자동 follows the colour; a picked one stays whatever the colour.
        assertEquals(CalendarLook(CalendarColor.Of(Palette.BLUE), MarkShape.X), CalendarStyle(shape = MarkShape.X).look(Palette.BLUE))
        assertEquals(MarkShape.DIAMOND, CalendarStyle(palette = Palette.PINK, shape = MarkShape.DIAMOND).look(Palette.BLUE).shape)
        // A colour from the wheel wins over a palette colour, and takes the nearest colour's shape.
        val custom = CalendarStyle(palette = Palette.PINK, hex = "#2fa84f").look(Palette.BLUE)
        assertEquals(CalendarColor.Custom("#2fa84f"), custom.color)
        assertEquals(Palette.GREEN.markShape, custom.shape)
        assertEquals("직접 고른 색", custom.name)
        // Holidays keep their provider's colour and shape.
        assertEquals(CalendarLook(Palette.RED), CalendarStyle(palette = Palette.BLUE, shape = MarkShape.X).look(Palette.RED, isHoliday = true))
        // A hex that is not #RRGGBB counts as none.
        for (bad in listOf("#12345", "#1234567", "+12345", "#gg0000")) {
            assertEquals(CalendarLook(Palette.TEAL), CalendarStyle(palette = Palette.TEAL, hex = bad).look(Palette.BLUE), bad)
        }
    }

    @Test fun syncMovesOnlyTheProviderColour() {
        val google = FakeGoogle(SyncTest.twoCalendars)
        google.events["me@example.com"] = mutableMapOf("" to (200 to """{"items":[],"nextSyncToken":"s1"}"""), "s1" to (200 to """{"items":[],"nextSyncToken":"s1"}"""))
        google.events["ko.south_korea#holiday@group.v.calendar.google.com"] =
            mutableMapOf("" to (200 to """{"items":[],"nextSyncToken":"h1"}"""), "h1" to (200 to """{"items":[],"nextSyncToken":"h1"}"""))
        val tests = SyncTest()
        val (store, engine, api) = tests.setup(google)
        engine.upsertAccount(tests.account, CalendarProviderKind.GOOGLE, "me@example.com")
        runSuspend { engine.sync(tests.account, api, tests.cal) }
        val work = tests.account + "|me@example.com"
        fun auto() = store.source(work)!!.palette
        val picked = CalendarStyle(palette = Palette.GREEN, shape = MarkShape.TRIANGLE)
        assertEquals(CalendarLook(CalendarColor.Of(Palette.GREEN), MarkShape.TRIANGLE), picked.look(auto()))

        // Google changes the calendar's colour: the automatic look follows, the picked one stays.
        google.calendars = SyncTest.twoCalendars.replace("#4986e7", "#fad165")
        runSuspend { engine.sync(tests.account, api, tests.cal) }
        assertEquals(Palette.YELLOW, auto())
        assertEquals(CalendarLook(Palette.YELLOW), CalendarStyle().look(auto()))
        assertEquals(CalendarLook(CalendarColor.Of(Palette.GREEN), MarkShape.TRIANGLE), picked.look(auto()))
    }

    @Test fun stylesLiveInTheSharedDefaultsUntilTheAccountGoes() {
        val defaults = MemoryDefaults()
        CalendarStyles.set(CalendarStyle(hex = "#123456", shape = MarkShape.CROSS), "google:1|work", defaults = defaults)
        CalendarStyles.set(CalendarStyle(palette = Palette.TEAL), "icloud:1|home", defaults = defaults)
        assertEquals(CalendarStyle(hex = "#123456", shape = MarkShape.CROSS), CalendarStyles.all(defaults)["google:1|work"])
        // Back to 자동 for both: nothing kept.
        CalendarStyles.set(CalendarStyle(), "icloud:1|home", defaults = defaults)
        assertEquals(listOf("google:1|work"), CalendarStyles.all(defaults).keys.sorted())
        CalendarStyles.set(CalendarStyle(palette = Palette.TEAL), "icloud:1|home", defaults = defaults)
        CalendarStyles.remove("google:1", defaults = defaults)
        assertEquals(listOf("icloud:1|home"), CalendarStyles.all(defaults).keys.sorted())
    }

    // Monday weeks

    @Test fun mondayWeeksRunMondayToSunday() {
        val week = Period(PeriodTest.date(2026, 11, 8, cal = monday), PeriodScope.WEEK, monday)
        assertEquals(monday.instant(2026, 11, 2), week.start)
        assertEquals(7, week.days.size)
        assertEquals("11.2 – 11.8", week.rangeText)
        assertEquals("11월 1주차", week.title)
        // Named after the month of its first day: 10.26 – 11.1 is still October's.
        assertEquals("10월 4주차", week.advanced(-1).title)
        assertEquals(listOf(2, 3, 4, 5, 6, 7, 1), monday.weekdaysInOrder)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), sunday.weekdaysInOrder)

        val grid = MonthGrid(PeriodTest.date(2026, 11, 3, cal = monday), monday)
        assertEquals(monday.instant(2026, 10, 26), grid.weeks.first().first())
        assertEquals(monday.instant(2026, 12, 6), grid.weeks.last().last())
        assertEquals(6, grid.weeks.size)
    }

    @Test fun mondayWeekKeepsTheKeyOfTheSundayWeekItStartsIn() {
        // 11.2 – 11.8 shares six days with the Sunday week 11.1 – 11.7, and its memo.
        val mondayWeek = Period(PeriodTest.date(2026, 11, 4, cal = monday), PeriodScope.WEEK, monday)
        val sundayWeek = Period(PeriodTest.date(2026, 11, 4, cal = sunday), PeriodScope.WEEK, sunday)
        assertEquals(sundayWeek.key, mondayWeek.key)
        assertEquals("2026-W45", mondayWeek.key)
        // A year starting on a Sunday, where plain Monday week numbers would run one ahead.
        assertEquals("2023-W01", Period(PeriodTest.date(2023, 1, 2, cal = monday), PeriodScope.WEEK, monday).key)
        assertEquals("2022-W53", Period(PeriodTest.date(2023, 1, 1, cal = monday), PeriodScope.WEEK, monday).key)
        assertEquals(monday.instant(2023, 1, 2), Period.of("2023-W01", PeriodScope.WEEK, monday)?.start)
    }

    @Test fun weekKeysHoldAcrossYearEnds() {
        // Every week of 2015 – 2035 in both calendars: one key each, read back to the same week, and a
        // Monday week keyed like the Sunday week that starts the day before it.
        for (calendar in listOf(sunday, monday)) {
            var week = Period(PeriodTest.date(2015, 1, 1, cal = calendar), PeriodScope.WEEK, calendar)
            val seen = mutableSetOf<String>()
            while (calendar.date(week.start).year < 2036) {
                assertTrue(seen.add(week.key), "${week.key} twice")
                assertEquals(week, Period.of(week.key, PeriodScope.WEEK, calendar), week.key)
                if (calendar.firstWeekday == 2) {
                    val before = sunday.addDays(week.start, -1)
                    assertEquals(week.key, Period(before, PeriodScope.WEEK, sunday).key)
                }
                week = week.advanced(1)
            }
        }
    }

    @Test fun firstWeekdaySettingReadsSundayUnlessMonday() {
        val defaults = MemoryDefaults()
        assertEquals(1, SharedSettings.firstWeekday(defaults))
        defaults[SharedSettings.FIRST_WEEKDAY] = 2
        assertEquals(2, SharedSettings.firstWeekday(defaults))
        defaults[SharedSettings.FIRST_WEEKDAY] = 5
        assertEquals(1, SharedSettings.firstWeekday(defaults))
    }

    // Patterns

    @Test fun patternsAreOffUntilTurnedOnAndReachTheWidgets() {
        val defaults = MemoryDefaults()
        assertFalse(SharedSettings.showsPatterns(defaults))
        defaults[SharedSettings.SHOWS_PATTERNS] = true
        assertTrue(SharedSettings.showsPatterns(defaults))
    }

    @Test fun everyColourHasItsOwnShapeUnlessPicked() {
        assertEquals(Palette.entries.size, Palette.entries.map { it.markShape }.toSet().size)
        assertEquals(MarkShape.SQUARE, Palette.RED.markShape)
    }

    // New event calendar

    @Test fun newEventCalendarFallsBackToTheLastUsed() {
        val writable = listOf("a", "b", "c")
        assertEquals("b", NewEventCalendar.pick(null, "b", writable))
        assertEquals("c", NewEventCalendar.pick("c", "b", writable))
        // Turned read-only or gone: the last one used, then the first one there is.
        assertEquals("b", NewEventCalendar.pick("gone", "b", writable))
        assertEquals("a", NewEventCalendar.pick("gone", "gone too", writable))
        assertNull(NewEventCalendar.pick("c", null, emptyList()))
    }
}
