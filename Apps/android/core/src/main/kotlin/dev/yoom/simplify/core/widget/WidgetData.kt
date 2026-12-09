package dev.yoom.simplify.core.widget

import dev.yoom.simplify.core.calendar.DayKey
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

/** The store-free parts of Swift's `WidgetStore`. */
object WidgetStore {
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
