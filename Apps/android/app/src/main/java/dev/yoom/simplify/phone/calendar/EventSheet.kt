package dev.yoom.simplify.phone.calendar

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.calendar.EventEditor
import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.core.calendar.EventText
import dev.yoom.simplify.core.calendar.PendingWrite
import dev.yoom.simplify.core.calendar.StateCells
import dev.yoom.simplify.core.calendar.UnsentWrites
import dev.yoom.simplify.core.calendar.isFailed
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.followsCaret
import dev.yoom.simplify.ui.ButtonKind
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.InkChoiceDialog
import dev.yoom.simplify.ui.InkDatePicker
import dev.yoom.simplify.ui.InkSheet
import dev.yoom.simplify.ui.InkTimePicker
import dev.yoom.simplify.ui.InkToggle
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.Mark
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.NoticeBar
import dev.yoom.simplify.ui.SegmentedTabs
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.display
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.ui.chevron
import dev.yoom.simplify.ui.system
import kotlinx.coroutines.launch
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** The editor's fields as Compose state, so the sheet redraws as they change. */
object ComposeCells : StateCells {
    override fun <T> cell(initial: T): ReadWriteProperty<Any?, T> = object : ReadWriteProperty<Any?, T> {
        val state = mutableStateOf(initial)
        override fun getValue(thisRef: Any?, property: KProperty<*>) = state.value
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) { state.value = value }
    }
}

private enum class Field { START, END, END_DAY }

private enum class Question { SAVE, DELETE }

/** The reason shown when a save or a delete fails. */
private val Throwable.eventWriteMessage: String get() = (this as? CalendarSyncError)?.message ?: "잠시 뒤 다시 시도해 주세요."

/**
 * 일정 만들기·고치기 as a sheet from the bottom (docs/MOBILE_SCREENS.md §1.2). 저장 closes it at once: the
 * change shows on the calendar and goes to the provider behind the screen.
 */
@Composable
fun EventSheet(editor: EventEditor, app: PhoneApp, onDismiss: () -> Unit) {
    val calendars = app.calendars
    val calendar = app.model.calendar
    val c = Ink.colors
    val scope = rememberCoroutineScope()
    var opened by remember { mutableStateOf<Field?>(null) }
    var asking by remember { mutableStateOf<Question?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val f = editor.fields

    InkSheet(onDismiss, hasChanges = { editor.isDirty }) { close ->
        fun write(writeScope: CalendarController.WriteScope) {
            saving = true
            scope.launch {
                try {
                    calendars.save(editor, writeScope)
                    calendars.rememberSource(editor.fields.sourceID)
                    close()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    saving = false
                    failure = e.eventWriteMessage
                }
            }
        }

        fun delete(writeScope: CalendarController.WriteScope) {
            val occurrence = editor.occurrence ?: return
            scope.launch {
                try {
                    calendars.delete(occurrence, writeScope)
                    close()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e.eventWriteMessage
                }
            }
        }

        fun save() {
            if (editor.isRepeating && !editor.changesOnlyEnd) asking = Question.SAVE
            else write(if (editor.changesOnlyEnd) CalendarController.WriteScope.ALL_OCCURRENCES else CalendarController.WriteScope.THIS_OCCURRENCE)
        }

        Row(Modifier.fillMaxWidth().padding(start = Metrics.spaceXl, end = Metrics.spaceXl, top = Metrics.spaceS, bottom = Metrics.spaceM),
            verticalAlignment = Alignment.CenterVertically) {
            DrawnButton("취소", close.cancel)
            Spacer(Modifier.weight(1f))
            Text(if (editor.isNew) "새 일정" else "일정 고치기", style = system(15f, FontWeight.W600))
            Spacer(Modifier.weight(1f))
            DrawnButton("저장", { save() }, kind = ButtonKind.Primary, enabled = editor.canSave(saving))
        }
        Column(Modifier.verticalScroll(rememberScrollState()).imePadding().padding(bottom = Metrics.spaceXxxl)) {
            Box(Modifier.fillMaxWidth().padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceM)) {
                InkField(f.title, { editor.fields = editor.fields.copy(title = it) }, "제목", display(20f))
            }
            Box(Modifier.fillMaxWidth().height(Metrics.line).background(c.ink))
            CalendarRow(editor, app)
            SheetRow {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("종일", Modifier.weight(1f), style = system(15f))
                    InkToggle(f.isAllDay, { editor.setAllDay(it) }, "종일")
                }
            }
            // 시작 | 끝 side by side, the picker for the one opened under them.
            Row(Modifier.height(IntrinsicSize.Min)) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    SheetRow("시작", Modifier.fillMaxHeight()) { FieldButton(EventText.stamp(f.start, day = true, time = !f.isAllDay, calendar), opened == Field.START) { opened = if (opened == Field.START) null else Field.START } }
                }
                Box(Modifier.width(Metrics.line).fillMaxHeight().background(c.shadeSoft))
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    val sameDay = calendar.date(f.start) == calendar.date(f.end)
                    SheetRow(if (f.isAllDay) "마지막 날" else "끝", Modifier.fillMaxHeight()) {
                        FieldButton(EventText.stamp(if (f.isAllDay) editor.lastDay else f.end, day = f.isAllDay || !sameDay, time = !f.isAllDay, calendar),
                            opened == Field.END) { opened = if (opened == Field.END) null else Field.END }
                    }
                }
            }
            when (opened) {
                Field.START -> Picker(app, f.start, { editor.setStartDay(it) }, if (f.isAllDay) null else { t -> editor.setStart(t) })
                Field.END -> Picker(app, if (f.isAllDay) editor.lastDay else f.end, { editor.setEndDay(it) },
                    if (f.isAllDay) null else { t -> editor.fields = editor.fields.copy(end = t) })
                else -> {}
            }
            if (editor.showsRepeat) RepeatRows(editor, app, opened == Field.END_DAY) { opened = if (opened == Field.END_DAY) null else Field.END_DAY }
            SheetRow("장소") { InkField(f.location, { editor.fields = editor.fields.copy(location = it) }, "장소 없음", system(15f)) }
            SheetRow("메모") { InkField(f.notes, { editor.fields = editor.fields.copy(notes = it) }, "메모 없음", system(15f), singleLine = false) }
            val problem = editor.problem
            if (problem != null && (editor.isDirty || !editor.isNew)) {
                Text(problem, Modifier.fillMaxWidth().padding(horizontal = Metrics.spaceXl).padding(top = Metrics.spaceM), style = system(12f), color = c.inkSoft)
            }
            failure?.let { NoticeBar(it, Modifier.padding(Metrics.spaceXl)) }
            if (!editor.isNew) {
                Box(Modifier.fillMaxWidth().padding(top = Metrics.spaceXxl), contentAlignment = Alignment.Center) {
                    DrawnButton("일정 삭제", { asking = Question.DELETE },
                        kind = ButtonKind.DangerText)
                }
            }
        }
        if (asking == Question.DELETE && !editor.isRepeating) {
            val occurrence = editor.occurrence
            InkChoiceDialog("이 일정을 지울까요?", { asking = null }, listOf("지우기" to { delete(CalendarController.WriteScope.THIS_OCCURRENCE) }),
                message = occurrence?.let { "${it.title} · ${EventText.`when`(it, isReminder = false, calendar = calendar)}" }, danger = setOf("지우기"))
        } else asking?.let { question ->
            fun answer(writeScope: CalendarController.WriteScope) = if (question == Question.SAVE) write(writeScope) else delete(writeScope)
            InkChoiceDialog("반복 일정이에요", { asking = null }, listOf(
                "이 일정만" to { answer(CalendarController.WriteScope.THIS_OCCURRENCE) },
                "이후 모든 일정" to { answer(CalendarController.WriteScope.THIS_AND_FOLLOWING) },
                "모든 일정" to { answer(CalendarController.WriteScope.ALL_OCCURRENCES) },
            ))
        }
    }
}

@Composable
private fun CalendarRow(editor: EventEditor, app: PhoneApp) {
    val calendars = app.calendars
    val c = Ink.colors
    val current = calendars.sources[editor.fields.sourceID]
    var menu by remember { mutableStateOf(false) }
    fun accountName(id: String) = calendars.accounts.firstOrNull { it.id == id }?.let { if (it.provider.label == "iCloud") "iCloud" else it.email } ?: ""
    SheetRow("캘린더") {
        Box {
            // A changed event stays in its calendar; moving between calendars is not offered.
            Row(Modifier.fillMaxWidth().plainClick(editor.isNew) { menu = true }, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
                Mark(current?.look?.ink, size = 10.dp, outlined = false, shape = current?.look?.shape)
                Text(current?.let { "${it.name} · ${accountName(it.accountID)}" } ?: "캘린더 고르기", Modifier.weight(1f), style = system(15f),
                    color = if (editor.isNew) c.ink else c.inkSoft)
                Text("›", style = chevron(15f), color = c.inkSoft)
            }
            DropdownMenu(menu, { menu = false }, containerColor = c.paper) {
                calendars.writableSources.forEach { (account, sources) ->
                    Text(account.email, Modifier.padding(horizontal = Metrics.spaceL, vertical = Metrics.spaceXs), style = system(12f, FontWeight.W600), color = c.inkSoft)
                    sources.forEach { source ->
                        DropdownMenuItem(text = { Text(source.name, style = system(15f)) }, onClick = {
                            menu = false
                            editor.fields = editor.fields.copy(sourceID = source.id)
                        }, leadingIcon = { Mark(source.look.ink, size = 10.dp, outlined = false, shape = source.look.shape) })
                    }
                }
            }
        }
    }
}

@Composable
private fun RepeatRows(editor: EventEditor, app: PhoneApp, endDayOpen: Boolean, toggleEndDay: () -> Unit) {
    val calendar = app.model.calendar
    val c = Ink.colors
    val f = editor.fields
    var menu by remember { mutableStateOf(false) }
    SheetRow("반복") {
        Box {
            Row(Modifier.fillMaxWidth().plainClick { menu = true }, verticalAlignment = Alignment.CenterVertically) {
                Text(f.repeatChoice.label(f.start, calendar), Modifier.weight(1f), style = system(15f),
                    color = if (f.repeatChoice == EventEditor.RepeatChoice.NONE) c.inkSoft else c.ink)
                Text("›", style = chevron(15f), color = c.inkSoft)
            }
            DropdownMenu(menu, { menu = false }, containerColor = c.paper) {
                EventEditor.RepeatChoice.presets.forEach { choice ->
                    DropdownMenuItem(text = { Text(choice.label(f.start, calendar), style = system(15f)) }, onClick = {
                        menu = false
                        editor.fields = editor.fields.copy(repeatChoice = choice)
                    })
                }
            }
        }
    }
    if (editor.showsEnd) {
        SheetRow("반복 종료") {
            Column(verticalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
                SegmentedTabs(EventEditor.EndKind.entries.map { it to it.label }, f.endKind, { editor.setEndKind(it) }, textSize = 13f)
                when (f.endKind) {
                    EventEditor.EndKind.NEVER -> {}
                    EventEditor.EndKind.DATE -> {
                        FieldButton(EventText.stamp(f.endDay, day = true, time = false, calendar), endDayOpen, toggleEndDay)
                        if (endDayOpen) InkDatePicker(f.endDay, { editor.fields = editor.fields.copy(endDay = it) }, calendar, today = app.model.today)
                    }
                    EventEditor.EndKind.COUNT -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
                        Box(Modifier.width(60.dp)) {
                            InkField(f.endCount, { editor.fields = editor.fields.copy(endCount = it) }, "10", system(15f, tabular = true), keyboard = KeyboardType.Number)
                        }
                        Text("회", style = system(15f), color = c.inkSoft)
                    }
                }
            }
        }
    }
}

/** A row of the sheet: its small label over what it holds, a hairline under. */
@Composable
private fun SheetRow(label: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    // SpaceBetween keeps the hairline at the bottom when a taller neighbour (시작 | 끝) stretches the row.
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Metrics.spaceXl, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
            label?.let { Text(it, style = system(12f, FontWeight.W600)) }
            content()
        }
        Box(Modifier.fillMaxWidth().height(Metrics.line).background(Ink.colors.shadeSoft))
    }
}

@Composable
private fun FieldButton(text: String, isOpen: Boolean, toggle: () -> Unit) {
    Text(text, Modifier.fillMaxWidth().plainClick(onClick = toggle),
        style = system(15f, tabular = true).copy(textDecoration = if (isOpen) TextDecoration.Underline else null))
}

/** A plain text field in ink with a faint prompt, as SwiftUI's `TextField` in a list. */
@Composable
private fun InkField(value: String, onChange: (String) -> Unit, prompt: String, style: TextStyle, singleLine: Boolean = true, keyboard: KeyboardType = KeyboardType.Text) {
    val c = Ink.colors
    BasicTextField(
        value, onChange, Modifier.fillMaxWidth().followsCaret(value), textStyle = style.copy(color = c.ink), singleLine = singleLine,
        maxLines = if (singleLine) 1 else 5, cursorBrush = SolidColor(c.ink), keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Text(prompt, style = style, color = c.inkFaint)
                inner()
            }
        },
    )
}

/** The ink month, and the time wheels for a timed event, on the raised paper under the row. */
@Composable
private fun Picker(app: PhoneApp, value: Instant, setDay: (Instant) -> Unit, setTime: ((Instant) -> Unit)?) {
    val calendar = app.model.calendar
    Column(Modifier.fillMaxWidth().background(Ink.colors.raised).padding(horizontal = Metrics.spaceXl, vertical = Metrics.spaceM),
        verticalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
        InkDatePicker(calendar.startOfDay(value), setDay, calendar, today = app.model.today)
        setTime?.let { InkTimePicker(value, calendar, it) }
    }
}

/**
 * An event this phone cannot change (a holiday, a read-only calendar, an account to connect again), as the
 * Mac's `EventDetailView`: what, when, which calendar, where, its notes, and why it cannot be changed.
 */
@Composable
fun EventDetailSheet(occurrence: EventOccurrence, app: PhoneApp, onDismiss: () -> Unit) {
    val calendars = app.calendars
    val calendar = app.model.calendar
    val c = Ink.colors
    val source = calendars.sources[occurrence.sourceID]
    val event = calendars.event(occurrence.eventID)
    InkSheet(onDismiss, full = false) { close ->
        Row(Modifier.fillMaxWidth().padding(horizontal = Metrics.spaceXl).padding(top = Metrics.spaceS)) {
            Spacer(Modifier.weight(1f))
            DrawnButton("닫기", close)
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(Metrics.spaceXl), verticalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
                if (source?.isHoliday != true) Mark(source?.look?.ink, size = 11.dp, outlined = false, shape = source?.look?.shape)
                Text(occurrence.title, Modifier.semantics { heading() }, style = display(20f), color = if (source?.isHoliday == true) c.holiday else c.ink)
            }
            Column(verticalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
                Fact(FactIcon.CLOCK, EventText.`when`(occurrence, isReminder = false, calendar = calendar))
                event?.let { EventText.repeats(it, occurrence.start, calendar) }?.let { (text, end) -> Fact(FactIcon.REPEAT, text, end) }
                source?.let { s -> Fact(FactIcon.CALENDAR, s.name, calendars.accounts.firstOrNull { it.id == s.accountID }?.provider?.label) }
                occurrence.location?.takeIf { it.isNotEmpty() }?.let { Fact(FactIcon.PLACE, it) }
            }
            event?.notes?.trim()?.takeIf { it.isNotEmpty() }?.let { notes ->
                Box(Modifier.fillMaxWidth().height(Metrics.line).background(c.ink))
                Text(notes, style = system(15f))
            }
            Box(Modifier.fillMaxWidth().height(Metrics.line).background(c.ink))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
                FactGlyph(FactIcon.LOCK, c.inkSoft)
                Text(calendars.readOnlyReason(occurrence.sourceID), style = system(12f), color = c.inkSoft)
            }
        }
    }
}

internal enum class FactIcon { CLOCK, REPEAT, CALENDAR, PLACE, LOCK }

@Composable
internal fun Fact(icon: FactIcon, text: String, soft: String? = null, style: TextStyle = system(15f)) {
    val c = Ink.colors
    Row(horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
        // The 11 dp glyph's middle on the letters' middle.
        Box(Modifier.width(14.dp).padding(top = ((style.lineHeight.takeIf { it.isSp }?.value ?: (style.fontSize.value * 1.33f)) / 2 - 5.5f).dp), contentAlignment = Alignment.Center) { FactGlyph(icon, c.inkSoft) }
        Text(buildAnnotatedString {
            append(text)
            soft?.let { withStyle(SpanStyle(color = c.inkSoft)) { append(" · $it") } }
        }, style = style)
    }
}

/** Small line pictures in place of the SF Symbols beside the facts. */
@Composable
internal fun FactGlyph(icon: FactIcon, color: Color) {
    Canvas(Modifier.size(11.dp)) {
        val s = size.width
        val stroke = Stroke(1.2.dp.toPx())
        when (icon) {
            FactIcon.CLOCK -> {
                drawCircle(color, s / 2 - stroke.width / 2, style = stroke)
                drawLine(color, Offset(s / 2, s / 2), Offset(s / 2, s * 0.22f), stroke.width)
                drawLine(color, Offset(s / 2, s / 2), Offset(s * 0.72f, s / 2), stroke.width)
            }
            FactIcon.REPEAT -> {
                drawArc(color, 200f, 250f, false, Offset(s * 0.1f, s * 0.1f), Size(s * 0.8f, s * 0.8f), style = stroke)
                drawLine(color, Offset(s * 0.12f, s * 0.2f), Offset(s * 0.14f, s * 0.45f), stroke.width)
                drawLine(color, Offset(s * 0.14f, s * 0.45f), Offset(s * 0.38f, s * 0.4f), stroke.width)
            }
            FactIcon.CALENDAR -> {
                drawRect(color, Offset(s * 0.08f, s * 0.15f), Size(s * 0.84f, s * 0.77f), style = stroke)
                drawLine(color, Offset(s * 0.08f, s * 0.38f), Offset(s * 0.92f, s * 0.38f), stroke.width)
            }
            FactIcon.PLACE -> {
                drawCircle(color, s * 0.28f, Offset(s / 2, s * 0.38f), style = stroke)
                drawLine(color, Offset(s / 2, s * 0.66f), Offset(s / 2, s), stroke.width)
            }
            FactIcon.LOCK -> {
                drawRect(color, Offset(s * 0.15f, s * 0.45f), Size(s * 0.7f, s * 0.5f), style = stroke)
                drawArc(color, 180f, 180f, false, Offset(s * 0.28f, s * 0.08f), Size(s * 0.44f, s * 0.7f), style = stroke)
            }
        }
    }
}

/** 보내지 못한 일정: what waits or was refused, each with 다시 시도 (refused) and 버리기. */
@Composable
fun UnsentListSheet(app: PhoneApp, onDismiss: () -> Unit) {
    val calendars = app.calendars
    val c = Ink.colors
    InkSheet(onDismiss, full = false) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(Metrics.spaceXl), verticalArrangement = Arrangement.spacedBy(Metrics.spaceXs)) {
            Row(Modifier.padding(bottom = Metrics.spaceXs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
                Text("보내기 대기", Modifier.semantics { heading() }, style = TextStyleToken.section.style)
                Box(Modifier.weight(1f).height(Metrics.line).background(c.ink))
            }
            calendars.unsentWrites.forEach { UnsentRow(it, app) }
            if (calendars.unsentWrites.isEmpty()) Text("모두 보냈어요.", style = TextStyleToken.body.style, color = c.inkSoft)
        }
    }
}

@Composable
internal fun UnsentRow(write: PendingWrite, app: PhoneApp) {
    val calendars = app.calendars
    val c = Ink.colors
    val source = calendars.sources[write.calendar.sourceID]
    Row(Modifier.padding(vertical = Metrics.spaceXs), horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
        Mark(source?.look?.ink, Modifier.padding(top = 4.dp), size = 10.dp, shape = source?.look?.shape)
        Column(verticalArrangement = Arrangement.spacedBy(Metrics.spaceXxs)) {
            Text(UnsentWrites.title(write), style = TextStyleToken.body.style.copy(fontWeight = FontWeight.W600), maxLines = 1)
            val detail = UnsentWrites.detail(write, source?.name, calendars.isOffline)
            Text(if (write.isFailed) "⚠ $detail" else detail, style = TextStyleToken.small.style, color = if (write.isFailed) c.error else c.inkSoft)
            Row(Modifier.padding(top = Metrics.spaceXxs), horizontalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
                if (write.isFailed) DrawnButton("다시 시도", { calendars.retryWrite(write.id) }, kind = ButtonKind.Text)
                DrawnButton("버리기", { calendars.discardWrite(write.id) }, kind = ButtonKind.DangerText)
            }
        }
    }
}

/**
 * A word over the page's foot when the calendar refuses a change saved here, for six seconds. 보기 opens
 * 보내지 못한 일정; the change itself waits there.
 */
@Composable
fun WriteFailureToast(app: PhoneApp, modifier: Modifier = Modifier) {
    val calendars = app.calendars
    val failure = calendars.newFailure ?: return
    androidx.compose.runtime.LaunchedEffect(failure.id) {
        kotlinx.coroutines.delay(6_000)
        calendars.dismissFailure(failure)
    }
    NoticeBar(failure.message, modifier.padding(Metrics.spaceXl), action = "보기" to {
        // Discarded meanwhile, there is no list to open.
        if (calendars.showsUnsentWrites) calendars.showsUnsentList = true
        calendars.dismissFailure(failure)
    })
}
