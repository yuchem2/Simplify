import SwiftUI
import SimplifyKit

/// The app's screen by its width: from the Mac window's narrowest (`MainView.minWidth`) the Mac's
/// screen, narrower the phone's. An iPad crosses it in split view or when turned, and the picked
/// day goes along; a phone never reaches it.
struct ScreenRoot: View {
    let phone: PhoneModel
    let wide: AppModel
    let calendars: CalendarController
    let memos: PhoneMemos
    let sync: PhoneSync
    @State private var isWide = false

    var body: some View {
        Group {
            if isWide {
                MainView(model: wide, calendars: calendars, memos: memos, sync: sync)
            } else {
                RootView(model: phone, calendars: calendars, memos: memos, sync: sync)
            }
        }
        .onGeometryChange(for: Bool.self) { [minWidth = MainView.minWidth] in $0.size.width >= minWidth } action: { toWide in
            // Only a crossing: the first measure of a phone leaves its day as the app opened it.
            guard toWide != isWide else { return }
            if toWide {
                // A memo being written on the phone's screen is saved now, and its keyboard goes with it.
                memos.flush()
                phone.isEditingMemo = false
                // What changed while the narrow screen showed: the time zone and today (only the
                // shown screen hears those), and the settings it set (the first weekday, the marks).
                wide.timeZoneDidChange()
                wide.takeSyncedSettings()
                wide.select(phone.selectedDay)
            } else {
                // The settings box's changes (the first weekday, the marks).
                phone.takeSyncedSettings()
                phone.refreshToday()
                phone.select(wide.selectedDay)
                // The wide screen may have shown a whole year; the phone's month is what it needs.
                calendars.show(days: phone.grid.weeks.flatMap { $0 }, calendar: phone.calendar)
            }
            isWide = toWide
        }
        .focusedSceneValue(\.showsWideScreen, isWide)
        .focusedSceneValue(\.isWritingMemo, memos.isWriting)
        #if DEBUG && targetEnvironment(simulator)
        .task { await PhoneSample.openWide(wide, calendars: calendars) }
        #endif
        // A widget or another app opened `simplify://…`: the phone's model reads it (`AppLink`).
        // The wide screen goes there too, as the Mac's `AppModel.open`: not over settings or an
        // event popover; a memo link opens its period's memo in the panel.
        .onOpenURL { url in
            phone.open(url)
            guard isWide else { return }
            // The panel opens the memo itself; the phone's page must not open it again later.
            phone.requestedNote = nil
            wide.refreshToday()
            guard !wide.isModalOpen, let target = AppLink.target(from: url, calendar: wide.calendar) else { return }
            wide.select(target.day)
            if target.tab == .memo {
                wide.panelScope = target.scope
                memos.open(Period(containing: wide.selectedDay, scope: target.scope, calendar: wide.calendar), note: target.note)
            } else {
                wide.panelScope = .day
            }
        }
    }
}
