package dev.yoom.simplify.core.widget

import dev.yoom.simplify.core.calendar.DayKey
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.PeriodRef
import dev.yoom.simplify.core.store.TodoEntry
import java.time.Instant
import java.util.UUID

/** Example contents around [now], for the widget picker's preview. Never stored. */
fun WidgetData.Companion.sample(now: Instant = Instant.now(), calendar: SimplifyCalendar = SimplifyCalendar()): WidgetData {
    val today = calendar.startOfDay(now)
    fun at(day: Int, hour: Int, minute: Int = 0): Instant =
        calendar.zoned(today).plusDays(day.toLong()).plusHours(hour.toLong()).plusMinutes(minute.toLong()).toInstant()
    fun timed(title: String, day: Int, hour: Int, minute: Int = 0, minutes: Long = 60, palette: Palette, reminder: Boolean = false): WidgetEvent {
        val start = at(day, hour, minute)
        return WidgetEvent("$title@$day", title, start, if (reminder) start else start.plusSeconds(minutes * 60), false, false, palette, isReminder = reminder)
    }
    fun band(title: String, day: Int, days: Int, palette: Palette) =
        WidgetEvent("$title@$day", title, at(day, 0), at(day + days, 0), true, true, palette)
    val events = mutableListOf(
        timed("주간 스탠드업", 0, 9, 30, minutes = 30, palette = Palette.BLUE), timed("점심 미팅", 0, 12, palette = Palette.ORANGE),
        timed("디자인 시스템 정리 회의", 0, 14, minutes = 90, palette = Palette.BLUE),
        timed("영양제 주문", 0, 17, palette = Palette.YELLOW, reminder = true),
        timed("필라테스", 0, 19, 30, palette = Palette.GREEN), timed("독서 모임", 0, 21, palette = Palette.ORANGE),
        timed("건강검진", 3, 8, palette = Palette.ORANGE), timed("연말정산 서류", 4, 10, palette = Palette.YELLOW, reminder = true),
        band("UX 컨퍼런스", 9, 3, Palette.PURPLE), timed("사촌 결혼식", 12, 12, 30, palette = Palette.TEAL),
        timed("분기 회고", 17, 15, palette = Palette.BLUE), timed("대학 동기 저녁", 19, 18, 30, palette = Palette.ORANGE),
        timed("부모님 점심", 24, 11, palette = Palette.TEAL),
    )
    // A weekly standup and pilates, so the ledger has some rhythm.
    for (week in listOf(-21, -14, -7, 7, 14, 21)) {
        events += timed("주간 스탠드업", week, 9, 30, minutes = 30, palette = Palette.BLUE)
        events += timed("필라테스", week + 1, 19, 30, palette = Palette.GREEN)
    }
    val key = DayKey.key(today, calendar)
    fun todo(title: String, done: Boolean = false, label: Palette? = null) =
        TodoEntry(UUID.randomUUID(), null, title, done, label, 0.0, PeriodRef(PeriodScope.DAY, key), emptyList(), null)
    val todos = listOf(todo("분기 리포트 초안 보내기", label = Palette.PINK), todo("연휴 전 경비 정산"),
        todo("제주 숙소 체크인 확인", label = Palette.TEAL), todo("회의록 정리", done = true))
    val memo = WidgetMemo(null, WidgetMemo.DAY_NAME, listOf(
        WidgetMemo.Line(WidgetMemo.Kind.Plain, "08:30", "출근길에 견적서 금액 다시 확인"),
        WidgetMemo.Line(WidgetMemo.Kind.Todo(false), null, "견적서 보내기"),
        WidgetMemo.Line(WidgetMemo.Kind.Heading, null, "디자인 리뷰"),
        WidgetMemo.Line(WidgetMemo.Kind.Plain, "14:00", "아이폰은 아래 탭으로 넘기기로"),
    ), 4)
    return WidgetData(WidgetData.State.READY, events, mapOf(key to todos), memos = mapOf(key to memo))
}
