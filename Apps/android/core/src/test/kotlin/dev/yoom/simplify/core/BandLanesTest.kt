package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.BandLanes
import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.core.calendar.OccurrenceBuilder
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Port of BandLanesTests.swift. */
class BandLanesTest {
    private val cal = SimplifyCalendar(1, ZoneId.of("Asia/Seoul"))

    private fun date(m: Int, d: Int, h: Int = 0) = cal.instant(2026, m, d, h)

    /** Sunday 10.25 to Saturday 10.31. */
    private val week = (25..31).map { date(10, it) }

    /** All-day from [first] to [last] October, inclusive. */
    private fun band(title: String, first: Int, last: Int, completed: Boolean = false) =
        EventOccurrence(title, title, "s", title, null, true, date(10, first), cal.addDays(date(10, last), 1), completed)

    private fun timed(title: String, day: Int, hour: Int) =
        EventOccurrence(title, title, "s", title, null, false, date(10, day, hour), date(10, day, hour + 1))

    private fun lanes(occurrences: List<EventOccurrence>): Map<String, Int> {
        val lanes = BandLanes(occurrences, week, cal)
        return occurrences.mapNotNull { o -> lanes.lane(o)?.let { o.title to it } }.toMap()
    }

    @Test fun bandKeepsItsRowAfterAnEarlierBandEnds() {
        val result = lanes(listOf(band("마감", 25, 27), band("스프린트", 26, 29), band("워크숍", 29, 31)))
        assertEquals(mapOf("마감" to 0, "스프린트" to 1, "워크숍" to 0), result)
    }

    @Test fun longerBandFirstOnTheSameStart() {
        assertEquals(mapOf("긴" to 0, "짧은" to 1), lanes(listOf(band("짧은", 26, 26), band("긴", 26, 30))))
    }

    @Test fun bandsFromAnotherWeekAreCutAtTheWeekEdges() {
        val lanes = BandLanes(
            listOf(band("여행", 20, 27), band("휴가", 30, 31), EventOccurrence("다음", "다음", "s", "다음", null, true, date(10, 30), date(11, 4))),
            week, cal,
        )
        val spans = lanes.placements.map { "${it.occurrence.title} ${it.lane} ${it.firstDay}-${it.lastDay}" }
        assertEquals(listOf("여행 0 0-2", "다음 0 5-6", "휴가 1 5-6"), spans)
        assertEquals(2, lanes.count)
    }

    @Test fun timedEventsTakeNoRow() {
        val lanes = BandLanes(listOf(timed("회의", 26, 9), band("휴가", 26, 26)), week, cal)
        assertEquals(listOf("휴가"), lanes.placements.map { it.occurrence.title })
        assertNull(lanes.lane(timed("회의", 26, 9)))
    }

    @Test fun completedRemindersGoBelowOpenOnes() {
        assertEquals(mapOf("서류" to 0, "반품" to 1), lanes(listOf(band("반품", 25, 25, completed = true), band("서류", 25, 25))))
    }

    @Test fun rowsLeaveGapsAndKeepTimedAfter() {
        val occurrences = listOf(band("마감", 25, 27), band("스프린트", 26, 29), band("워크숍", 29, 31), timed("회의", 28, 9))
        val lanes = BandLanes(occurrences, week, cal)
        val slots = OccurrenceBuilder.byDay(occurrences, week, cal)
        // Wednesday 10.28: 마감 is over, 스프린트 stays on the second row.
        assertEquals(listOf(null, "스프린트", "회의"), lanes.rows(slots[date(10, 28)]!!).map { it?.occurrence?.title })
        assertEquals(listOf("워크숍", "스프린트"), lanes.rows(slots[date(10, 29)]!!).map { it?.occurrence?.title })
    }
}
