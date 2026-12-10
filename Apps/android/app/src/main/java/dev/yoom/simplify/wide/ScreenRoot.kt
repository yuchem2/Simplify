package dev.yoom.simplify.wide

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import dev.yoom.simplify.phone.PhoneApp
import dev.yoom.simplify.phone.PhoneRoot

/**
 * The app's screen by its width (Swift's `ScreenRoot`): from [WIDE_MIN_WIDTH] the Mac's screen, narrower the
 * phone's. The Fold crosses it when turned or folded (the activity stays, `configChanges`), and the picked day
 * goes along both ways.
 */
@Composable
fun ScreenRoot(app: PhoneApp) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val toWide = maxWidth >= WIDE_MIN_WIDTH
        // Which screen was last shown; not state, as only a crossing hands over. The first measure of a wide
        // screen hands over too, so it opens on the phone's day.
        val shown = remember { BooleanArray(1) }
        if (toWide != shown[0]) {
            handOver(app, toWide)
            shown[0] = toWide
        }
        if (toWide) MainView(app, app.wide) else PhoneRoot(app)
    }
}

/** What one screen leaves the other, before it shows (the screen not shown hears neither the clock nor its settings). */
private fun handOver(app: PhoneApp, toWide: Boolean) {
    val phone = app.model
    val wide = app.wide
    if (toWide) {
        // A memo being written on the phone's screen is saved now, and its keyboard goes with it.
        app.memos.flush()
        phone.isEditingMemo = false
        // The sample keeps its own 오늘 (12월 7일), as [PhoneApp.clockChanged] does.
        if (!app.services.isSample) wide.timeZoneDidChange()
        wide.takeSyncedSettings()
        wide.select(phone.selectedDay)
    } else {
        // What the settings box changed (the first weekday, the marks).
        phone.takeSyncedSettings()
        if (!app.services.isSample) phone.refreshToday()
        phone.select(wide.selectedDay)
        // The wide screen may have shown a whole year; the phone's month is what it needs.
        app.calendars.show(phone.grid.weeks.flatten(), phone.calendar)
    }
}
