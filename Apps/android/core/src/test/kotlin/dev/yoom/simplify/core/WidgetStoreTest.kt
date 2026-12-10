package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.CalendarAccount
import dev.yoom.simplify.core.calendar.CalendarLook
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.CalendarSource
import dev.yoom.simplify.core.calendar.EventDraft
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.PendingWrite
import dev.yoom.simplify.core.calendar.RemoteCalendar
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.MemoryDiaryStore
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.core.widget.MemoryDefaults
import dev.yoom.simplify.core.widget.SharedSettings
import dev.yoom.simplify.core.widget.WidgetData
import dev.yoom.simplify.core.widget.WidgetStore
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of WidgetTests.swift's WidgetStoreTests that read the stores, and MobileTests' theMemoWidgetFollowsTheEntrysDay. */
class WidgetStoreTest {
    private val cal = PeriodTest.calendar()
    private val now: Instant = cal.instant(2026, 11, 2, 13, 20)
    private val cache = MemoryCalendarCache()
    private val diary = MemoryDiaryStore()

    private fun event(id: String, source: String, hour: Long, done: Boolean = false): EventSnapshot {
        val start = cal.startOfDay(now).plusSeconds(hour * 3600)
        return EventSnapshot(source + ":" + id, source, id, id, false, start = start, end = start.plusSeconds(3600)).apply { isCompleted = done }
    }

    /** One Google account with a shown and a hidden calendar, and the Mac's reminders. */
    private fun fillCache() {
        cache.putAccount(CalendarAccount("google:1", CalendarProviderKind.GOOGLE, "me@example.com"))
        cache.putAccount(CalendarAccount("reminders:local", CalendarProviderKind.REMINDERS, ""))
        val work = CalendarSource("google:1", "work", "업무", palette = Palette.PURPLE)
        val hidden = CalendarSource("google:1", "hidden", "숨김", isVisible = false)
        val list = CalendarSource("reminders:local", "list", "미리알림")
        listOf(work, hidden, list).forEach(cache::putSource)
        cache.putEvent(event("회의", work.id, 14))
        cache.putEvent(event("비밀", hidden.id, 15))
        cache.putEvent(event("약", list.id, 9, done = true))
        cache.putEvent(event("우유", list.id, 18))
    }

    private fun load(pending: List<PendingWrite> = emptyList(), defaults: MemoryDefaults = MemoryDefaults(),
                     withCache: Boolean = true, withDiary: Boolean = true) =
        WidgetStore.load(now, cal, cache.takeIf { withCache }, diary.takeIf { withDiary }, pending, defaults)

    @Test fun readsVisibleCalendarsWithTheirKind() {
        fillCache()
        val data = load()
        assertEquals(WidgetData.State.READY, data.state)
        assertEquals(listOf("회의", "우유"), data.events.map { it.title }, "hidden calendar and finished reminder left out")
        assertEquals(CalendarLook(Palette.PURPLE), data.events[0].look)
        assertTrue(!data.events[0].isReminder && data.events[1].isReminder)
    }

    @Test fun followsTheCompletedRemindersSetting() {
        fillCache()
        val shared = MemoryDefaults().apply { this[SharedSettings.SHOWS_COMPLETED_REMINDERS] = true }
        assertEquals(listOf("약", "회의", "우유"), load(defaults = shared).events.map { it.title })
    }

    @Test fun showsUnsentChanges() {
        fillCache()
        val start = cal.startOfDay(now).plusSeconds(16 * 3600L)
        val write = PendingWrite(UUID.randomUUID(), "google:1", RemoteCalendar.Reference("google:1|work", "work"),
            PendingWrite.Kind.Create("new"), draft = EventDraft("오프라인에서 만든 일정", false, start, start.plusSeconds(1800)), createdAt = Instant.now())
        assertEquals(listOf("회의", "오프라인에서 만든 일정", "우유"), load(listOf(write)).events.map { it.title })
    }

    @Test fun emptyAndBrokenStores() {
        assertEquals(WidgetData.State.NO_ACCOUNTS, load().state)
        val broken = load(withCache = false, withDiary = false)
        assertEquals(WidgetData.State.UNAVAILABLE, broken.state)
        assertNull(broken.todos(now, cal))
    }

    @Test fun readsTodayAndTomorrowsTodos() {
        val today = Period(now, PeriodScope.DAY, cal)
        val tomorrow = today.advanced(1)
        Todos.add("리포트", today, store = diary)
        Todos.add("정산", tomorrow, store = diary)
        val data = load(withCache = false)
        assertEquals(listOf("리포트"), data.todos(now, cal)?.map { it.title })
        assertEquals(listOf("정산"), data.todos(tomorrow.start, cal)?.map { it.title })
        assertEquals(emptyList(), data.todos(tomorrow.advanced(1).start, cal))
    }

    @Test fun theMemoWidgetFollowsTheEntrysDay() {
        val day7 = cal.instant(2026, 12, 7, 0, 0)
        val day8 = cal.instant(2026, 12, 8, 0, 0)
        Memos.saveFirst(AttributedText("오늘 메모"), Period(day7, PeriodScope.DAY, cal), diary)
        Memos.saveFirst(AttributedText("내일 메모"), Period(day8, PeriodScope.DAY, cal), diary)
        val data = WidgetStore.load(day7.plusSeconds(23 * 3600L), cal, null, diary, emptyList(), MemoryDefaults())
        assertEquals("오늘 메모", data.memo(day7, cal)?.lines?.first()?.text)
        assertEquals("내일 메모", data.memo(day8, cal)?.lines?.first()?.text)
        assertTrue(data.memo(cal.instant(2026, 12, 9, 0, 0), cal)?.lines?.isEmpty() == true)
    }

    @Test fun tickingFromAWidgetSavesTheTodo() {
        val today = Period(now, PeriodScope.DAY, cal)
        val item = Todos.add("리포트", today, store = diary)!!
        val defaults = MemoryDefaults()
        WidgetStore.setTodo(item.id, true, diary, defaults)
        assertTrue(Todos.entries(today, diary).single().isDone)
        assertTrue(SharedSettings.diaryChangedAt(defaults) != null)
    }
}
