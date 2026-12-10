import SwiftData
import SwiftUI
import SimplifyKit

@main
struct SimplifyiOSApp: App {
    @State private var model: PhoneModel
    /// The iPad's wide screen (the Mac's views); the phone's own screen keeps `model`.
    @State private var wide: AppModel
    @State private var calendars: CalendarController
    @State private var memos: PhoneMemos
    @State private var sync: PhoneSync
    @Environment(\.scenePhase) private var scenePhase
    private let container: ModelContainer

    init() {
        SimplifyFonts.register()
        var isSaved = true
        var sample = false
        #if DEBUG && targetEnvironment(simulator)
        sample = PhoneSample.isOn
        #endif
        do {
            // Sample runs keep their memos and ToDos in memory: the simulator's own diary is not touched.
            container = try SimplifyStore.makeContainer(inMemory: sample)
        } catch {
            // Keep the app usable if the store cannot open; nothing is saved or synced this run.
            container = try! SimplifyStore.makeContainer(inMemory: true)
            isSaved = false
        }
        var model = PhoneModel()
        #if DEBUG && targetEnvironment(simulator)
        // Screenshots: 오늘 is the mockup's 12월 7일, so the sample's memos and ToDos show.
        if sample { model = PhoneModel(now: PhoneSample.today) }
        #endif
        // And their calendars too, so no account of the simulator's shows or is written to.
        let cache = sample ? try! SimplifyStore.makeCacheContainer(inMemory: true) : SimplifyStore.openCache()
        #if DEBUG && targetEnvironment(simulator)
        // Screenshots: example events, memos and ToDos in the simulator's own containers.
        if PhoneSample.isOn { PhoneSample.seed(diary: container, cache: cache, calendar: model.calendar) }
        #endif
        let memos = PhoneMemos(container: container, isSaved: isSaved, sweepsAttachments: isSaved && !sample)
        let calendars = CalendarController(container: cache, calendar: model.calendar)
        let wide = AppModel(calendar: model.calendar)
        _model = State(initialValue: model)
        _wide = State(initialValue: wide)
        _memos = State(initialValue: memos)
        _calendars = State(initialValue: calendars)
        // Sample runs never open a saved sync folder.
        let sync = PhoneSync(memos: memos, model: model, calendars: calendars, isEnabled: !sample)
        sync.onSettings = { wide.takeSyncedSettings() }
        _sync = State(initialValue: sync)
    }

    var body: some Scene {
        WindowGroup {
            ScreenRoot(phone: model, wide: wide, calendars: calendars, memos: memos, sync: sync)
                .task {
                    calendars.show(days: model.grid.weeks.flatMap { $0 }, calendar: model.calendar)
                    #if DEBUG && targetEnvironment(simulator)
                    if PhoneSample.isOn { return PhoneSample.open(model) }
                    #endif
                    calendars.startAutoSync()
                }
                .onChange(of: scenePhase) { _, phase in
                    switch phase {
                    case .active:
                        #if DEBUG && targetEnvironment(simulator)
                        if PhoneSample.isOn { break }
                        #endif
                        model.refreshToday()
                        wide.refreshToday()
                        memos.reloadIfChangedElsewhere()
                        calendars.appBecameActive()
                        sync.appBecameActive()
                    case .background:
                        memos.flush()
                        sync.flushNow()
                        WidgetRefresh.flush()
                    default: break
                    }
                }
                // Midnight while the app is open: 오늘 moves on.
                .onReceive(NotificationCenter.default.publisher(for: .NSCalendarDayChanged).receive(on: DispatchQueue.main)) { _ in
                    model.refreshToday()
                }
                .onReceive(NotificationCenter.default.publisher(for: .NSSystemTimeZoneDidChange)) { _ in
                    NSTimeZone.resetSystemTimeZone()
                    model.rebuildCalendar()
                }
        }
        .modelContainer(container)
        // The Mac's menus and ⌘ keys, for the iPad's wide screen (`MainCommands`).
        .commands { MainCommands(model: wide, calendars: calendars) }
    }
}
