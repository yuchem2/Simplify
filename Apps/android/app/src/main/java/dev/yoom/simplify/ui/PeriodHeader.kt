package dev.yoom.simplify.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import dev.yoom.simplify.core.mobile.DayFollow
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.phone.PhoneModel

// Swift's `PeriodHeader`, `ScopeSegment` and `TodayButton` (Apps/iOS/RootView.swift): the header of 메모 and 할 일.

/**
 * ‹ the day, week or month › and the page's controls. 할 일 passes [PeriodScope.DAY] so it always steps
 * by the day, leaving 메모's scope alone.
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
    PageHeader(
        leading = { StepTitle(main, small, "이전 $unit", "다음 $unit") { model.step(it, shown) } },
        trailing = extra,
    )
}

/** 오늘 · 하루/주/달: the picked day need not be today. */
@Composable
fun ScopeSegment(model: PhoneModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXs)) {
        TodayButton(model)
        SegmentedTabs(
            listOf(PeriodScope.DAY to if (model.selectedDay == model.today) "오늘" else "하루", PeriodScope.WEEK to "주", PeriodScope.MONTH to "달"),
            selection = model.scope,
            onSelect = { model.scope = it },
            textSize = 12f,
        )
    }
}

/** 오늘 as one more square segment just before the header's segments, while the picked day is another; never shown as chosen. */
@Composable
fun TodayButton(model: PhoneModel) {
    if (model.selectedDay != model.today) {
        SegmentedTabs(listOf(true to "오늘"), selection = false, onSelect = { model.goToToday() }, textSize = 12f)
    }
}
