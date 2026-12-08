import AppIntents
import SwiftUI
import WidgetKit
import SimplifyKit

/// The iPhone's home and lock screen widgets (docs/MOBILE_SCREENS.md §4).
@main
struct PhoneWidgets: WidgetBundle {
    init() {
        SimplifyFonts.register()
    }

    var body: some Widget {
        NextEventWidget()
        TodayTodoWidget()
        TodayWidget()
        TodayMemoWidget()
        MonthWidget()
        LockDateWidget()
        LockEventWidget()
        LockTodoWidget()
    }
}

struct NextEventWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "PhoneNextEvent", provider: DayProvider()) { entry in
            PhoneNextView(entry.moment).containerBackground(Color.widgetSurface, for: .widget)
        }
        .configurationDisplayName("다음 일정")
        .description("오늘 날짜와 다음 일정을 보여 줘요.")
        .supportedFamilies([.systemSmall])
        .contentMarginsDisabled()
    }
}

struct TodayTodoWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "PhoneTodayTodo", provider: DayProvider()) { entry in
            PhoneTodoView(entry.moment, todoIntent: ToggleTodoIntent.make).containerBackground(Color.widgetSurface, for: .widget)
        }
        .configurationDisplayName("오늘 할 일")
        .description("오늘 할 일을 보여 주고, 위젯에서 바로 체크해요.")
        .supportedFamilies([.systemSmall])
        .contentMarginsDisabled()
    }
}

struct TodayWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "PhoneToday", provider: DayProvider()) { entry in
            PhoneTodayView(entry.moment).containerBackground(Color.widgetSurface, for: .widget)
        }
        .configurationDisplayName("오늘")
        .description("오늘 남은 일정과 다가오는 일정을 보여 줘요.")
        .supportedFamilies([.systemMedium])
        .contentMarginsDisabled()
    }
}

struct TodayMemoWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "PhoneTodayMemo", provider: DayProvider()) { entry in
            PhoneMemoView(entry.moment).containerBackground(Color.widgetSurface, for: .widget)
        }
        .configurationDisplayName("오늘 메모")
        .description("오늘 메모의 첫 줄들을 보여 줘요.")
        .supportedFamilies([.systemMedium])
        .contentMarginsDisabled()
    }
}

/// 이번 달, in either look (위젯 편집 › 보기).
struct MonthWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: "PhoneMonth", intent: MonthLookIntent.self, provider: MonthProvider()) { entry in
            PhoneMonthView(entry.moment, look: entry.look, todoIntent: ToggleTodoIntent.make)
                .containerBackground(Color.widgetSurface, for: .widget)
        }
        .configurationDisplayName("이번 달")
        .description("이번 달 장부를 보여 줘요. 위젯 편집에서 '달력과 일정' 또는 '달력만'을 골라요.")
        .supportedFamilies([.systemLarge])
        .contentMarginsDisabled()
    }
}

struct LockDateWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "PhoneLockDate", provider: DayProvider()) { entry in
            PhoneLockDateView(entry.moment).containerBackground(.clear, for: .widget)
        }
        .configurationDisplayName("날짜")
        .description("오늘 날짜와 요일")
        .supportedFamilies([.accessoryCircular])
    }
}

struct LockEventWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "PhoneLockEvent", provider: DayProvider()) { entry in
            PhoneLockEventView(entry.moment).containerBackground(.clear, for: .widget)
        }
        .configurationDisplayName("다음 일정")
        .description("다음 일정과 그 캘린더, 장소")
        .supportedFamilies([.accessoryRectangular])
    }
}

struct LockTodoWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "PhoneLockTodo", provider: DayProvider()) { entry in
            PhoneLockTodoView(entry.moment).containerBackground(.clear, for: .widget)
        }
        .configurationDisplayName("할 일")
        .description("오늘 할 일")
        .supportedFamilies([.accessoryRectangular])
    }
}

// MARK: - Timelines

struct DayEntry: TimelineEntry {
    let date: Date
    let moment: WidgetMoment
    var look: PhoneMonthLook = .withEvents
}

/// As the Mac's: reads the shared stores once per timeline and makes an entry for every moment the
/// content changes on its own (an event starting or ending, midnight).
struct DayProvider: TimelineProvider {
    func placeholder(in context: Context) -> DayEntry {
        DayEntry(date: .now, moment: WidgetMoment(data: .sample(), date: .now))
    }

    func getSnapshot(in context: Context, completion: @escaping (DayEntry) -> Void) {
        completion(DayEntry(date: .now, moment: WidgetMoment(data: context.isPreview ? .sample() : WidgetStore.load(), date: .now)))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<DayEntry>) -> Void) {
        completion(Self.timeline())
    }

    static func timeline(look: PhoneMonthLook = .withEvents) -> Timeline<DayEntry> {
        // The extension process outlives a time zone change; read the zone afresh.
        NSTimeZone.resetSystemTimeZone()
        let now = Date.now
        let calendar = Calendar.simplify
        let data = WidgetStore.load(now: now, calendar: calendar)
        let dates = WidgetContent.timeline(now: now, events: data.events, calendar: calendar)
        return Timeline(entries: dates.map { DayEntry(date: $0, moment: WidgetMoment(data: data, date: $0, calendar: calendar), look: look) },
                        policy: .after(WidgetContent.renewal(now: now, calendar: calendar)))
    }
}

struct MonthLookIntent: WidgetConfigurationIntent {
    static let title: LocalizedStringResource = "이번 달 보기"
    static let description = IntentDescription("이번 달 위젯의 모양")

    @Parameter(title: "보기", default: .withEvents) var look: MonthLookChoice

    init() {}
}

enum MonthLookChoice: String, AppEnum {
    case withEvents, calendarOnly

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "보기"
    static let caseDisplayRepresentations: [MonthLookChoice: DisplayRepresentation] = [
        .withEvents: "달력과 일정",
        .calendarOnly: "달력만",
    ]

    var look: PhoneMonthLook { self == .calendarOnly ? .calendarOnly : .withEvents }
}

struct MonthProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> DayEntry {
        DayEntry(date: .now, moment: WidgetMoment(data: .sample(), date: .now))
    }

    func snapshot(for configuration: MonthLookIntent, in context: Context) async -> DayEntry {
        DayEntry(date: .now, moment: WidgetMoment(data: context.isPreview ? .sample() : WidgetStore.load(), date: .now),
                 look: configuration.look.look)
    }

    func timeline(for configuration: MonthLookIntent, in context: Context) async -> Timeline<DayEntry> {
        DayProvider.timeline(look: configuration.look.look)
    }
}
