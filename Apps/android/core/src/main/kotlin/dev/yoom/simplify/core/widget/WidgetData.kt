package dev.yoom.simplify.core.widget

import dev.yoom.simplify.core.calendar.CalendarCache
import dev.yoom.simplify.core.calendar.CalendarCacheStore
import dev.yoom.simplify.core.calendar.CalendarKey
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.CalendarStyle
import dev.yoom.simplify.core.calendar.CalendarStyles
import dev.yoom.simplify.core.calendar.DayKey
import dev.yoom.simplify.core.calendar.OccurrenceBuilder
import dev.yoom.simplify.core.calendar.PendingOverlay
import dev.yoom.simplify.core.calendar.PendingWrite
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.DiaryStore
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.core.period.DateInterval
import dev.yoom.simplify.core.period.MonthGrid
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.TodoEntry
import java.time.Instant

/** What the widgets read from the shared stores, once per timeline. Reading the stores is the Android app's (Room). */
data class WidgetData(
    val state: State,
    val events: List<WidgetEvent> = emptyList(),
    /** ToDos by day key (`yyyy-MM-dd`); null when the diary store would not open. */
    val todos: Map<String, List<TodoEntry>>? = emptyMap(),
    /** Marks take their calendar's shape too (설정 › 일반). */
    val showsPatterns: Boolean = false,
    /** Each day's first memo by day key, today's and tomorrow's; null when the diary store would not open. */
    val memos: Map<String, WidgetMemo>? = emptyMap(),
) {
    enum class State {
        READY,
        /** No calendar account is connected yet. */
        NO_ACCOUNTS,
        /** The calendar cache would not open. */
        UNAVAILABLE,
    }

    /** The day's first memo; one without any reads as an empty `하루`. */
    fun memo(day: Instant, calendar: SimplifyCalendar): WidgetMemo? =
        memos?.let { it[DayKey.key(day, calendar)] ?: WidgetMemo(null, WidgetMemo.DAY_NAME, emptyList(), 0) }

    fun todos(day: Instant, calendar: SimplifyCalendar): List<TodoEntry>? = todos?.let { it[DayKey.key(day, calendar)] ?: emptyList() }

    companion object
}

/** Swift's `WidgetStore`: what the widgets read from the app's stores. */
object WidgetStore {
    /**
     * Today's and tomorrow's ToDos and memos, and the events around [now] as the app shows them: the cache with
     * unsent changes on top, visible calendars only. A null store is one that would not open; unlike Swift, a cache
     * that fails while being read is [WidgetData.State.UNAVAILABLE] too (Swift reads a failed fetch as no accounts).
     */
    fun load(now: Instant, calendar: SimplifyCalendar, cache: CalendarCacheStore?, diary: DiaryStore?,
             pending: List<PendingWrite>, defaults: Defaults): WidgetData {
        val days = (0..1L).map { calendar.addDays(now, it) }
        val todos = diary?.let { store ->
            days.associate { day -> Period(day, PeriodScope.DAY, calendar).let { it.key to (runCatching { Todos.entries(it, store) }.getOrNull() ?: emptyList()) } }
        }
        // A store that cannot be read says so, rather than showing an empty memo.
        val memos = diary?.let { store ->
            days.associate { day -> DayKey.key(day, calendar) to (WidgetMemo.load(day, calendar, store) ?: return@let null) }
        }
        val patterns = SharedSettings.showsPatterns(defaults)
        cache ?: return WidgetData(WidgetData.State.UNAVAILABLE, todos = todos, showsPatterns = patterns, memos = memos)
        return runCatching {
            val accounts = cache.accounts()
            if (accounts.isEmpty()) return WidgetData(WidgetData.State.NO_ACCOUNTS, todos = todos, showsPatterns = patterns, memos = memos)
            val reminderAccounts = accounts.filter { it.provider == CalendarProviderKind.REMINDERS }.map { it.id }.toSet()
            val sources = cache.sources()
            val visible = sources.filter { it.isVisible }.map { it.id }.toSet()
            val styles = CalendarStyles.all(defaults)
            val keys = CalendarKey.keys(sources, accounts)
            val calendars = sources.reversed().associate {
                it.id to WidgetCalendar((CalendarStyles.style(it.id, keys[it.id], styles) ?: CalendarStyle()).look(it.palette, it.isHoliday),
                    isReminderList = it.accountID in reminderAccounts, isHoliday = it.isHoliday, name = it.name)
            }
            val waiting = pending.filter { it.isWaiting || it.isSent }
            val snapshots = PendingOverlay.apply(waiting, CalendarCache.visibleSnapshots(cache), calendar)
                .filter { it.sourceID in visible && (SharedSettings.showsCompletedReminders(defaults) || !it.isCompleted) }
            val occurrences = OccurrenceBuilder.occurrences(snapshots, range(now, calendar), calendar)
            WidgetData(WidgetData.State.READY, WidgetContent.events(occurrences, calendars), todos, patterns, memos)
        }.getOrElse { WidgetData(WidgetData.State.UNAVAILABLE, todos = todos, showsPatterns = patterns, memos = memos) }
    }

    /** A widget's checkbox when the app is not running: ticks or unticks the ToDo, and leaves Swift's note (a running Android app is told directly). */
    fun setTodo(id: java.util.UUID, done: Boolean, store: DiaryStore, defaults: Defaults) {
        Todos.setDone(id, done, store)
        SharedSettings.markDiaryChanged(defaults)
    }

    /** How far ahead the lists look for the next days with events. */
    const val COMING_DAYS = 7

    /**
     * The days the widgets can show from [now] until tomorrow ends: the month grids of today and tomorrow
     * (they differ on a month's last day), and the week of coming days the lists run on into, from tomorrow.
     */
    fun range(now: Instant, calendar: SimplifyCalendar): DateInterval {
        val tomorrow = calendar.addDays(calendar.startOfDay(now), 1)
        val first = MonthGrid(now, calendar).weeks.first().first()
        val last = MonthGrid(tomorrow, calendar).weeks.last().last()
        val gridEnd = calendar.addDays(last, 1)
        val weekAhead = calendar.addDays(tomorrow, 1L + COMING_DAYS)
        return DateInterval(first, maxOf(gridEnd, weekAhead))
    }
}
