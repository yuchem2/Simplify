package dev.yoom.simplify.wide.event

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.calendar.EventEditor
import dev.yoom.simplify.core.calendar.EventText
import dev.yoom.simplify.core.calendar.RepeatPreset
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.calendar.CalendarController
import dev.yoom.simplify.phone.calendar.label
import dev.yoom.simplify.ui.followsCaret
import dev.yoom.simplify.ui.AnchoredPop
import dev.yoom.simplify.ui.ButtonKind
import dev.yoom.simplify.ui.CheckBox
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.InkDatePicker
import dev.yoom.simplify.ui.InkMenu
import dev.yoom.simplify.ui.InkMenuEntry
import dev.yoom.simplify.ui.InkMenuSwatch
import dev.yoom.simplify.ui.InkTimePicker
import dev.yoom.simplify.ui.Mark
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.NoticeBar
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.ui.system
import dev.yoom.simplify.wide.WideModel
import dev.yoom.simplify.wide.event.EventPopoverState.Phase
import dev.yoom.simplify.wide.event.EventPopoverState.Question
import kotlinx.coroutines.launch
import java.time.Instant

// The editor in the popover and the questions over it (Swift's `EventEditor.swift`): title, all day, start and
// end, repeat, calendar, place, memo; then 삭제 · 취소 · 저장. Touch stands in for the Mac's keys: a day opens
// the ink month under its box, a time the phone's wheels.

@Composable
internal fun EventEditorView(app: PhoneApp, wide: WideModel, content: EventPopoverState.Content.Editor) {
    val calendars = app.calendars
    val editor = content.editor
    val f = editor.fields
    val calendar = editor.calendar
    val c = Ink.colors
    val locked = content.phase == Phase.Saving
    val canSave = editor.canSave(isSaving = locked)

    fun save() {
        if (!canSave) return
        // A new end alone is the whole series' (an end on one occurrence means nothing).
        if (!editor.isNew && editor.isRepeating && !editor.changesOnlyEnd) wide.ask(Question.SAVE_SCOPE)
        else wide.saveEvent(content, CalendarController.WriteScope.ALL_OCCURRENCES, calendars)
    }

    Column {
        Column(Modifier.padding(start = Metrics.spaceXl, end = Metrics.spaceXl, top = Metrics.spaceXl, bottom = Metrics.spaceL),
            verticalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
            DrawnField(f.title, { editor.fields = editor.fields.copy(title = it) }, "제목", TextStyleToken.subheading.style, !locked, underline = true)
            EditorRow("종일") {
                Row(Modifier.plainClick(!locked, role = Role.Checkbox) { editor.setAllDay(!f.isAllDay) }
                    .semantics(mergeDescendants = true) { contentDescription = "종일"; toggleableState = ToggleableState(f.isAllDay) }) { CheckBox(f.isAllDay) }
            }
            EditorRow("시작") {
                DayField(f.start, calendar, wide, app, !locked) { editor.setStartDay(it) }
                if (!f.isAllDay) TimeField(f.start, calendar, !locked) { editor.setStart(it) }
            }
            EditorRow("끝") {
                DayField(if (f.isAllDay) editor.lastDay else f.end, calendar, wide, app, !locked) { editor.setEndDay(it) }
                if (!f.isAllDay) TimeField(f.end, calendar, !locked) { editor.fields = editor.fields.copy(end = it) }
            }
            if (editor.showsRepeat) EditorRow("반복") { RepeatMenu(editor, !locked) }
            if (editor.showsEnd) {
                EditorRow("반복 종료") { RepeatEndRow(editor, wide, app, !locked) }
                editor.endProblem?.let {
                    Text(it, Modifier.fillMaxWidth().background(c.errorTint).padding(horizontal = Metrics.spaceM, vertical = Metrics.spaceXs),
                        style = TextStyleToken.small.style)
                }
            }
            EditorRow("캘린더") { CalendarMenu(app, editor, !locked) }
            EditorRow("장소") { DrawnField(f.location, { editor.fields = editor.fields.copy(location = it) }, "장소", TextStyleToken.body.style, !locked) }
            EditorRow("메모", top = true) {
                DrawnField(f.notes, { editor.fields = editor.fields.copy(notes = it) }, "메모", TextStyleToken.body.style, !locked, lines = 2..5)
            }
            when (val phase = content.phase) {
                is Phase.Failed -> NoticeBar(phase.message, title = "저장하지 못했어요.")
                else -> if (calendars.isOffline) {
                    NoticeBar("지금은 인터넷에 연결되어 있지 않아요. 저장하면 이 기기에 맡겨 두었다가 연결되면 보내요.", warning = false)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(Metrics.line).background(c.ink))
        Row(Modifier.padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceL), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
            if (!editor.isNew) DrawnButton("삭제", { wide.ask(Question.DELETE) }, kind = ButtonKind.Danger, enabled = !locked)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                val problem = editor.problem
                if (locked) Text("저장하는 중…", style = TextStyleToken.cell.style, color = c.inkSoft)
                else if (problem != null && problem != editor.endProblem && (editor.isNew || editor.isDirty)) {
                    Text(problem, style = TextStyleToken.cell.style, color = c.inkSoft, maxLines = 1)
                }
            }
            DrawnButton("취소", { wide.requestClosePopover() }, enabled = !locked)
            DrawnButton(if (content.phase == Phase.Editing || locked) "저장" else "다시 저장", { save() }, kind = ButtonKind.Primary, enabled = canSave)
        }
    }
}

/** A label on the left, 52 dp wide, and what it holds. */
@Composable
private fun EditorRow(label: String, top: Boolean = false, content: @Composable RowScope.() -> Unit) {
    Row(verticalAlignment = if (top) Alignment.Top else Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
        Text(label, Modifier.width(52.dp).padding(top = if (top) Metrics.spaceS else 0.dp), style = TextStyleToken.section.style, color = Ink.colors.inkSoft)
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceS), content = content)
    }
}

/** A drawn box: an ink outline, grey while what it opens is open. */
@Composable
private fun Modifier.drawnBox(active: Boolean = false): Modifier =
    background(if (active) Ink.colors.rowActive else Ink.colors.paper).border(Metrics.line, Ink.colors.ink)
        .padding(horizontal = Metrics.spaceM, vertical = Metrics.spaceS)

/** A text field in a drawn box, or over an ink rule for the title ([underline]). */
@Composable
private fun DrawnField(value: String, onChange: (String) -> Unit, prompt: String, style: TextStyle, enabled: Boolean, underline: Boolean = false,
                       lines: IntRange = 1..1, keyboard: KeyboardType = KeyboardType.Text, align: TextAlign = TextAlign.Start, modifier: Modifier = Modifier.fillMaxWidth()) {
    val c = Ink.colors
    val shape = if (underline) {
        Modifier.drawBehind {
            val w = Metrics.line.toPx()
            drawLine(c.ink, Offset(0f, size.height - w / 2), Offset(size.width, size.height - w / 2), w)
        }.padding(vertical = Metrics.spaceXs)
    } else Modifier.drawnBox()
    BasicTextField(
        value, onChange, modifier.followsCaret(value).then(shape).semantics { contentDescription = prompt }, enabled = enabled,
        textStyle = style.copy(color = if (enabled) c.ink else c.inkSoft, textAlign = align), singleLine = lines.last == 1,
        minLines = lines.first, maxLines = lines.last, cursorBrush = SolidColor(c.ink), keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Text(prompt, Modifier.fillMaxWidth(), style = style.copy(textAlign = align), color = c.inkFaint)
                inner()
            }
        },
    )
}

/** What a menu shows when closed: a drawn box with a chevron, grey while its menu is open; [stretch] puts the chevron at the end of a full-width box. */
@Composable
internal fun MenuLabel(text: String, isOpen: Boolean, enabled: Boolean, modifier: Modifier = Modifier, soft: String? = null, mark: InkMenuSwatch? = null,
                      stretch: Boolean = false,
                      onClick: () -> Unit) {
    val c = Ink.colors
    Row(modifier.plainClick(enabled, onClick = onClick).drawnBox(isOpen), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
        mark?.let { Mark(it.color, size = 10.dp, shape = it.shape) }
        Text(buildAnnotatedString {
            append(text)
            soft?.let { withStyle(SpanStyle(color = c.inkSoft)) { append(" · $it") } }
        }, Modifier.weight(1f, fill = stretch), style = TextStyleToken.body.style, color = if (enabled) c.ink else c.inkSoft, maxLines = 1)
        // SF `chevron.down` at 9 pt semibold, at the box's end.
        Canvas(Modifier.size(9.dp, 6.dp)) {
            val w = 1.5.dp.toPx()
            drawPath(Path().apply { moveTo(w, w); lineTo(size.width / 2, size.height - w); lineTo(size.width - w, w) }, c.ink, style = Stroke(w))
        }
    }
}

/** A date in a drawn box; a tap opens a small ink month under it, and a picked day closes it. */
@Composable
private fun DayField(day: Instant, calendar: SimplifyCalendar, wide: WideModel, app: PhoneApp, enabled: Boolean, error: Boolean = false, onPick: (Instant) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Text(EventText.day(day, calendar), Modifier.plainClick(enabled) { open = true }.drawnBox(open)
            .then(if (error) Modifier.background(Ink.colors.errorTint) else Modifier),
            style = system(TextStyleToken.body.size, tabular = true), color = if (enabled) Ink.colors.ink else Ink.colors.inkSoft)
        AnchoredPop(open, { open = false }) {
            InkDatePicker(calendar.startOfDay(day), { onPick(it); open = false }, calendar,
                Modifier.padding(start = Metrics.spaceL, end = Metrics.spaceL, top = Metrics.spaceM, bottom = Metrics.spaceL),
                today = wide.today, isHoliday = { it in app.calendars.holidayDays })
        }
    }
}

/** A time in a drawn box; a tap opens the hour and minute wheels under it. */
@Composable
private fun TimeField(time: Instant, calendar: SimplifyCalendar, enabled: Boolean, onPick: (Instant) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Text(EventText.clock(time, calendar), Modifier.plainClick(enabled) { open = true }.drawnBox(open),
            style = system(TextStyleToken.body.size, tabular = true), color = if (enabled) Ink.colors.ink else Ink.colors.inkSoft)
        AnchoredPop(open, { open = false }) {
            Box(Modifier.padding(Metrics.spaceL)) { InkTimePicker(time, calendar, onPick) }
        }
    }
}

@Composable
private fun RepeatMenu(editor: EventEditor, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    val start = editor.fields.start
    // A custom rule stays unless another frequency is picked, so the preset of its own frequency is left out.
    val own = RepeatPreset.of(editor.event?.recurrence)
    val choices = if (editor.initial.repeatChoice == EventEditor.RepeatChoice.CUSTOM)
        EventEditor.RepeatChoice.presets.filter { it.preset != own } + EventEditor.RepeatChoice.CUSTOM
        else EventEditor.RepeatChoice.presets
    Box {
        MenuLabel(editor.fields.repeatChoice.label(start, editor.calendar), open, enabled) { open = true }
        InkMenu(open, { open = false }, {
            choices.map { choice ->
                InkMenuEntry.Item(choice.label(start, editor.calendar), checked = editor.fields.repeatChoice == choice) {
                    editor.fields = editor.fields.copy(repeatChoice = choice)
                }
            }
        })
    }
}

/** 안 함 / 날짜 / 횟수, then the day or the count. */
@Composable
private fun RepeatEndRow(editor: EventEditor, wide: WideModel, app: PhoneApp, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    val f = editor.fields
    Box {
        MenuLabel(f.endKind.label, open, enabled) { open = true }
        InkMenu(open, { open = false }, {
            EventEditor.EndKind.entries.map { kind -> InkMenuEntry.Item(kind.label, checked = f.endKind == kind) { editor.setEndKind(kind) } }
        })
    }
    when (f.endKind) {
        EventEditor.EndKind.NEVER -> {}
        EventEditor.EndKind.DATE -> DayField(f.endDay, editor.calendar, wide, app, enabled, error = editor.endProblem != null) {
            editor.fields = editor.fields.copy(endDay = it)
        }
        EventEditor.EndKind.COUNT -> {
            // Typed as it is; anything but 1–999 stops the save and says why.
            DrawnField(f.endCount, { editor.fields = editor.fields.copy(endCount = it) }, "반복 횟수", system(TextStyleToken.body.size, tabular = true),
                enabled, keyboard = KeyboardType.Number, align = TextAlign.End, modifier = Modifier.width(52.dp))
            Text("회", style = TextStyleToken.body.style, color = Ink.colors.inkSoft)
        }
    }
}

@Composable
private fun RowScope.CalendarMenu(app: PhoneApp, editor: EventEditor, enabled: Boolean) {
    val calendars = app.calendars
    val c = Ink.colors
    var open by remember { mutableStateOf(false) }
    val source = calendars.sources[editor.fields.sourceID]
    val provider = source?.let { s -> calendars.accounts.firstOrNull { it.id == s.accountID }?.provider?.label }
    Box(Modifier.weight(1f)) {
        // A changed event stays in its calendar; moving between calendars is not offered.
        MenuLabel(source?.name ?: "캘린더", open, enabled && editor.isNew, Modifier.fillMaxWidth(), provider,
            source?.let { InkMenuSwatch(it.look.ink, it.look.shape) }, stretch = true) { open = true }
        InkMenu(open, { open = false }, {
            calendars.writableSources.flatMapIndexed { index, (account, sources) ->
                (if (index > 0) listOf(InkMenuEntry.Divider) else emptyList()) + InkMenuEntry.Section(account.title) +
                    sources.map { s ->
                        InkMenuEntry.Item(s.name, swatch = InkMenuSwatch(s.look.ink(c), s.look.shape), checked = editor.fields.sourceID == s.id) {
                            editor.fields = editor.fields.copy(sourceID = s.id)
                        }
                    }
            }
        })
    }
}

// Questions

/** Takes over the popover to ask one thing: drop the changes, delete, or how far a change reaches. */
@Composable
internal fun EventQuestionView(app: PhoneApp, wide: WideModel, state: EventPopoverState, question: Question) {
    val calendars = app.calendars
    val c = Ink.colors
    var picked by remember(question) { mutableStateOf<CalendarController.WriteScope?>(null) }
    var isDeleting by remember(question) { mutableStateOf(false) }
    var failure by remember(question) { mutableStateOf<String?>(null) }
    val content = state.content as? EventPopoverState.Content.Editor
    val occurrence = state.occurrence
    val event = occurrence?.let { calendars.event(it.eventID) }
    val isRepeating = event?.let(EventEditor::isRepeating) ?: false
    val asksScope = question != Question.DISCARD && isRepeating
    val deleting = question == Question.DELETE

    class Scope(val scope: CalendarController.WriteScope, val title: String, val detail: String, val enabled: Boolean = true)
    val scopes = if (occurrence == null) emptyList() else buildList {
        val day = EventText.day(occurrence.start, wide.calendar)
        // A new repeat rule cannot go on one occurrence alone; a delete ignores the rule.
        val ruleChanged = !deleting && content?.editor?.repeatChanged == true
        add(Scope(CalendarController.WriteScope.THIS_OCCURRENCE, "이 일정만", "$day 하나만 ${if (deleting) "지워져요" else "바뀌어요"}", !ruleChanged))
        if (event != null && !EventEditor.isFirstOccurrence(occurrence, event, wide.calendar)) {
            add(Scope(CalendarController.WriteScope.THIS_AND_FOLLOWING, "이후 모든 일정",
                "${day}부터 앞으로의 반복이 ${if (deleting) "지워져요. 지난 일정은 남아요" else "바뀌어요. 지난 일정은 그대로예요"}"))
        }
        add(Scope(CalendarController.WriteScope.ALL_OCCURRENCES, "모든 일정", if (deleting) "반복 전체가 지워져요" else "지난 일정을 포함해 반복 전체가 바뀌어요"))
    }
    // 이 일정만 unless the rule changed; then the narrowest choice left.
    val chosen = scopes.firstOrNull { it.scope == picked && it.enabled }?.scope ?: scopes.firstOrNull { it.enabled }?.scope
        ?: CalendarController.WriteScope.ALL_OCCURRENCES

    val name = "“${occurrence?.title ?: content?.editor?.fields?.title ?: ""}”"
    val title = when (question) {
        Question.DISCARD -> "고친 내용을 버릴까요?"
        Question.DELETE -> if (isRepeating) "반복 일정을 지울까요?" else "일정을 지울까요?"
        Question.SAVE_SCOPE -> "반복 일정을 바꿀까요?"
    }
    val message = when {
        question == Question.DISCARD -> "저장하지 않은 내용이 사라져요."
        deleting && !isRepeating -> occurrence?.let {
            "$name · ${EventText.`when`(it, isReminder = false, calendar = wide.calendar)}\n“${calendars.sources[it.sourceID]?.name ?: "캘린더"}” 캘린더에서 지워지고, 되돌릴 수 없어요."
        } ?: ""
        else -> "${name}은 반복 일정이에요. 어디까지 ${if (deleting) "지울지" else "바꿀지"} 골라 주세요."
    }

    fun delete() {
        val target = occurrence ?: return
        isDeleting = true
        failure = null
        wide.popover = wide.popover?.copy(isBusy = true)
        val scope = if (isRepeating) chosen else CalendarController.WriteScope.ALL_OCCURRENCES
        calendars.work.launch {
            try {
                calendars.delete(target, scope)
                wide.popover = wide.popover?.copy(isBusy = false)
                if (wide.popover?.occurrence?.id == target.id) {
                    wide.selectedEventID = null
                    wide.popover = null
                }
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e.eventWriteMessage
                isDeleting = false
                wide.popover = wide.popover?.copy(isBusy = false)
            }
        }
    }

    Column(Modifier.padding(Metrics.spaceXl), verticalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
        Text(title, Modifier.semantics { heading() }, style = TextStyleToken.subheading.style)
        Text(message, style = TextStyleToken.body.style)
        if (asksScope) {
            Column(verticalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
                scopes.forEach { ScopeOption(it.title, it.detail, chosen == it.scope, it.enabled) { picked = it.scope } }
            }
        }
        failure?.let { NoticeBar(it, title = "지우지 못했어요.") }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
            Spacer(Modifier.weight(1f))
            // A dragged event's question: cancelling leaves the event on its own day.
            DrawnButton(if (question == Question.DISCARD) "계속 고치기" else "취소",
                { if (state.cancelClosesPopover) wide.popover = null else wide.ask(null) }, enabled = !isDeleting)
            when (question) {
                // Dropped edits cannot come back, so this is red like delete.
                Question.DISCARD -> DrawnButton("버리기", { wide.popover = null }, kind = ButtonKind.Danger)
                Question.DELETE -> DrawnButton(if (isDeleting) "지우는 중…" else "삭제", { delete() }, kind = ButtonKind.Danger, enabled = !isDeleting)
                Question.SAVE_SCOPE -> DrawnButton("저장", { content?.let { wide.saveEvent(it, chosen, calendars) } }, kind = ButtonKind.Primary,
                    enabled = content?.phase != Phase.Saving)
            }
        }
    }
}

/** One choice of how far a change reaches; the chosen one is filled with ink, like any choice from many. */
@Composable
private fun ScopeOption(title: String, detail: String, isOn: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val c = Ink.colors
    val text = if (isOn) c.onInk else if (enabled) c.ink else c.inkFaint
    Row(
        Modifier.fillMaxWidth().background(if (isOn) c.selection else c.paper).border(Metrics.line, if (enabled) c.ink else c.inkFaint)
            .plainClick(enabled, role = null, onClick = onClick)
            .semantics(mergeDescendants = true) { role = Role.RadioButton; selected = isOn }
            .padding(horizontal = Metrics.spaceL, vertical = Metrics.spaceM),
        horizontalArrangement = Arrangement.spacedBy(Metrics.spaceL),
    ) {
        Canvas(Modifier.padding(top = 1.dp).size(16.dp)) {
            val edge = Metrics.lineBox.toPx()
            drawCircle(text, size.width / 2 - edge / 2, style = Stroke(edge))
            if (isOn) drawCircle(c.onInk, size.width / 2 - Metrics.spaceXs.toPx())
        }
        Column(verticalArrangement = Arrangement.spacedBy(Metrics.spaceXxs)) {
            Text(title, style = TextStyleToken.body.style.copy(fontWeight = FontWeight.W600), color = text)
            Text(if (enabled) detail else "반복을 바꾸면 고를 수 없어요", style = TextStyleToken.small.style, color = if (isOn) c.onInk else c.inkSoft)
        }
    }
}
