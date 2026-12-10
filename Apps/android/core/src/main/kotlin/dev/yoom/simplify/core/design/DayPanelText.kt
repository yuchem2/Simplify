package dev.yoom.simplify.core.design

import dev.yoom.simplify.core.calendar.EventText
import dev.yoom.simplify.core.calendar.OccurrenceBuilder
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.TodoEntry
import java.time.Instant
import java.time.temporal.ChronoUnit

/** The day panel's words (Swift's `DayPanel.scopeName`, `todoSummary` and `EventTime.label`). */
object DayPanelText {
    /**
     * `오늘`, `이번 주`, `이번 달` while the chosen day's day, week or month holds today; `일`, `주`, `월` otherwise.
     * Each on its own: a day last week reads `일 · 주 · 이번 달`.
     */
    fun scopeName(scope: PeriodScope, chosen: Instant, today: Instant, calendar: SimplifyCalendar): String {
        val holdsToday = Period(chosen, scope, calendar).contains(today)
        return when (scope) {
            PeriodScope.DAY -> if (holdsToday) "오늘" else "일"
            PeriodScope.WEEK -> if (holdsToday) "이번 주" else "주"
            PeriodScope.MONTH -> if (holdsToday) "이번 달" else "월"
        }
    }

    /** A folded list's count on its rule, `7 · 완료 2`, read as `할 일 7개, 완료 2개`; null for no ToDos. */
    fun todoSummary(rows: List<TodoEntry>): Pair<String, String>? {
        if (rows.isEmpty()) return null
        val done = rows.count { it.isDone }
        return "${rows.size} · 완료 $done" to "할 일 ${rows.size}개, 완료 ${done}개"
    }

    /** `오전 9:30` or `종일`; a band over several days reads `~ 30일` on its first day and `2일째`, `3일째` … after that. */
    fun eventLabel(slot: OccurrenceBuilder.Slot, day: Instant, calendar: SimplifyCalendar): String {
        val occurrence = slot.occurrence
        if (!occurrence.isBand) return EventText.clock(occurrence.start, calendar)
        if (slot.continuesFromPrevious) {
            return "${ChronoUnit.DAYS.between(calendar.date(occurrence.start), calendar.date(day)) + 1}일째"
        }
        if (!slot.continuesToNext) return "종일"
        return "~ ${calendar.date(occurrence.end.minusSeconds(1)).dayOfMonth}일"
    }

    /**
     * Where today's now line goes among [slots]: before the first event still to come; completed reminders trail
     * the list out of time order, so before them when nothing is left; at the end otherwise.
     */
    fun nowIndex(slots: List<OccurrenceBuilder.Slot>, now: Instant): Int {
        val next = slots.indexOfFirst { !it.occurrence.isBand && !it.occurrence.isCompleted && it.occurrence.start >= now }
        if (next >= 0) return next
        val completed = slots.indexOfFirst { it.occurrence.isCompleted }
        return if (completed >= 0) completed else slots.size
    }
}

/**
 * A memo's tab (하나씩) or header (모아 보기) dragged among its period's memos (Swift's `MemoReorder.slot`): the
 * gap nearest the pointer. Frames are in one space, in dp.
 */
object MemoReorder {
    enum class Axis { HORIZONTAL, VERTICAL }

    data class Frame(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val midX: Float get() = (left + right) / 2
        val midY: Float get() = (top + bottom) / 2
    }

    /** The index to move to (counted before the move) and the line drawn in the gap. */
    data class Slot(val index: Int, val line: Frame)

    /**
     * In 하나씩, among the tabs of the line the pointer is nearest (tabs wrap onto several lines), before the
     * first tab whose middle is past it; in 모아 보기, before the first memo whose middle is under it. Null when
     * that is [dragging]'s own place, where letting go moves nothing.
     */
    fun <T> slot(x: Float, y: Float, dragging: T, ids: List<T>, frames: Map<T, Frame>, axis: Axis, gap: Float): Slot? {
        val items = ids.mapIndexedNotNull { index, id -> frames[id]?.let { index to it } }
        val from = ids.indexOf(dragging)
        if (from < 0 || items.isEmpty()) return null
        val found = when (axis) {
            Axis.HORIZONTAL -> {
                // Tabs of one line share a bottom edge (the flow row lines them up by it).
                val lines = mutableListOf<MutableList<Pair<Int, Frame>>>()
                for (item in items) {
                    val last = lines.lastOrNull()?.lastOrNull()
                    if (last != null && kotlin.math.abs(last.second.bottom - item.second.bottom) < 2) lines.last().add(item) else lines.add(mutableListOf(item))
                }
                fun distance(row: List<Pair<Int, Frame>>): Float {
                    val top = row.minOf { it.second.top }
                    val bottom = row.maxOf { it.second.bottom }
                    return if (y < top) top - y else if (y > bottom) y - bottom else 0f
                }
                val row = lines.minBy(::distance)
                val top = row.minOf { it.second.top }
                val bottom = row.maxOf { it.second.bottom }
                val next = row.firstOrNull { x < it.second.midX }
                if (next != null) Slot(next.first, Frame(next.second.left - gap / 2 - 1, top, next.second.left - gap / 2 + 1, bottom))
                else row.last().let { (index, frame) -> Slot(index + 1, Frame(frame.right + gap / 2 - 1, top, frame.right + gap / 2 + 1, bottom)) }
            }
            Axis.VERTICAL -> {
                val left = items.minOf { it.second.left }
                val right = items.maxOf { it.second.right }
                val next = items.firstOrNull { y < it.second.midY }
                if (next != null) Slot(next.first, Frame(left, next.second.top - gap / 2 - 1, right, next.second.top - gap / 2 + 1))
                else items.last().let { (index, frame) -> Slot(index + 1, Frame(left, frame.bottom + gap / 2 - 1, right, frame.bottom + gap / 2 + 1)) }
            }
        }
        return if (found.index == from || found.index == from + 1) null else found
    }
}
