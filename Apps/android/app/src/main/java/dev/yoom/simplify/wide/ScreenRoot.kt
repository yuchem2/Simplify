package dev.yoom.simplify.wide

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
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
        // The width inside the bars and the cutout, as SwiftUI's safe area measures it.
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val insets = WindowInsets.safeDrawing
        val sides = with(density) { (insets.getLeft(density, direction) + insets.getRight(density, direction)).toDp() }
        val toWide = maxWidth - sides >= WIDE_MIN_WIDTH
        // Which screen was last shown, kept by the app (not state, as only a crossing hands over) so a recreated
        // activity does not hand over again. The first measure of a wide screen hands over too, so it opens on the phone's day.
        if (toWide != app.showsWide) {
            handOver(app, toWide)
            app.showsWide = toWide
        }
        if (toWide) MainView(app, app.wide) else PhoneRoot(app)
        // Swift's `onOpenURL`: the screen shown takes the link.
        LaunchedEffect(app.link) {
            val url = app.link ?: return@LaunchedEffect
            app.link = null
            if (app.showsWide) app.wide.open(url, app.memos) else app.model.open(url)
        }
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
        // Details, or an editor with nothing changed, would come back stale after the phone's changes; an editor
        // with changes, or one saving or deleting, stays for the wide screen's return rather than losing them.
        wide.popover?.let { state ->
            val editor = state.content as? dev.yoom.simplify.wide.event.EventPopoverState.Content.Editor
            val keeps = state.isBusy || editor != null && (editor.editor.isDirty || editor.phase == dev.yoom.simplify.wide.event.EventPopoverState.Phase.Saving)
            if (!keeps) wide.popover = null
        }
        // What the settings box changed (the first weekday, the marks).
        phone.takeSyncedSettings()
        if (!app.services.isSample) phone.refreshToday()
        phone.select(wide.selectedDay)
        // The wide screen may have shown a whole year; the phone's month is what it needs.
        app.calendars.show(phone.grid.weeks.flatten(), phone.calendar)
    }
}
