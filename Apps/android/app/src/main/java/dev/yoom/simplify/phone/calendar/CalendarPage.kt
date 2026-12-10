package dev.yoom.simplify.phone.calendar

import dev.yoom.simplify.phone.PhoneSample
import kotlinx.coroutines.delay
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import dev.yoom.simplify.core.calendar.CalendarLook
import dev.yoom.simplify.core.calendar.EventEditor
import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.core.calendar.EventText
import dev.yoom.simplify.core.calendar.OccurrenceBuilder
import dev.yoom.simplify.core.calendar.isFailed
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.mobile.DayFollow
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.PhoneModel
import dev.yoom.simplify.ui.ButtonKind
import dev.yoom.simplify.ui.DayStrip
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.Glyph
import dev.yoom.simplify.ui.GlyphKind
import dev.yoom.simplify.ui.Hairline
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Mark
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.PageHeader
import dev.yoom.simplify.ui.SegmentedTabs
import dev.yoom.simplify.ui.Spine
import dev.yoom.simplify.ui.StepTitle
import dev.yoom.simplify.ui.StripItem
import dev.yoom.simplify.ui.SwipeStep
import dev.yoom.simplify.ui.TodaySegment
import dev.yoom.simplify.ui.display
import dev.yoom.simplify.ui.dragEnded
import dev.yoom.simplify.ui.fixedSp
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.stepSwipe
import dev.yoom.simplify.ui.chevron
import dev.yoom.simplify.ui.system
import dev.yoom.simplify.ui.tapOnly
import dev.yoom.simplify.ui.tint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlin.math.floor

/**
 * 달력: the month grid with the picked day's events under it, or the week as seven day strips
 * (docs/MOBILE_SCREENS.md §1.1). ‹ › or a sideways swipe turns the month (the week in 주); a swipe up folds
 * the month to small cells and a long list, a pull down opens it again.
 */
@Composable
fun CalendarPage(app: PhoneApp) {
    val model = app.model
    val calendars = app.calendars
    var editor by remember { mutableStateOf<EventEditor?>(null) }
    // An event this phone cannot change, shown without the editor.
    var detail by remember { mutableStateOf<EventOccurrence?>(null) }
    val facts = rememberDiaryFacts(app)

    LaunchedEffect(model.month, model.calendar) { calendars.show(model.grid.weeks.flatten(), model.calendar) }

    fun open(occurrence: EventOccurrence) {
        val event = calendars.event(occurrence.eventID)
        if (!calendars.isWritable(occurrence.sourceID) || event == null) {
            detail = occurrence
            return
        }
        editor = EventEditor.editing(occurrence, event, model.calendar, ComposeCells)
    }

    fun newEvent() {
        val source = calendars.defaultSourceForNewEvent ?: calendars.writableSources.firstOrNull()?.second?.firstOrNull()?.id ?: return
        editor = EventEditor.new(model.selectedDay, source, model.calendar, cells = ComposeCells)
    }

    Column(Modifier.fillMaxSize()) {
        Header(app, ::newEvent)
        when (model.calendarMode) {
            PhoneModel.CalendarMode.MONTH -> MonthView(app, facts, ::open)
            PhoneModel.CalendarMode.WEEK -> {
                Spine()
                WeekList(app, facts, ::open)
            }
        }
    }
    LaunchedEffect(Unit) {
        if (PhoneSample.shot == "event") { delay(1000); newEvent() }
    }
    editor?.let { EventSheet(it, app) { editor = null } }
    detail?.let { EventDetailSheet(it, app) { detail = null } }
}

/** What the diary says about the shown days: read off the main thread, again whenever it changes. */
private class DiaryFacts(
    val memoKeys: Set<String> = emptySet(),
    /** Unfinished ToDos by period key. */
    val remaining: Map<String, Int> = emptyMap(),
    val memoCount: Int = 0,
    val todoDone: Int = 0,
    val todoTotal: Int = 0,
) {
    fun hasMemo(day: Instant, calendar: SimplifyCalendar) = Period(day, PeriodScope.DAY, calendar).key in memoKeys
    fun remaining(day: Instant, calendar: SimplifyCalendar) = remaining[Period(day, PeriodScope.DAY, calendar).key] ?: 0
}

@Composable
private fun rememberDiaryFacts(app: PhoneApp): DiaryFacts {
    val model = app.model
    val day = model.selectedDay
    val calendar = model.calendar
    val state = produceState(DiaryFacts(), model.diaryRevision, day, calendar) {
        value = withContext(Dispatchers.IO) {
            val diary = app.services.diary
            val period = Period(day, PeriodScope.DAY, calendar)
            val entries = Todos.entries(period, diary)
            DiaryFacts(Memos.keys(diary), Todos.remaining(diary), Memos.notes(period, diary).size, entries.count { it.isDone }, entries.size)
        }
    }
    return state.value
}

@Composable
private fun Header(app: PhoneApp, newEvent: () -> Unit) {
    val model = app.model
    val calendars = app.calendars
    val c = Ink.colors
    PageHeader(
        leading = {
            when (model.calendarMode) {
                PhoneModel.CalendarMode.MONTH -> {
                    val month = model.calendar.date(model.month.start)
                    StepTitle("${month.monthValue}월", "${month.year}", "지난달", "다음 달") { model.turnMonth(it) }
                }
                PhoneModel.CalendarMode.WEEK -> {
                    val (main, small) = DayFollow.title(model.selectedDay, PeriodScope.WEEK, model.calendar)
                    StepTitle(main, small, "지난주", "다음 주") { model.turnWeek(it) }
                }
            }
        },
        trailing = {
            if (calendars.showsUnsentWrites) UnsentButton(calendars)
            TodaySegment(model.selectedDay == model.today) { model.goToToday() }
            SegmentedTabs(listOf(PhoneModel.CalendarMode.MONTH to "월", PhoneModel.CalendarMode.WEEK to "주"), model.calendarMode,
                { model.calendarMode = it }, textSize = 12f)
            val enabled = calendars.writableSources.isNotEmpty()
            Box(Modifier.size(34.dp).plainClick(enabled) { newEvent() }.semantics { contentDescription = "일정 추가" }, contentAlignment = Alignment.Center) {
                val tint = if (enabled) c.ink else c.inkFaint
                Canvas(Modifier.size(14.dp)) {
                    val w = 1.5.dp.toPx()
                    drawLine(tint, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), w)
                    drawLine(tint, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), w)
                }
            }
        },
    )
}

/** The Mac's title-bar `UnsentWritesButton` in short: a sign and the count, opening the list. */
@Composable
private fun UnsentButton(calendars: CalendarController) {
    val c = Ink.colors
    val failed = calendars.unsentWrites.count { it.isFailed }
    val label = if (failed > 0) "보내지 못한 일정 ${failed}건" else "보내기 대기 ${calendars.unsentWrites.size}건"
    Row(
        Modifier.sizeIn(minWidth = 28.dp, minHeight = 34.dp).plainClick { calendars.showsUnsentList = true }.clearAndSetSemantics {
            contentDescription = label
            role = Role.Button
            onClick { calendars.showsUnsentList = true; true }
        },
        horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val style = system(12f, if (failed > 0) FontWeight.W600 else FontWeight.W400, tabular = true)
        val color = if (failed > 0) c.ink else c.inkSoft
        Text(if (failed > 0) "⚠" else "↻", style = style, color = color)
        Text("${if (failed > 0) failed else calendars.unsentWrites.size}", style = style, color = color)
    }
}

// Month

private val WEEKDAY_ROW = 20.dp
private val MIN_CELL = 54.dp
/** The title line, an event or two and 메모 · 할 일 stay in sight under the grid. */
private val DAY_SECTION_MIN = 160.dp

@Composable
private fun MonthView(app: PhoneApp, facts: DiaryFacts, open: (EventOccurrence) -> Unit) {
    val model = app.model
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val weeks = model.grid.weeks.size
        val chrome = WEEKDAY_ROW + Metrics.lineSpine
        // The grid takes what the picked day's list leaves, never under 54 a week; folded, the cells keep
        // that minimum. Only folding moves the height: a month of five or six weeks does not.
        val free = maxHeight - chrome - DAY_SECTION_MIN
        val openCell = max(MIN_CELL, floor((free / weeks - Metrics.line).value).dp)
        val folded = model.isMonthFolded
        val progress by animateFloatAsState(if (folded) 1f else 0f, tween(Metrics.motionPanel), label = "fold")
        val cell = lerp(openCell, MIN_CELL, progress)
        val list = rememberScrollState()
        val width = maxWidth
        Column(
            Modifier.fillMaxSize().dragEnded { dx, dy, startY ->
                // Up and down folds and opens; mostly sideways turns the month. Folded, a pull down opens
                // from the grid, or from the list once it is at its top.
                SwipeStep.of(dx.value, dy.value)?.let { model.turnMonth(it); return@dragEnded }
                if (abs(dy.value) <= 50 || abs(dy.value) <= abs(dx.value)) return@dragEnded
                val onGrid = startY < chrome + (cell + Metrics.line) * weeks
                if (dy < 0.dp && !folded) model.isMonthFolded = true
                else if (dy > 0.dp && folded && (onGrid || list.value == 0)) model.isMonthFolded = false
            },
        ) {
            MonthGrid(app, facts, cell, folded, width)
            DaySection(app, facts, list, folded, open, Modifier.weight(1f))
        }
    }
}

@Composable
private fun MonthGrid(app: PhoneApp, facts: DiaryFacts, cellHeight: Dp, folded: Boolean, width: Dp) {
    val model = app.model
    val c = Ink.colors
    val grid = model.grid
    // A seventh of the grid: 8.5 pt titles on a 6.1" phone, up to 10 pt on the widest.
    val titleSize = minOf(10f, maxOf(8f, (width - Metrics.spaceM * 2).value / 7 * 0.16f))
    Column(
        Modifier.padding(horizontal = Metrics.spaceM).semantics {
            customActions = listOf(
                CustomAccessibilityAction("지난달") { model.turnMonth(-1); true },
                CustomAccessibilityAction("다음 달") { model.turnMonth(1); true },
            )
        },
    ) {
        Row(Modifier.height(WEEKDAY_ROW), verticalAlignment = Alignment.CenterVertically) {
            model.calendar.weekdaysInOrder.forEach { weekday ->
                Text(SimplifyCalendar.weekdayName(weekday), Modifier.weight(1f), style = system(11f, FontWeight.W500).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                    color = if (weekday == 1) c.holiday else c.inkSoft)
            }
        }
        Spine()
        grid.weeks.forEach { week ->
            Row(Modifier.height(cellHeight)) {
                week.forEach { day ->
                    DayCell(app, day, grid.isInMonth(day), facts.hasMemo(day, model.calendar), facts.remaining(day, model.calendar),
                        cellHeight, folded, titleSize, Modifier.weight(1f))
                }
            }
            Box(Modifier.fillMaxWidth().height(Metrics.line).background(c.ink))
        }
    }
}

@Composable
private fun DayCell(
    app: PhoneApp, day: Instant, inMonth: Boolean, hasMemo: Boolean, todoCount: Int, height: Dp, folded: Boolean, titleSize: Float,
    modifier: Modifier,
) {
    val model = app.model
    val calendars = app.calendars
    val c = Ink.colors
    val slots = calendars.slots[day].orEmpty()
    val isRed = model.isRedDay(day) || day in calendars.holidayDays
    val isToday = day == model.today
    val isPicked = day == model.selectedDay
    val weekday = SimplifyCalendar.weekday(model.calendar.date(day))
    // One title line: 10 on 12.5, and smaller titles in proportion; under the 5 inset and the 16 date line.
    val titleLine = (titleSize * 1.25f).dp
    val fit = dev.yoom.simplify.core.widget.WidgetContent.cellFit(slots.size, maxOf(0, ((height - 23.dp) / titleLine).toInt()))
    val label = listOfNotNull(
        dev.yoom.simplify.ui.longDay(day, model.calendar), if (isToday) "오늘" else null,
        if (slots.isNotEmpty()) "일정 ${slots.size}개" else null, if (hasMemo) "메모 있음" else null,
        if (todoCount > 0) "할 일 ${todoCount}개" else null,
    ).joinToString(", ")
    Box(
        modifier.fillMaxHeight().background(if (weekday == 1 || weekday == 7) c.raised else c.paper).clipToBounds()
            .tapOnly { model.select(day) }
            .clearAndSetSemantics {
                contentDescription = label
                selected = isPicked
                role = Role.Button
                onClick { model.select(day); true }
            },
    ) {
        Column(Modifier.padding(top = 5.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.height(16.dp).padding(start = 5.dp, end = 3.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("${model.calendar.date(day).dayOfMonth}",
                    style = system(13f, if (!inMonth) FontWeight.W400 else if (isToday) FontWeight.W700 else FontWeight.W600, tabular = true),
                    color = if (!inMonth) c.inkFaint else if (isRed) c.holiday else c.ink, maxLines = 1, softWrap = false)
                if (hasMemo) Glyph(GlyphKind.PENCIL, c.inkSoft, 9.dp)
                Spacer(Modifier.weight(1f))
                if (todoCount > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                        Glyph(GlyphKind.CHECK, c.inkSoft, 8.dp, Metrics.lineBox)
                        Text("$todoCount", style = system(10f, tabular = true), color = c.inkSoft, maxLines = 1, softWrap = false)
                    }
                }
            }
            Column(Modifier.alpha(if (inMonth) 1f else Metrics.opacityOutOfMonth)) {
                if (folded) {
                    val timed = slots.filter { !it.occurrence.isBand }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        slots.filter { it.occurrence.isBand }.take(2).forEach { slot ->
                            Box(Modifier.fillMaxWidth().height(5.dp).background(look(calendars, slot).ink))
                        }
                        if (timed.isNotEmpty()) {
                            Row(Modifier.padding(start = 5.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                timed.take(4).forEach { slot -> Mark(look(calendars, slot).ink, size = 6.dp, outlined = false, shape = look(calendars, slot).shape) }
                            }
                        }
                    }
                } else {
                    slots.take(fit.first).forEach { CellRow(calendars, it, weekday == model.calendar.firstWeekday, titleSize, titleLine) }
                    if (fit.second > 0) {
                        Text("+${fit.second}개 더", Modifier.height(titleLine).padding(start = 5.dp), style = system(0f, tabular = true).copy(fontSize = fixedSp(titleSize)),
                            color = c.inkSoft, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
        if (isToday) Box(Modifier.fillMaxWidth().height(3.dp).background(c.ink))
        if (isPicked) Box(Modifier.fillMaxSize().border(2.dp, c.ink))
    }
}

private fun look(calendars: CalendarController, slot: OccurrenceBuilder.Slot): CalendarLook =
    calendars.sources[slot.occurrence.sourceID]?.look ?: CalendarLook(Palette.BLUE)

/**
 * As the Mac's month cell: a holiday in red letters; an all-day event a pale band with its colour on the
 * left (the title again only where a week starts); else a mark and the title.
 */
@Composable
private fun CellRow(calendars: CalendarController, slot: OccurrenceBuilder.Slot, weekStarts: Boolean, titleSize: Float, titleLine: Dp) {
    val c = Ink.colors
    val source = calendars.sources[slot.occurrence.sourceID]
    val look = look(calendars, slot)
    val done = slot.occurrence.isCompleted
    val color = if (done) c.inkSoft else if (source?.isHoliday == true) c.holiday else c.ink
    val style = system(0f).copy(fontSize = fixedSp(titleSize), letterSpacing = (-0.2).sp,
        textDecoration = if (done) TextDecoration.LineThrough else null)
    @Composable fun title(modifier: Modifier = Modifier) =
        Text(slot.occurrence.title, modifier, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    when {
        source?.isHoliday == true -> Box(Modifier.height(titleLine).padding(start = 5.dp), contentAlignment = Alignment.CenterStart) { title() }
        slot.occurrence.isBand -> {
            val starts = !slot.continuesFromPrevious
            // Run to the cell edges where the band goes on.
            Box(
                Modifier.padding(start = if (starts) 3.dp else 0.dp, end = if (slot.continuesToNext) 0.dp else 3.dp).padding(vertical = 0.5.dp)
                    .fillMaxWidth().heightIn(min = titleLine - 1.dp).background(look.tint),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (starts) Box(Modifier.width(2.dp).height(titleLine).background(look.ink))
                title(Modifier.padding(start = if (starts) 4.dp else 2.dp).alpha(if (starts || weekStarts) 1f else 0f))
            }
        }
        else -> Row(Modifier.height(titleLine).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Mark(look.ink, size = 5.dp, outlined = false, shape = look.shape)
            title()
        }
    }
}

// The picked day

/** Under the grid: the picked day's events, then 메모 n개 · 할 일 a/b, which opens 메모. */
@Composable
private fun DaySection(app: PhoneApp, facts: DiaryFacts, scroll: ScrollState, folded: Boolean, open: (EventOccurrence) -> Unit, modifier: Modifier) {
    val model = app.model
    val calendars = app.calendars
    val c = Ink.colors
    val slots = calendars.slots[model.selectedDay].orEmpty()
    val header: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(bottom = Metrics.spaceS)) {
            Text(dev.yoom.simplify.ui.longDay(model.selectedDay, model.calendar), style = system(12f, FontWeight.W600))
            Spacer(Modifier.weight(1f))
            if (slots.isNotEmpty()) Text("일정 ${slots.size}", style = system(12f), color = c.inkSoft)
        }
        if (calendars.accounts.isEmpty()) {
            Column(Modifier.padding(vertical = Metrics.spaceS), verticalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
                Text("설정에서 캘린더를 연결하면 일정이 보여요", style = system(14f), color = c.inkSoft)
                DrawnButton("설정 열기", { model.tab = PhoneModel.Tab.SETTINGS }, kind = ButtonKind.Plain)
            }
        } else if (slots.isEmpty()) {
            Text("일정 없음", Modifier.padding(vertical = Metrics.spaceS), style = system(14f), color = c.inkSoft)
        }
    }
    val row: @Composable (Int) -> Unit = { index ->
        val slot = slots[index]
        if (index > 0) Hairline()
        EventRow(slot.occurrence, calendars.sources[slot.occurrence.sourceID], model.calendar, calendars.isUnsent(slot.occurrence),
            Modifier.tapOnly { open(slot.occurrence) })
    }
    // A tap, not a click: a sideways swipe over it turns the month and never opens 메모.
    val summary: @Composable () -> Unit = {
        Column(Modifier.padding(top = Metrics.spaceS)) {
            Hairline()
            Row(
                Modifier.fillMaxWidth().tapOnly("이날 메모로") { model.scope = PeriodScope.DAY; model.tab = PhoneModel.Tab.MEMO }
                    .padding(vertical = Metrics.spaceM),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text("메모 ${facts.memoCount}개 · 할 일 ${facts.todoDone}/${facts.todoTotal}", style = system(14f, tabular = true))
                    Text("누르면 이날 메모로", style = system(12f), color = c.inkSoft)
                }
                Text("›", style = chevron(13f), color = c.inkSoft)
            }
        }
    }
    val inset = Modifier.padding(horizontal = Metrics.spaceXl).padding(top = Metrics.spaceM)
    if (folded) {
        Column(modifier.fillMaxWidth().verticalScroll(scroll).then(inset)) {
            header()
            slots.indices.forEach { row(it) }
            summary()
        }
    } else {
        // Open, the list holds still so a swipe up on it folds the month; what does not fit whole is told, not cut.
        FittingList(slots.size, header, row, summary, modifier.fillMaxWidth().clipToBounds().then(inset)) { hidden ->
            Column(Modifier.tapOnly("달 접기") { model.isMonthFolded = true }) {
                Hairline()
                Text("일정 ${hidden}개 더 · 위로 밀어 보기", Modifier.padding(vertical = Metrics.spaceS), style = system(12f), color = c.inkSoft)
            }
        }
    }
}

/**
 * [header], the [count] rows and [footer] top to bottom when they all fit; otherwise the rows that fit whole and
 * [more] with how many are left, so no row shows cut in half (docs/MOBILE_SCREENS.md §1.1).
 */
@Composable
private fun FittingList(count: Int, header: @Composable () -> Unit, row: @Composable (Int) -> Unit, footer: @Composable () -> Unit,
                        modifier: Modifier, more: @Composable (Int) -> Unit) {
    SubcomposeLayout(modifier) { constraints ->
        val loose = constraints.copy(minWidth = constraints.maxWidth, minHeight = 0, maxHeight = Constraints.Infinity)
        fun measure(key: Any, content: @Composable () -> Unit) = subcompose(key) { Column { content() } }.map { it.measure(loose) }
        val head = measure("header", header)
        val rows = (0 until count).map { measure("row$it") { row(it) } }
        val foot = measure("footer", footer)
        fun height(list: List<androidx.compose.ui.layout.Placeable>) = list.sumOf { it.height }
        val all = height(head) + rows.sumOf(::height) + height(foot)
        val placed = if (all <= constraints.maxHeight) head + rows.flatten() + foot else {
            val rest = measure("more") { more(count) }
            var room = constraints.maxHeight - height(head) - height(rest)
            val shown = rows.takeWhile { room -= height(it); room >= 0 }
            // Every row fits but not the summary under them: it waits for the fold, with nothing to tell.
            val tail = if (shown.size == count) emptyList() else measure("more-n") { more(count - shown.size) }
            head + shown.flatten() + tail
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            var y = 0
            placed.forEach { it.placeRelative(0, y); y += it.height }
        }
    }
}

/** `14:00 / 15:00 ■ 디자인 리뷰` with the place under it. */
@Composable
private fun EventRow(occurrence: EventOccurrence, source: CalendarController.Source?, calendar: SimplifyCalendar, isUnsent: Boolean, modifier: Modifier) {
    val c = Ink.colors
    Row(modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM + 2.dp)) {
        Text(
            if (occurrence.isBand) "종일" else "${EventText.shortClock(occurrence.start, calendar)}\n${EventText.shortClock(occurrence.end, calendar)}",
            Modifier.width(44.dp), style = system(12f, tabular = true), color = c.inkSoft,
        )
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Mark(source?.look?.ink, size = 8.dp, outlined = false, shape = source?.look?.shape)
                Text(occurrence.title, Modifier.weight(1f, fill = false),
                    style = system(14f).copy(textDecoration = if (occurrence.isCompleted) TextDecoration.LineThrough else null))
                if (isUnsent) Text("↻", style = system(10f), color = c.inkSoft)
            }
            occurrence.location?.takeIf { it.isNotEmpty() }?.let { Text(it, style = system(12f), color = c.inkSoft) }
        }
    }
}

// Week

/** A week as seven rows: the date, the day's bands, its 9–24 strip and a line of its times. */
@Composable
private fun WeekList(app: PhoneApp, facts: DiaryFacts, open: (EventOccurrence) -> Unit) {
    val model = app.model
    Column(
        Modifier.fillMaxSize().stepSwipe { model.turnWeek(it) }.verticalScroll(rememberScrollState()).semantics {
            customActions = listOf(
                CustomAccessibilityAction("지난주") { model.turnWeek(-1); true },
                CustomAccessibilityAction("다음 주") { model.turnWeek(1); true },
            )
        },
    ) {
        model.shownWeek.days.forEach { day ->
            WeekRow(app, day, facts.remaining(day, model.calendar), open)
            Hairline()
        }
    }
}

@Composable
private fun WeekRow(app: PhoneApp, day: Instant, todoCount: Int, open: (EventOccurrence) -> Unit) {
    val model = app.model
    val calendars = app.calendars
    val c = Ink.colors
    val slots = calendars.slots[day].orEmpty()
    val bands = slots.filter { it.occurrence.isBand }
    val timed = slots.filter { !it.occurrence.isBand }
    val weekday = SimplifyCalendar.weekday(model.calendar.date(day))
    val isToday = day == model.today
    val isRed = weekday == 1 || day in calendars.holidayDays
    // A band or the times line opens its event; the rest of the row picks the day.
    fun pick(occurrence: EventOccurrence) {
        model.select(day)
        open(occurrence)
    }
    Box(
        Modifier.fillMaxWidth().background(if (weekday == 1 || weekday == 7) c.raised else c.paper).tapOnly { model.select(day) }
            .semantics {
                selected = day == model.selectedDay
                customActions = slots.map { slot -> CustomAccessibilityAction("${slot.occurrence.title} 열기") { pick(slot.occurrence); true } }
            },
    ) {
        Row(Modifier.padding(horizontal = Metrics.spaceXl, vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
            Box(Modifier.width(44.dp)) {
                Column(Modifier.padding(top = if (isToday) 4.dp else 0.dp)) {
                    Text("${model.calendar.date(day).dayOfMonth}", style = display(20f), color = if (isRed) c.holiday else c.ink)
                    Text(SimplifyCalendar.weekdayName(weekday), style = system(11f, FontWeight.W500), color = c.inkSoft)
                }
                if (isToday) Box(Modifier.fillMaxWidth().height(3.dp).background(c.ink))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Metrics.spaceXs)) {
                bands.forEach { slot ->
                    val look = look(calendars, slot)
                    Box(Modifier.fillMaxWidth().heightIn(min = 18.dp).background(look.tint).tapOnly { pick(slot.occurrence) },
                        contentAlignment = Alignment.CenterStart) {
                        Box(Modifier.width(3.dp).height(18.dp).background(look.ink))
                        Text(slot.occurrence.title, Modifier.padding(start = 6.dp), style = system(12f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                TimesArea(app, timed, bandsOnly = bands.isNotEmpty(), isToday, todoCount, ::pick)
            }
        }
        if (day == model.selectedDay) Box(Modifier.matchParentSize().border(2.dp, c.ink))
    }
}

/** The strip and its line are one place to tap: one event opens, more ask which, none picks the day. */
@Composable
private fun TimesArea(app: PhoneApp, timed: List<OccurrenceBuilder.Slot>, bandsOnly: Boolean, isToday: Boolean, todoCount: Int, pick: (EventOccurrence) -> Unit) {
    val model = app.model
    val calendar = model.calendar
    val c = Ink.colors
    var asking by remember { mutableStateOf(false) }
    val tap = when (timed.size) {
        0 -> Modifier
        1 -> Modifier.tapOnly { pick(timed[0].occurrence) }
        else -> Modifier.tapOnly { asking = true }
    }
    val now = if (isToday) calendar.zoned(Instant.now()).let { it.hour * 60 + it.minute } else null
    Box {
        Column(tap, verticalArrangement = Arrangement.spacedBy(Metrics.spaceXs)) {
            DayStrip(timed.map { slot ->
                val start = calendar.zoned(slot.occurrence.start).let { it.hour * 60 + it.minute }
                val length = Duration.between(slot.occurrence.start, slot.occurrence.end).toMinutes().toInt()
                StripItem(slot.occurrence.id, start, start + maxOf(length, 15), look(app.calendars, slot))
            }, now)
            val line = buildAnnotatedString {
                if (timed.isEmpty()) append(if (bandsOnly) "" else "일정 없음")
                timed.forEachIndexed { index, slot ->
                    if (index > 0) append(" · ")
                    withStyle(SpanStyle(color = c.ink, fontWeight = FontWeight.W500)) { append(EventText.shortClock(slot.occurrence.start, calendar)) }
                    append(" ${slot.occurrence.title}")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(line, Modifier.weight(1f, fill = false), style = system(12f, tabular = true), color = c.inkSoft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (todoCount > 0) {
                    Text(" · ", style = system(12f), color = c.inkSoft)
                    Glyph(GlyphKind.CHECK, c.inkSoft, 9.dp, Metrics.lineBox)
                    Text("$todoCount", style = system(12f, tabular = true), color = c.inkSoft)
                }
            }
        }
        DropdownMenu(asking, { asking = false }, containerColor = c.paper) {
            timed.forEach { slot ->
                DropdownMenuItem(
                    text = { Text("${EventText.shortClock(slot.occurrence.start, calendar)} ${slot.occurrence.title}", style = system(15f)) },
                    onClick = { asking = false; pick(slot.occurrence) },
                )
            }
        }
    }
}
