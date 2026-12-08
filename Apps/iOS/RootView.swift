import SwiftUI
import SimplifyKit

/// The phone's one screen: 달력 · 메모 · 할 일 as pages that swipe sideways, 설정 by its tab only,
/// and the tab bar under them (docs/MOBILE_SCREENS.md §1–2).
struct RootView: View {
    @Bindable var model: PhoneModel
    @Bindable var calendars: CalendarController
    let memos: PhoneMemos
    let sync: PhoneSync
    /// The page the swipe has reached; kept in step with `model.tab`.
    @State private var page: PhoneModel.Tab? = .calendar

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
            ZStack {
                pager
                    .opacity(model.tab == .settings ? 0 : 1)
                    .allowsHitTesting(model.tab != .settings)
                if model.tab == .settings {
                    SettingsPage(model: model, calendars: calendars, sync: sync, memos: memos)
                }
            }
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
            if PhoneModel.Tab.pages.contains(tab), page != tab {
                withAnimation(.easeOut(duration: Metrics.motionPanel)) { page = tab }
            }
            if tab != .memo { memos.flush() }
        }
        // A ToDo ticked, renamed or gone (here, a widget, another device): the open memo's chips follow, as on the Mac.
        .onChange(of: memos.todos.revision) { memos.refreshChips() }
        .onChange(of: page) { _, page in
            if let page, model.tab != .settings, model.tab != page { model.tab = page }
        }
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

    /// The three pages side by side, one screen wide each, snapping to a page.
    private var pager: some View {
        ScrollView(.horizontal) {
            LazyHStack(spacing: 0) {
                ForEach(PhoneModel.Tab.pages, id: \.self) { tab in
                    Group {
                        switch tab {
                        case .calendar: CalendarPage(model: model, calendars: calendars, memos: memos)
                        case .memo: MemoPage(model: model, memos: memos)
                        default: TodoPage(model: model, todos: memos.todos)
                        }
                    }
                    .containerRelativeFrame(.horizontal)
                    .id(tab)
                }
            }
            .scrollTargetLayout()
        }
        .scrollTargetBehavior(.paging)
        .scrollPosition(id: $page)
        .scrollIndicators(.hidden)
        // Writing a memo, a finger on the month grid, or a sheet: the pages hold still.
        .scrollDisabled(model.pausesPaging)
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
            HStack(alignment: .firstTextBaseline, spacing: Metrics.spaceXs) {
                Text(main).font(.display(22)).monospacedDigit()
                Text(small).font(.system(size: 13)).foregroundStyle(.inkSoft).monospacedDigit()
            }
            .lineLimit(1)
            .fixedSize()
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

/// 하루 / 주 / 달, which 메모 and 할 일 share.
struct ScopeSegment: View {
    @Bindable var model: PhoneModel

    var body: some View {
        // Day, week, month: the picked day need not be today.
        SegmentedTabs([(PeriodScope.day, "하루"), (.week, "주"), (.month, "달")], selection: $model.scope)
            .font(.system(size: 12))
    }
}

/// The header of 메모 and 할 일: ‹ the day, week or month › and the scope segment.
struct PeriodHeader<Extra: View>: View {
    @Bindable var model: PhoneModel
    @ViewBuilder var extra: Extra

    var body: some View {
        let title = DayFollow.title(model.selectedDay, scope: model.scope, calendar: model.calendar)
        let unit = switch model.scope {
        case .day: "날"
        case .week: "주"
        case .month: "달"
        }
        PageHeader {
            StepTitle(main: title.main, small: title.small, previous: "이전 \(unit)", next: "다음 \(unit)") { model.step(by: $0) }
        } trailing: {
            extra
        }
    }
}
