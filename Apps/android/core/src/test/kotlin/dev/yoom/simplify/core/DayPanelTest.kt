package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.core.calendar.OccurrenceBuilder.Slot
import dev.yoom.simplify.core.design.DayPanelText
import dev.yoom.simplify.core.design.MemoReorder
import dev.yoom.simplify.core.design.MemoReorder.Frame
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.PeriodRef
import dev.yoom.simplify.core.store.TodoEntry
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The day panel's words and the memo drag's gaps (Swift's `DayPanel` statics and `MemoReorder.slot`). */
class DayPanelTest {
    private val cal = SimplifyCalendar(1, ZoneId.of("Asia/Seoul"))
    private fun day(m: Int, d: Int, h: Int = 0) = cal.instant(2026, m, d, h)

    private fun occurrence(id: String, start: Instant, end: Instant, allDay: Boolean = false, completed: Boolean = false) =
        EventOccurrence(id, id, "s", id, null, allDay, start, end, completed)

    @Test fun scopeNamesSayThisOnlyWhereTodayIs() {
        val today = day(12, 7)
        assertEquals(listOf("오늘", "이번 주", "이번 달"), PeriodScope.entries.map { DayPanelText.scopeName(it, today, today, cal) })
        // A day last week, in the same month.
        assertEquals(listOf("일", "주", "이번 달"), PeriodScope.entries.map { DayPanelText.scopeName(it, day(12, 1), today, cal) })
    }

    @Test fun aFoldedListCountsItsRowsAndTheDoneOnes() {
        fun entry(done: Boolean) = TodoEntry(UUID.randomUUID(), null, "t", done, null, 0.0, PeriodRef(PeriodScope.DAY, "2026-12-07"), emptyList(), null)
        assertNull(DayPanelText.todoSummary(emptyList()))
        assertEquals("3 · 완료 1" to "할 일 3개, 완료 1개", DayPanelText.todoSummary(listOf(entry(true), entry(false), entry(false))))
    }

    @Test fun bandsReadTheirSpanAndTimedEventsTheirClock() {
        val band = occurrence("b", day(12, 5), day(12, 9), allDay = true)
        assertEquals("~ 8일", DayPanelText.eventLabel(Slot(band, false, true), day(12, 5), cal))
        assertEquals("3일째", DayPanelText.eventLabel(Slot(band, true, true), day(12, 7), cal))
        assertEquals("종일", DayPanelText.eventLabel(Slot(occurrence("a", day(12, 7), day(12, 8), allDay = true), false, false), day(12, 7), cal))
        assertEquals("오전 9:30", DayPanelText.eventLabel(Slot(occurrence("t", day(12, 7, 9).plusSeconds(1800), day(12, 7, 10)), false, false), day(12, 7), cal))
    }

    @Test fun theNowLineGoesBeforeWhatIsStillToCome() {
        val slots = listOf(
            Slot(occurrence("band", day(12, 7), day(12, 8), allDay = true), false, false),
            Slot(occurrence("9", day(12, 7, 9), day(12, 7, 10)), false, false),
            Slot(occurrence("14", day(12, 7, 14), day(12, 7, 15)), false, false),
            Slot(occurrence("done", day(12, 7, 8), day(12, 7, 8), completed = true), false, false),
        )
        assertEquals(1, DayPanelText.nowIndex(slots, day(12, 7, 8)))
        assertEquals(2, DayPanelText.nowIndex(slots, day(12, 7, 12)))
        // Nothing left: before the completed reminders.
        assertEquals(3, DayPanelText.nowIndex(slots, day(12, 7, 20)))
        assertEquals(1, DayPanelText.nowIndex(slots.take(1), day(12, 7, 20)))
    }

    @Test fun tabsDropIntoTheGapNearestThePointerOnItsLine() {
        val ids = listOf("a", "b", "c", "d")
        // a b c on the first line, d on the second.
        val frames = mapOf("a" to Frame(0f, 0f, 40f, 20f), "b" to Frame(52f, 0f, 92f, 20f), "c" to Frame(104f, 0f, 144f, 20f), "d" to Frame(0f, 24f, 40f, 44f))
        fun slot(x: Float, y: Float, id: String = "a") = MemoReorder.slot(x, y, id, ids, frames, MemoReorder.Axis.HORIZONTAL, 12f)
        assertEquals(2, slot(80f, 10f)?.index)
        assertEquals(97f, slot(80f, 10f)?.line?.left)
        assertEquals(3, slot(150f, 10f)?.index)
        assertEquals(4, slot(50f, 34f)?.index)
        // Its own place moves nothing.
        assertNull(slot(10f, 10f))
        assertNull(slot(50f, 10f))
        assertEquals(0, slot(10f, 10f, "c")?.index)
    }

    @Test fun memosDropIntoTheGapUnderThePointer() {
        val ids = listOf(1, 2, 3)
        val frames = mapOf(1 to Frame(0f, 0f, 300f, 100f), 2 to Frame(0f, 116f, 300f, 200f), 3 to Frame(0f, 216f, 300f, 260f))
        fun slot(y: Float, id: Int) = MemoReorder.slot(10f, y, id, ids, frames, MemoReorder.Axis.VERTICAL, 16f)
        assertEquals(2, slot(220f, 1)?.index)
        assertEquals(Frame(0f, 207f, 300f, 209f), slot(220f, 1)?.line)
        assertEquals(0, slot(20f, 3)?.index)
        assertNull(slot(150f, 2))
    }
}
