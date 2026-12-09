package dev.yoom.simplify.core.store

import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.util.UUID

/** A day, week or month as the store names it, without a calendar. */
data class PeriodRef(val scope: PeriodScope, val key: String) {
    constructor(period: Period) : this(period.scope, period.key)

    fun period(calendar: SimplifyCalendar): Period? = Period.of(key, scope, calendar)
}

/** One row of a period's ToDo list: the ToDo itself, shown where it is filed or through a link. */
data class TodoEntry(
    val todoID: UUID,
    /** Null for the ToDo's own period, the link's id where it shows through "잇기". */
    val linkID: UUID?,
    val title: String,
    val isDone: Boolean,
    val label: Palette?,
    val order: Double,
    /** Where the ToDo is filed; "넘기기" moves this. */
    val home: PeriodRef,
    /** Every other period it shows in, its home included when this row is a link. */
    val elsewhere: List<PeriodRef>,
    val sourceNoteID: UUID?,
) {
    val id: UUID get() = linkID ?: todoID
    val isLink: Boolean get() = linkID != null
}

/** The store-free part of Swift's `Todos`; reading and changing ToDos comes with the Android store. */
object Todos {
    /** A row's order between its new neighbours: rows are ordered by fractional values, so moving one rewrites only it. */
    fun order(before: Double?, after: Double?): Double = when {
        before == null && after == null -> 1.0
        after == null -> before!! + 1
        before == null -> after - 1
        else -> (before + after) / 2
    }
}
