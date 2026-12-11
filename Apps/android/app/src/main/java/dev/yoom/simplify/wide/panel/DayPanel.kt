package dev.yoom.simplify.wide.panel

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.core.calendar.EventText
import dev.yoom.simplify.core.calendar.OccurrenceBuilder
import dev.yoom.simplify.core.design.DayPanelText
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.TodoEntry
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.PhoneSample
import dev.yoom.simplify.phone.calendar.CalendarController
import dev.yoom.simplify.phone.memo.PhoneMemos
import dev.yoom.simplify.ui.ButtonKind
import dev.yoom.simplify.ui.DayStrip
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Mark
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.SegmentedTabs
import dev.yoom.simplify.ui.StripItem
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.ui.system
import dev.yoom.simplify.wide.WideModel
import dev.yoom.simplify.wide.event.EventAnchor
import dev.yoom.simplify.wide.event.eventAnchor
import dev.yoom.simplify.wide.event.newEvent
import dev.yoom.simplify.wide.calendar.movesEvent
import dev.yoom.simplify.wide.event.openEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID
import kotlin.math.max

/** The memo is never shorter than this; when events and ToDos leave less, the whole panel scrolls (Swift's `MemoStyle.minHeight`). */
private val MEMO_MIN_HEIGHT = 170.dp

/**
 * Below this the panel is short: with three events and three ToDos, what sits above the memo with the day strip
 * (about 550 dp) leaves it less than [MEMO_MIN_HEIGHT] + the foot's padding; more ToDos only make the panel scroll further. iPads on their side (about 760 dp)
 * and tablets upright stay above it and keep the Mac's layout.
 */
private val SHORT_PANEL = 740.dp

/** A short panel drops the day strip and its memo is at least this share of the panel (the whole panel scrolls). */
private const val SHORT_MEMO_SHARE = 0.4f

/**
 * The day panel past the spine (Swift's `DayPanel`, as the iPad shows it): 오늘·이번 주·이번 달 over the period's
 * name, the day strip, then its events, ToDos ([TodoList]) and memos ([MemoSection], the phone's `MemoBox` under
 * the Mac's tabs). A wide panel leaves the events to the small month. [modifier] carries its width.
 */
@Composable
fun DayPanel(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    val c = Ink.colors
    val memos = app.memos
    val period = wide.panelPeriod
    val facts = rememberPanelFacts(app, period)
    val memo = remember(memos) { PanelMemoState(memos) }
    // The iPad's memo: its editor is up, or 찾기 under it.
    var writing by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    var pop by remember { mutableStateOf<PanelPop?>(null) }
    // The panel scrolls as one: the ToDos and the memo stand at their full height, nothing scrolls inside them.
    val scroll = rememberScrollState()
    // The memo's format or 찾기 bar, pinned under the scroll: always in view, and what scrolls ends above it.
    val bar = remember { mutableStateOf<(@Composable () -> Unit)?>(null) }

    // Another day or scope: writing ends, every pop closes and the panel goes back to its top; the period's memos are
    // opened here, since 모아 보기 draws a box only for the open memo, which a new period's memos do not hold until the period is opened.
    LaunchedEffect(period.key, period.scope, period.start, period.calendar.firstWeekday) {
        scroll.scrollTo(0)
        writing = false
        finding = false
        pop = null
        memo.leave()
        memos.open(period)
    }
    LaunchedEffect(Unit) { if (PhoneSample.shot == "wide-write") { delay(3000); writing = true } }

    var memoTop by remember { mutableStateOf(0.dp) }
    val content = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val density = LocalDensity.current

    BoxWithConstraints(modifier.fillMaxHeight().background(c.paper)) {
        // A short panel (the Fold open on its side) gives the memo the room the day strip would take.
        val isShort = maxHeight < SHORT_PANEL
        val memoMin = if (isShort) max(MEMO_MIN_HEIGHT.value, maxHeight.value * SHORT_MEMO_SHARE).dp else MEMO_MIN_HEIGHT
        Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.padding(start = Metrics.spaceXxl, end = Metrics.spaceXxl, top = Metrics.spaceXxl, bottom = Metrics.spaceM),
                verticalArrangement = Arrangement.spacedBy(Metrics.spaceL),
            ) {
                SegmentedTabs(
                    PeriodScope.entries.map { it to DayPanelText.scopeName(it, wide.selectedDay, wide.today, wide.calendar) },
                    wide.panelScope, { wide.panelScope = it }, fillsWidth = true,
                    marked = PeriodScope.entries.filter { Period(wide.selectedDay, it, wide.calendar).key in facts.memoKeys }.toSet(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(period.title, Modifier.weight(1f).semantics { heading() }, style = TextStyleToken.heading.style, maxLines = 1)
                    when {
                        period.scope == PeriodScope.WEEK -> Text(period.rangeText, style = TextStyleToken.meta.style, color = c.inkSoft)
                        period.scope == PeriodScope.MONTH -> Text(monthMeta(app.calendars, period, facts.tally), style = TextStyleToken.meta.style, color = c.inkSoft)
                        period.contains(wide.today) -> Tag("오늘")
                    }
                }
                if (period.scope == PeriodScope.DAY && !isShort) PanelDayStrip(app.calendars, period.start, period.contains(wide.today), wide.calendar)
            }

            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // The memo runs at least to the panel's foot, and is never shorter than it used to be; a longer one grows.
                val memoHeight = max(memoMin.value, (maxHeight - memoTop - Metrics.spaceXxl).value).dp
                // The keyboard or the bar came up (or grew) after the caret or 찾기's place was shown: shown again above them.
                LaunchedEffect(maxHeight) { if (writing || finding) memos.revealRequest++ }
                Column(
                    Modifier.fillMaxWidth().verticalScroll(scroll)
                        .padding(start = Metrics.spaceXxl, end = Metrics.spaceXxl, bottom = Metrics.spaceXxl)
                        .onGloballyPositioned { content[0] = it },
                    verticalArrangement = Arrangement.spacedBy(Metrics.spaceXxl),
                ) {
                    for (section in sections(period.scope, isWide = wide.isPanelWide && !wide.isPanelHidden)) {
                        Column(verticalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
                            when (section.kind) {
                                Kind.EVENTS -> {
                                    val writable = app.calendars.writableSources.isNotEmpty()
                                    SectionRule(section.title) {
                                        section.action?.let { DrawnButton(it, { wide.newEvent(period.start, app.calendars) }, kind = ButtonKind.Text, enabled = writable) }
                                    }
                                    if (period.scope == PeriodScope.WEEK) WeekEvents(app, wide, period)
                                    else DayEvents(app, wide, period.start, section.empty)
                                }
                                Kind.TODOS -> {
                                    SectionRule(section.title, detail = if (wide.isTodoFolded) DayPanelText.todoSummary(facts.todos) else null) {
                                        Box {
                                            DrawnButton("가져오기", {
                                                // Lines typed a moment ago are in the store before the list is read.
                                                memos.flush()
                                                pop = PanelPop.Importer(period)
                                            }, kind = ButtonKind.Text)
                                            ImportPop(pop as? PanelPop.Importer, app, wide) { pop = null }
                                        }
                                        FoldButton(wide.isTodoFolded) { wide.isTodoFolded = !wide.isTodoFolded }
                                    }
                                    if (!wide.isTodoFolded) TodoList(app, wide, period, facts, pop, { pop = it }) { notePeriod, note ->
                                        // Opens the memo a ToDo was made from: its period, and that memo among the period's.
                                        memos.open(notePeriod, note)
                                        wide.select(notePeriod.start)
                                        wide.panelScope = notePeriod.scope
                                    }
                                }
                                Kind.MEMO -> {
                                    SectionRule(section.title, lineWidth = if (writing || finding) Metrics.lineSpine else Metrics.line) {
                                        if (writing || finding) DrawnButton("완료", { finding = false; writing = false }, kind = ButtonKind.Text)
                                        MemoLayoutSwitch(wide.memoLayout) { finding = false; writing = false; memo.leave(); wide.memoLayout = it }
                                        if (wide.memoLayout == WideModel.MemoLayout.ALL) MemoAddButton { memo.newMemo() }
                                    }
                                    MemoSection(
                                        app, wide, period, memo, writing, { writing = it }, finding, { finding = it }, memoHeight, bar,
                                        Modifier.onGloballyPositioned { at ->
                                            val box = content[0] ?: return@onGloballyPositioned
                                            if (box.isAttached && at.isAttached) memoTop = with(density) { box.localPositionOf(at, Offset.Zero).y.toDp() }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            PinnedBar(bar)
        }
    }
}

/** Its own scope, so a new bar redraws only itself. */
@Composable
private fun PinnedBar(bar: State<(@Composable () -> Unit)?>) {
    bar.value?.invoke()
}

/** What the store says about the panel's period, read off the main thread and again whenever the diary changes. */
internal class PanelFacts(
    val todos: List<TodoEntry> = emptyList(),
    val memoKeys: Set<String> = emptySet(),
    /** The month's ToDos finished and in all. */
    val tally: Pair<Int, Int> = 0 to 0,
    /** Each ToDo's memo it was made from: that memo's period and its name beside it (null for a period's one unnamed memo). */
    val sources: Map<UUID, Pair<Period, String?>> = emptyMap(),
)

@Composable
private fun rememberPanelFacts(app: PhoneApp, period: Period): PanelFacts = produceState(PanelFacts(), app.model.diaryRevision, period, period.calendar) {
    value = withContext(Dispatchers.IO) {
        val store = app.services.diary
        runCatching {
            val todos = Todos.entries(period, store)
            val sources = todos.mapNotNull { it.sourceNoteID }.distinct().mapNotNull { id ->
                val note = Memos.note(id, store) ?: return@mapNotNull null
                val home = Period.of(note.periodKey, note.scope, period.calendar) ?: return@mapNotNull null
                val notes = Memos.notes(home, store)
                val unnamed = PhoneMemos.periodName(home.scope)
                val names = notes.zip(Memos.names(notes.map { it.title })).associate { (n, name) -> n.id to if (n.title.isEmpty()) unnamed else name }
                val name = names[id]?.takeUnless { notes.size == 1 && it == unnamed }
                id to (home to name)
            }.toMap()
            PanelFacts(todos, Memos.keys(store), if (period.scope == PeriodScope.MONTH) Todos.tally(period, store) else 0 to 0, sources)
        }.getOrDefault(PanelFacts())
    }
}.value

/** `일정 16 · 할 일 4/9`: the month's events, and its ToDos finished out of all. */
private fun monthMeta(calendars: CalendarController, month: Period, tally: Pair<Int, Int>): String {
    val ids = month.days.flatMap { day -> calendars.slots[day].orEmpty().map { it.occurrence.eventID } }.toSet()
    return "일정 ${ids.size} · 할 일 ${tally.first}/${tally.second}"
}

private enum class Kind { EVENTS, TODOS, MEMO }

private class Section(val title: String, val action: String?, val empty: String, val kind: Kind)

/** A wide panel leaves the events to the small month's list. */
private fun sections(scope: PeriodScope, isWide: Boolean): List<Section> {
    val all = when (scope) {
        PeriodScope.DAY -> listOf(
            Section("일정", "추가", "이날은 일정이 없어요.", Kind.EVENTS),
            Section("할 일", "가져오기", "할 일이 없어요.", Kind.TODOS),
            Section("메모", null, "이날의 메모를 적어 보세요.", Kind.MEMO),
        )
        PeriodScope.WEEK -> listOf(
            Section("이번 주 일정", null, "이번 주는 일정이 없어요.", Kind.EVENTS),
            Section("이번 주 할 일", "가져오기", "할 일이 없어요.", Kind.TODOS),
            Section("주간 메모", null, "이번 주 메모를 적어 보세요.", Kind.MEMO),
        )
        PeriodScope.MONTH -> listOf(
            Section("이번 달 할 일", "가져오기", "할 일이 없어요.", Kind.TODOS),
            Section("월간 메모", null, "이번 달 메모를 적어 보세요.", Kind.MEMO),
        )
    }
    return if (isWide) all.filter { it.kind != Kind.EVENTS } else all
}

/** The "할 일" rule's chevron: folds the list (rows and the add row) to its rule. Down while open, right while folded. */
@Composable
private fun FoldButton(isFolded: Boolean, toggle: () -> Unit) {
    val ink = Ink.colors.ink
    Box(
        Modifier.size(28.dp).plainClick(onClick = toggle).semantics {
            contentDescription = if (isFolded) "할 일 펼치기" else "할 일 접기"
            stateDescription = if (isFolded) "접힘" else "펼침"
        },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(10.dp)) {
            val u = size.width / 10
            val points = if (isFolded) listOf(3.5f to 1.5f, 7f to 5f, 3.5f to 8.5f) else listOf(1.5f to 3.5f, 5f to 7f, 8.5f to 3.5f)
            val path = androidx.compose.ui.graphics.Path().apply {
                points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * u, y * u) else lineTo(x * u, y * u) }
            }
            drawPath(path, ink, style = Stroke(Metrics.lineBox.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Square))
        }
    }
}

/** The day strip under the heading: the day's timed events from 9 to 24 o'clock, and the time now on today. */
@Composable
private fun PanelDayStrip(calendars: CalendarController, day: Instant, isToday: Boolean, calendar: SimplifyCalendar) {
    val now = if (isToday) minuteClock() else null
    fun minutes(date: Instant) = calendar.zoned(date).let { it.hour * 60 + it.minute }
    val items = calendars.slots[day].orEmpty().mapNotNull { slot ->
        val occurrence = slot.occurrence
        val source = calendars.sources[occurrence.sourceID]
        if (occurrence.isBand || source?.isHoliday == true) return@mapNotNull null
        val start = minutes(occurrence.start)
        // An event that runs past midnight fills the strip to its end.
        val end = if (calendar.date(occurrence.end) == calendar.date(day)) minutes(occurrence.end) else 24 * 60
        StripItem(occurrence.id, start, max(end, start + 15), source?.look ?: dev.yoom.simplify.core.calendar.CalendarLook(dev.yoom.simplify.core.design.Palette.GREY))
    }
    DayStrip(items, now?.let(::minutes), height = 34.dp, labels = true)
}

// Events

/** The chosen day's events: all-day first, then by time, each with its calendar; on today a now line between what is over and what is to come. */
@Composable
internal fun DayEvents(app: PhoneApp, wide: WideModel, day: Instant, empty: String) {
    val c = Ink.colors
    val slots = app.calendars.slots[day].orEmpty()
    if (slots.isEmpty()) {
        Text(empty, style = TextStyleToken.item.style, color = c.inkSoft)
        return
    }
    val now = if (wide.isToday(day)) minuteClock() else null
    val nowIndex = now?.let { DayPanelText.nowIndex(slots, it) }
    Column(verticalArrangement = Arrangement.spacedBy(Metrics.spaceXxs)) {
        slots.forEachIndexed { index, slot ->
            if (now != null && index == nowIndex) NowLine(EventText.clock(now, wide.calendar))
            key(slot.occurrence.id, day) { DayEventRow(app, wide, slot, day, isPast = now != null && !slot.occurrence.isBand && slot.occurrence.end <= now) }
        }
        if (now != null && nowIndex == slots.size) NowLine(EventText.clock(now, wide.calendar))
    }
}

@Composable
private fun DayEventRow(app: PhoneApp, wide: WideModel, slot: OccurrenceBuilder.Slot, day: Instant, isPast: Boolean) {
    val c = Ink.colors
    val occurrence = slot.occurrence
    val source = app.calendars.sources[occurrence.sourceID]
    val chosen = wide.selectedEventID == occurrence.id
    val color = if (chosen) c.onInk else if (isPast) c.inkSoft else titleColor(occurrence, source)
    val anchor = EventAnchor.row(occurrence.id, day, EventAnchor.Place.PANEL)
    val lift = with(LocalDensity.current) { MARK_LIFT.roundToPx() }
    Row(
        // After the tap, or the tap swallows the long press that lifts the row.
        Modifier.fillMaxWidth().pickedEvent(app, wide, occurrence, day, anchor).movesEvent(occurrence, day, app.calendars).padding(vertical = Metrics.spaceXs),
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM),
    ) {
        Text(DayPanelText.eventLabel(slot, day, wide.calendar), Modifier.width(58.dp).alignBy(FirstBaseline), style = TextStyleToken.meta.style,
            color = if (chosen) c.onInk else c.inkSoft, maxLines = 1)
        // Its middle on the middle of the first line's letters, as the 할 일 rows.
        Mark(source?.look?.ink, Modifier.alignBy { it.measuredHeight / 2 + lift }, size = 10.dp, shape = source?.look?.shape)
        TitleAndCalendar(
            occurrence.title, source?.name, color, if (chosen) c.onInk else c.inkSoft, occurrence.isCompleted,
            Modifier.weight(1f).alignBy(FirstBaseline),
        )
    }
}

/** Half the 14 sp title's capital height: how far above the baseline its letters' middle is. */
internal val MARK_LIFT = 5.dp

/**
 * A title that fits on one line keeps the calendar at the row's end; a longer one takes the whole width and the
 * calendar goes under it, so it never wraps in a narrow panel. Reports the title's first baseline.
 */
@Composable
private fun TitleAndCalendar(title: String, calendar: String?, color: androidx.compose.ui.graphics.Color, soft: androidx.compose.ui.graphics.Color,
                             isCompleted: Boolean, modifier: Modifier) {
    val style = TextStyleToken.item.style.copy(textDecoration = if (isCompleted) TextDecoration.LineThrough else null)
    Layout(
        content = {
            Text(title, style = style, color = color, maxLines = 1, softWrap = false)
            Text(title, style = style, color = color)
            Text(calendar ?: "", style = TextStyleToken.meta.style, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val gap = Metrics.spaceM.roundToPx()
        val name = measurables[2].measure(Constraints(maxWidth = width))
        val line = measurables[0].measure(Constraints())
        if (line.width + gap + name.width <= width) {
            val baseline = line[FirstBaseline]
            layout(width, max(line.height, name.height), mapOf(FirstBaseline to baseline)) {
                line.place(0, 0)
                name.place(width - name.width, baseline - name[FirstBaseline])
            }
        } else {
            val wrapped = measurables[1].measure(Constraints(maxWidth = width))
            val under = if (calendar == null) 0 else name.height + Metrics.spaceXxs.roundToPx()
            layout(width, wrapped.height + under, mapOf(FirstBaseline to wrapped[FirstBaseline])) {
                wrapped.place(0, 0)
                if (calendar != null) name.place(0, wrapped.height + Metrics.spaceXxs.roundToPx())
            }
        }
    }
}

/** The current time between today's events: the time, then an ink line with a dot. */
@Composable
private fun NowLine(time: String) {
    val now = Ink.colors.now
    Row(
        Modifier.height(TextStyleToken.meta.lineHeight.dp).clearAndSetSemantics { contentDescription = "지금 $time" },
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(time, Modifier.width(58.dp), style = TextStyleToken.meta.style.copy(fontWeight = FontWeight.W600), maxLines = 1)
        Box(Modifier.weight(1f).height(7.dp), contentAlignment = Alignment.CenterStart) {
            Box(Modifier.fillMaxWidth().height(Metrics.lineBox).background(now))
            Box(Modifier.offset(x = -3.dp).size(7.dp).clip(CircleShape).background(now))
        }
    }
}

/** The week's (or, beside a wide panel, the month's) events grouped by day, from its first day to its last. */
@Composable
internal fun WeekEvents(app: PhoneApp, wide: WideModel, week: Period) {
    val c = Ink.colors
    val calendars = app.calendars
    Column(verticalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
        week.days.forEachIndexed { index, day ->
            val slots = calendars.slots[day].orEmpty()
            val weekday = SimplifyCalendar.weekday(wide.calendar.date(day))
            val isToday = wide.isToday(day)
            val red = weekday == 1 || day in calendars.holidayDays
            if (index > 0) Box(Modifier.fillMaxWidth().height(Metrics.line).background(c.shade))
            Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
                Column(Modifier.width(44.dp)) {
                    Text("${wide.calendar.date(day).dayOfMonth}", style = TextStyleToken.date.style.copy(fontWeight = if (isToday) FontWeight.W700 else FontWeight.W600),
                        color = if (red) c.holiday else c.ink)
                    Text(SimplifyCalendar.weekdayName(weekday) + if (isToday) " · 오늘" else "", style = TextStyleToken.meta.style, color = c.inkSoft, maxLines = 1)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Metrics.spaceXxs)) {
                    if (slots.isEmpty()) Text("일정이 없어요.", style = TextStyleToken.body.style, color = c.inkSoft)
                    for (slot in slots) {
                        val occurrence = slot.occurrence
                        val source = calendars.sources[occurrence.sourceID]
                        val chosen = wide.selectedEventID == occurrence.id
                        val color = if (chosen) c.onInk else titleColor(occurrence, source)
                        Row(
                            Modifier.fillMaxWidth().pickedEvent(app, wide, occurrence, day, EventAnchor.row(occurrence.id, day, EventAnchor.Place.WEEK))
                                .padding(vertical = Metrics.spaceXxs),
                            horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Mark(source?.look?.ink, size = 10.dp, shape = source?.look?.shape)
                            Text(occurrence.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, color = color,
                                style = TextStyleToken.item.style.copy(textDecoration = if (occurrence.isCompleted) TextDecoration.LineThrough else null))
                            Spacer(Modifier.width(Metrics.spaceXs))
                            Text(DayPanelText.eventLabel(slot, day, wide.calendar), style = TextStyleToken.meta.style, color = if (chosen) c.onInk else c.inkSoft, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/** Red for public holidays, soft for completed reminders. */
@Composable
private fun titleColor(occurrence: EventOccurrence, source: CalendarController.Source?) = when {
    occurrence.isCompleted -> Ink.colors.inkSoft
    source?.isHoliday == true -> Ink.colors.holiday
    else -> Ink.colors.ink
}

/** A panel row that opens its event beside it; the picked one is filled with ink, as everywhere. */
@Composable
private fun Modifier.pickedEvent(app: PhoneApp, wide: WideModel, occurrence: EventOccurrence, day: Instant, anchor: String): Modifier =
    selectableRow(wide.selectedEventID == occurrence.id)
        .unsentOutline(app.calendars.isUnsent(occurrence))
        .eventAnchor(anchor)
        .plainClick { wide.openEvent(occurrence, day, anchor, app.calendars) }
        .semantics(mergeDescendants = true) { selected = wide.selectedEventID == occurrence.id }
