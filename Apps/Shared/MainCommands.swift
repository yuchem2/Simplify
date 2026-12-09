import SwiftUI
import SimplifyKit

/// The menu commands of the calendar window: 설정…, 새 일정, the view and panel switches and the
/// 이동 menu, with their shortcuts. The Mac's menu bar has them, and the iPad's (a hardware
/// keyboard's ⌘ keys, and the menu bar iPadOS shows) while its wide screen is up; under the
/// phone's screen they wait (`showsWideScreen`).
struct MainCommands: Commands {
    let model: AppModel
    let calendars: CalendarController
    #if !os(macOS)
    @FocusedValue(\.showsWideScreen) private var showsWide
    #endif

    private var isOn: Bool {
        #if os(macOS)
        true
        #else
        showsWide == true
        #endif
    }

    var body: some Commands {
        CommandGroup(replacing: .appSettings) {
            Button("설정…") { model.isSettingsOpen = true }
                .keyboardShortcut(",", modifiers: .command)
                .disabled(!isOn || model.popover != nil)
        }
        CommandGroup(replacing: .newItem) {
            Button("새 일정") { model.newEvent(on: model.selectedDay, calendars: calendars) }
                .keyboardShortcut("n", modifiers: .command)
                .disabled(!isOn || model.isModalOpen || calendars.writableSources.isEmpty)
        }
        CommandGroup(before: .toolbar) {
            // The title bar's view switch, also from the keyboard (and with the toolbar hidden).
            ForEach(Array(AppModel.CalendarView.allCases.enumerated()), id: \.element) { index, view in
                Button("\(view.label) 보기") { model.calendarView = view }
                    .keyboardShortcut(KeyEquivalent(Character("\(index + 1)")), modifiers: .command)
                    .disabled(!isOn || model.isModalOpen)
            }
            Divider()
        }
        CommandGroup(after: .toolbar) {
            // The title bar's three panel segments. ⌘\ folds the panel and brings it back as it
            // was; ⌘⇧\ goes between normal and wide.
            Group {
                Toggle(AppModel.PanelMode.hidden.label, isOn: Binding(get: { model.isPanelHidden }, set: { model.isPanelHidden = $0 }))
                    .keyboardShortcut("\\", modifiers: .command)
                Toggle(AppModel.PanelMode.normal.label, isOn: Binding(get: { model.panelMode == .normal }, set: { if $0 { model.panelMode = .normal } }))
                Toggle(AppModel.PanelMode.wide.label, isOn: Binding(get: { model.panelMode == .wide }, set: { _ in model.togglePanelWidth() }))
                    .keyboardShortcut("\\", modifiers: [.command, .shift])
            }
            .disabled(!isOn || model.isModalOpen)
        }
        MoveCommands(model: model, isOn: isOn)
    }
}

extension FocusedValues {
    /// The iPad shows the Mac's screen (`ScreenRoot`), so the window's commands act.
    @Entry var showsWideScreen: Bool?
    /// A memo is being written on the iPad: ⌘← and ⌘→ move the caret, not the page.
    @Entry var isWritingMemo: Bool?
}

/// The 이동 menu. Off under the settings modal or an event popover, and while a memo is being
/// written, so ⌘← and ⌘→ move the caret instead of the page.
private struct MoveCommands: Commands {
    let model: AppModel
    let isOn: Bool
    #if os(macOS)
    @FocusedValue(\.memoDraft) private var focusedMemo
    private var isWriting: Bool { focusedMemo != nil }
    #else
    @FocusedValue(\.isWritingMemo) private var writing
    private var isWriting: Bool { writing == true }
    #endif

    var body: some Commands {
        CommandMenu("이동") {
            Group {
                Button("오늘") { model.goToToday() }
                    .keyboardShortcut("t", modifiers: .command)
                let unit = model.pageView.unit
                Button("이전 \(unit)") { model.turnPage(by: -1) }
                    .keyboardShortcut(.leftArrow, modifiers: .command)
                Button("다음 \(unit)") { model.turnPage(by: 1) }
                    .keyboardShortcut(.rightArrow, modifiers: .command)
            }
            .disabled(!isOn || model.isModalOpen || isWriting)
        }
    }
}
