package dev.yoom.simplify.core.mobile

import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.time.Instant

/** Short names for periods under ToDos and in 넘기기 (Swift's `TodoNames`). */
object TodoNames {
    /** `11/2`, `11월 1주차`, `11월`; today's day reads `11/6 오늘`. */
    fun short(period: Period, now: Instant = Instant.now()): String {
        val d = period.firstDay
        return when (period.scope) {
            PeriodScope.DAY -> "${d.monthValue}/${d.dayOfMonth}" + if (period.contains(now)) " 오늘" else ""
            PeriodScope.WEEK -> period.title
            PeriodScope.MONTH -> "${d.monthValue}월"
        }
    }

    /**
     * `11월 2일`, `11월 1주차`, `2026년 11월`, for lists that mix periods; the period holding today says so
     * after it (`11월 6일 · 오늘`, `11월 1주차 · 이번 주`, `2026년 11월 · 이번 달`).
     */
    fun long(period: Period, now: Instant = Instant.now()): String {
        val d = period.firstDay
        val name = if (period.scope == PeriodScope.DAY) "${d.monthValue}월 ${d.dayOfMonth}일" else period.title
        if (!period.contains(now)) return name
        return "$name · " + when (period.scope) {
            PeriodScope.DAY -> "오늘"
            PeriodScope.WEEK -> "이번 주"
            PeriodScope.MONTH -> "이번 달"
        }
    }

    /** The right column of a menu line: `11.4`, `11월 2주차`, `12월`. */
    fun menuDetail(period: Period): String {
        val d = period.firstDay
        return when (period.scope) {
            PeriodScope.DAY -> "${d.monthValue}.${d.dayOfMonth}"
            PeriodScope.WEEK -> period.title
            PeriodScope.MONTH -> "${d.monthValue}월"
        }
    }

    data class PassTarget(val name: String, val period: Period)

    /** 넘기기's quick choices, in groups: the next period of each size, then this row's own week and month. The period the row is in is left out. */
    fun passTargets(from: Period): List<List<PassTarget>> {
        val week = Period(from.start, PeriodScope.WEEK, from.calendar)
        val month = Period(from.start, PeriodScope.MONTH, from.calendar)
        return when (from.scope) {
            PeriodScope.DAY -> listOf(
                listOf(PassTarget("내일", from.advanced(1)), PassTarget("다음 주", week.advanced(1)), PassTarget("다음 달", month.advanced(1))),
                listOf(PassTarget("이번 주로", week), PassTarget("이번 달로", month)),
            )
            PeriodScope.WEEK -> listOf(
                listOf(PassTarget("다음 주", from.advanced(1)), PassTarget("다음 달", month.advanced(1))),
                listOf(PassTarget("이번 달로", month)),
            )
            PeriodScope.MONTH -> listOf(listOf(PassTarget("다음 달", from.advanced(1))))
        }
    }

    /** 할 일's group heads: `오늘` / `12월 7일`, `이번 주 · 12.6 – 12.12` / `12월 1주차`, `이번 달 · 12월` / `12월`. */
    fun groupTitle(day: Instant, scope: PeriodScope, today: Instant, calendar: SimplifyCalendar): String {
        val (main, small) = DayFollow.title(day, scope, calendar)
        if (!Period(day, scope, calendar).contains(today)) return main
        return when (scope) {
            PeriodScope.DAY -> "오늘"
            PeriodScope.WEEK -> "이번 주 · $small"
            PeriodScope.MONTH -> "이번 달 · $main"
        }
    }
}
