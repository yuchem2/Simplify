package dev.yoom.simplify.wide

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.calendar.EventText
import dev.yoom.simplify.core.calendar.UnsentWrites
import dev.yoom.simplify.core.calendar.isFailed
import dev.yoom.simplify.core.design.PanelLayout
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.calendar.FactIcon
import dev.yoom.simplify.phone.calendar.FactGlyph
import dev.yoom.simplify.phone.calendar.CalendarController
import dev.yoom.simplify.phone.calendar.WriteFailureToast
import dev.yoom.simplify.ui.AnchoredPop
import dev.yoom.simplify.ui.ButtonKind
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.SegmentedTabs
import dev.yoom.simplify.ui.SimplifyTheme
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.chevron
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.wide.calendar.MonthSheet
import dev.yoom.simplify.wide.calendar.MonthSheetMetrics
import dev.yoom.simplify.wide.calendar.WeekGrid
import dev.yoom.simplify.wide.calendar.WideCalendar
import dev.yoom.simplify.wide.calendar.YearGrid
import dev.yoom.simplify.wide.event.EventAnchors
import dev.yoom.simplify.wide.event.EventPopoverLayer
import dev.yoom.simplify.wide.event.LocalEventAnchors
import dev.yoom.simplify.wide.event.UnsentWritesList
import dev.yoom.simplify.wide.event.newEvent
import dev.yoom.simplify.wide.event.requestClosePopover
import dev.yoom.simplify.wide.panel.DayPanel
import dev.yoom.simplify.wide.settings.SettingsModal
import dev.yoom.simplify.wide.settings.closeSettings
import kotlin.math.ceil

/** The calendar's narrowest: seven of the smallest day cells with the sheet's padding (488 dp). */
val CALENDAR_MIN_WIDTH: Dp = MonthSheetMetrics.sheetPadding * 2 + MonthSheetMetrics.minCellWidth * 7

/**
 * From this width the Mac screen shows (Swift's `MainView.minWidth`): the spine, the narrowest panel and the
 * narrowest calendar, 790 dp. The Fold unfolded in landscape (932 dp) is past it, in portrait (704 dp) not.
 */
val WIDE_MIN_WIDTH: Dp = ceil(Metrics.lineSpine.value + PanelLayout.NORMAL_MIN + CALENDAR_MIN_WIDTH.value).dp

/**
 * The Mac's window on a wide screen (Swift's `MainView` as the iPad shows it): the top bar's controls in a row
 * ([MainTopBar]), then one sheet of paper: the calendar (its heading over the month, week or year) and the day
 * panel past an ink spine; a wide panel folds the calendar into a small month, and dragging the spine moves the
 * line between them. The event popover floats over the paper, settings over the whole dimmed screen.
 */
@Composable
fun MainView(app: PhoneApp, wide: WideModel) {
    val calendars = app.calendars
    val anchors = remember { EventAnchors() }
    // The month grid's weeks, or the whole year in the year view.
    LaunchedEffect(wide.shownRange) { calendars.show(wide.shownDays, wide.calendar) }
    BackHandler(enabled = wide.isModalOpen) { if (wide.isSettingsOpen) wide.closeSettings(calendars) else wide.requestClosePopover() }
    SimplifyTheme(showsPatterns = wide.showsPatterns) {
        CompositionLocalProvider(LocalEventAnchors provides anchors) {
            Box(Modifier.fillMaxSize().background(Ink.colors.paper).wideKeys(app, wide)) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    MainTopBar(app, wide)
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        Sheet(app, wide)
                        EventPopoverLayer(app, wide)
                        WriteFailureToast(app, Modifier.align(Alignment.BottomCenter))
                    }
                }
                // Over everything, top bar included, as the Mac's title bar dims under it.
                if (wide.isSettingsOpen) SettingsModal(app, wide)
            }
        }
    }
}

/** The paper: the calendar or the small month, the spine and the panel, with the shade line along its top. */
@Composable
private fun Sheet(app: PhoneApp, wide: WideModel) {
    val c = Ink.colors
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val space = PanelLayout.Space(maxWidth.value.toDouble(), CALENDAR_MIN_WIDTH.value.toDouble(), Metrics.lineSpine.value.toDouble())
        val isWide = wide.isPanelWide && !wide.isPanelHidden
        val panelWidth = PanelLayout.normalWidth(wide.panelWidth, space).dp
        val miniWidth = PanelLayout.miniWidth(wide.miniMonthWidth).dp
        val motion = tween<Float>(Metrics.motionPanel)
        Row(Modifier.fillMaxSize()) {
            if (isWide) {
                WideCalendar(app, wide, Modifier.width(miniWidth))
            } else {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    CalendarHeader(wide)
                    val content = Modifier.weight(1f)
                    when (wide.calendarView) {
                        WideModel.CalendarView.MONTH -> MonthSheet(app, wide, content)
                        WideModel.CalendarView.WEEK -> WeekGrid(app, wide, content)
                        WideModel.CalendarView.YEAR -> YearGrid(app, wide, content)
                    }
                }
            }
            AnimatedVisibility(
                !wide.isPanelHidden,
                if (isWide) Modifier.weight(1f) else Modifier,
                enter = slideInHorizontally(tween(Metrics.motionPanel)) { it } + fadeIn(motion),
                exit = slideOutHorizontally(tween(Metrics.motionPanel)) { it } + fadeOut(motion),
            ) {
                Row {
                    Box(Modifier.width(Metrics.lineSpine).fillMaxHeight().background(c.ink))
                    DayPanel(app, wide, if (isWide) Modifier.weight(1f) else Modifier.width(panelWidth))
                }
            }
        }
        // Where the paper meets the top bar.
        Box(Modifier.fillMaxWidth().height(Metrics.line).background(c.shade))
        if (!wide.isPanelHidden) {
            val calendarWidth = if (isWide) miniWidth else maxWidth - Metrics.lineSpine - panelWidth
            SpineHandle(wide, space, calendarWidth)
        }
    }
}

/**
 * A finger's reach either side of the spine; nothing is drawn until it is pressed. Dragging moves the panel's
 * edge, and past the calendar's narrowest folds the calendar into the small month (and back), as a Finder
 * sidebar folds. A double tap puts the width back to its default. The panel segments do the same from the top bar.
 */
@Composable
private fun SpineHandle(wide: WideModel, space: PanelLayout.Space, calendarWidth: Dp) {
    val reach = 12.dp
    val density = LocalDensity.current
    val current by rememberUpdatedState(space)
    val from by rememberUpdatedState(calendarWidth)
    var dragging by remember { mutableStateOf(false) }
    Box(
        Modifier.offset(x = calendarWidth - reach).width(Metrics.lineSpine + reach * 2).fillMaxHeight()
            .background(if (dragging) Ink.colors.hover.copy(alpha = 0.5f) else Color.Transparent)
            .pointerInput(Unit) {
                var start = 0.0
                var travel = 0f
                detectHorizontalDragGestures(
                    onDragStart = { start = from.value.toDouble(); travel = 0f; dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, amount ->
                    change.consume()
                    travel += amount
                    val x = start + with(density) { travel.toDp() }.value
                    // Only what changed, so a still finger writes nothing.
                    when (val place = PanelLayout.drag(x, wide.isPanelWide, current)) {
                        is PanelLayout.Place.Normal -> {
                            if (wide.isPanelWide) wide.isPanelWide = false
                            if (wide.panelWidth != place.panel) wide.panelWidth = place.panel
                        }
                        is PanelLayout.Place.Wide -> {
                            if (!wide.isPanelWide) wide.isPanelWide = true
                            if (wide.miniMonthWidth != place.mini) wide.miniMonthWidth = place.mini
                        }
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { if (wide.isPanelWide) wide.miniMonthWidth = null else wide.panelWidth = null })
            },
    )
}

/** The calendar's own heading on the paper: the year, month or week name, and ‹ 오늘 › to turn pages. */
@Composable
private fun CalendarHeader(wide: WideModel) {
    val c = Ink.colors
    val view = wide.calendarView
    val title = when (view) {
        WideModel.CalendarView.WEEK -> wide.shownWeek.title
        WideModel.CalendarView.MONTH -> wide.month.title
        WideModel.CalendarView.YEAR -> "${wide.shownYear}년"
    }
    val range = if (view == WideModel.CalendarView.WEEK) wide.shownWeek.rangeText else null
    Row(
        Modifier.fillMaxWidth().padding(start = MonthSheetMetrics.sheetPadding, end = MonthSheetMetrics.sheetPadding, top = Metrics.spaceXl, bottom = Metrics.spaceS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Sized for the widest title of the view so the heading never jumps while turning pages.
        Box(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
            val widest = when (view) { WideModel.CalendarView.WEEK -> "12월 5주차"; WideModel.CalendarView.MONTH -> "2026년 12월"; else -> "2026년" }
            TitleLine(widest, if (range == null) null else "10.25 – 10.31", Modifier.alpha(0f))
            TitleLine(title, range)
        }
        Row {
            DrawnButton("‹", { wide.turnPage(-1) }, Modifier.semantics { contentDescription = "이전 ${view.unit}" }, glyph = NAV_GLYPH)
            DrawnButton("오늘", { wide.goToToday() }, Modifier.offset(x = -Metrics.line))
            DrawnButton("›", { wide.turnPage(1) }, Modifier.offset(x = -Metrics.line * 2).semantics { contentDescription = "다음 ${view.unit}" }, glyph = NAV_GLYPH)
        }
    }
}

/** ‹ › as large as SF's `chevron.left` at 11 pt semibold. */
internal val NAV_GLYPH = chevron(11f).copy(fontWeight = FontWeight.W600)

@Composable
private fun TitleLine(title: String, range: String?, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM), verticalAlignment = Alignment.Bottom) {
        Text(title, style = TextStyleToken.title.style, maxLines = 1)
        range?.let { Text(it, Modifier.padding(bottom = 5.dp), style = TextStyleToken.meta.style, color = Ink.colors.inkSoft, maxLines = 1) }
    }
}

/**
 * The Mac's title bar controls in a row over the paper (Swift's `MainTopBar` and `MainBarControls`): 새 일정
 * at the calendar's edge, the view switch in the middle, the sync state and the panel segments at the panel's
 * edge. Drawn controls with rounded corners here only ([TITLE_BAR_RADIUS]), as the Mac's title bar buttons have.
 * They wait while settings or a popover is open, and step out of sight under settings.
 */
@Composable
fun MainTopBar(app: PhoneApp, wide: WideModel) {
    val calendars = app.calendars
    val shape = RoundedCornerShape(TITLE_BAR_RADIUS)
    val waiting = wide.isModalOpen
    Box(
        Modifier.fillMaxWidth().padding(horizontal = MonthSheetMetrics.sheetPadding, vertical = Metrics.spaceS)
            .alpha(if (wide.isSettingsOpen) 0f else 1f),
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Metrics.spaceL), verticalAlignment = Alignment.CenterVertically) {
            DrawnButton("+ 새 일정", { wide.newEvent(wide.selectedDay, calendars) }, kind = ButtonKind.Primary,
                enabled = !waiting && calendars.writableSources.isNotEmpty(), shape = shape)
            Box(Modifier.weight(1f))
            SyncStatus(app, enabled = !waiting) { wide.isSettingsOpen = true }
            PanelSegments(wide, enabled = !waiting)
        }
        SegmentedTabs(
            WideModel.CalendarView.entries.map { it to it.label }, wide.calendarView, { if (!waiting) wide.calendarView = it },
            Modifier.semantics { contentDescription = "보기" },
            disabled = if (waiting) WideModel.CalendarView.entries.toSet() else emptySet(), shape = shape,
        )
    }
}

/** The title bar controls' corners: the Mac's control size, and nowhere else in the app. */
val TITLE_BAR_RADIUS = 6.dp

/**
 * The calendars' state, a tap opening settings (Swift's `SyncStatusView`); while event changes have not reached
 * their calendar, `보내기 대기 n건` or `⚠ 보내지 못한 일정 n건` instead, listing them in a box under it.
 */
@Composable
private fun SyncStatus(app: PhoneApp, enabled: Boolean, openSettings: () -> Unit) {
    val calendars = app.calendars
    val c = Ink.colors
    val meta = TextStyleToken.meta.style
    if (calendars.showsUnsentWrites) {
        val failed = calendars.unsentWrites.count { it.isFailed }
        Box {
            Text(
                (if (failed > 0) "⚠ " else "") + UnsentWrites.label(calendars.unsentWrites),
                Modifier.plainClick(enabled) { calendars.showsUnsentList = !calendars.showsUnsentList }.padding(vertical = Metrics.spaceXs),
                style = meta.copy(fontWeight = if (failed > 0) FontWeight.W600 else FontWeight.W400),
            )
            AnchoredPop(calendars.showsUnsentList, { calendars.showsUnsentList = false }) { UnsentWritesList(app) }
        }
        return
    }
    val calendar = app.model.calendar
    fun synced(last: java.time.Instant?) = when {
        last == null -> "아직 맞추지 않음"
        java.time.Duration.between(last, java.time.Instant.now()).seconds < 60 -> "방금 맞춤"
        else -> "${EventText.shortClock(last, calendar)}에 맞춤"
    }
    val (text, color, tappable) = when (val status = calendars.status) {
        CalendarController.Status.NoAccounts -> Triple("+ 캘린더 연결", c.ink, true)
        CalendarController.Status.Syncing -> Triple("맞추는 중…", c.inkSoft, false)
        is CalendarController.Status.UpToDate -> Triple("계정 ${calendars.accounts.size}개 · ${synced(status.last)}", c.inkSoft, true)
        is CalendarController.Status.NeedsReauth -> Triple("⚠ ${status.email} 다시 연결 필요", c.error, true)
        is CalendarController.Status.Offline -> Triple("오프라인 · ${synced(status.lastSynced)}", c.inkSoft, false)
        is CalendarController.Status.Failed -> Triple("⚠ ${status.email} 동기화 실패", c.error, true)
    }
    Row(Modifier.plainClick(enabled && tappable, role = if (tappable) Role.Button else null, onClick = openSettings).padding(vertical = Metrics.spaceXs),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXs)) {
        // Swift's `arrow.triangle.2.circlepath` before the up-to-date line.
        if (calendars.status is CalendarController.Status.UpToDate) FactGlyph(FactIcon.REPEAT, color)
        Text(text, style = if (calendars.status == CalendarController.Status.NoAccounts) TextStyleToken.body.style else meta, color = color, maxLines = 1)
    }
}

/** 패널 숨기기 · 보통 · 넓게: bare segments, only the chosen one filled, each a window with the panel's part filled in. */
@Composable
private fun PanelSegments(wide: WideModel, enabled: Boolean) {
    val c = Ink.colors
    Row(Modifier.semantics { contentDescription = "패널" }, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceXxs)) {
        WideModel.PanelMode.entries.forEach { mode ->
            val isOn = mode == wide.panelMode
            val tint = if (isOn) c.onInk else if (enabled) c.ink else c.inkFaint
            Box(
                Modifier.size(36.dp, 28.dp).clip(RoundedCornerShape(TITLE_BAR_RADIUS)).background(if (isOn) c.selection else Color.Transparent)
                    .plainClick(enabled, role = Role.Tab) { wide.panelMode = mode }
                    .semantics { contentDescription = mode.label; selected = isOn },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(18.dp, 12.dp)) {
                    val filled = when (mode) { WideModel.PanelMode.HIDDEN -> 0f; WideModel.PanelMode.NORMAL -> 6.dp.toPx(); WideModel.PanelMode.WIDE -> 12.dp.toPx() }
                    drawRect(tint, Offset(size.width - filled, 0f), Size(filled, size.height))
                    val e = Metrics.lineMark.toPx()
                    drawRect(tint, Offset(e / 2, e / 2), Size(size.width - e, size.height - e), style = Stroke(e))
                }
            }
        }
    }
}
