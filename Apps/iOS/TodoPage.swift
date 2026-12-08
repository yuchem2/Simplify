import SwiftUI
import SimplifyKit

/// 할 일: the picked period's ToDos, the same ones memo chips stand for; on a day the week's
/// follow under them (docs/MOBILE_SCREENS.md §1.4).
struct TodoPage: View {
    @Bindable var model: PhoneModel
    let todos: TodoBook
    @State private var newTitle = ""
    @FocusState private var adding: Bool

    var body: some View {
        let period = model.period
        VStack(spacing: 0) {
            PeriodHeader(model: model) { ScopeSegment(model: model) }
                .stepSwipe { model.step(by: $0) }
            Spine()
            List {
                section(period, title: sectionTitle(period))
                if model.scope == .day {
                    let week = Period(containing: model.selectedDay, scope: .week, calendar: model.calendar)
                    section(week, title: DayFollow.title(model.selectedDay, scope: .week, calendar: model.calendar).small)
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .environment(\.defaultMinListRowHeight, 40)
            .stepSwipe { model.step(by: $0) }
            HStack(spacing: Metrics.spaceM) {
                TextField("", text: $newTitle, prompt: Text("+ \(addLabel) 할 일 추가").foregroundStyle(Color.inkSoft))
                    .font(.system(size: 14))
                    .focused($adding)
                    .submitLabel(.done)
                    .onSubmit(add)
                if adding, !newTitle.isEmpty {
                    Button("추가", action: add).buttonStyle(DrawnButtonStyle(.primary))
                }
            }
            .padding(.horizontal, Metrics.spaceXl)
            .padding(.vertical, Metrics.spaceM + 2)
            .overlay(alignment: .top) { Rectangle().fill(.shade).frame(height: Metrics.line) }
        }
        .onChange(of: adding) { _, on in model.isEditingMemo = on }
    }

    private var addLabel: String {
        switch model.scope {
        case .day: model.holdsToday ? "오늘" : "이날"
        case .week: model.holdsToday ? "이번 주" : "이 주"
        case .month: model.holdsToday ? "이번 달" : "이 달"
        }
    }

    private func sectionTitle(_ period: Period) -> String {
        switch period.scope {
        case .day: model.holdsToday ? "오늘" : DayFollow.title(model.selectedDay, scope: .day, calendar: model.calendar).main
        case .week: model.holdsToday ? "이번 주" : DayFollow.title(model.selectedDay, scope: .week, calendar: model.calendar).main
        case .month: model.holdsToday ? "이번 달" : DayFollow.title(model.selectedDay, scope: .month, calendar: model.calendar).main
        }
    }

    @ViewBuilder
    private func section(_ period: Period, title: String) -> some View {
        let entries = todos.entries(for: period)
        let heading = period.scope == .week && model.scope == .day ? "이번 주 · \(title)" : title
        Section {
            if entries.isEmpty {
                Text("할 일이 없어요").font(.system(size: 14)).foregroundStyle(.inkSoft)
                    // Where a row's title starts, past its box.
                    .listRowInsets(EdgeInsets(top: 0, leading: Metrics.spaceXl + TodoRow.boxWidth + TodoRow.gap, bottom: 0, trailing: Metrics.spaceXl))
                    .listRowBackground(Color.paper)
                    .listRowSeparator(.hidden)
            }
            ForEach(entries) { entry in
                TodoRow(entry: entry) { todos.setDone(entry.todoID, !entry.isDone) }
                    .listRowInsets(EdgeInsets(top: 0, leading: Metrics.spaceXl, bottom: 0, trailing: Metrics.spaceXl))
                    .listRowBackground(Color.paper)
                    .listRowSeparatorTint(.shadeSoft)
                    // A long press, so sideways stays the period's step.
                    .contextMenu {
                        Button("지우기", role: .destructive) { todos.remove(entry) }
                    }
            }
        } header: {
            HStack {
                Text(heading).font(.system(size: 12, weight: .semibold)).foregroundStyle(.ink)
                Spacer()
                Text("\(entries.count { $0.isDone })/\(entries.count)").font(.system(size: 12)).monospacedDigit().foregroundStyle(.inkSoft)
            }
            .listRowInsets(EdgeInsets(top: Metrics.spaceL, leading: Metrics.spaceXl, bottom: Metrics.spaceXs, trailing: Metrics.spaceXl))
            .background(Color.paper)
        }
    }

    private func add() {
        let title = newTitle.trimmingCharacters(in: .whitespaces)
        guard !title.isEmpty else { adding = false; return }
        todos.add(title, to: model.period)
        newTitle = ""
    }
}

/// A ToDo with its box; the label's colour mark at the right.
private struct TodoRow: View {
    let entry: TodoEntry
    let toggle: () -> Void
    static let boxWidth: CGFloat = 28
    static let gap: CGFloat = Metrics.spaceM + 2

    var body: some View {
        HStack(spacing: Self.gap) {
            Button(action: toggle) { CheckBox(isOn: entry.isDone, size: 16) }
                .buttonStyle(.plain)
                .frame(width: Self.boxWidth, height: 40)
                .contentShape(Rectangle())
            Text(entry.title).font(.system(size: 14))
                .foregroundStyle(entry.isDone ? Color.inkSoft : Color.ink)
                .ledgerStrikethrough(entry.isDone, color: .inkFaint)
            Spacer(minLength: 0)
            if let label = entry.label { Mark(label.ink, size: 8, outlined: false) }
        }
        .frame(minHeight: 40)
        .accessibilityElement(children: .combine)
        .accessibilityValue(entry.isDone ? "완료" : "안 함")
        .accessibilityAction(named: entry.isDone ? "완료 취소" : "완료", toggle)
    }
}
