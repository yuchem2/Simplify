import SwiftUI
import SimplifyKit

/// 일정 만들기·고치기 as a sheet from the bottom (docs/MOBILE_SCREENS.md §1.2). 저장 closes it at
/// once: the change shows on the calendar and goes to the provider behind the screen.
struct EventSheet: View {
    @Bindable var editor: EventEditorModel
    let calendars: CalendarController
    let model: PhoneModel
    @Environment(\.dismiss) private var dismiss
    @State private var opened: Field?
    @State private var asking: Question?
    @State private var askingDiscard = false

    enum Field { case start, end, endDay }
    enum Question: Identifiable {
        case save, delete
        /// 일정 삭제 of an event that does not repeat: asked once, with its title.
        case deleteOne
        var id: Self { self }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button("취소") { if editor.isDirty { askingDiscard = true } else { dismiss() } }.buttonStyle(DrawnButtonStyle(.plain))
                Spacer()
                Text(editor.isNew ? "새 일정" : "일정 고치기").font(.system(size: 15, weight: .semibold))
                Spacer()
                Button("저장") { save() }.buttonStyle(DrawnButtonStyle(.primary)).disabled(!editor.canSave)
            }
            .padding(.horizontal, Metrics.spaceXl)
            .padding(.top, Metrics.spaceL)
            .padding(.bottom, Metrics.spaceM)
            ScrollView {
                VStack(spacing: 0) {
                    TextField("제목", text: $editor.fields.title)
                        .font(.display(20))
                        .padding(.horizontal, Metrics.spaceXl)
                        .padding(.vertical, Metrics.spaceM)
                        .overlay(alignment: .bottom) { Rectangle().fill(.ink).frame(height: Metrics.line) }
                    calendarRow
                    row {
                        HStack {
                            Text("종일").font(.system(size: 15))
                            Spacer()
                            InkToggle(isOn: Binding(get: { editor.fields.isAllDay }, set: { editor.setAllDay($0) }), label: "종일")
                        }
                    }
                    timeRows
                    if editor.showsRepeat { repeatRows }
                    row(label: "장소") { TextField("", text: $editor.fields.location, prompt: Text("장소 없음")).font(.system(size: 15)) }
                    row(label: "메모") {
                        TextField("", text: $editor.fields.notes, prompt: Text("메모 없음"), axis: .vertical).font(.system(size: 15)).lineLimit(1...5)
                    }
                    if let problem = editor.problem, editor.isDirty || !editor.isNew {
                        Text(problem).font(.system(size: 12)).foregroundStyle(.inkSoft)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, Metrics.spaceXl).padding(.top, Metrics.spaceM)
                    }
                    if case .failed(let message) = editor.phase {
                        NoticeBar(message).padding(Metrics.spaceXl)
                    }
                    if !editor.isNew {
                        Button("일정 삭제") { asking = editor.isRepeating ? .delete : .deleteOne }
                            .buttonStyle(DrawnButtonStyle(.dangerText))
                            .padding(.top, Metrics.spaceXxl)
                    }
                }
                .padding(.bottom, Metrics.spaceXxxl)
            }
        }
        .foregroundStyle(.ink)
        .tint(.ink)
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .presentationBackground(Color.paper)
        .presentationCornerRadius(0)
        .overlay(alignment: .top) { Rectangle().fill(.ink).frame(height: Metrics.lineSpine) }
        .discardGuard(editor.isDirty, asking: $askingDiscard) { dismiss() }
        #if DEBUG && targetEnvironment(simulator)
        .task {
            try? await Task.sleep(for: .seconds(1))
            if PhoneSample.shot == "event-discard" { editor.fields.title += " 2차"; askingDiscard = true }
            if PhoneSample.shot == "event-delete" { asking = editor.isRepeating ? .delete : .deleteOne }
        }
        #endif
        .confirmationDialog(asking == .deleteOne ? "이 일정을 지울까요?" : "반복 일정이에요",
                            isPresented: Binding(get: { asking != nil }, set: { if !$0 { asking = nil } }),
                            titleVisibility: .visible, presenting: asking) { question in
            if question == .deleteOne {
                Button("지우기", role: .destructive) { delete(.thisOccurrence) }
            } else {
                Button("이 일정만") { answer(question, .thisOccurrence) }
                Button("이후 모든 일정") { answer(question, .thisAndFollowing) }
                Button("모든 일정") { answer(question, .allOccurrences) }
            }
            // Shown for the one-event question, as on Android; a popover hides a `.cancel` button.
            Button("취소", role: question == .deleteOne ? nil : .cancel) {}
        } message: { question in
            if question == .deleteOne { Text(deletedTitle) }
        }
    }

    // MARK: Rows

    private var calendarRow: some View {
        let current = calendars.sources[editor.fields.sourceID]
        return row(label: "캘린더") {
            Menu {
                ForEach(calendars.writableSources, id: \.0.id) { account, sources in
                    Section(account.email) {
                        ForEach(sources) { source in
                            Button(source.name) { editor.fields.sourceID = source.id }
                        }
                    }
                }
            } label: {
                HStack(spacing: Metrics.spaceM) {
                    Mark(current?.look.ink, size: 10, outlined: false, shape: current?.look.shape)
                    Text(current.map { "\($0.name) · \(accountName($0.accountID))" } ?? "캘린더 고르기").font(.system(size: 15))
                    Spacer()
                    Text("›").foregroundStyle(.inkSoft)
                }
                .foregroundStyle(.ink)
            }
            // A changed event stays in its calendar; moving between calendars is not offered.
            .disabled(!editor.isNew)
        }
    }

    @ViewBuilder private var timeRows: some View {
        let all = editor.fields.isAllDay
        HStack(spacing: 0) {
            row(label: "시작") {
                fieldButton(stamp(editor.fields.start, day: true, time: !all), field: .start)
            }
            Rectangle().fill(.shadeSoft).frame(width: Metrics.line)
            row(label: all ? "마지막 날" : "끝") {
                fieldButton(stamp(all ? editor.lastDay : editor.fields.end,
                                  day: all || !model.calendar.isDate(editor.fields.start, inSameDayAs: editor.fields.end), time: !all), field: .end)
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        if opened == .start {
            picker(day: Binding(get: { editor.fields.start }, set: { editor.setStartDay($0) }),
                   time: all ? nil : Binding(get: { editor.fields.start }, set: { editor.setStart($0) }))
        } else if opened == .end {
            picker(day: Binding(get: { all ? editor.lastDay : editor.fields.end }, set: { editor.setEndDay($0) }),
                   time: all ? nil : $editor.fields.end)
        }
    }

    @ViewBuilder private var repeatRows: some View {
        let start = editor.fields.start
        row(label: "반복") {
            Menu {
                ForEach(EventEditorModel.RepeatChoice.presets, id: \.self) { choice in
                    Button(choice.label(start: start, calendar: model.calendar)) { editor.fields.repeatChoice = choice }
                }
            } label: {
                HStack {
                    Text(editor.fields.repeatChoice.label(start: start, calendar: model.calendar)).font(.system(size: 15))
                        .foregroundStyle(editor.fields.repeatChoice == .none ? Color.inkSoft : Color.ink)
                    Spacer()
                    Text("›").foregroundStyle(.inkSoft)
                }
            }
        }
        if editor.showsEnd {
            row(label: "반복 종료") {
                VStack(alignment: .leading, spacing: Metrics.spaceS) {
                    SegmentedTabs(EventEditorModel.EndKind.allCases.map { ($0, $0.label) },
                                  selection: Binding(get: { editor.fields.endKind }, set: { editor.setEndKind($0) }))
                        .font(.system(size: 13))
                    switch editor.fields.endKind {
                    case .never: EmptyView()
                    case .date:
                        fieldButton(stamp(editor.fields.endDay, day: true, time: false), field: .endDay)
                        if opened == .endDay { InkDatePicker(selection: $editor.fields.endDay, calendar: model.calendar, takesFocus: false, commitsOnClick: false) }
                    case .count:
                        HStack {
                            TextField("10", text: $editor.fields.endCount).keyboardType(.numberPad).frame(width: 60)
                            Text("회").foregroundStyle(.inkSoft)
                        }
                        .font(.system(size: 15))
                    }
                }
            }
        }
    }

    private func row<Content: View>(label: String? = nil, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: Metrics.spaceS) {
            if let label { Text(label).font(.system(size: 12, weight: .semibold)) }
            content()
        }
        .padding(.horizontal, Metrics.spaceXl)
        .padding(.vertical, 9)
        .frame(maxWidth: .infinity, alignment: .leading)
        .overlay(alignment: .bottom) { Rectangle().fill(.shadeSoft).frame(height: Metrics.line) }
    }

    private func fieldButton(_ text: String, field: Field) -> some View {
        Button {
            withAnimation(.easeOut(duration: Metrics.motionQuick)) { opened = opened == field ? nil : field }
        } label: {
            Text(text).font(.system(size: 15)).monospacedDigit()
                .frame(maxWidth: .infinity, alignment: .leading)
                .underline(opened == field)
        }
        .buttonStyle(.plain)
    }

    private func picker(day: Binding<Date>, time: Binding<Date>?) -> some View {
        VStack(alignment: .leading, spacing: Metrics.spaceS) {
            InkDatePicker(selection: day, calendar: model.calendar, today: model.today, takesFocus: false, commitsOnClick: false)
            if let time {
                DatePicker("시각", selection: time, displayedComponents: .hourAndMinute)
                    .datePickerStyle(.wheel)
                    .labelsHidden()
                    .frame(height: 120)
                    .clipped()
                    .environment(\.locale, Locale(identifier: "ko_KR"))
            }
        }
        .padding(.horizontal, Metrics.spaceXl)
        .padding(.vertical, Metrics.spaceM)
        .background(Color.raised)
    }

    /// `12.9 수 12:30`, the day part or the time part alone where the row says the rest.
    private func stamp(_ date: Date, day: Bool, time: Bool) -> String {
        var parts: [String] = []
        if day {
            let c = model.calendar.dateComponents([.month, .day, .weekday], from: date)
            parts.append("\(c.month!).\(c.day!) \(Calendar.weekdayName(c.weekday!))")
        }
        if time { parts.append(DateText.shortClock(date, calendar: model.calendar)) }
        return parts.joined(separator: " ")
    }

    private func accountName(_ id: String) -> String {
        calendars.accounts.first { $0.id == id }.map { $0.provider == .icloud ? "iCloud" : $0.email } ?? ""
    }

    // MARK: Saving

    private func save() {
        if editor.isRepeating, !editor.changesOnlyEnd {
            asking = .save
        } else {
            write(editor.changesOnlyEnd ? .allOccurrences : .thisOccurrence)
        }
    }

    private func answer(_ question: Question, _ scope: CalendarController.WriteScope) {
        switch question {
        case .save: write(scope)
        case .delete, .deleteOne: delete(scope)
        }
    }

    private func write(_ scope: CalendarController.WriteScope) {
        editor.phase = .saving
        Task {
            do {
                try await calendars.save(editor, scope: scope)
                calendars.rememberSource(editor.fields.sourceID)
                dismiss()
            } catch {
                editor.phase = .failed(error.eventWriteMessage)
            }
        }
    }

    /// The event's title as it is on the calendar, for the question before it goes.
    private var deletedTitle: String {
        let title = editor.occurrence?.title ?? editor.fields.title
        return title.trimmingCharacters(in: .whitespaces).isEmpty ? "(제목 없음)" : title
    }

    private func delete(_ scope: CalendarController.WriteScope) {
        guard let occurrence = editor.occurrence else { return }
        Task {
            do {
                try await calendars.delete(occurrence, scope: scope)
                dismiss()
            } catch {
                editor.phase = .failed(error.eventWriteMessage)
            }
        }
    }
}

/// An event this phone cannot change (a holiday, a read-only calendar, an account to connect
/// again), as the Mac's `EventDetailView`: what, when, which calendar, where, its notes, and why
/// it cannot be changed in place of 편집 and 삭제.
struct EventDetailSheet: View {
    let occurrence: EventOccurrence
    let calendars: CalendarController
    let calendar: Calendar
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let source = calendars.sources[occurrence.sourceID]
        let event = calendars.event(id: occurrence.eventID)
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Spacer()
                Button("닫기") { dismiss() }.buttonStyle(DrawnButtonStyle(.plain))
            }
            .padding(.horizontal, Metrics.spaceXl)
            .padding(.top, Metrics.spaceL)
            ScrollView {
                VStack(alignment: .leading, spacing: Metrics.spaceL) {
                    HStack(alignment: .firstTextBaseline, spacing: Metrics.spaceM) {
                        if source?.isHoliday != true {
                            Mark(source?.look.ink, size: 11, outlined: false, shape: source?.look.shape)
                        }
                        Text(occurrence.title).font(.display(20))
                            .foregroundStyle(source?.isHoliday == true ? Color.holiday : Color.ink)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityAddTraits(.isHeader)
                    }
                    VStack(alignment: .leading, spacing: Metrics.spaceS) {
                        fact("clock", EventText.when(occurrence, isReminder: source?.isReminderList == true, calendar: calendar))
                        if let repeats = event.flatMap({ EventText.repeats($0, start: occurrence.start, calendar: calendar) }) {
                            fact("repeat", repeats.text, soft: repeats.end)
                        }
                        if let source {
                            fact("calendar", source.name, soft: calendars.accounts.first { $0.id == source.accountID }?.provider.label)
                        }
                        if let location = occurrence.location, !location.isEmpty {
                            fact("mappin.and.ellipse", location)
                        }
                    }
                    if let notes = event?.notes?.trimmingCharacters(in: .whitespacesAndNewlines), !notes.isEmpty {
                        Rectangle().fill(.ink).frame(height: Metrics.line)
                        Text(notes).font(.system(size: 15)).fixedSize(horizontal: false, vertical: true).textSelection(.enabled)
                    }
                    Rectangle().fill(.ink).frame(height: Metrics.line)
                    Label(calendars.readOnlyReason(occurrence.sourceID), systemImage: "lock")
                        .font(.system(size: 12)).foregroundStyle(.inkSoft)
                }
                .padding(Metrics.spaceXl)
            }
        }
        .foregroundStyle(.ink)
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .presentationBackground(Color.paper)
        .presentationCornerRadius(0)
        .overlay(alignment: .top) { Rectangle().fill(.ink).frame(height: Metrics.lineSpine) }
    }

    private func fact(_ icon: String, _ text: String, soft: String? = nil) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: Metrics.spaceM) {
            Image(systemName: icon).font(.system(size: 11)).foregroundStyle(.inkSoft).frame(width: 14)
            Text("\(text)\(Text(soft.map { " · " + $0 } ?? "").foregroundStyle(.inkSoft))").font(.system(size: 15))
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}

/// The ledger's switch: a square 34×20 outline; on, filled with ink and the knob in paper.
struct InkToggle: View {
    @Binding var isOn: Bool
    let label: String

    var body: some View {
        Button { isOn.toggle() } label: {
            ZStack(alignment: isOn ? .trailing : .leading) {
                Rectangle().fill(isOn ? Color.ink : Color.paper)
                Rectangle().fill(isOn ? Color.onInk : Color.ink).frame(width: 13, height: 13).padding(2.5)
            }
            .frame(width: 34, height: 20)
            .overlay(Rectangle().strokeBorder(.ink, lineWidth: Metrics.lineBox))
            .animation(.easeOut(duration: Metrics.motionQuick), value: isOn)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
        .accessibilityAddTraits(.isToggle)
        .accessibilityValue(isOn ? "켬" : "끔")
    }
}
