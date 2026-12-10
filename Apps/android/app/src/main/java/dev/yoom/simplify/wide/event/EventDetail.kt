package dev.yoom.simplify.wide.event

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.yoom.simplify.core.calendar.EventOccurrence
import dev.yoom.simplify.core.calendar.EventText
import dev.yoom.simplify.core.calendar.PendingWrite
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.calendar.Fact
import dev.yoom.simplify.phone.calendar.FactGlyph
import dev.yoom.simplify.phone.calendar.FactIcon
import dev.yoom.simplify.phone.calendar.label
import dev.yoom.simplify.ui.ButtonKind
import dev.yoom.simplify.ui.DrawnButton
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.Mark
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.NoticeBar
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.wide.WideModel

/**
 * An event's details in the popover (Swift's `EventDetailView`): when, how it repeats, its calendar, where, its
 * notes. Events in calendars this device can write get 편집 and 삭제; holidays and read-only calendars say why not.
 */
@Composable
internal fun EventDetailView(app: PhoneApp, wide: WideModel, occurrence: EventOccurrence) {
    val calendars = app.calendars
    val c = Ink.colors
    val source = calendars.sources[occurrence.sourceID]
    val event = calendars.event(occurrence.eventID)
    val writable = calendars.isWritable(occurrence.sourceID)
    Column(Modifier.padding(Metrics.spaceXl), verticalArrangement = Arrangement.spacedBy(Metrics.spaceL)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
            if (source?.isHoliday != true) Mark(source?.look?.ink, size = 11.dp, shape = source?.look?.shape)
            Text(occurrence.title, Modifier.semantics { heading() }, style = TextStyleToken.subheading.style,
                color = if (source?.isHoliday == true) c.holiday else c.ink)
        }
        Column(verticalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
            val body = TextStyleToken.body.style
            Fact(FactIcon.CLOCK, EventText.`when`(occurrence, isReminder = false, calendar = wide.calendar), style = body)
            event?.let { EventText.repeats(it, occurrence.start, wide.calendar) }?.let { (text, end) -> Fact(FactIcon.REPEAT, text, end, body) }
            source?.let { s -> Fact(FactIcon.CALENDAR, s.name, calendars.accounts.firstOrNull { it.id == s.accountID }?.provider?.label, body) }
            occurrence.location?.takeIf { it.isNotEmpty() }?.let { Fact(FactIcon.PLACE, it, style = body) }
        }
        event?.notes?.trim()?.takeIf { it.isNotEmpty() }?.let { notes ->
            Spacer(Modifier.fillMaxWidth().height(Metrics.line).background(c.ink))
            Text(notes, style = TextStyleToken.body.style, maxLines = 8)
        }
        calendars.unsentWrite(occurrence)?.let { write ->
            val status = write.status
            if (status is PendingWrite.Status.Failed) NoticeBar(status.error.message, title = "보내지 못했어요.")
            else NoticeBar("이 변경은 아직 캘린더에 보내지 않았어요. 연결되면 보내요.", warning = false)
        }
        Spacer(Modifier.fillMaxWidth().height(Metrics.line).background(c.ink))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.spaceM)) {
            if (writable) {
                Spacer(Modifier.weight(1f))
                DrawnButton("삭제", { wide.ask(EventPopoverState.Question.DELETE) }, kind = ButtonKind.Danger)
                DrawnButton("편집", { wide.edit(occurrence, calendars) }, kind = ButtonKind.Primary)
            } else {
                FactGlyph(FactIcon.LOCK, c.inkSoft)
                Text(calendars.readOnlyReason(occurrence.sourceID), Modifier.weight(1f), style = TextStyleToken.meta.style, color = c.inkSoft)
            }
        }
    }
}
