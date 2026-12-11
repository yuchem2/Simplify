import SwiftUI
import SimplifyKit

/// 할 일: the picked day, its week and its month on one page, each group the same ToDos memo chips
/// stand for, under a head line like the Mac panel's that folds it and holds its 가져오기 (docs/MOBILE_SCREENS.md §1.4).
struct TodoPage: View {
    @Bindable var model: PhoneModel
    let memos: PhoneMemos
    /// The group whose "할 일 추가" is open; one at a time.
    @State private var addingTo: PeriodScope?
    @State private var newTitle = ""
    @FocusState private var focus: PeriodScope?
    /// Where the open field is, so a tap on it does not put the keyboard away.
    @State private var fieldFrame: CGRect = .zero
    @State private var importing: Period?
    /// 이름 고치기: the row whose title is a field in its place.
    @State private var renaming: TodoEntry?
    @State private var editTitle = ""
    @FocusState private var isRenaming: Bool
    /// 넘기기 › 다른 날짜…: the ToDo and the period it is passed from.
    @State private var passing: (entry: TodoEntry, from: Period)?
    private nonisolated static let space = "todoPage"

    private var todos: TodoBook { memos.todos }

    var body: some View {
        VStack(spacing: 0) {
            PeriodHeader(model: model, scope: .day) { TodayButton(model: model) }
                .stepSwipe { model.step(by: $0, scope: .day) }
            Spine()
            List {
                ForEach([PeriodScope.day, .week, .month], id: \.self, content: section)
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .environment(\.defaultMinListRowHeight, 40)
            .scrollDismissesKeyboard(.immediately)
            .stepSwipe { model.step(by: $0, scope: .day) }
            if [PeriodScope.day, .week, .month].contains(where: { !todos.entries(for: period($0)).isEmpty }) {
                LongPressHint("hint.todoLongPress", "할 일을 길게 누르면 이름·색·넘기기를 고칠 수 있어요.")
            }
        }
        .coordinateSpace(.named(Self.space))
        // A link that takes the page away keeps a name being typed.
        .onDisappear { finishRenaming() }
        // A tap anywhere but the open field (buttons still work) puts the keyboard away; typed words stay.
        .simultaneousGesture(SpatialTapGesture(coordinateSpace: .named(Self.space)).onEnded { tap in
            // finishRenaming too, in case the field never got the keyboard.
            if !fieldFrame.contains(tap.location) { focus = nil; isRenaming = false; finishRenaming() }
        })
        .onChange(of: focus) { old, new in
            model.isEditingMemo = new != nil || isRenaming
            // The keyboard went down on an empty field: fold it back to "할 일 추가". Checked after this
            // event's handlers, so Return's add and another group's "할 일 추가" come first.
            guard new == nil else { return }
            Task { if focus == nil, addingTo == old, newTitle.trimmingCharacters(in: .whitespaces).isEmpty { addingTo = nil } }
        }
        // Return or the keyboard going down keeps the new name.
        .onChange(of: isRenaming) { _, on in
            model.isEditingMemo = on || focus != nil
            if !on { finishRenaming() }
        }
        // A swipe or ‹ › to another day.
        .onChange(of: model.selectedDay) { focus = nil; isRenaming = false }
        .sheet(isPresented: Binding { importing != nil } set: { if !$0 { importing = nil } }) {
            if let importing { TodoImportSheet(period: importing, model: model, memos: memos) }
        }
        .sheet(isPresented: Binding { passing != nil } set: { if !$0 { passing = nil } }) {
            if let passing { TodoPassSheet(entry: passing.entry, from: passing.from, model: model, todos: todos) }
        }
        #if DEBUG && targetEnvironment(simulator)
        .task {
            if PhoneSample.shot == "import" || PhoneSample.shot == "import-discard" { importing = period(.day) }
            if PhoneSample.shot == "pass-discard", let scope = [PeriodScope.day, .week, .month].first(where: { !todos.entries(for: period($0)).isEmpty }) {
                passing = (todos.entries(for: period(scope))[0], period(scope))
            }
            if PhoneSample.shot == "adding" { try? await Task.sleep(for: .seconds(1)); open(.week) }
        }
        #endif
    }

    private func period(_ scope: PeriodScope) -> Period {
        Period(containing: model.selectedDay, scope: scope, calendar: model.calendar)
    }

    /// 오늘 / 12월 7일, 이번 주 · 12.6 – 12.12 / 12월 1주차, 이번 달 · 12월 / 12월.
    private func title(_ scope: PeriodScope) -> String {
        let name = DayFollow.title(model.selectedDay, scope: scope, calendar: model.calendar)
        guard period(scope).contains(model.today) else { return name.main }
        switch scope {
        case .day: return "오늘"
        case .week: return "이번 주 · \(name.small)"
        case .month: return "이번 달 · \(name.main)"
        }
    }

    @ViewBuilder
    private func section(_ scope: PeriodScope) -> some View {
        let entries = todos.entries(for: period(scope))
        let isFolded = model.foldedTodos.contains(scope)
        Section {
            if !isFolded {
                if entries.isEmpty {
                    Text("할 일이 없어요").font(.system(size: 14)).foregroundStyle(.inkSoft)
                        .frame(minHeight: 40)
                        .ledgerRow(leading: Self.titleInset)
                }
                ForEach(entries) { row($0, in: period(scope)) }
                addLine(scope)
            }
        } header: {
            head(scope, entries: entries, isFolded: isFolded)
        }
    }

    /// The Mac panel's "할 일" rule: the title, its count while folded (`7 · 완료 2`), the ink line,
    /// 가져오기 and the chevron. A tap on the line (가져오기 aside) folds or opens the group.
    private func head(_ scope: PeriodScope, entries: [TodoEntry], isFolded: Bool) -> some View {
        let done = entries.count(where: \.isDone)
        let fold = {
            if isFolded { model.foldedTodos.remove(scope) } else { model.foldedTodos.insert(scope) }
        }
        // SectionRule's line, with the title held whole: a week's name with its count would wrap there.
        return HStack(spacing: Metrics.spaceM) {
            Text(title(scope)).font(.system(size: 12, weight: .semibold)).fixedSize()
                .accessibilityAddTraits(.isHeader)
            if isFolded, !entries.isEmpty {
                Text("\(entries.count) · 완료 \(done)").font(.system(size: 12)).foregroundStyle(.inkSoft).monospacedDigit().fixedSize()
                    .accessibilityLabel("할 일 \(entries.count)개, 완료 \(done)개")
            }
            Rectangle().fill(.ink).frame(height: Metrics.line)
            Button("가져오기") { importing = period(scope) }.buttonStyle(DrawnButtonStyle(.text)).fixedSize()
            Button(action: fold) {
                Text("›").font(.system(size: 17)).rotationEffect(.degrees(isFolded ? 0 : 90))
                    .frame(width: 24, height: 32)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(isFolded ? "펼치기" : "접기")
            .accessibilityValue(isFolded ? "접힘" : "펼침")
        }
        .contentShape(Rectangle())
        .onTapGesture(perform: fold)
        .listRowInsets(EdgeInsets(top: Metrics.spaceL, leading: Metrics.spaceXl, bottom: Metrics.spaceXs, trailing: Metrics.spaceXl))
        .background(Color.paper)
    }

    private func row(_ entry: TodoEntry, in home: Period) -> some View {
        let places = entry.elsewhere.compactMap { $0.period(calendar: model.calendar) }
        return Group {
            if renaming?.id == entry.id {
                renameLine(entry)
            } else {
                TodoRow(entry: entry, linked: places.isEmpty ? nil : places.map { TodoNames.short($0, now: model.today) }.joined(separator: " · ")) {
                    todos.setDone(entry.todoID, !entry.isDone)
                }
                // A long press, so sideways stays the day's step.
                .contextMenu { menu(entry, in: home) }
            }
        }
        .listRowInsets(EdgeInsets(top: 0, leading: Metrics.spaceXl, bottom: 0, trailing: Metrics.spaceXl))
        .listRowBackground(Color.paper)
        .listRowSeparatorTint(.shadeSoft)
    }

    /// The Mac's right-click menu: 이름 고치기 · 색 › · 넘기기 › · 지우기 (for a linked row, 이 칸에서 빼기).
    @ViewBuilder
    private func menu(_ entry: TodoEntry, in home: Period) -> some View {
        Button("이름 고치기") { startRenaming(entry) }
        // 색: 없음 and the nine colours, the label's ticked, as in the Mac's right-click menu.
        Picker("색", selection: Binding { entry.label } set: { todos.setLabel(entry.todoID, $0) }) {
            Text("없음").tag(Palette?.none)
            ForEach(Palette.allCases, id: \.self) { palette in
                Label {
                    Text(palette.name)
                } icon: {
                    // A menu draws its icons in one colour unless the image keeps its own.
                    Image(uiImage: UIImage(systemName: "square.fill")!.withTintColor(UIColor(palette.ink), renderingMode: .alwaysOriginal))
                }
                .tag(Optional(palette))
            }
        }
        .pickerStyle(.menu)
        let groups = TodoNames.passTargets(from: home)
        Menu("넘기기") {
            ForEach(groups.indices, id: \.self) { index in
                ForEach(groups[index]) { target in
                    Button { todos.pass(entry, to: target.period) } label: {
                        Text(target.name)
                        Text(TodoNames.menuDetail(target.period))
                    }
                }
                Divider()
            }
            Button("다른 날짜…") { passing = (entry, home) }
        }
        Divider()
        Button(entry.isLink ? "이 칸에서 빼기" : "지우기", role: .destructive) { todos.remove(entry) }
    }

    /// 이름 고치기: the row's title as a field in its place, as on the Mac.
    private func renameLine(_ entry: TodoEntry) -> some View {
        HStack(spacing: TodoRow.gap) {
            CheckBox(isOn: entry.isDone, size: 16).frame(width: TodoRow.boxWidth)
            TextField("", text: $editTitle)
                .font(.system(size: 14))
                .focused($isRenaming)
                .submitLabel(.done)
                .onSubmit { isRenaming = false }
        }
        .frame(minHeight: 40)
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.space)) } action: { fieldFrame = $0 }
    }

    private func startRenaming(_ entry: TodoEntry) {
        focus = nil
        // The add line would claim the keyboard's frame while it stays open.
        addingTo = nil
        editTitle = entry.title
        renaming = entry
        // After the menu has gone and the field is on screen.
        Task { isRenaming = true }
    }

    /// A blank name leaves the ToDo as it was (`Todos.rename`), as on the Mac.
    private func finishRenaming() {
        guard let entry = renaming else { return }
        todos.rename(entry.todoID, to: editTitle)
        renaming = nil
    }

    /// The group's last line, as on the Mac: + in the box's column and "할 일 추가", the field once pressed.
    @ViewBuilder
    private func addLine(_ scope: PeriodScope) -> some View {
        HStack(spacing: TodoRow.gap) {
            Image(systemName: "plus").font(.system(size: 12, weight: .medium)).foregroundStyle(.inkSoft)
                .frame(width: TodoRow.boxWidth)
            if addingTo == scope {
                TextField("", text: $newTitle, prompt: Text("할 일 추가").foregroundStyle(Color.inkSoft))
                    .font(.system(size: 14))
                    .focused($focus, equals: scope)
                    .submitLabel(.done)
                    .onSubmit { add(to: scope) }
                if !newTitle.isEmpty {
                    Button("추가") { add(to: scope) }.buttonStyle(DrawnButtonStyle(.primary))
                }
            } else {
                Text("할 일 추가").font(.system(size: 14)).foregroundStyle(.inkSoft)
                Spacer(minLength: 0)
            }
        }
        .frame(minHeight: 40)
        .contentShape(Rectangle())
        .onTapGesture { if addingTo != scope { open(scope) } }
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.space)) } action: { if addingTo == scope { fieldFrame = $0 } }
        .accessibilityAddTraits(addingTo == scope ? [] : .isButton)
        .ledgerRow(leading: Metrics.spaceXl)
    }

    private func open(_ scope: PeriodScope) {
        if addingTo != scope { newTitle = "" }
        addingTo = scope
        // After the page's tap has put any other field away and this one is on screen.
        Task { focus = scope }
    }

    private func add(to scope: PeriodScope) {
        let title = newTitle.trimmingCharacters(in: .whitespaces)
        guard !title.isEmpty else { addingTo = nil; focus = nil; return }
        todos.add(title, to: period(scope))
        // 추가 keeps the keyboard for the next one; Return puts it away and the empty field folds.
        newTitle = ""
    }

    /// Where a row's title starts, past its box.
    private static let titleInset = Metrics.spaceXl + TodoRow.boxWidth + TodoRow.gap
}

private extension View {
    /// A plain line in a group (empty note, add) on the page's paper, without a rule under it.
    func ledgerRow(leading: CGFloat) -> some View {
        listRowInsets(EdgeInsets(top: 0, leading: leading, bottom: 0, trailing: Metrics.spaceXl))
            .listRowBackground(Color.paper)
            .listRowSeparator(.hidden)
    }
}

/// A ToDo with its box; the label's colour mark before its title. Shown in other periods too, it says
/// where under its title, as on the Mac: `🔗 11월 5주차 · 12/7 오늘에 연결됨`.
private struct TodoRow: View {
    let entry: TodoEntry
    let linked: String?
    let toggle: () -> Void
    static let boxWidth: CGFloat = 28
    static let gap: CGFloat = Metrics.spaceM + 2
    /// Half the title's capital height: how far above the baseline the letters' middle is.
    static let markLift = UIFont.systemFont(ofSize: 14).capHeight / 2

    var body: some View {
        VStack(alignment: .leading, spacing: -Metrics.spaceS) {
            line
            if let linked {
                HStack(spacing: Metrics.spaceXxs) {
                    Image(systemName: "link").font(.system(size: 9, weight: .medium))
                    Text(linked + "에 연결됨")
                }
                .font(.system(size: 12)).foregroundStyle(.inkSoft).lineLimit(1)
                .padding(.leading, Self.boxWidth + Self.gap)
                .padding(.bottom, Metrics.spaceS)
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityValue(entry.isDone ? "완료" : "안 함")
        .accessibilityAction(named: entry.isDone ? "완료 취소" : "완료", toggle)
    }

    private var line: some View {
        HStack(spacing: Self.gap) {
            Button(action: toggle) { CheckBox(isOn: entry.isDone, size: 16) }
                .buttonStyle(.plain)
                .frame(width: Self.boxWidth, height: 40)
                .contentShape(Rectangle())
            // The colour mark just before the title, on its first line, as on the Mac.
            HStack(alignment: .firstTextBaseline, spacing: Metrics.spaceS) {
                if let label = entry.label {
                    // Its middle on the middle of the title's first line, not sitting on the baseline.
                    Mark(label.ink, size: 8).alignmentGuide(.firstTextBaseline) { $0[VerticalAlignment.center] + Self.markLift }
                }
                Text(entry.title).font(.system(size: 14))
                    .foregroundStyle(entry.isDone ? Color.inkSoft : Color.ink)
                    .ledgerStrikethrough(entry.isDone, color: .inkFaint)
            }
            Spacer(minLength: 0)
        }
        .frame(minHeight: 40)
    }
}

/// 가져오기, as on the Mac (`ImportPop`): unfinished ToDos from other periods and ToDo lines in
/// memos, picked several at a time. 잇기 shows each ToDo here too; a memo line becomes a new ToDo
/// here and a chip in its memo.
private struct TodoImportSheet: View {
    let period: Period
    let model: PhoneModel
    let memos: PhoneMemos
    @Environment(\.dismiss) private var dismiss
    @State private var todos: [TodoItem] = []
    @State private var lines: [Memos.FoundLine] = []
    @State private var picked: Set<String> = []
    @State private var askingDiscard = false

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button("취소") { if picked.isEmpty { dismiss() } else { askingDiscard = true } }.buttonStyle(DrawnButtonStyle(.plain))
                Spacer()
                Text("할 일 가져오기").font(.system(size: 15, weight: .semibold))
                Spacer()
                Button(picked.isEmpty ? "잇기" : "\(picked.count)개 잇기", action: finish)
                    .buttonStyle(DrawnButtonStyle(.primary))
                    .disabled(picked.isEmpty)
            }
            .padding(.horizontal, Metrics.spaceXl)
            .padding(.top, Metrics.spaceL)
            .padding(.bottom, Metrics.spaceM)
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    group("아직 못 한 할 일")
                    if todos.isEmpty { empty("다른 날·주·달에 남은 할 일이 없어요.") }
                    ForEach(todos, id: \.id) { item in
                        let home = Period(key: item.periodKey, scope: item.scope, calendar: model.calendar)
                        row(item.id.uuidString, title: item.title, detail: home.map { TodoNames.long($0, now: model.today) } ?? "")
                    }
                    group("메모 속 할 일 줄")
                    if lines.isEmpty { empty("[ ] 나 TODO: 로 시작하는 줄이 없어요.") }
                    ForEach(lines.indices, id: \.self) { index in
                        let found = lines[index]
                        let place = TodoNames.long(found.period, now: model.today).components(separatedBy: " · ")[0]
                        row(lineKey(found), title: found.line.title, detail: found.name.map { "\(place) · \($0)" } ?? "\(place) 메모")
                    }
                }
                .padding(.bottom, Metrics.spaceXxxl)
            }
        }
        .foregroundStyle(.ink)
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .presentationBackground(Color.paper)
        .presentationCornerRadius(0)
        .overlay(alignment: .top) { Rectangle().fill(.ink).frame(height: Metrics.lineSpine) }
        .discardGuard(!picked.isEmpty, asking: $askingDiscard) { dismiss() }
        #if DEBUG && targetEnvironment(simulator)
        .task {
            guard PhoneSample.shot == "import-discard" else { return }
            try? await Task.sleep(for: .seconds(1))
            if let line = lines.first { picked.insert(lineKey(line)) }
            askingDiscard = true
        }
        #endif
        // Read once, when the sheet opens; picking does not move rows around.
        .onAppear {
            todos = memos.todos.open(notIn: period)
            lines = memos.todoLines(calendar: model.calendar)
        }
    }

    private func group(_ title: String) -> some View {
        Text(title).font(.system(size: 12, weight: .semibold))
            .padding(.horizontal, Metrics.spaceXl)
            .padding(.top, Metrics.spaceL)
            .padding(.bottom, Metrics.spaceXs)
    }

    private func empty(_ text: String) -> some View {
        Text(text).font(.system(size: 14)).foregroundStyle(.inkSoft)
            .padding(.horizontal, Metrics.spaceXl)
            .padding(.vertical, Metrics.spaceS)
    }

    private func lineKey(_ found: Memos.FoundLine) -> String {
        "\(found.note.uuidString):\(found.line.line)"
    }

    private func row(_ key: String, title: String, detail: String) -> some View {
        let isOn = picked.contains(key)
        return Button {
            if isOn { picked.remove(key) } else { picked.insert(key) }
        } label: {
            HStack(spacing: TodoRow.gap) {
                CheckBox(isOn: isOn, size: 16).frame(width: TodoRow.boxWidth)
                VStack(alignment: .leading, spacing: 1) {
                    Text(title).font(.system(size: 14))
                    Text(detail).font(.system(size: 12)).foregroundStyle(.inkSoft)
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, Metrics.spaceXl)
            .padding(.vertical, Metrics.spaceS)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
            .overlay(alignment: .bottom) { Rectangle().fill(.shadeSoft).frame(height: Metrics.line).padding(.leading, Metrics.spaceXl) }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }

    private func finish() {
        for item in todos where picked.contains(item.id.uuidString) {
            memos.todos.link(item.id, to: period)
        }
        memos.todos.bring(lines.filter { picked.contains(lineKey($0)) }, to: period, rewrite: memos.rewrite(note:_:))
        dismiss()
    }
}

/// 넘기기 › 다른 날짜…, as on the Mac (`DayPop`): a day, then that day, its week or its month.
private struct TodoPassSheet: View {
    let entry: TodoEntry
    let model: PhoneModel
    let todos: TodoBook
    @Environment(\.dismiss) private var dismiss
    @State private var day: Date
    /// The day the sheet opened on: another one picked is a change to ask about before it goes.
    private let firstDay: Date
    @State private var askingDiscard = false

    init(entry: TodoEntry, from: Period, model: PhoneModel, todos: TodoBook) {
        self.entry = entry
        self.model = model
        self.todos = todos
        firstDay = from.calendar.date(byAdding: .day, value: 1, to: from.start) ?? from.start
        _day = State(initialValue: firstDay)
    }

    var body: some View {
        VStack(spacing: Metrics.spaceM) {
            HStack {
                Button("취소") { if day == firstDay { dismiss() } else { askingDiscard = true } }.buttonStyle(DrawnButtonStyle(.plain))
                Spacer()
                Text("넘기기").font(.system(size: 15, weight: .semibold))
                Spacer()
                Button("\(model.calendar.component(.day, from: day))일로") { finish(.day) }.buttonStyle(DrawnButtonStyle(.primary))
            }
            InkDatePicker(selection: $day, calendar: model.calendar, today: model.today, takesFocus: false, commitsOnClick: false)
            HStack {
                Button("그 주로") { finish(.week) }.buttonStyle(DrawnButtonStyle())
                Button("그 달로") { finish(.month) }.buttonStyle(DrawnButtonStyle())
                Spacer()
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, Metrics.spaceXl)
        .padding(.top, Metrics.spaceL)
        .foregroundStyle(.ink)
        .presentationDetents([.medium])
        .presentationDragIndicator(.visible)
        .presentationBackground(Color.paper)
        .presentationCornerRadius(0)
        .overlay(alignment: .top) { Rectangle().fill(.ink).frame(height: Metrics.lineSpine) }
        .discardGuard(day != firstDay, asking: $askingDiscard) { dismiss() }
        #if DEBUG && targetEnvironment(simulator)
        .task {
            guard PhoneSample.shot == "pass-discard" else { return }
            try? await Task.sleep(for: .seconds(1))
            day = model.calendar.date(byAdding: .day, value: 3, to: firstDay)!
            askingDiscard = true
        }
        #endif
    }

    private func finish(_ scope: PeriodScope) {
        todos.pass(entry, to: Period(containing: day, scope: scope, calendar: model.calendar))
        dismiss()
    }
}
