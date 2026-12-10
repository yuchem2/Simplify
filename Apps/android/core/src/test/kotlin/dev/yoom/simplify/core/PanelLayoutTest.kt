package dev.yoom.simplify.core

import dev.yoom.simplify.core.design.PanelLayout
import dev.yoom.simplify.core.design.PanelLayout.Place
import dev.yoom.simplify.core.design.PopoverPlacement
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.period.yearDays
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Port of PanelLayoutTests (MemoTimelineTests.swift), with the wide screen's popover placement and year days. */
class PanelLayoutTest {
    private val space = PanelLayout.Space(window = 1440.0, calendarMin = 488.0, spine = 1.75)

    @Test fun theNormalPanelStartsAtAThirdUpTo460() {
        assertEquals(460.0, PanelLayout.normalWidth(null, space))
        assertEquals(320.0, PanelLayout.normalWidth(null, PanelLayout.Space(1000.0, 488.0, 1.75)))
        assertEquals(300.0, PanelLayout.normalWidth(null, PanelLayout.Space(790.0, 488.0, 1.75)))
    }

    @Test fun aDraggedPanelKeepsTheCalendarAtItsNarrowest() {
        assertEquals(1440 - 1.75 - 488, PanelLayout.normalWidth(1200.0, space))
        assertEquals(300.0, PanelLayout.normalWidth(200.0, space))
        assertEquals(620.0, PanelLayout.normalWidth(620.0, space))
        // A window made smaller later squeezes the chosen width back.
        assertEquals(900 - 1.75 - 488, PanelLayout.normalWidth(620.0, PanelLayout.Space(900.0, 488.0, 1.75)))
    }

    @Test fun draggingPastTheCalendarsNarrowestFoldsIt() {
        assertEquals(Place.Normal(1440 - 1.75 - 500), PanelLayout.drag(500.0, false, space))
        // Just under the narrowest: held there, not folded yet.
        assertEquals(Place.Normal(1440 - 1.75 - 488), PanelLayout.drag(450.0, false, space))
        assertEquals(Place.Wide(360.0), PanelLayout.drag(390.0, false, space))
        assertEquals(Place.Wide(300.0), PanelLayout.drag(300.0, true, space))
        assertEquals(Place.Wide(248.0), PanelLayout.drag(100.0, true, space))
    }

    @Test fun draggingPastTheSmallMonthsWidestUnfoldsIt() {
        assertEquals(Place.Wide(360.0), PanelLayout.drag(420.0, true, space))
        assertEquals(Place.Normal(1440 - 1.75 - 488), PanelLayout.drag(420.0, false, space))
        assertEquals(Place.Normal(1440 - 1.75 - 488), PanelLayout.drag(460.0, true, space))
        assertEquals(Place.Normal(1440 - 1.75 - 900), PanelLayout.drag(900.0, true, space))
    }

    @Test fun theSmallMonthStaysInItsRange() {
        assertEquals(248.0, PanelLayout.miniWidth(null))
        assertEquals(360.0, PanelLayout.miniWidth(400.0))
        assertEquals(250.0, PanelLayout.miniWidth(250.0))
    }

    @Test fun aPopoverSitsRightOfItsTargetWhenItFitsElseLeft() {
        val right = PopoverPlacement.beside(100.0, 200.0, 180.0, 220.0, 340.0, 300.0, 932.0, 600.0, gap = 10.0, margin = 12.0)
        assertEquals(190.0, right.x)
        assertTrue(right.arrowOnLeft)
        assertEquals(182.0, right.y)
        assertEquals(28.0, right.arrowY)
        val left = PopoverPlacement.beside(700.0, 500.0, 800.0, 540.0, 340.0, 300.0, 932.0, 600.0, gap = 10.0, margin = 12.0)
        assertEquals(350.0, left.x)
        assertFalse(left.arrowOnLeft)
        // Kept inside the bottom; the arrow still points at the target's middle.
        assertEquals(288.0, left.y)
        assertEquals(232.0, left.arrowY)
    }

    @Test fun aBoxHangsUnderItsAnchorOrAboveWhenThereIsNoRoom() {
        assertEquals(10.0 to 39.0, PopoverPlacement.below(10.0, 20.0, 40.0, 200.0, 100.0, 932.0, 600.0, overlap = 1.0))
        // Near the right edge it moves in; near the bottom it goes above.
        assertEquals(732.0 to 421.0, PopoverPlacement.below(900.0, 520.0, 540.0, 200.0, 100.0, 932.0, 600.0, overlap = 1.0))
    }

    @Test fun theYearRunsInWholeWeeks() {
        val days = SimplifyCalendar(1, ZoneId.of("Asia/Seoul")).yearDays(2026)
        val calendar = SimplifyCalendar(1, ZoneId.of("Asia/Seoul"))
        // 1 Jan 2026 is a Thursday; 31 Dec a Thursday too.
        assertEquals("2025-12-28", calendar.date(days.first()).toString())
        assertEquals("2027-01-02", calendar.date(days.last()).toString())
        assertEquals(0, days.size % 7)
    }
}
