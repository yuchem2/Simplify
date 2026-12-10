package dev.yoom.simplify.core.store

import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.sync.SyncKind
import java.time.Instant
import java.util.UUID

// Swift's SwiftData models as they are now (schema V5), as plain rows a [DiaryStore] keeps. Every field
// has a default, as on Apple's side; rows point at each other by id, never through a relationship.

/** One memo of a day, week or month; a period may have several ([Memos]). */
data class DiaryNote(
    val id: UUID = UUID.randomUUID(),
    val scopeRaw: String = PeriodScope.DAY.raw,
    val periodKey: String = "",
    /** [MemoText]'s encoding; null for a memo with no words. */
    val body: ByteArray? = null,
    val updatedAt: Instant = Instant.now(),
    /** The name on its tab, as typed or given (`새 메모(1)`); empty for a memo from before a period could have several. */
    val title: String = "",
    /** When it was made, for the order of the period's tabs. */
    val createdAt: Instant = Instant.now(),
    /** Its place among the period's tabs once one of them was dragged ([Memos.move]); null until then. */
    val order: Double? = null,
) {
    val scope: PeriodScope get() = PeriodScope.of(scopeRaw) ?: PeriodScope.DAY

    // The body is bytes: equal by content, as Swift's `Data`.
    override fun equals(other: Any?): Boolean = other is DiaryNote && id == other.id && scopeRaw == other.scopeRaw &&
        periodKey == other.periodKey && body.contentEquals(other.body) && updatedAt == other.updatedAt &&
        title == other.title && createdAt == other.createdAt && order == other.order

    override fun hashCode(): Int = id.hashCode() * 31 + body.contentHashCode()

    companion object {
        fun of(period: Period, title: String = "", createdAt: Instant = Instant.now(), updatedAt: Instant = Instant.now()) =
            DiaryNote(scopeRaw = period.scope.raw, periodKey = period.key, title = title, createdAt = createdAt, updatedAt = updatedAt)
    }
}

/** A ToDo filed under one day, week or month. */
data class TodoItem(
    val id: UUID = UUID.randomUUID(),
    val title: String = "",
    val isDone: Boolean = false,
    val scopeRaw: String = PeriodScope.DAY.raw,
    val periodKey: String = "",
    /** Position within its period; fractional so a row can move between two others. */
    val order: Double = 0.0,
    /** A [dev.yoom.simplify.core.design.Palette] raw value, or null for no label. */
    val colorLabel: String? = null,
    /** The memo it was made from, if any. */
    val sourceNoteID: UUID? = null,
    val createdAt: Instant = Instant.now(),
    /** The last change, so another device's copy can be told older or newer. */
    val updatedAt: Instant = Instant.now(),
) {
    val scope: PeriodScope get() = PeriodScope.of(scopeRaw) ?: PeriodScope.DAY
}

/**
 * One more place a ToDo shows up besides its own period ("잇기"), pointing at it by id. A link whose
 * ToDo is gone (a sync race) is ignored.
 */
data class TodoLink(
    val id: UUID = UUID.randomUUID(),
    val todoID: UUID = UUID.randomUUID(),
    val scopeRaw: String = PeriodScope.DAY.raw,
    val periodKey: String = "",
    /** Position among that period's rows, in the same order space as [TodoItem.order]. */
    val order: Double = 0.0,
    val createdAt: Instant = Instant.now(),
    /** The last move, as on [TodoItem]. */
    val updatedAt: Instant = Instant.now(),
) {
    val scope: PeriodScope get() = PeriodScope.of(scopeRaw) ?: PeriodScope.DAY
}

/**
 * Something deleted on this device or another, kept with the time it went so a copy still on another
 * device is not brought back by the next sync. [key] is a ToDo's, link's or memo's id; tombstones from
 * before several memos per period name a memo by its period ([dev.yoom.simplify.core.sync.SyncKey.note]).
 * [kindRaw] stays as written, so a kind this version does not know is kept.
 */
data class SyncTombstone(val kindRaw: String, val key: String, val deletedAt: Instant) {
    val kind: SyncKind? get() = SyncKind.entries.firstOrNull { it.raw == kindRaw }
}
