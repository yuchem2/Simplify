package dev.yoom.simplify.ui

import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import dev.yoom.simplify.core.mobile.DayFollow
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.phone.PhoneModel

/** 오늘 as one more square segment just before the header's segments, while the picked day is another (Swift's `TodayButton`). */
@Composable
fun TodayButton(model: PhoneModel) {
    // Never shown as chosen; picking it goes back to today.
    if (model.selectedDay != model.today) SegmentedTabs(listOf(true to "오늘"), selection = false, onSelect = { model.goToToday() }, textSize = 12f)
}

/**
 * The header of 메모 and 할 일 (Swift's `PeriodHeader`): ‹ the day, week or month › and the page's controls.
 * 할 일 passes [PeriodScope.DAY] so it always steps by the day, leaving 메모's scope alone.
 */
@Composable
fun PeriodHeader(model: PhoneModel, scope: PeriodScope? = null, extra: @Composable RowScope.() -> Unit = {}) {
    val shown = scope ?: model.scope
    val (main, small) = DayFollow.title(model.selectedDay, shown, model.calendar)
    val unit = when (shown) {
        PeriodScope.DAY -> "날"
        PeriodScope.WEEK -> "주"
        PeriodScope.MONTH -> "달"
    }
    PageHeader(leading = { StepTitle(main, small, "이전 $unit", "다음 $unit") { model.step(it, shown) } }, trailing = extra)
}
