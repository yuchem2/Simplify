package dev.yoom.simplify.core

import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.PeriodRef
import dev.yoom.simplify.core.store.TodoEntry
import dev.yoom.simplify.core.widget.DayLink
import dev.yoom.simplify.core.widget.MemoryDefaults
import dev.yoom.simplify.core.widget.SharedSettings
import dev.yoom.simplify.core.widget.WidgetContent
import dev.yoom.simplify.core.widget.WidgetContent.ScheduleCosts
import dev.yoom.simplify.core.widget.WidgetData
import dev.yoom.simplify.core.widget.WidgetEvent
import dev.yoom.simplify.core.widget.WidgetStore
import dev.yoom.simplify.core.widget.sample
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of WidgetTests.swift: all of WidgetContentTests (Monday 2 Nov 2026, 13:20 in Seoul) and, of
 * WidgetStoreTests, settingsMoveToTheSharedDefaultsOnce and the note half of tickingFromAWidgetSavesAndLeavesANote.
 * Skipped (the calendar cache and diary store in SwiftData): readsVisibleCalendarsWithTheirKind,
 * followsTheCompletedRemindersSetting, showsUnsentChanges, emptyAndBrokenStores, readsTodayAndTomorrowsTodos.
 */
class WidgetTest {
    private val cal = PeriodTest.calendar()
    private val now get() = at(2, 13, 20)

    private fun at(day: Int, hour: Int, minute: Int = 0, month: Int = 11): Instant = cal.instant(2026, month, day, hour, minute)

    private fun timed(title: String, start: Instant, minutes: Long = 60, palette: Palette = Palette.BLUE,
                      reminder: Boolean = false, done: Boolean = false, holiday: Boolean = false) =
        WidgetEvent(title, title, start, if (reminder) start else start.plusSeconds(minutes * 60), false, false, palette,
            isReminder = reminder, isHoliday = holiday, isCompleted = done)

    private fun allDay(title: String, day: Int, days: Long = 1, holiday: Boolean = false, month: Int = 11): WidgetEvent {
        val start = at(day, 0, month = month)
        return WidgetEvent(title, title, start, cal.addDays(start, days), true, true, Palette.TEAL, isHoliday = holiday)
    }

    private val monday = listOf(
        timed("스탠드업", at(2, 9, 30), minutes = 30), timed("점심 미팅", at(2, 12), palette = Palette.ORANGE),
        timed("디자인 회의", at(2, 14), minutes = 90), timed("영양제 주문", at(2, 17), palette = Palette.YELLOW, reminder = true),
        timed("필라테스", at(2, 19, 30), palette = Palette.GREEN), timed("독서 모임", at(2, 21), palette = Palette.ORANGE),
    )

    private fun titles(list: List<WidgetEvent>) = list.map { it.title }

    @Test fun dayListsBandsFirstThenTimedThenFinished() {
        val events = listOf(timed("저녁", at(2, 19)), allDay("여행", 1, days = 3), timed("아침", at(2, 8), done = true),
            timed("점심", at(2, 12)), timed("내일", at(3, 9)))
        assertEquals(listOf("여행", "점심", "저녁", "아침"), titles(WidgetContent.day(at(2, 15), events, cal)))
    }

    @Test fun upNextKeepsTheOneUnderWayAndSkipsAllDayWhileTimedRemain() {
        val today = WidgetContent.day(now, monday + allDay("휴가 신청", 2), cal)
        // 디자인 회의 starts at 14:00, 점심 미팅 ended at 13:00.
        assertEquals(listOf("디자인 회의", "영양제 주문"), titles(WidgetContent.upNext(today, now)))
        assertEquals(listOf("디자인 회의", "영양제 주문"), titles(WidgetContent.upNext(today, at(2, 14, 30))), "under way")
        // A reminder is over once its time comes.
        assertEquals(listOf("필라테스", "독서 모임"), titles(WidgetContent.upNext(today, at(2, 17, 1))))
        assertEquals(listOf("휴가 신청"), titles(WidgetContent.upNext(today, at(2, 22, 30))), "only all-day left")
        assertTrue(WidgetContent.upNext(emptyList(), now).isEmpty())
    }

    @Test fun upNextLeavesOutFinishedReminders() {
        val today = listOf(timed("약 먹기", at(2, 15), reminder = true, done = true), timed("운동", at(2, 18)))
        assertEquals(listOf("운동"), titles(WidgetContent.upNext(today, now)))
    }

    @Test fun agendaRunsOnIntoTheNextDays() {
        val later = listOf(timed("병원", at(3, 10)), timed("모레 회의", at(4, 9)), timed("약 먹기", at(3, 8), reminder = true, done = true))
        // 13:20: four of today's six are still to come, more than fit.
        val (busy, more) = WidgetContent.agenda(monday + later, now, cal, 3)
        assertEquals(listOf(0), busy.map { it.offset })
        assertEquals(listOf("디자인 회의", "영양제 주문"), busy[0].rows.map { it.event.title })
        assertEquals(2, more)
        // 20:40: one left today, then tomorrow under its heading (the ticked reminder left out), then the day after.
        val (evening, none) = WidgetContent.agenda(monday + later, at(2, 20, 40), cal, 5)
        assertEquals(listOf(0, 1, 2), evening.map { it.offset })
        assertEquals(listOf(listOf("독서 모임"), listOf("병원"), listOf("모레 회의")), evening.map { day -> day.rows.map { it.event.title } })
        assertEquals(0, none)
        // A later day needs room for its heading and one event.
        assertEquals(listOf(0), WidgetContent.agenda(monday + later, at(2, 20, 40), cal, 2).first.map { it.offset })
        // Nothing ahead within the week: today's latest past events fill the room, faint.
        val quiet = WidgetContent.agenda(monday, at(2, 20, 40), cal, 3).first
        assertEquals(listOf("영양제 주문", "필라테스", "독서 모임"), quiet[0].rows.map { it.event.title })
        assertEquals(listOf(true, true, false), quiet[0].rows.map { it.isPast })
        assertTrue(WidgetContent.agenda(emptyList(), now, cal, 3).first.isEmpty())
        assertTrue(WidgetContent.agenda(monday, now, cal, 0).first.isEmpty())
    }

    @Test fun scheduleFillsTheColumnByHeight() {
        val costs = ScheduleCosts(heading = 16.0, allDay = 19.0, timed = 32.0, more = 16.0, gap = 4.0)
        val later = listOf(allDay("생일", 4), timed("특강", at(4, 16)), allDay("다른 생일", 5), timed("주간회의", at(5, 10)),
            timed("약 먹기", at(3, 8), reminder = true, done = true))
        // 20:40: one event left today, then the 4th (the 3rd has only a ticked reminder).
        val (column, more) = WidgetContent.schedule(monday + later, at(2, 20, 40), cal, 140.0, costs)
        assertEquals(listOf(0, 2), column.map { it.offset })
        assertEquals(listOf(listOf("독서 모임"), listOf("생일", "특강")), column.map { day -> day.rows.map { it.event.title } })
        assertEquals(2, more)
        // With room for the 5th's heading, one block and the line, the 5th shows in part.
        val (roomy, roomyMore) = WidgetContent.schedule(monday + later, at(2, 20, 40), cal, 180.0, costs)
        assertEquals(listOf(0, 2, 3), roomy.map { it.offset })
        assertEquals(listOf("다른 생일"), roomy.last().rows.map { it.event.title })
        assertEquals(1, roomyMore)
        // Everything fits: no "그 밖에" line.
        val (all, allMore) = WidgetContent.schedule(later, now, cal, 400.0, costs)
        assertTrue(all.map { it.offset } == listOf(2, 3) && allMore == 0)
        assertTrue(WidgetContent.schedule(emptyList(), now, cal, 140.0, costs).first.isEmpty())
    }

    @Test fun aReminderTickedEarlyKeepsItsPlaceInTime() {
        val events = listOf(timed("회의", at(2, 10)), timed("약 먹기", at(2, 18), reminder = true, done = true), timed("운동", at(2, 19)))
        val list = WidgetContent.agenda(events, now, cal, 3).first
        assertEquals(listOf("회의", "약 먹기", "운동"), list[0].rows.map { it.event.title })
        assertEquals(listOf(true, false, false), list[0].rows.map { it.isPast })
    }

    @Test fun rangeReachesIntoNextMonthOnItsLastDay() {
        val range = WidgetStore.range(at(31, 15, month = 10), cal)
        // October's grid starts on Sun 27 Sep; November's ends on Sat 5 Dec.
        assertEquals(at(27, 0, month = 9), range.start)
        assertEquals(at(6, 0, month = 12), range.end)
        val midday = WidgetStore.range(now, cal)
        assertTrue(midday.start == at(1, 0) && midday.end == at(6, 0, month = 12))
        // Late in a month the week ahead reaches past the grid.
        assertEquals(at(7, 0, month = 12), WidgetStore.range(at(28, 15), cal).end)
    }

    @Test fun ledgerCoversWholeWeeksWithMarksAndRedDays() {
        val events = monday + listOf(allDay("UX 컨퍼런스", 11, days = 3), allDay("공휴일", 5, holiday = true), allDay("가을", 30, month = 10))
        val weeks = WidgetContent.ledger(now, now, events, cal)
        // November 2026 starts on a Sunday and has 30 days: five rows, ending on Sat 5 Dec.
        assertEquals(5, weeks.size)
        assertTrue(weeks.all { it.size == 7 })
        val days = weeks.flatten()
        assertTrue(days.first().number == 1 && days.first().isRed)
        assertTrue(days.last().number == 5 && !days.last().isInMonth)
        val today = days.first { it.isToday }
        assertEquals(2, today.number)
        assertEquals(listOf("스탠드업", "점심 미팅", "디자인 회의"), titles(today.marks), "three at most")
        assertEquals("스탠드업", today.first?.title)
        val holiday = days.first { it.number == 5 && it.isInMonth }
        assertTrue(holiday.isRed && holiday.marks.isEmpty() && holiday.first == null, "holidays only redden")
        assertEquals(listOf(11, 12, 13), days.filter { it.isInMonth && it.first?.title == "UX 컨퍼런스" }.map { it.number })
        // Saturday 31 Oct belongs to no week of November's grid.
        assertFalse(days.any { it.first?.title == "가을" })
    }

    @Test fun timelineHasEveryChangeUntilTheDayAfterTomorrow() {
        val tomorrow = listOf(timed("병원", at(3, 10)), timed("모레", at(4, 9)))
        val dates = WidgetContent.timeline(now, monday + tomorrow + allDay("여행", 2), cal)
        assertEquals(now, dates.first())
        assertTrue(dates == dates.sorted() && dates.toSet().size == dates.size)
        assertTrue(at(2, 14) in dates && at(2, 15, 30) in dates, "start and end")
        assertTrue(at(2, 17) in dates, "a reminder's time once")
        assertTrue(at(3, 0) in dates && at(3, 10) in dates && at(3, 11) in dates)
        // The data ends with tomorrow: no entry for the day after, the timeline is renewed then.
        assertEquals(at(3, 11), dates.last())
        assertEquals(at(4, 0), WidgetContent.renewal(now, cal))
        assertTrue(at(2, 9, 30) !in dates && at(4, 0) !in dates && at(4, 9) !in dates, "past and too far")
        assertEquals(3, WidgetContent.timeline(now, monday, cal, limit = 3).size)
    }

    @Test fun nextChangeIsTheNextStartOrEndElseMidnight() {
        assertEquals(at(2, 14), WidgetContent.nextChange(now, monday, cal))
        assertEquals(at(3, 0), WidgetContent.nextChange(now, emptyList(), cal))
        assertEquals(at(3, 0), WidgetContent.nextChange(at(2, 23, 59), monday, cal))
    }

    @Test fun todosPutFinishedOnesLast() {
        fun entry(title: String, done: Boolean) =
            TodoEntry(UUID.randomUUID(), null, title, done, null, 0.0, PeriodRef(PeriodScope.DAY, "2026-11-02"), emptyList(), null)
        val rows = WidgetContent.todoRows(listOf(entry("회의록", true), entry("리포트", false), entry("정산", false)))
        assertEquals(listOf("리포트", "정산", "회의록"), rows.map { it.title })
    }

    @Test fun dayLinkRoundTrips() {
        val url = DayLink.url(now, cal)
        assertEquals("simplify://day/2026-11-02", url)
        assertEquals(at(2, 0), DayLink.day(url, cal))
        assertNull(DayLink.day("simplify://day/2026-02-31", cal))
        assertNull(DayLink.day("simplify://memo/2026-11-02", cal))
        assertNull(DayLink.day("https://day/2026-11-02", cal))
    }

    // WidgetStoreTests

    @Test fun tickingFromAWidgetLeavesANote() {
        val shared = MemoryDefaults()
        assertNull(SharedSettings.diaryChangedAt(shared))
        SharedSettings.markDiaryChanged(shared, now)
        assertEquals(now, SharedSettings.diaryChangedAt(shared))
    }

    @Test fun settingsMoveToTheSharedDefaultsOnce() {
        val old = MemoryDefaults()
        val shared = MemoryDefaults()
        old[SharedSettings.SHOWS_COMPLETED_REMINDERS] = true
        old[SharedSettings.SHOWS_CELL_TIMES] = false
        old["theme"] = "dark"
        SharedSettings.migrate(old, shared)
        assertTrue(SharedSettings.showsCompletedReminders(shared))
        assertFalse(SharedSettings.showsCellTimes(shared))
        assertNull(old[SharedSettings.SHOWS_CELL_TIMES])
        assertEquals("dark", old["theme"], "the theme stays with the app")
        // A value already in the shared defaults wins over a stale copy.
        old[SharedSettings.SHOWS_CELL_TIMES] = true
        SharedSettings.migrate(old, shared)
        assertFalse(SharedSettings.showsCellTimes(shared))
        // Nothing chosen yet: the defaults hold.
        assertTrue(SharedSettings.showsCellTimes(MemoryDefaults()))
        // Same store (no App Group): nothing moves or disappears.
        SharedSettings.migrate(shared, shared)
        assertNotNull(shared[SharedSettings.SHOWS_COMPLETED_REMINDERS])
    }

    /** Kotlin only: the gallery sample holds today's ToDos and memo, and events around today. */
    @Test fun theSampleIsReadyAroundToday() {
        val sample = WidgetData.sample(now, cal)
        assertEquals(WidgetData.State.READY, sample.state)
        assertEquals(4, sample.todos(now, cal)?.size)
        assertEquals("출근길에 견적서 금액 다시 확인", sample.memo(now, cal)?.lines?.first()?.text)
        assertEquals(listOf("주간 스탠드업", "점심 미팅"), titles(WidgetContent.day(now, sample.events, cal)).take(2))
    }
}
