import AppKit
import SwiftUI
import SimplifyKit

// MARK: - The editor

/// The editor in the popover: title, all day, start and end, repeat, calendar, place, memo.
struct EventEditorView: View {
    let model: AppModel
    let calendars: CalendarController
    @Bindable var editor: EventEditorModel
    @FocusState private var focus: Field?
    @State private var isRepeatOpen = false
    @State private var isEndOpen = false
    @State private var isCalendarOpen = false

    private enum Field: Hashable { case title, count, location, notes }

    private var locked: Bool { editor.phase == .saving }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            VStack(alignment: .leading, spacing: Metrics.spaceL) {
                TextField("제목", text: $editor.fields.title)
                    .focused($focus, equals: .title)
                    .drawnField(.title, focused: focus == .title)
                    .onSubmit { if editor.canSave { save() } }
                row("종일") {
                    Toggle("종일", isOn: Binding(get: { editor.fields.isAllDay }, set: { editor.setAllDay($0) }))
                        .toggleStyle(DrawnCheckboxStyle())
                        .labelsHidden()
                }
                row("시작") {
                    DayField(day: editor.fields.start, calendar: editor.calendar, today: model.today, holidays: calendars.holidayDays) { editor.setStartDay($0) }
                    if !editor.fields.isAllDay {
                        TimeField(time: editor.fields.start, calendar: editor.calendar) { editor.setStart($0) }
                    }
                }
                row("끝") {
                    DayField(day: editor.fields.isAllDay ? editor.lastDay : editor.fields.end, calendar: editor.calendar, today: model.today,
                             holidays: calendars.holidayDays) { editor.setEndDay($0) }
                    if !editor.fields.isAllDay {
                        TimeField(time: editor.fields.end, calendar: editor.calendar) { editor.fields.end = $0 }
                    }
                }
                if editor.showsRepeat {
                    row("반복") { repeatMenu }
                }
                if editor.showsEnd {
                    row("반복 종료") { repeatEndRow }
                    if let problem = editor.endProblem {
                        Text(problem)
                            .textStyle(.small)
                            .padding(.horizontal, Metrics.spaceM)
                            .padding(.vertical, Metrics.spaceXs)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(Color.errorTint)
                    }
                }
                row("캘린더") { calendarMenu }
                row("장소") {
                    TextField("장소", text: $editor.fields.location)
                        .focused($focus, equals: .location)
                        .drawnField(.box, focused: focus == .location)
                }
                row("메모", top: true) {
                    TextField("메모", text: $editor.fields.notes, axis: .vertical)
                        .lineLimit(2...5)
                        .focused($focus, equals: .notes)
                        .padding(.vertical, Metrics.spaceS)
                        .drawnField(.box, focused: focus == .notes)
                }
                status
            }
            .disabled(locked)
            .padding(.horizontal, Metrics.spaceXl)
            .padding(.top, Metrics.spaceXl)
            .padding(.bottom, Metrics.spaceL)

            Rectangle().fill(.ink).frame(height: Metrics.line)
            footer
                .padding(.horizontal, Metrics.spaceXl)
                .padding(.vertical, Metrics.spaceL)
        }
        .onAppear { if editor.isNew { focus = .title } }
    }

    private func row<Content: View>(_ label: String, top: Bool = false, @ViewBuilder content: () -> Content) -> some View {
        HStack(alignment: top ? .top : .center, spacing: Metrics.spaceM) {
            Text(label)
                .textStyle(.section)
                .foregroundStyle(.inkSoft)
                .frame(width: 52, alignment: .leading)
                .padding(.top, top ? Metrics.spaceS : 0)
            HStack(spacing: Metrics.spaceS) { content() }
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    // MARK: Menus

    private var repeatMenu: some View {
        let start = editor.fields.start
        // A custom rule stays unless another frequency is picked (the engine keeps a rule whose preset is
        // unchanged), so the preset of its own frequency would change nothing and is left out.
        let ownPreset = RepeatPreset(editor.event?.recurrence)
        let choices = editor.initial.repeatChoice == .custom
            ? EventEditorModel.RepeatChoice.presets.filter { $0.preset != ownPreset } + [.custom]
            : EventEditorModel.RepeatChoice.presets
        return Button { isRepeatOpen = true } label: {
            MenuLabel(text: editor.fields.repeatChoice.label(start: start, calendar: editor.calendar), isOpen: isRepeatOpen)
        }
        .buttonStyle(FocusOnlyStyle())
        .fixedSize()
        .inkMenu(isPresented: $isRepeatOpen) {
            choices.map { choice in
                .item(choice.label(start: start, calendar: editor.calendar), checked: editor.fields.repeatChoice == choice) {
                    editor.fields.repeatChoice = choice
                }
            }
        }
    }

    /// 안 함 / 날짜 / 횟수, then the day or the count. A count shows the day it reaches.
    @ViewBuilder private var repeatEndRow: some View {
        Button { isEndOpen = true } label: {
            MenuLabel(text: editor.fields.endKind.label, isOpen: isEndOpen)
        }
        .buttonStyle(FocusOnlyStyle())
        .fixedSize()
        .inkMenu(isPresented: $isEndOpen) {
            EventEditorModel.EndKind.allCases.map { kind in
                .item(kind.label, checked: editor.fields.endKind == kind) { editor.setEndKind(kind) }
            }
        }
        switch editor.fields.endKind {
        case .never:
            EmptyView()
        case .date:
            DayField(day: editor.fields.endDay, calendar: editor.calendar, today: model.today, holidays: calendars.holidayDays,
                     error: editor.endProblem != nil) { editor.fields.endDay = $0 }
        case .count:
            // Typed as it is; anything but 1–999 stops the save and says why.
            TextField("", text: $editor.fields.endCount)
                .multilineTextAlignment(.trailing)
                .monospacedDigit()
                .focused($focus, equals: .count)
                .drawnField(.box, focused: focus == .count, error: editor.endProblem != nil)
                .frame(width: 52)
                .accessibilityLabel("반복 횟수")
            Text("회").foregroundStyle(.inkSoft)
            if let last = editor.lastCounted {
                Text("· \(EventText.endDay(last, calendar: editor.calendar))까지")
                    .textStyle(.small)
                    .foregroundStyle(.inkSoft)
                    .lineLimit(1)
            }
        }
    }

    private var calendarMenu: some View {
        let source = calendars.sources[editor.fields.sourceID]
        return Button { isCalendarOpen = true } label: {
            MenuLabel(text: source?.name ?? "캘린더", soft: source.flatMap(providerLabel), mark: source?.look, isOpen: isCalendarOpen)
        }
        .buttonStyle(FocusOnlyStyle())
        .inkMenu(isPresented: $isCalendarOpen) {
            calendars.writableSources.enumerated().flatMap { index, group in
                let (account, sources) = group
                return (index > 0 ? [InkMenuEntry.divider] : []) + [.section("\(account.provider.label) · \(account.email)")]
                    + sources.map { source in
                        .item(source.name, swatch: InkMenuSwatch(source.look.ink, shape: source.look.shape), checked: editor.fields.sourceID == source.id) {
                            editor.fields.sourceID = source.id
                        }
                    }
            }
        }
        // A changed event stays in its calendar; moving between calendars is not part of this stage.
        .disabled(!editor.isNew)
        .help(editor.isNew ? "" : "만든 뒤에는 캘린더를 옮길 수 없어요")
    }

    private func providerLabel(_ source: CalendarController.Source) -> String? {
        calendars.accounts.first { $0.id == source.accountID }?.provider.label
    }

    // MARK: Status and buttons

    @ViewBuilder private var status: some View {
        switch editor.phase {
        case .failed(let reason):
            NoticeBar(reason, title: "저장하지 못했어요.", tone: .warning)
        case .editing, .saving:
            if calendars.isOffline {
                NoticeBar("지금은 인터넷에 연결되어 있지 않아요. 저장하면 이 Mac에 맡겨 두었다가 연결되면 보내요.", tone: .info, icon: "wifi.slash")
            }
        }
    }

    private var footer: some View {
        HStack(spacing: Metrics.spaceM) {
            if !editor.isNew {
                Button("삭제") { model.popover?.question = .delete }
                    .buttonStyle(DrawnButtonStyle(.danger))
                    .disabled(locked)
            }
            Spacer(minLength: Metrics.spaceXs)
            if locked {
                HStack(spacing: Metrics.spaceS) {
                    ProgressView().controlSize(.small)
                    Text("저장하는 중…")
                }
                .textStyle(.cell)
                .foregroundStyle(.inkSoft)
            } else if let problem = editor.problem, problem != editor.endProblem, editor.isNew || editor.isDirty {
                Text(problem).textStyle(.cell).foregroundStyle(.inkSoft).lineLimit(1)
            }
            Button("취소") { model.requestClosePopover() }
                .buttonStyle(DrawnButtonStyle())
                .disabled(locked)
            Button(editor.phase == .editing ? "저장" : "다시 저장") { save() }
                .buttonStyle(DrawnButtonStyle(.primary))
                .keyboardShortcut(.return, modifiers: .command)
                .disabled(!editor.canSave)
        }
    }

    // MARK: Actions

    private func save() {
        guard editor.canSave else { return }
        // A new end alone is the whole series' (an end on one occurrence means nothing).
        if !editor.isNew, editor.isRepeating, !editor.changesOnlyEnd {
            model.popover?.question = .saveScope
        } else {
            EventActions.save(editor, scope: .allOccurrences, model: model, calendars: calendars)
        }
    }
}

/// Saving and deleting, shared by the editor and the questions over it.
@MainActor
enum EventActions {
    /// The change shows at once and goes to the calendar behind the screen; one the calendar
    /// refuses comes back as a toast and waits in 보내지 못한 일정. `failureAnchor`: a save with no
    /// popover of its own (an event dragged to another day) opens the editor there when it cannot
    /// be saved at all, so the failure shows and the save can be tried again.
    static func save(_ editor: EventEditorModel, scope: CalendarController.WriteScope, model: AppModel, calendars: CalendarController,
                     failureAnchor: String? = nil) {
        model.popover?.question = nil
        editor.phase = .saving
        Task {
            do {
                try await calendars.save(editor, scope: scope)
                calendars.rememberSource(editor.fields.sourceID)
                // Only this editor's popover: another may have opened meanwhile.
                if case .editor(let shown)? = model.popover?.content, shown === editor { model.popover = nil }
            } catch {
                editor.phase = .failed(error.eventWriteMessage)
                showFailure(of: editor, at: failureAnchor, model: model)
            }
        }
    }

    /// Opens the failed editor at `anchor` when nothing else is open; otherwise the event just
    /// stays on its own day.
    private static func showFailure(of editor: EventEditorModel, at anchor: String?, model: AppModel) {
        guard let anchor, !model.isModalOpen else { return }
        model.popover = EventPopoverState(content: .editor(editor), anchor: anchor)
    }
}

// MARK: - Questions

/// Takes over the popover to ask one thing: discard changes, delete, or how far a change reaches.
struct EventQuestionView: View {
    let model: AppModel
    let calendars: CalendarController
    let state: EventPopoverState
    let question: EventPopoverState.Question
    @State private var scope: CalendarController.WriteScope?
    @State private var isDeleting = false
    @State private var failure: String?

    var body: some View {
        VStack(alignment: .leading, spacing: Metrics.spaceL) {
            Text(title).textStyle(.subheading).accessibilityAddTraits(.isHeader)
            Text(message)
                .textStyle(.body)
                .fixedSize(horizontal: false, vertical: true)
            if asksScope {
                VStack(spacing: Metrics.spaceS) {
                    ForEach(scopes, id: \.scope) { option in
                        ScopeOption(title: option.title, detail: option.detail, isOn: chosenScope == option.scope, isEnabled: option.enabled) {
                            scope = option.scope
                        }
                    }
                }
            }
            if let failure {
                NoticeBar(failure, title: "지우지 못했어요.", tone: .warning)
            }
            HStack(spacing: Metrics.spaceM) {
                Spacer()
                // A dragged event's question: cancelling leaves the event on its own day.
                Button(cancelTitle) { if state.cancelClosesPopover { model.popover = nil } else { model.popover?.question = nil } }
                    .buttonStyle(DrawnButtonStyle())
                    .keyboardShortcut(.cancelAction)
                    .disabled(isDeleting)
                confirmButton
            }
        }
        .padding(Metrics.spaceXl)
    }

    @ViewBuilder private var confirmButton: some View {
        switch question {
        case .discard:
            // Dropped edits cannot come back, so this is red like delete.
            Button("버리기") { model.popover = nil }
                .buttonStyle(DrawnButtonStyle(.danger))
                .keyboardShortcut(.defaultAction)
        case .delete:
            Button(isDeleting ? "지우는 중…" : "삭제") { delete() }
                .buttonStyle(DrawnButtonStyle(.danger))
                .keyboardShortcut(.defaultAction)
                .disabled(isDeleting)
        case .saveScope:
            Button("저장") {
                guard let editor else { return }
                EventActions.save(editor, scope: chosenScope, model: model, calendars: calendars)
            }
            .buttonStyle(DrawnButtonStyle(.primary))
            .keyboardShortcut(.defaultAction)
        }
    }

    private var editor: EventEditorModel? {
        if case .editor(let editor) = state.content { return editor }
        return nil
    }

    private var event: EventSnapshot? {
        state.occurrence.flatMap { calendars.event(id: $0.eventID) }
    }

    private var isRepeating: Bool { event.map(EventEditorModel.isRepeating) ?? false }
    private var asksScope: Bool { question != .discard && isRepeating }

    private var title: String {
        switch question {
        case .discard: "고친 내용을 버릴까요?"
        case .delete: isRepeating ? "반복 일정을 지울까요?" : "일정을 지울까요?"
        case .saveScope: "반복 일정을 바꿀까요?"
        }
    }

    private var message: String {
        let name = "“\(state.occurrence?.title ?? editor?.fields.title ?? "")”"
        switch question {
        case .discard:
            return "저장하지 않은 내용이 사라져요."
        case .delete where !isRepeating:
            guard let occurrence = state.occurrence else { return "" }
            let calendarName = calendars.sources[occurrence.sourceID]?.name ?? "캘린더"
            return "\(name) · \(EventText.when(occurrence, isReminder: false, calendar: model.calendar))\n“\(calendarName)” 캘린더에서 지워지고, 되돌릴 수 없어요."
        case .delete, .saveScope:
            return "\(name)은 반복 일정이에요. 어디까지 \(question == .delete ? "지울지" : "바꿀지") 골라 주세요."
        }
    }

    private var cancelTitle: String { question == .discard ? "계속 고치기" : "취소" }

    private struct Scope {
        var scope: CalendarController.WriteScope
        var title: String
        var detail: String
        var enabled = true
    }

    private var scopes: [Scope] {
        guard let occurrence = state.occurrence else { return [] }
        let day = EventText.day(occurrence.start, calendar: model.calendar)
        let deleting = question == .delete
        // A new repeat rule cannot go on one occurrence alone; a delete ignores the rule.
        let ruleChanged = !deleting && editor?.repeatChanged == true
        var list = [Scope(scope: .thisOccurrence, title: "이 일정만",
                          detail: "\(day) 하나만 \(deleting ? "지워져요" : "바뀌어요")", enabled: !ruleChanged)]
        if let event, !EventEditorModel.isFirstOccurrence(occurrence, of: event, calendar: model.calendar) {
            list.append(Scope(scope: .thisAndFollowing, title: "이후 모든 일정",
                              detail: "\(day)부터 앞으로의 반복이 \(deleting ? "지워져요. 지난 일정은 남아요" : "바뀌어요. 지난 일정은 그대로예요")"))
        }
        list.append(Scope(scope: .allOccurrences, title: "모든 일정",
                          detail: deleting ? "반복 전체가 지워져요" : "지난 일정을 포함해 반복 전체가 바뀌어요"))
        return list
    }

    /// "이 일정만" unless the rule changed; then the narrowest choice left.
    private var chosenScope: CalendarController.WriteScope {
        if let scope, scopes.contains(where: { $0.scope == scope && $0.enabled }) { return scope }
        return scopes.first { $0.enabled }?.scope ?? .allOccurrences
    }

    private func delete() {
        guard let occurrence = state.occurrence else { return }
        isDeleting = true
        model.popover?.isBusy = true
        failure = nil
        let scope = isRepeating ? chosenScope : .allOccurrences
        Task {
            do {
                try await calendars.delete(occurrence, scope: scope)
                model.popover?.isBusy = false
                if model.popover?.occurrence?.id == occurrence.id {
                    model.selectedEventID = nil
                    model.popover = nil
                }
            } catch {
                failure = error.eventWriteMessage
                isDeleting = false
                model.popover?.isBusy = false
            }
        }
    }
}

/// One choice of how far a change reaches. The chosen one is filled with ink, like any choice from many.
private struct ScopeOption: View {
    let title: String
    let detail: String
    let isOn: Bool
    let isEnabled: Bool
    let action: () -> Void
    @State private var hovering = false

    var body: some View {
        let text = isOn ? Color.onInk : isEnabled ? Color.ink : Color.inkFaint
        Button(action: action) {
            HStack(alignment: .top, spacing: Metrics.spaceL) {
                ZStack {
                    Circle().strokeBorder(text, lineWidth: Metrics.lineBox)
                    if isOn { Circle().fill(.onInk).padding(Metrics.spaceXs) }
                }
                .frame(width: 16, height: 16)
                .padding(.top, 1)
                VStack(alignment: .leading, spacing: Metrics.spaceXxs) {
                    Text(title).textStyle(.body).fontWeight(.semibold)
                    Text(isEnabled ? detail : "반복을 바꾸면 고를 수 없어요")
                        .textStyle(.small)
                        .foregroundStyle(isOn ? Color.onInk : Color.inkSoft)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .foregroundStyle(text)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, Metrics.spaceL)
            .padding(.vertical, Metrics.spaceM)
            .background(isOn ? Tokens.selection : hovering && isEnabled ? Color.hover : Color.paper)
            .overlay(Rectangle().strokeBorder(isEnabled ? Color.ink : Color.inkFaint, lineWidth: Metrics.line))
            .contentShape(Rectangle())
            .onHover { hovering = $0 }
        }
        .buttonStyle(FocusOnlyStyle())
        .disabled(!isEnabled)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}

// MARK: - Pieces

/// A date in a drawn box; a click opens a small ledger month under it.
private struct DayField: View {
    let day: Date
    let calendar: Calendar
    let today: Date
    let holidays: Set<Date>
    var error = false
    let onPick: (Date) -> Void
    @State private var isPicking = false

    var body: some View {
        Button { isPicking = true } label: {
            Text(EventText.day(day, calendar: calendar))
                .monospacedDigit()
                .drawnField(.box, focused: false, error: error, active: isPicking)
                .contentShape(Rectangle())
        }
        // The box draws itself; the button adds the focus ring.
        .buttonStyle(FocusOnlyStyle())
        .fixedSize()
        .anchoredPop(isPresented: $isPicking) {
            DayPick(day: day, calendar: calendar, today: today, holidays: holidays) { picked in
                onPick(picked)
                isPicking = false
            }
        }
    }
}

/// The month in DayField's box: the arrows move the day, Return or a click takes it.
private struct DayPick: View {
    let calendar: Calendar
    let today: Date
    let holidays: Set<Date>
    let onPick: (Date) -> Void
    @State private var day: Date

    init(day: Date, calendar: Calendar, today: Date, holidays: Set<Date>, onPick: @escaping (Date) -> Void) {
        self.calendar = calendar
        self.today = today
        self.holidays = holidays
        self.onPick = onPick
        _day = State(initialValue: day)
    }

    var body: some View {
        InkDatePicker(selection: $day, calendar: calendar, today: today, isHoliday: { holidays.contains($0) }) { onPick(day) }
            .padding(.horizontal, Metrics.spaceL)
            .padding(.top, Metrics.spaceM)
            .padding(.bottom, Metrics.spaceL)
    }
}

/// A time in a drawn box; a click lists the day in quarter hours, nine at a time with the chosen
/// one in the middle. Typing a time (`14`, `230`) moves the cursor to the nearest.
private struct TimeField: View {
    let time: Date
    let calendar: Calendar
    let onPick: (Date) -> Void
    @State private var isOpen = false

    var body: some View {
        let day = calendar.startOfDay(for: time)
        // By clock time, once each: on a daylight-saving day the skipped quarter hours map onto one moment.
        let options = (0..<96).compactMap { calendar.date(bySettingHour: $0 / 4, minute: $0 % 4 * 15, second: 0, of: day) }
            .reduce(into: [Date]()) { if $0.last != $1 { $0.append($1) } }
        let minutes = options.map(minutesOfDay)
        Button { isOpen = true } label: {
            Text(EventText.time(time, calendar: calendar))
                .monospacedDigit()
                .drawnField(.box, focused: false, active: isOpen)
                .contentShape(Rectangle())
        }
        .buttonStyle(FocusOnlyStyle())
        .fixedSize()
        .inkMenu(isPresented: $isOpen, maxItems: 9, typeahead: { TimeTypeahead.nearest($0, in: minutes, near: minutesOfDay(time)) }) {
            options.map { option in
                .item(EventText.time(option, calendar: calendar), checked: option == time) { onPick(option) }
            }
        }
    }

    private func minutesOfDay(_ date: Date) -> Int {
        let c = calendar.dateComponents([.hour, .minute], from: date)
        return c.hour! * 60 + c.minute!
    }
}

/// What a menu shows when closed: a drawn box with a chevron, grey while its menu is open. The
/// button around it adds the focus ring.
struct MenuLabel: View {
    let text: String
    var soft: String?
    var mark: CalendarLook?
    var isOpen = false

    var body: some View {
        HStack(spacing: Metrics.spaceS) {
            if let mark { Mark(mark.ink, size: 10, shape: mark.shape) }
            Text("\(text)\(Text(soft.map { " · " + $0 } ?? "").foregroundStyle(.inkSoft))")
            Spacer(minLength: Metrics.spaceXs)
            Image(systemName: "chevron.down").font(.system(size: 9, weight: .semibold))
        }
        .lineLimit(1)
        .drawnField(.box, focused: false, active: isOpen)
        .contentShape(Rectangle())
    }
}

