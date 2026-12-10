package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Where a value that a screen watches is kept: plain here, Compose state in the app. */
interface StateCells {
    fun <T> cell(initial: T): ReadWriteProperty<Any?, T>

    object Plain : StateCells {
        override fun <T> cell(initial: T): ReadWriteProperty<Any?, T> = object : ReadWriteProperty<Any?, T> {
            var value = initial
            override fun getValue(thisRef: Any?, property: KProperty<*>) = value
            override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) { this.value = value }
        }
    }
}

/**
 * What the event editor holds while an event is being made or changed (Swift's `EventEditorModel`, without
 * its saving phase, which is the screen's). [fields] lives in a [StateCells] cell so the screen redraws on change.
 */
class EventEditor private constructor(
    /** The occurrence being edited; null for a new event. */
    val occurrence: EventOccurrence?,
    val event: EventSnapshot?,
    val calendar: SimplifyCalendar,
    val initial: Fields,
    cells: StateCells,
) {
    enum class RepeatChoice {
        NONE, DAILY, WEEKLY, MONTHLY, YEARLY,
        /** A rule the presets do not cover (every other week, on two weekdays …); kept as it is unless changed. */
        CUSTOM;

        /** `매주 (수요일)`, `매월 (28일)` …, named after the day the event starts. */
        fun label(start: Instant, calendar: SimplifyCalendar): String = when (this) {
            NONE -> "안 함"
            DAILY -> "매일"
            WEEKLY -> "매주 (${EventText.format(start, "EEEE", calendar)})"
            MONTHLY -> "매월 (${EventText.format(start, "d일", calendar)})"
            YEARLY -> "매년 (${EventText.format(start, "M월 d일", calendar)})"
            CUSTOM -> "사용자 지정"
        }

        /** The engine's preset; null for "사용자 지정", which keeps the stored rule. */
        val preset: RepeatPreset?
            get() = when (this) {
                NONE -> RepeatPreset.NONE
                DAILY -> RepeatPreset.DAILY
                WEEKLY -> RepeatPreset.WEEKLY
                MONTHLY -> RepeatPreset.MONTHLY
                YEARLY -> RepeatPreset.YEARLY
                CUSTOM -> null
            }

        companion object {
            val presets = listOf(NONE, DAILY, WEEKLY, MONTHLY, YEARLY)

            /** The preset [recurrence] matches when it repeats every period on [start]'s own day; otherwise [CUSTOM]. */
            fun of(recurrence: dev.yoom.simplify.core.recurrence.Recurrence, start: Instant, calendar: SimplifyCalendar): RepeatChoice =
                when (RepeatPreset.matching(recurrence, start, calendar)) {
                    RepeatPreset.DAILY -> DAILY
                    RepeatPreset.WEEKLY -> WEEKLY
                    RepeatPreset.MONTHLY -> MONTHLY
                    RepeatPreset.YEARLY -> YEARLY
                    RepeatPreset.NONE, null -> CUSTOM
                }
        }
    }

    /** How the 반복 종료 row reads. */
    enum class EndKind(val label: String) { NEVER("안 함"), DATE("날짜"), COUNT("횟수") }

    data class Fields(
        val title: String = "",
        val isAllDay: Boolean = false,
        val start: Instant,
        /** Exclusive: an all-day event ends at midnight after its last day. */
        val end: Instant,
        val repeatChoice: RepeatChoice = RepeatChoice.NONE,
        val endKind: EndKind = EndKind.NEVER,
        /** The last day it may repeat on (midnight); used when [endKind] is [EndKind.DATE]. */
        val endDay: Instant,
        /** What the count box holds, as typed; used when [endKind] is [EndKind.COUNT]. */
        val endCount: String = "10",
        val sourceID: String,
        val location: String = "",
        val notes: String = "",
    ) {
        /** The fields with the end values the row does not show set aside, so picking 날짜 and going back to 안 함 is no change. */
        val compared: Fields
            get() {
                val shows = repeatChoice.preset?.let { it != RepeatPreset.NONE } ?: false
                val kind = if (shows) endKind else EndKind.NEVER
                return copy(
                    endKind = kind,
                    endDay = if (kind == EndKind.DATE) endDay else DISTANT_PAST,
                    // As a number: "010" is the 10 it was.
                    endCount = if (kind == EndKind.COUNT) endCount.trim().toIntOrNull()?.toString() ?: endCount else "",
                )
            }
    }

    var fields: Fields by cells.cell(initial)

    val isNew: Boolean get() = occurrence == null
    val isDirty: Boolean get() = fields.compared != initial.compared

    /** Part of a series, so a change asks how far it reaches. */
    val isRepeating: Boolean get() = event?.let(::isRepeating) ?: false
    /** A changed occurrence of a series has no rule of its own, so its repeat row is hidden. */
    val showsRepeat: Boolean get() = event?.recurringEventID == null
    /** 반복 종료 shows under a preset; a custom rule is kept as it is, end and all. */
    val showsEnd: Boolean get() = showsRepeat && fields.repeatChoice.preset.let { it != null && it != RepeatPreset.NONE }

    /** The repeat rule or where it ends changed: that cannot go on one occurrence alone. */
    val repeatChanged: Boolean get() = fields.repeatChoice != initial.repeatChoice || endChanged

    private val endChanged: Boolean
        get() {
            val now = fields.compared
            val before = initial.compared
            return Triple(now.endKind, now.endDay, now.endCount) != Triple(before.endKind, before.endDay, before.endCount)
        }

    /** Only where the series stops changed: that goes to the whole series without asking how far. */
    val changesOnlyEnd: Boolean
        get() {
            if (isNew || !endChanged || fields.repeatChoice != initial.repeatChoice) return false
            val rest = fields.copy(endKind = initial.endKind, endDay = initial.endDay, endCount = initial.endCount)
            return rest.compared == initial.compared
        }

    /** The end the row says, or null while the count box holds something other than 1–999. */
    val repeatEnd: RepeatEnd?
        get() = when (fields.endKind) {
            EndKind.NEVER -> RepeatEnd.Never
            EndKind.DATE -> RepeatEnd.Until(calendar.startOfDay(fields.endDay))
            EndKind.COUNT -> fields.endCount.trim().toIntOrNull()?.takeIf { it in RepeatEnd.counts }?.let { RepeatEnd.Count(it) }
        }

    /** Why the 반복 종료 row stops a save. */
    val endProblem: String?
        get() {
            if (!showsEnd) return null
            return when (fields.endKind) {
                EndKind.NEVER -> null
                EndKind.DATE -> if (calendar.startOfDay(fields.endDay) < calendar.startOfDay(fields.start)) "반복 종료일이 시작보다 빨라요." else null
                EndKind.COUNT -> if (repeatEnd == null) "반복 횟수는 1–999회로 적어 주세요." else null
            }
        }

    /** Why 저장 is off, when it is for a reason the person can fix. */
    val problem: String?
        get() = when {
            fields.end <= fields.start -> "끝이 시작보다 빨라요."
            endProblem != null -> endProblem
            fields.title.isBlank() -> "제목을 적으면 저장할 수 있어요."
            else -> null
        }

    fun canSave(isSaving: Boolean): Boolean = problem == null && !isSaving && (isNew || isDirty)

    /** 날짜 starts a month after the start, 횟수 at 10, unless the series already ended that way. */
    fun setEndKind(kind: EndKind) {
        if (kind == fields.endKind) return
        var f = fields
        if (kind == EndKind.DATE && initial.endKind != EndKind.DATE) f = f.copy(endDay = monthLater(f.start, calendar))
        if (kind == EndKind.COUNT && initial.endKind != EndKind.COUNT) f = f.copy(endCount = "10")
        if (kind == initial.endKind) f = f.copy(endDay = initial.endDay, endCount = initial.endCount)
        fields = f.copy(endKind = kind)
    }

    /**
     * What goes to the write engine. A change starts from the stored event, so what the editor does not show
     * (its zone, a richer repeat rule) stays as it was.
     */
    fun draft(): EventDraft {
        val event = event
        val occurrence = occurrence
        val draft = if (event != null && occurrence != null) EventDraft.editing(event, occurrence.start, calendar)
        else EventDraft("", false, fields.start, fields.end)
        draft.title = fields.title.trim()
        draft.isAllDay = fields.isAllDay
        draft.start = fields.start
        draft.end = fields.end
        draft.location = fields.location.trim().ifEmpty { null }
        draft.notes = fields.notes.trim().ifEmpty { null }
        // "사용자 지정" leaves the rule alone: the engine keeps a rule whose preset did not change.
        val preset = fields.repeatChoice.preset
        if (preset != null && showsRepeat) {
            draft.repeatRule = preset
            draft.repeatEnd = if (showsEnd) repeatEnd ?: RepeatEnd.Never else RepeatEnd.Never
        }
        return draft
    }

    // Changing times

    /** Moving the start carries the end along, so the event keeps its length. */
    fun setStart(date: Instant) {
        // All-day events keep their count of days: across a daylight-saving change a day is 23 or 25 hours.
        if (fields.isAllDay) {
            fields = fields.copy(start = date, end = calendar.addDays(date, maxOf(calendar.daysBetween(fields.start, fields.end), 0).toLong()))
            return
        }
        val length = Duration.between(fields.start, fields.end)
        fields = fields.copy(start = date, end = date + maxOf(length, Duration.ZERO))
    }

    /** For an all-day event [day] is the last day; it ends at midnight after it. */
    fun setEndDay(day: Instant) {
        fields = fields.copy(end = if (fields.isAllDay) calendar.addDays(calendar.startOfDay(day), 1) else combine(day, fields.end))
    }

    fun setStartDay(day: Instant) = setStart(if (fields.isAllDay) calendar.startOfDay(day) else combine(day, fields.start))

    fun setAllDay(on: Boolean) {
        if (on == fields.isAllDay) return
        val firstDay = calendar.startOfDay(fields.start)
        fields = if (on) {
            val lastDay = calendar.startOfDay(maxOf(fields.start, fields.end.minusSeconds(1)))
            fields.copy(isAllDay = true, start = firstDay, end = calendar.addDays(lastDay, 1))
        } else if (!initial.isAllDay && calendar.startOfDay(initial.start) == firstDay) {
            // Back to a time: the original one when there was one, else 9 to 10 on the first day.
            fields.copy(isAllDay = false, start = initial.start, end = initial.end)
        } else {
            val nine = calendar.wallTime(calendar.date(firstDay), LocalTime.of(9, 0))
            fields.copy(isAllDay = false, start = nine, end = nine.plusSeconds(3600))
        }
    }

    /** The last day an all-day event covers. */
    val lastDay: Instant get() = calendar.addDays(fields.end, -1)

    /** [day]'s date at [time]'s hour and minute. */
    fun combine(day: Instant, time: Instant): Instant {
        val t = calendar.zoned(time).toLocalTime()
        return calendar.wallTime(calendar.date(day), LocalTime.of(t.hour, t.minute))
    }

    companion object {
        fun editing(occurrence: EventOccurrence, event: EventSnapshot, calendar: SimplifyCalendar, cells: StateCells = StateCells.Plain): EventEditor {
            // Providers show an untitled event as "(제목 없음)"; it must not be saved back as its title.
            var fields = Fields(
                title = if (occurrence.title == "(제목 없음)") "" else occurrence.title, isAllDay = occurrence.isAllDay,
                start = occurrence.start, end = occurrence.end, endDay = monthLater(occurrence.start, calendar),
                sourceID = occurrence.sourceID, location = occurrence.location ?: "", notes = event.notes ?: "",
            )
            val recurrence = event.recurrence
            if (event.recurrenceUnsupported) {
                fields = fields.copy(repeatChoice = RepeatChoice.CUSTOM)
            } else if (recurrence != null) {
                fields = fields.copy(repeatChoice = RepeatChoice.of(recurrence, occurrence.start, calendar))
                when (val end = RepeatEnd.of(event, calendar)) {
                    RepeatEnd.Never -> {}
                    is RepeatEnd.Until -> fields = fields.copy(endKind = EndKind.DATE, endDay = end.day)
                    is RepeatEnd.Count -> fields = fields.copy(endKind = EndKind.COUNT, endCount = end.count.toString())
                }
            }
            return EventEditor(occurrence, event, calendar, fields, cells)
        }

        /** A new event on [day], from the next full hour for an hour. */
        fun new(day: Instant, sourceID: String, calendar: SimplifyCalendar, now: Instant = Instant.now(), cells: StateCells = StateCells.Plain): EventEditor {
            val hour = minOf(calendar.zoned(now).hour + 1, 23)
            val start = calendar.wallTime(calendar.date(day), LocalTime.of(hour, 0))
            val fields = Fields(start = start, end = start.plusSeconds(3600), endDay = monthLater(start, calendar), sourceID = sourceID)
            return EventEditor(null, null, calendar, fields, cells)
        }

        fun monthLater(start: Instant, calendar: SimplifyCalendar): Instant =
            calendar.zoned(calendar.startOfDay(start)).plusMonths(1).toInstant()

        /** The series' first occurrence, where 이후 모든 일정 would be the whole series. */
        fun isFirstOccurrence(occurrence: EventOccurrence, event: EventSnapshot, calendar: SimplifyCalendar): Boolean {
            if (event.recurringEventID != null) return false
            val seriesStart = if (event.isAllDay) event.startDay?.let { DayKey.date(it, calendar) } else event.start
            return seriesStart?.let { Duration.between(it, occurrence.start).abs() < Duration.ofSeconds(1) } ?: false
        }

        fun isRepeating(event: EventSnapshot): Boolean =
            event.recurrence != null || event.recurrenceUnsupported || event.recurringEventID != null
    }
}
