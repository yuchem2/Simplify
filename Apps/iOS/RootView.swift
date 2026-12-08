import SwiftUI
import SimplifyKit

/// The phone's one screen: the page the tab bar picked, and the tab bar under it. Pages change by
/// the tab bar only; a sideways swipe steps the page's own day, week or month (docs/MOBILE_SCREENS.md §1–2).
struct RootView: View {
    @Bindable var model: PhoneModel
    @Bindable var calendars: CalendarController
    let memos: PhoneMemos
    let sync: PhoneSync

    var body: some View {
        #if DEBUG && targetEnvironment(simulator)
        if let shot = PhoneSample.shot, shot.hasPrefix("widgets") {
            WidgetBoard(page: shot == "widgets" ? 1 : 2)
        } else {
            screen
        }
        #else
        screen
        #endif
    }

    private var screen: some View {
        VStack(spacing: 0) {
            Group {
                switch model.tab {
                case .calendar: CalendarPage(model: model, calendars: calendars, memos: memos)
                case .memo: MemoPage(model: model, memos: memos)
                case .todo: TodoPage(model: model, memos: memos)
                case .settings: SettingsPage(model: model, calendars: calendars, sync: sync, memos: memos)
                }
            }
            .frame(maxHeight: .infinity)
            .overlay(alignment: .bottom) {
                WriteFailureToast(calendars: calendars)
            }
            if !model.isEditingMemo {
                TabBar(selection: $model.tab)
            }
        }
        .background(Color.paper.ignoresSafeArea())
        .foregroundStyle(.ink)
        .environment(\.showsPalettePatterns, model.showsPatterns)
        .onChange(of: model.tab) { _, tab in
            if tab != .memo { memos.flush() }
        }
        // A ToDo ticked, renamed or gone (here, a widget, another device): the open memo's chips follow, as on the Mac.
        .onChange(of: memos.todos.revision) { memos.refreshChips() }
        .onChange(of: model.month) { _, _ in
            calendars.show(days: model.grid.weeks.flatMap { $0 }, calendar: model.calendar)
        }
        .onChange(of: model.calendar) { _, _ in
            calendars.show(days: model.grid.weeks.flatMap { $0 }, calendar: model.calendar)
        }
        .sheet(isPresented: $calendars.showsUnsentList) {
            ScrollView { UnsentWritesList(calendars: calendars) }
                .presentationDetents([.medium])
                .presentationBackground(Color.paper)
        }
    }
}

/// 달력 · 메모 · 할 일 · 설정, with a 2 pt ink bar over the open one.
struct TabBar: View {
    @Binding var selection: PhoneModel.Tab

    var body: some View {
        HStack(spacing: 0) {
            ForEach(PhoneModel.Tab.allCases, id: \.self) { tab in
                let isOn = tab == selection
                Button { selection = tab } label: {
                    VStack(spacing: Metrics.spaceXxs) {
                        TabGlyph(tab: tab).frame(width: 22, height: 22)
                        Text(tab.label).font(.system(size: 11, weight: isOn ? .semibold : .regular))
                    }
                    .foregroundStyle(isOn ? Color.ink : Color.inkSoft)
                    .frame(maxWidth: .infinity)
                    .padding(.top, Metrics.spaceS + Metrics.spaceXs)
                    .padding(.bottom, Metrics.spaceXs)
                    .overlay(alignment: .top) {
                        if isOn { Rectangle().fill(.ink).frame(height: 2) }
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(isOn ? .isSelected : [])
            }
        }
        .padding(.horizontal, Metrics.spaceM)
        .background(Color.paper)
        .overlay(alignment: .top) { Rectangle().fill(.shade).frame(height: Metrics.line) }
    }
}

/// The tab pictures, drawn in ink lines like the mockup's (no SF Symbols weight to fight with).
private struct TabGlyph: View {
    let tab: PhoneModel.Tab

    var body: some View {
        Canvas { context, size in
            let s = size.width / 24
            func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: x * s, y: y * s) }
            var path = Path()
            switch tab {
            case .calendar:
                path.addRect(CGRect(x: 4 * s, y: 5 * s, width: 16 * s, height: 15 * s))
                path.move(to: p(4, 9.5)); path.addLine(to: p(20, 9.5))
                path.move(to: p(9, 3)); path.addLine(to: p(9, 7))
                path.move(to: p(15, 3)); path.addLine(to: p(15, 7))
            case .memo:
                path.move(to: p(5, 19)); path.addLine(to: p(6, 15)); path.addLine(to: p(16, 5))
                path.addLine(to: p(19, 8)); path.addLine(to: p(9, 18)); path.closeSubpath()
            case .todo:
                path.addRect(CGRect(x: 4.5 * s, y: 4.5 * s, width: 15 * s, height: 15 * s))
                path.move(to: p(8.5, 12)); path.addLine(to: p(11, 14.5)); path.addLine(to: p(15.5, 9.5))
            case .settings:
                path.addEllipse(in: CGRect(x: 9 * s, y: 9 * s, width: 6 * s, height: 6 * s))
                for (a, b) in [((12, 3), (12, 5.5)), ((12, 18.5), (12, 21)), ((3, 12), (5.5, 12)), ((18.5, 12), (21, 12)),
                               ((5.6, 5.6), (7.4, 7.4)), ((16.6, 16.6), (18.4, 18.4)), ((5.6, 18.4), (7.4, 16.6)), ((16.6, 7.4), (18.4, 5.6))] {
                    path.move(to: p(CGFloat(a.0), CGFloat(a.1))); path.addLine(to: p(CGFloat(b.0), CGFloat(b.1)))
                }
            }
            context.stroke(path, with: .foreground, lineWidth: 1.5)
        }
        .accessibilityHidden(true)
    }
}

/// ‹ what moves ›: the title in the display face with its small note after it.
struct StepTitle: View {
    let main: String
    let small: String
    let previous: String
    let next: String
    let step: (Int) -> Void

    var body: some View {
        HStack(spacing: 0) {
            arrow("‹", label: previous) { step(-1) }
            // Where 오늘 and the segment leave no room (a week on a 6.1" phone), the small span goes
            // first; a title that ran on would widen the whole page past the screen.
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .firstTextBaseline, spacing: Metrics.spaceXs) {
                    Text(main).font(.display(22)).monospacedDigit()
                    Text(small).font(.system(size: 13)).foregroundStyle(.inkSoft).monospacedDigit()
                }
                Text(main).font(.display(22)).monospacedDigit()
            }
            .lineLimit(1)
            .accessibilityElement(children: .combine)
            arrow("›", label: next) { step(1) }
        }
        .padding(.leading, -Metrics.spaceM)
    }

    private func arrow(_ glyph: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(glyph).font(.system(size: 22)).foregroundStyle(.inkSoft)
                .frame(width: 28, height: 40)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

extension View {
    /// A sideways drag steps what the page shows: to the left the next, to the right the previous.
    /// Simultaneous, so the scroll view under it keeps scrolling up and down.
    func stepSwipe(isEnabled: Bool = true, _ step: @escaping (Int) -> Void) -> some View {
        simultaneousGesture(DragGesture(minimumDistance: 20).onEnded { value in
            if let steps = SwipeStep.of(value.translation) { step(steps) }
        }, isEnabled: isEnabled)
    }
}

enum SwipeStep {
    /// Judged on letting go: past 50 pt and more sideways than up or down, +1 to the left, -1 to the right.
    static func of(_ translation: CGSize) -> Int? {
        let dx = translation.width
        guard abs(dx) > 50, abs(dx) > abs(translation.height) else { return nil }
        return dx < 0 ? 1 : -1
    }
}

/// The header row over a page: what moves on the left, the page's controls on the right.
struct PageHeader<Leading: View, Trailing: View>: View {
    @ViewBuilder var leading: Leading
    @ViewBuilder var trailing: Trailing

    var body: some View {
        HStack(spacing: Metrics.spaceM) {
            leading
            Spacer(minLength: 0)
            trailing
        }
        .padding(.horizontal, Metrics.spaceXl)
        .padding(.top, Metrics.spaceXs)
        .padding(.bottom, Metrics.spaceS)
    }
}

/// The heavy rule under a header.
struct Spine: View {
    var body: some View {
        Rectangle().fill(.ink).frame(height: Metrics.lineSpine)
    }
}

/// 하루 / 주 / 달 over 메모.
struct ScopeSegment: View {
    @Bindable var model: PhoneModel

    var body: some View {
        // Day, week, month: the picked day need not be today.
        HStack(spacing: Metrics.spaceXs) {
            TodayButton(model: model)
            SegmentedTabs([(PeriodScope.day, model.selectedDay == model.today ? "오늘" : "하루"), (.week, "주"), (.month, "달")], selection: $model.scope)
                .font(.system(size: 12))
        }
    }
}

/// 오늘 as one more square segment just before the header's segments, while the picked day is another.
struct TodayButton: View {
    let model: PhoneModel

    var body: some View {
        if model.selectedDay != model.today {
            // Never shown as chosen; picking it goes back to today.
            SegmentedTabs([(true, "오늘")], selection: Binding(get: { false }, set: { _ in model.goToToday() }))
                .font(.system(size: 12))
        }
    }
}

/// The header of 메모 and 할 일: ‹ the day, week or month › and the page's controls. 할 일 passes
/// `.day` so it always steps by the day, leaving 메모's scope alone.
struct PeriodHeader<Extra: View>: View {
    @Bindable var model: PhoneModel
    var scope: PeriodScope?
    @ViewBuilder var extra: Extra

    var body: some View {
        let scope = scope ?? model.scope
        let title = DayFollow.title(model.selectedDay, scope: scope, calendar: model.calendar)
        let unit = switch scope {
        case .day: "날"
        case .week: "주"
        case .month: "달"
        }
        PageHeader {
            StepTitle(main: title.main, small: title.small, previous: "이전 \(unit)", next: "다음 \(unit)") { model.step(by: $0, scope: scope) }
        } trailing: {
            extra
        }
    }
}
