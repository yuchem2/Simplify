package dev.yoom.simplify.core.widget

import dev.yoom.simplify.core.sync.codePointCompare

import dev.yoom.simplify.core.calendar.CalendarLook
import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.period.MonthGrid
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.TodoEntry
import java.time.Instant

/** One event as a widget draws it: the occurrence with its calendar's colour and kind. */
data class WidgetEvent(
    val id: String,
    val title: String,
    val start: Instant,
    /** Exclusive. */
    val end: Instant,
    val isAllDay: Boolean,
    val isBand: Boolean,
    /** Its calendar's colour and shape, as picked in 설정 or following the provider. */
    val look: CalendarLook,
    /** From reminders: a round mark, due at [start]. */
    val isReminder: Boolean = false,
    /** From a holiday calendar: it reddens the date and stays out of the marks. */
    val isHoliday: Boolean = false,
    val isCompleted: Boolean = false,
    /** Its calendar's name and the event's place, for the lock screen line `업무 · 3층 회의실`. */
    val calendarName: String? = null,
    val location: String? = null,
) {
    /** In a palette colour with that colour's shape. */
    constructor(
        id: String, title: String, start: Instant, end: Instant, isAllDay: Boolean, isBand: Boolean, palette: Palette,
        isReminder: Boolean = false, isHoliday: Boolean = false, isCompleted: Boolean = false,
    ) : this(id, title, start, end, isAllDay, isBand, CalendarLook(palette), isReminder, isHoliday, isCompleted)

    /** Over by [now]: a timed event once it ends, a reminder once its time comes. Bands last the day. */
    fun isOver(now: Instant): Boolean = when {
        isBand -> end <= now
        isReminder -> start <= now
        else -> end <= now
    }
}

/** What a calendar contributes to a widget besides its events. */
data class WidgetCalendar(
    val look: CalendarLook,
    val isReminderList: Boolean = false,
    val isHoliday: Boolean = false,
    val name: String? = null,
)

/** Everything a widget shows at one moment, worked out from the stores' contents. Pure. */
object WidgetContent {
    /** One line of an agenda or schedule. */
    data class Row(val event: WidgetEvent, /** Over already; drawn faint. */ val isPast: Boolean)

    /** One day of the month ledger. */
    data class LedgerDay(
        val date: Instant,
        val number: Int,
        val isInMonth: Boolean,
        val isToday: Boolean,
        /** Sunday or a public holiday. */
        val isRed: Boolean,
        /** The first [MARK_LIMIT] of the day's events (holidays aside), in the order the day lists them. */
        val marks: List<WidgetEvent>,
        /** All the day's events, holidays aside. */
        val count: Int,
        val first: WidgetEvent?,
        /** The day's public holidays, which only turn the number red in the ledger with marks. */
        val holidays: List<WidgetEvent>,
        /** All the day's events, holidays aside, in the order the day lists them. */
        val events: List<WidgetEvent>,
    ) {
        /** What a titles-only cell lists: holidays, then all-day events, then timed ones, finished last. */
        val titled: List<WidgetEvent> get() = holidays + events
    }

    const val MARK_LIMIT = 3

    /** How many of a cell's [count] titles show in [lines] lines: all when they fit, otherwise one fewer and `+more` (4 → 2 and +2). */
    fun cellFit(count: Int, lines: Int = MARK_LIMIT): Pair<Int, Int> {
        if (count <= lines) return count to 0
        val shown = maxOf(0, lines - 1)
        return shown to count - shown
    }

    fun events(occurrences: List<EventOccurrence>, calendars: Map<String, WidgetCalendar>): List<WidgetEvent> =
        occurrences.map { occurrence ->
            val info = calendars[occurrence.sourceID] ?: WidgetCalendar(CalendarLook(Palette.BLUE))
            WidgetEvent(
                occurrence.id, occurrence.title, occurrence.start, occurrence.end, occurrence.isAllDay, occurrence.isBand, info.look,
                isReminder = info.isReminderList, isHoliday = info.isHoliday, isCompleted = occurrence.isCompleted,
                calendarName = info.name, location = occurrence.location,
            )
        }

    /** [day]'s events: bands covering it first (earlier, then longer), then the timed ones starting on it by time, unfinished before finished. */
    fun day(day: Instant, events: List<WidgetEvent>, calendar: SimplifyCalendar): List<WidgetEvent> {
        val start = calendar.startOfDay(day)
        val end = calendar.addDays(start, 1)
        val bands = events.filter { it.isBand && it.start < end && it.end > start }
            .sortedWith(compareBy<WidgetEvent> { it.start }.thenByDescending { it.end }.thenComparator { a, b -> codePointCompare(a.title, b.title) })
        val timed = events.filter { !it.isBand && it.start >= start && it.start < end }.sortedWith(byTime)
        val all = bands + timed
        return all.filter { !it.isCompleted } + all.filter { it.isCompleted }
    }

    /** The phone's 다가오는 일정: events of the days after today, unfinished and not holidays, the first [limit]. */
    fun upcoming(events: List<WidgetEvent>, now: Instant, calendar: SimplifyCalendar, limit: Int,
                 days: Int = WidgetStore.COMING_DAYS): List<WidgetEvent> {
        val today = calendar.startOfDay(now)
        val found = mutableListOf<WidgetEvent>()
        for (offset in 1..maxOf(1, days)) {
            if (found.size >= limit) continue
            val date = calendar.addDays(today, offset.toLong())
            // A band shows on the first of its days only.
            val list = timeOrdered(day(date, events, calendar))
                .filter { !it.isCompleted && !it.isHoliday && (!it.isBand || calendar.startOfDay(it.start) == date) }
                .filter { event -> found.none { it.id == event.id } }
            found += list.take(limit - found.size)
        }
        return found
    }

    /** The small widget's list: what is still to come today, timed events first. All-day ones show only when no timed one is left. */
    fun upNext(today: List<WidgetEvent>, now: Instant, limit: Int = 2): List<WidgetEvent> {
        val open = today.filter { !it.isCompleted && !it.isOver(now) }
        val timed = open.filter { !it.isBand }
        return (timed.ifEmpty { open }).take(limit)
    }

    /** A day's part of the agenda; today's has no heading of its own. */
    data class AgendaDay(val date: Instant, /** 0 for today, 1 for tomorrow, and so on. */ val offset: Int, val rows: List<Row>)

    /**
     * The agenda in [lines] lines: what is left of today, then the next days that have events, each under
     * its heading. A later day shows only with room for its heading and one event. When nothing comes
     * within [days], spare lines go to today's latest events that are over. The second value counts
     * today's events still to come that did not fit.
     */
    fun agenda(events: List<WidgetEvent>, now: Instant, calendar: SimplifyCalendar, lines: Int,
               days: Int = WidgetStore.COMING_DAYS): Pair<List<AgendaDay>, Int> {
        if (lines <= 0) return emptyList<AgendaDay>() to 0
        val today = calendar.startOfDay(now)
        val todays = timeOrdered(day(today, events, calendar))
        val coming = todays.filter { !it.isOver(now) }
        if (coming.size >= lines) {
            val shown = if (coming.size > lines) lines - 1 else lines
            return listOf(AgendaDay(today, 0, coming.take(shown).map { Row(it, false) })) to coming.size - shown
        }
        var room = lines - coming.size
        val later = mutableListOf<AgendaDay>()
        for (offset in 1..maxOf(1, days)) {
            if (room < 2) continue
            val date = calendar.addDays(today, offset.toLong())
            val list = timeOrdered(day(date, events, calendar).filter { !it.isCompleted })
            if (list.isEmpty()) continue
            val rows = list.take(room - 1).map { Row(it, false) }
            later += AgendaDay(date, offset, rows)
            room -= 1 + rows.size
        }
        val context = if (later.isEmpty() && room > 0) todays.filter { it.isOver(now) }.takeLast(room) else emptyList()
        val first = context.map { Row(it, true) } + coming.map { Row(it, false) }
        return ((if (first.isEmpty()) emptyList() else listOf(AgendaDay(today, 0, first))) + later) to 0
    }

    /** How tall each part of a schedule column is, in points, gaps included where they follow something. */
    data class ScheduleCosts(val heading: Double, val allDay: Double, val timed: Double, val more: Double, val gap: Double)

    /**
     * The medium widget's schedule column: what is left of today (no heading), then the next days within
     * [days] that have events, each under a heading, as many blocks as fit in [height]. A day is cut off
     * where the room ends and no later day follows it; the second value counts the events left out, and
     * the room for its line is kept free.
     */
    fun schedule(events: List<WidgetEvent>, now: Instant, calendar: SimplifyCalendar, height: Double, costs: ScheduleCosts,
                 days: Int = WidgetStore.COMING_DAYS): Pair<List<AgendaDay>, Int> {
        class DayList(val offset: Int, val date: Instant, val events: MutableList<WidgetEvent>)
        val today = calendar.startOfDay(now)
        val lists = mutableListOf<DayList>()
        for (offset in 0..maxOf(0, days)) {
            val date = calendar.addDays(today, offset.toLong())
            val list = timeOrdered(day(date, events, calendar)).filter { !it.isCompleted && (offset > 0 || !it.isOver(now)) }
            if (list.isNotEmpty()) lists += DayList(offset, date, list.toMutableList())
        }
        val total = lists.sumOf { it.events.size }
        fun cost(event: WidgetEvent) = costs.gap + if (event.isBand) costs.allDay else costs.timed

        val shown = mutableListOf<DayList>()
        var used = 0.0
        for (list in lists) {
            val heading = if (list.offset == 0) 0.0 else (if (shown.isEmpty()) 0.0 else costs.gap) + costs.heading
            val taken = mutableListOf<WidgetEvent>()
            var room = used + heading
            for (event in list.events) {
                if (room + cost(event) > height) break
                taken += event
                room += cost(event)
            }
            if (taken.isEmpty()) break
            shown += DayList(list.offset, list.date, taken)
            used = room
            if (taken.size < list.events.size) break
        }
        // Make room for the "그 밖에" line by giving back the last blocks.
        var count = shown.sumOf { it.events.size }
        while (count < total && used + costs.gap + costs.more > height && shown.isNotEmpty()) {
            val last = shown.removeAt(shown.size - 1)
            if (last.events.isEmpty()) break
            val event = last.events.removeAt(last.events.size - 1)
            used -= cost(event)
            count -= 1
            if (last.events.isEmpty()) {
                // A day without blocks goes, heading and all.
                if (last.offset > 0) used -= (if (shown.isEmpty()) 0.0 else costs.gap) + costs.heading
            } else {
                shown += last
            }
        }
        return shown.map { list -> AgendaDay(list.date, list.offset, list.events.map { Row(it, false) }) } to total - count
    }

    /** Bands first, then by start: the order a list reads in, finished or not. */
    internal fun timeOrdered(list: List<WidgetEvent>): List<WidgetEvent> = list.filter { it.isBand } + list.filter { !it.isBand }.sortedWith(byTime)

    /** The month ledger around [today]: whole weeks from the calendar's first weekday. */
    fun ledger(month: Instant, today: Instant, events: List<WidgetEvent>, calendar: SimplifyCalendar): List<List<LedgerDay>> {
        val grid = MonthGrid(month, calendar)
        val todayStart = calendar.startOfDay(today)
        // Only the events touching the grid, so each day sorts a handful rather than the whole range.
        val gridStart = grid.weeks.first().first()
        val gridEnd = calendar.addDays(grid.weeks.last().last(), 1)
        val shown = events.filter { it.start < gridEnd && maxOf(it.end, it.start.plusSeconds(1)) > gridStart }
        return grid.weeks.map { week ->
            week.map { date ->
                val list = day(date, shown, calendar)
                val own = list.filter { !it.isHoliday }
                val local = calendar.date(date)
                LedgerDay(
                    date = date, number = local.dayOfMonth, isInMonth = grid.isInMonth(date), isToday = date == todayStart,
                    isRed = SimplifyCalendar.weekday(local) == 1 || list.any { it.isHoliday },
                    marks = own.take(MARK_LIMIT), count = own.size, first = own.firstOrNull(),
                    holidays = list.filter { it.isHoliday }, events = own,
                )
            }
        }
    }

    /**
     * When a widget's content changes on its own: now, each start and end of the events of today and
     * tomorrow still ahead, and the next midnight. Sorted, without repeats; renew the timeline at [renewal].
     */
    fun timeline(now: Instant, events: List<WidgetEvent>, calendar: SimplifyCalendar, limit: Int = 60): List<Instant> {
        val midnight = calendar.addDays(calendar.startOfDay(now), 1)
        val horizon = renewal(now, calendar)
        val dates = mutableSetOf(now, midnight)
        for (event in events) {
            if (event.isBand) continue
            for (date in listOf(event.start, event.end)) if (date > now && date < horizon) dates += date
        }
        return dates.sorted().take(limit)
    }

    /** When to draw the widgets again by themselves: the first [timeline] moment after [now] (at the latest the next midnight). */
    fun nextChange(now: Instant, events: List<WidgetEvent>, calendar: SimplifyCalendar): Instant =
        timeline(now, events, calendar).firstOrNull { it > now } ?: renewal(now, calendar)

    /** The end of tomorrow: past it the data read at `now` has nothing to say. */
    fun renewal(now: Instant, calendar: SimplifyCalendar): Instant = calendar.addDays(calendar.startOfDay(now), 2)

    /** A day's ToDos for a widget: unfinished in their order, finished below. */
    fun todoRows(entries: List<TodoEntry>): List<TodoEntry> = entries.filter { !it.isDone } + entries.filter { it.isDone }

    private val byTime = compareBy<WidgetEvent> { it.start }.thenComparator { a, b -> codePointCompare(a.title, b.title) }
}
