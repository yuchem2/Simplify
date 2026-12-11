package dev.yoom.simplify.widget

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import dev.yoom.simplify.MainActivity
import dev.yoom.simplify.core.calendar.CalendarLook
import dev.yoom.simplify.core.mobile.AppLink
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.TodoEntry
import dev.yoom.simplify.core.widget.WidgetContent
import dev.yoom.simplify.core.widget.WidgetData
import dev.yoom.simplify.core.widget.WidgetEvent
import dev.yoom.simplify.core.widget.WidgetMemo
import dev.yoom.simplify.ui.DarkTokens
import dev.yoom.simplify.ui.LightTokens
import dev.yoom.simplify.ui.TokenColors
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.tint
import java.time.Instant
import java.util.UUID

// The phone widgets as PhoneWidgetViews.swift draws them: the Mac's frame C "lights off" (surface, a round mask,
// no lines) around the app's ink ledger. Taps open the app's tab for that day (AppLink).

private val pad = 14.dp

/** The token colours, light and dark (Swift's `WidgetInk` in full colour). */
internal object WidgetInk {
    private fun of(pick: TokenColors.() -> Color) = ColorProvider(LightTokens.pick(), DarkTokens.pick())
    val surface = of { widgetSurface }
    val nest = of { widgetNest }
    val ink = of { ink }
    val soft = of { inkSoft }
    val faint = of { inkFaint }
    val holiday = of { holiday }
    val onInk = of { onInk }
    val redTint = of { redTint }
    fun mark(look: CalendarLook) = ColorProvider(look.ink(LightTokens), look.ink(DarkTokens))
    fun tint(look: CalendarLook) = ColorProvider(look.tint(LightTokens), look.tint(DarkTokens))
}

private fun style(size: TextUnit, color: ColorProvider = WidgetInk.ink, weight: FontWeight = FontWeight.Normal, done: Boolean = false) =
    TextStyle(color = color, fontSize = size, fontWeight = weight, textDecoration = if (done) TextDecoration.LineThrough else null)

/** Gowun Batang on iOS; Glance cannot load the app's font files, so the system serif stands in. */
private fun display(size: TextUnit) = TextStyle(color = WidgetInk.ink, fontSize = size, fontFamily = FontFamily.Serif)

// What a moment says (Swift's `WidgetMoment` extensions)

private val WidgetMoment.date get() = calendar.date(now)
private val WidgetMoment.dayTitle get() = "${date.monthValue}월 ${date.dayOfMonth}일 ${SimplifyCalendar.weekdayName(SimplifyCalendar.weekday(date))}"
private val WidgetMoment.weekday get() = SimplifyCalendar.weekdayName(SimplifyCalendar.weekday(date)) + "요일"
private val WidgetMoment.todos get() = data.todos(now, calendar)?.let(WidgetContent::todoRows)

private fun WidgetMoment.monthDay(day: Instant) = calendar.date(day).let {
    "${it.monthValue}.${it.dayOfMonth} ${SimplifyCalendar.weekdayName(SimplifyCalendar.weekday(it))}"
}

/** `14:00`, or `종일` for an all-day event. */
private fun WidgetMoment.time(event: WidgetEvent): String =
    if (event.isBand) "종일" else event.start.atZone(calendar.zone).let { "%02d:%02d".format(it.hour, it.minute) }

/** What to say instead of events, or null when there are events to read. */
private val WidgetMoment.eventProblem get() = when (data.state) {
    WidgetData.State.READY -> null
    WidgetData.State.NO_ACCOUNTS -> "앱에서 캘린더를 연결하면 일정이 보여요"
    WidgetData.State.UNAVAILABLE -> "앱을 한 번 열면 일정을 다시 읽어요"
}

/** Today's events still to come, then the next days' when none are left: what 다음 일정 shows. */
private val WidgetMoment.next get() = WidgetContent.upNext(today, now, 2).ifEmpty { WidgetContent.upcoming(data.events, now, calendar, 2) }

@Composable
private fun open(url: String): Action =
    actionStartActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url), LocalContext.current, MainActivity::class.java))

@Composable
private fun WidgetMoment.link(tab: AppLink.Tab, day: Instant? = null, note: UUID? = null) =
    open(AppLink.url(tab, day ?: now, note = note, calendar = calendar))

// Parts

/** `12월 7일 월` in the nest-tone oval. */
@Composable
private fun Oval(text: String) {
    Box(GlanceModifier.background(WidgetInk.nest).cornerRadius(10.dp).padding(horizontal = 10.dp, vertical = 2.dp)) {
        Text(text, style = style(12.sp, weight = FontWeight.Medium), maxLines = 1)
    }
}

@Composable
private fun Section(text: String, modifier: GlanceModifier = GlanceModifier) =
    Text(text, modifier, style = style(11.sp, WidgetInk.soft, FontWeight.Medium), maxLines = 1)

@Composable
private fun Note(text: String, color: ColorProvider = WidgetInk.soft, modifier: GlanceModifier = GlanceModifier, size: TextUnit = 12.sp) =
    Text(text, modifier, style = style(size, color), maxLines = 2)

/**
 * A 7 dp mark, a time and a title on one line.
 * shortcut: the mark is a plain colour square even with 무늬 on (Glance draws no shapes without bitmaps); draw the shapes as bitmaps if wanted.
 */
@Composable
private fun Line(title: String, mark: CalendarLook? = null, time: String? = null, modifier: GlanceModifier = GlanceModifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (mark != null) {
            Box(GlanceModifier.size(7.dp).background(WidgetInk.mark(mark))) {}
            Spacer(GlanceModifier.width(6.dp))
        }
        if (time != null) {
            Text(time, style = style(12.sp, WidgetInk.soft), maxLines = 1)
            Spacer(GlanceModifier.width(6.dp))
        }
        Text(title, style = style(12.sp), maxLines = 1)
    }
}

/** A ToDo with its square box; with [action] the line ticks it in place. */
@Composable
private fun TodoLine(title: String, done: Boolean, action: Action?, modifier: GlanceModifier = GlanceModifier) {
    val row = if (action != null) modifier.clickable(action) else modifier
    Row(row.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(GlanceModifier.size(13.dp).background(WidgetInk.ink).padding(1.5.dp)) {
            Box(GlanceModifier.fillMaxSize().background(if (done) WidgetInk.ink else WidgetInk.surface), contentAlignment = Alignment.Center) {
                if (done) Text("✓", style = style(8.sp, WidgetInk.onInk, FontWeight.Bold))
            }
        }
        Spacer(GlanceModifier.width(6.dp))
        Text(title, style = style(12.sp, if (done) WidgetInk.soft else WidgetInk.ink, done = done), maxLines = 1)
    }
}

private fun tick(entry: TodoEntry): Action =
    actionRunCallback<ToggleTodo>(actionParametersOf(ToggleTodo.ID to entry.todoID.toString(), ToggleTodo.DONE to !entry.isDone))

private val gap = GlanceModifier.padding(top = 6.dp)

// Small

/** 다음 일정: the date, the next event's time large, it and the one after. */
class NextEventWidget : SimplifyWidget() {
    @Composable
    override fun Content(moment: WidgetMoment) {
        val next = moment.next
        val first = next.firstOrNull()
        Column(GlanceModifier.fillMaxSize().padding(pad)
            .clickable(moment.link(AppLink.Tab.CALENDAR, first?.let { moment.calendar.startOfDay(maxOf(it.start, moment.now)) }))) {
            Oval(moment.dayTitle)
            val problem = moment.eventProblem
            when {
                problem != null -> Note(problem, modifier = gap)
                first != null -> {
                    Text(moment.time(first), gap, style = display(30.sp), maxLines = 1)
                    Line(first.title, mark = first.look)
                    if (moment.calendar.startOfDay(first.start) != moment.calendar.startOfDay(moment.now) || first.isBand) {
                        Text(moment.monthDay(first.start), GlanceModifier.padding(top = 4.dp), style = style(11.sp, WidgetInk.soft))
                    }
                    next.getOrNull(1)?.let { Line(it.title, time = moment.time(it), modifier = gap) }
                }
                else -> Note("다가오는 일정이 없어요", modifier = gap)
            }
        }
    }
}

/** 오늘 할 일: today's ToDos, ticked in the widget. */
class TodayTodoWidget : SimplifyWidget() {
    @Composable
    override fun Content(moment: WidgetMoment) {
        val todos = moment.todos
        Column(GlanceModifier.fillMaxSize().padding(pad).clickable(moment.link(AppLink.Tab.TODO))) {
            Row {
                Section("오늘 할 일")
                if (!todos.isNullOrEmpty()) Section("${todos.count { !it.isDone }}개 남음", GlanceModifier.padding(start = 6.dp))
            }
            when {
                todos == null -> Note("할 일을 읽지 못했어요", modifier = gap)
                todos.isEmpty() -> Note("할 일이 없어요", modifier = gap)
                else -> {
                    val shown = todos.take(if (todos.size > 5) 4 else 5)
                    shown.forEach { TodoLine(it.title, it.isDone, tick(it), GlanceModifier.padding(top = 7.dp)) }
                    if (todos.size > shown.size) Text("+${todos.size - shown.size}개 더", GlanceModifier.padding(top = 7.dp), style = style(11.sp, WidgetInk.soft))
                }
            }
        }
    }
}

// Medium

/** 오늘: the date, 남은 일정 | 다가오는 일정. */
class TodayWidget : SimplifyWidget() {
    @Composable
    override fun Content(moment: WidgetMoment) {
        Row(GlanceModifier.fillMaxSize().padding(pad).clickable(moment.link(AppLink.Tab.CALENDAR))) {
            Column {
                Text("${moment.date.dayOfMonth}", style = display(40.sp), maxLines = 1)
                Box(GlanceModifier.padding(top = 4.dp)) { Oval(moment.weekday) }
            }
            Spacer(GlanceModifier.width(pad))
            val problem = moment.eventProblem
            if (problem != null) {
                Note(problem, modifier = GlanceModifier.defaultWeight())
                return@Row
            }
            Column(GlanceModifier.defaultWeight()) {
                Section("남은 일정")
                val left = WidgetContent.upNext(moment.today, moment.now, 5)
                if (left.isEmpty()) Note("없어요", modifier = GlanceModifier.padding(top = 5.dp))
                left.forEach { Line(it.title, mark = it.look, time = moment.time(it), modifier = GlanceModifier.padding(top = 5.dp)) }
            }
            Spacer(GlanceModifier.width(pad))
            Column(GlanceModifier.defaultWeight()) {
                Section("다가오는 일정")
                WidgetContent.upcoming(moment.data.events, moment.now, moment.calendar, 5)
                    .forEach { Line(it.title, time = moment.monthDay(it.start), modifier = GlanceModifier.padding(top = 5.dp)) }
            }
        }
    }
}

/** 오늘 메모: today's first memo, its first lines. */
class TodayMemoWidget : SimplifyWidget() {
    @Composable
    override fun Content(moment: WidgetMoment) {
        val memo = moment.data.memo(moment.now, moment.calendar)
        val line = GlanceModifier.padding(top = 4.dp)
        Column(GlanceModifier.fillMaxSize().padding(pad).clickable(moment.link(AppLink.Tab.MEMO, note = memo?.noteID))) {
            Section("오늘 메모 · ${memo?.name ?: WidgetMemo.DAY_NAME}")
            if (memo == null) {
                Note("메모를 읽지 못했어요", modifier = line)
                return@Column
            }
            if (memo.lines.isEmpty()) Note("오늘의 메모를 적어요", WidgetInk.faint, line)
            // As many lines as the widget's height holds (about 21 dp each under the 18 dp heading, with a little to spare), the last kept for `+ n줄 더`.
            val room = ((LocalSize.current.height - pad * 2 - 18.dp) / 22.dp).toInt().coerceAtLeast(1)
            val all = memo.lines.size + memo.more
            val rows = if (all > room) memo.lines.take(room - 1) else memo.lines
            rows.forEach { row ->
                when (val kind = row.kind) {
                    is WidgetMemo.Kind.Todo -> TodoLine(row.text, kind.isDone, null, line)
                    else -> Row(line, verticalAlignment = Alignment.CenterVertically) {
                        row.time?.let {
                            Text(it, style = style(12.sp, WidgetInk.soft), maxLines = 1)
                            Spacer(GlanceModifier.width(6.dp))
                        }
                        Text(row.text, style = style(12.sp, weight = if (kind == WidgetMemo.Kind.Heading) FontWeight.Bold else FontWeight.Normal), maxLines = 1)
                    }
                }
            }
            if (all > rows.size) Note("+ ${all - rows.size}줄 더", modifier = line)
        }
    }
}

// Large

/** 이번 달 with 다가오는 일정 and 오늘 할 일 under the ledger (iOS 보기 › 달력과 일정). */
class MonthWidget : SimplifyWidget() {
    @Composable
    override fun Content(moment: WidgetMoment) = MonthView(moment, titles = false)
}

/** 이번 달 · 달력만: the ledger alone, each day listing its titles (iOS 보기 › 달력만). */
class MonthCalendarWidget : SimplifyWidget() {
    @Composable
    override fun Content(moment: WidgetMoment) = MonthView(moment, titles = true)
}

@Composable
private fun MonthView(moment: WidgetMoment, titles: Boolean) {
    val side = if (titles) 8.dp else pad
    val top = if (titles) 12.dp else pad
    val bottom = if (titles) 10.dp else pad
    Column(GlanceModifier.fillMaxSize().padding(start = side, end = side, top = top, bottom = bottom).clickable(moment.link(AppLink.Tab.CALENDAR))) {
        Row(GlanceModifier.fillMaxWidth().padding(horizontal = if (titles) 4.dp else 0.dp, vertical = 0.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${moment.date.monthValue}월", style = display(22.sp), maxLines = 1)
            Spacer(GlanceModifier.defaultWeight())
            Oval("${moment.date.dayOfMonth}일 ${moment.weekday}")
        }
        // The ledger's height: what is left of the widget once the header (and the lists below) are taken.
        val lists = if (titles) 0.dp else 66.dp
        val ledgerHeight = LocalSize.current.height - top - bottom - 30.dp - lists
        Ledger(moment, titles, ledgerHeight, GlanceModifier.defaultWeight().padding(top = if (titles) 4.dp else 6.dp))
        if (titles) return@Column
        Row(GlanceModifier.fillMaxWidth().padding(top = 10.dp)) {
            Column(GlanceModifier.defaultWeight()) {
                Section("다가오는 일정")
                moment.eventProblem?.let { Note(it, modifier = GlanceModifier.padding(top = 4.dp), size = 11.sp) }
                WidgetContent.upcoming(moment.data.events, moment.now, moment.calendar, 2)
                    .forEach { Line(it.title, time = moment.monthDay(it.start), modifier = GlanceModifier.padding(top = 4.dp)) }
            }
            Spacer(GlanceModifier.width(10.dp))
            Column(GlanceModifier.defaultWeight()) {
                val todos = moment.todos ?: emptyList()
                Section("오늘 할 일 ${todos.count { !it.isDone }}")
                todos.take(2).forEach { TodoLine(it.title, it.isDone, tick(it), GlanceModifier.padding(top = 4.dp)) }
            }
        }
    }
}

/**
 * The month in the app's ledger rules, without weekend ground: 1.75 ink under the weekdays, 1 dp ink under
 * each week, a 3 dp ink bar over today's cell, red numbers for Sundays and holidays. With [titles] each day
 * lists its events ([WidgetContent.cellFit]), else a band and marks.
 */
@Composable
private fun Ledger(moment: WidgetMoment, titles: Boolean, height: Dp, modifier: GlanceModifier) {
    val weeks = WidgetContent.ledger(moment.now, moment.now,
        if (moment.data.state == WidgetData.State.READY) moment.data.events else emptyList(), moment.calendar)
    // Each week's cell, the weekday row (about 18 dp) and the rules aside.
    val cell = (height - 20.dp) / weeks.size - 1.dp
    Column(modifier.fillMaxWidth()) {
        Row(GlanceModifier.fillMaxWidth().padding(bottom = 2.dp)) {
            moment.calendar.weekdaysInOrder.forEach {
                Text(SimplifyCalendar.weekdayName(it), GlanceModifier.defaultWeight(),
                    style = style(11.sp, WidgetInk.soft).copy(textAlign = androidx.glance.text.TextAlign.Center))
            }
        }
        Rule(dev.yoom.simplify.ui.Metrics.lineSpine)
        weeks.forEach { week ->
            Column(GlanceModifier.fillMaxWidth().defaultWeight()) {
                Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
                    week.forEach { LedgerCell(it, titles, cell, open(AppLink.url(AppLink.Tab.CALENDAR, it.date, calendar = moment.calendar))) }
                }
                Rule(dev.yoom.simplify.ui.Metrics.line)
            }
        }
    }
}

@Composable
private fun Rule(thickness: Dp) = Box(GlanceModifier.fillMaxWidth().height(thickness).background(WidgetInk.ink)) {}

/**
 * One title line: 9 sp on 12.5 dp, grown with the phone's font size; the phone's own font (Samsung's, say) is often
 * taller than Roboto, and a shorter line cut the letters' tops and feet.
 */
@Composable
private fun titleLine(): Dp = 12.5.dp * maxOf(1f, LocalContext.current.resources.configuration.fontScale)

@Composable
private fun androidx.glance.layout.RowScope.LedgerCell(day: WidgetContent.LedgerDay, titles: Boolean, height: Dp, action: Action) {
    val color = if (!day.isInMonth) WidgetInk.faint else if (day.isRed) WidgetInk.holiday else WidgetInk.ink
    val number = style(if (titles) 12.sp else 11.sp, color, if (day.isToday) FontWeight.Bold else FontWeight.Normal)
    Box(GlanceModifier.defaultWeight().fillMaxHeight().clickable(action)) {
        if (titles) {
            val lines = ((height - 16.dp) / titleLine()).toInt().coerceIn(0, WidgetContent.MARK_LIMIT)
            val items = if (day.isInMonth) day.titled else emptyList()
            val (shown, more) = WidgetContent.cellFit(items.size, lines)
            Column(GlanceModifier.fillMaxSize().padding(top = 3.dp)) {
                Text("${day.number}", GlanceModifier.padding(start = 2.dp, bottom = 1.dp), style = number, maxLines = 1)
                items.take(shown).forEach { TitleItem(it) }
                if (more > 0) Text("+$more", GlanceModifier.padding(start = 1.dp), style = style(9.sp, WidgetInk.soft), maxLines = 1)
            }
        } else {
            Column(GlanceModifier.fillMaxSize().padding(start = 2.dp, end = 2.dp, top = 3.dp)) {
                Text("${day.number}", style = number, maxLines = 1)
                if (day.isInMonth) {
                    day.titled.firstOrNull { it.isBand }?.let { band ->
                        Box(GlanceModifier.fillMaxWidth().height(3.dp).background(if (band.isHoliday) WidgetInk.holiday else WidgetInk.mark(band.look))) {}
                        Spacer(GlanceModifier.height(2.dp))
                    }
                    Row {
                        day.marks.filter { !it.isBand }.forEach {
                            Box(GlanceModifier.size(5.dp).background(WidgetInk.mark(it.look))) {}
                            Spacer(GlanceModifier.width(2.dp))
                        }
                    }
                }
            }
        }
        if (day.isToday) Box(GlanceModifier.fillMaxWidth().height(3.dp).background(WidgetInk.ink)) {}
    }
}

/** A timed event: a 2 dp colour bar and its title. An all-day event or holiday: a pale band with a 2 dp line on its left. */
@Composable
private fun TitleItem(event: WidgetEvent) {
    val color = if (event.isHoliday) WidgetInk.holiday else WidgetInk.mark(event.look)
    val title = style(9.sp)
    val titleLine = titleLine()
    if (event.isBand) {
        Row(GlanceModifier.fillMaxWidth().height(titleLine).background(if (event.isHoliday) WidgetInk.redTint else WidgetInk.tint(event.look)),
            verticalAlignment = Alignment.CenterVertically) {
            Box(GlanceModifier.width(2.dp).fillMaxHeight().background(color)) {}
            Text(event.title, GlanceModifier.padding(start = 2.dp), style = title, maxLines = 1)
        }
    } else {
        Row(GlanceModifier.fillMaxWidth().height(titleLine).padding(start = 1.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(GlanceModifier.width(2.dp).height(9.dp).background(color)) {}
            Spacer(GlanceModifier.width(2.dp))
            Text(event.title, style = title, maxLines = 1)
        }
    }
}
