package dev.yoom.simplify.wide.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.mobile.TodoNames
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.TodoEntry
import dev.yoom.simplify.core.store.TodoItem
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.AnchoredPop
import dev.yoom.simplify.ui.ButtonKind
import dev.yoom.simplify.ui.CheckBox
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.InkDatePicker
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.wide.WideModel

/** The panel's pops (Swift's `PanelPop`): 가져오기 and 넘기기 › 다른 날짜…. The memo's own pops are the phone memo box's sheets. */
internal sealed interface PanelPop {
    data class Importer(val period: Period) : PanelPop
    data class PickDay(val entry: TodoEntry, val from: Period) : PanelPop
}

private val POP_WIDTH = 316.dp

/** A group's small title in a pop, with its rule. */
@Composable
private fun PopGroup(title: String) =
    androidx.compose.foundation.layout.Box(Modifier.padding(start = Metrics.spaceM, end = Metrics.spaceM, top = Metrics.spaceS, bottom = Metrics.spaceXs)) { SectionRule(title) }

/** An ink line, then the pop's buttons. */
@Composable
private fun PopFoot(content: @Composable () -> Unit) {
    Column(Modifier.padding(top = Metrics.spaceS)) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(Metrics.line).background(Ink.colors.ink))
        Row(Modifier.fillMaxWidth().padding(start = Metrics.spaceXs, end = Metrics.spaceXs, top = Metrics.spaceM, bottom = Metrics.spaceXxs),
            horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM), verticalAlignment = Alignment.CenterVertically) { content() }
    }
}

/**
 * 가져오기 under its button (Swift's `ImportPop`): unfinished ToDos from other periods and ToDo lines in memos,
 * picked several at a time. 잇기 shows each here too; 넘기기 moves a ToDo's own period here. A memo line becomes
 * a new ToDo here either way, and a chip in its memo.
 */
@Composable
internal fun ImportPop(pop: PanelPop.Importer?, app: PhoneApp, wide: WideModel, close: () -> Unit) {
    AnchoredPop(pop != null, close) {
        val period = pop?.period ?: return@AnchoredPop
        var todos by remember { mutableStateOf(emptyList<TodoItem>()) }
        var lines by remember { mutableStateOf(emptyList<Memos.FoundLine>()) }
        val picked = remember { mutableStateListOf<String>() }
        // Read once, when the pop opens; picking does not move rows around.
        LaunchedEffect(Unit) { app.todos.candidates(period).let { (t, l) -> todos = t; lines = l } }
        fun lineKey(found: Memos.FoundLine) = "${found.note}:${found.line.line}"
        fun toggle(key: String) { if (key in picked) picked.remove(key) else picked.add(key) }
        fun finish(passing: Boolean) {
            val chosen = todos.filter { it.id.toString() in picked }
            if (passing) chosen.forEach { app.todos.pass(Todos.homeEntry(it), period) }
            app.todos.bring(if (passing) emptyList() else chosen.map { it.id }, lines.filter { lineKey(it) in picked }, period)
            close()
        }
        Column(Modifier.width(POP_WIDTH).padding(Metrics.spaceS)) {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                PopGroup("아직 못 한 할 일")
                if (todos.isEmpty()) PopEmpty("다른 날·주·달에 남은 할 일이 없어요.")
                for (item in todos) {
                    val home = Period.of(item.periodKey, item.scope, wide.calendar)
                    PickRow(item.id.toString() in picked, item.title, home?.let { TodoNames.long(it, wide.today) } ?: "") { toggle(item.id.toString()) }
                }
                PopGroup("메모 속 할 일 줄")
                if (lines.isEmpty()) PopEmpty("[ ] 나 TODO: 로 시작하는 줄이 없어요.")
                for (found in lines) {
                    val place = TodoNames.long(found.period, wide.today).split(" · ")[0]
                    PickRow(lineKey(found) in picked, found.line.title, found.name?.let { "$place · $it" } ?: "$place 메모") { toggle(lineKey(found)) }
                }
            }
            PopFoot {
                DrawnButton("↳ 넘기기", { finish(passing = true) }, enabled = picked.isNotEmpty())
                Spacer(Modifier.weight(1f))
                DrawnButton("취소", close)
                DrawnButton(if (picked.isEmpty()) "잇기" else "${picked.size}개 잇기", { finish(passing = false) }, kind = ButtonKind.Primary, enabled = picked.isNotEmpty())
            }
        }
    }
}

@Composable
private fun PopEmpty(text: String) =
    Text(text, Modifier.padding(horizontal = Metrics.spaceM, vertical = Metrics.spaceXs), style = TextStyleToken.small.style, color = Ink.colors.inkSoft)

/** A row in a pick list: its box, the title and a small line under it; picked, filled with ink. */
@Composable
private fun PickRow(isOn: Boolean, title: String, detail: String, toggle: () -> Unit) {
    val c = Ink.colors
    Row(
        Modifier.fillMaxWidth().selectableRow(isOn, inset = 0.dp).plainClick(role = Role.Checkbox, onClick = toggle)
            .semantics(mergeDescendants = true) { stateDescription = if (isOn) "고름" else "안 고름" }
            .padding(horizontal = Metrics.spaceM, vertical = Metrics.spaceXs),
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM),
    ) {
        CheckBox(isOn, Modifier.padding(top = Metrics.spaceXxs), size = 14.dp, onInk = isOn)
        Column {
            Text(title, style = TextStyleToken.item.style, color = if (isOn) c.onInk else c.ink, maxLines = 2)
            Text(detail, style = TextStyleToken.cell.style, color = if (isOn) c.onInk else c.inkSoft, maxLines = 1)
        }
    }
}

/** 넘기기 › 다른 날짜… (Swift's `DayPop`): a day from a small calendar; 그 주로 and 그 달로 take its week or month instead. */
@Composable
internal fun DayPop(pop: PanelPop.PickDay?, app: PhoneApp, wide: WideModel, close: () -> Unit) {
    AnchoredPop(pop != null, close) {
        val (entry, from) = pop ?: return@AnchoredPop
        val calendar = wide.calendar
        var day by remember { mutableStateOf(calendar.startOfDay(from.firstDay.plusDays(1))) }
        fun finish(scope: PeriodScope) {
            close()
            app.todos.pass(entry, Period(day, scope, calendar))
        }
        Column(Modifier.padding(Metrics.spaceS)) {
            PopGroup("넘기기")
            InkDatePicker(day, { day = it }, calendar, Modifier.padding(horizontal = Metrics.spaceM, vertical = Metrics.spaceXs),
                today = wide.today, isHoliday = { it in app.calendars.holidayDays })
            PopFoot {
                DrawnButton("그 주로", { finish(PeriodScope.WEEK) })
                DrawnButton("그 달로", { finish(PeriodScope.MONTH) })
                Spacer(Modifier.weight(1f))
                DrawnButton("${calendar.date(day).dayOfMonth}일로", { finish(PeriodScope.DAY) }, kind = ButtonKind.Primary)
            }
        }
    }
}
