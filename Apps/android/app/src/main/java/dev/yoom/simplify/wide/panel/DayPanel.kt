package dev.yoom.simplify.wide.panel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.ui.Metrics
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.plainClick
import dev.yoom.simplify.ui.style
import dev.yoom.simplify.wide.Placeholder
import dev.yoom.simplify.wide.WideModel
import dev.yoom.simplify.wide.event.EventAnchor
import dev.yoom.simplify.wide.event.eventAnchor
import dev.yoom.simplify.wide.event.openEvent

/**
 * The day panel past the spine (Swift's `DayPanel`): the period header with 하루·주·달 ([WideModel.panelScope]),
 * the events, ToDos ([WideModel.isTodoFolded]) and memos ([WideModel.memoLayout], `PhoneMemos`). [modifier]
 * carries its width. Event rows register `EventAnchor.row(id, day, Place.PANEL)` (the week list `Place.WEEK`)
 * and open with [openEvent]. A4-1 placeholder: the picked day's title and its events as plain rows; A4-b fills it.
 */
@Composable
fun DayPanel(app: PhoneApp, wide: WideModel, modifier: Modifier = Modifier) {
    val day = wide.selectedDay
    Column(modifier.fillMaxSize().padding(Metrics.spaceXxl), verticalArrangement = Arrangement.spacedBy(Metrics.spaceS)) {
        Text(wide.panelPeriod.title, style = TextStyleToken.subheading.style)
        Placeholder("DayPanel · TodoList · MemoTabs (A4-b)")
        app.calendars.slots[day].orEmpty().forEach { slot ->
            val anchor = EventAnchor.row(slot.occurrence.id, day, EventAnchor.Place.PANEL)
            Text(
                slot.occurrence.title,
                Modifier.fillMaxWidth().eventAnchor(anchor).plainClick { wide.openEvent(slot.occurrence, day, anchor, app.calendars) }
                    .padding(vertical = Metrics.spaceXs),
                style = TextStyleToken.item.style,
            )
        }
    }
}
