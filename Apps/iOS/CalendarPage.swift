import SwiftUI
import SimplifyKit

/// 달력: the month grid with the picked day's events under it, or the week as seven day strips
/// (docs/MOBILE_SCREENS.md §1.1). ‹ › or a sideways swipe turns the month (the week in 주); a swipe
/// up folds the month to small cells and a long list, a pull down opens it again.
struct CalendarPage: View {
    @Bindable var model: PhoneModel
    @Bindable var calendars: CalendarController
    let memos: PhoneMemos
    @State private var editor: EditorItem?
    /// An event this phone cannot change, shown without the editor.
    @State private var detail: EventOccurrence?

    var body: some View {
        VStack(spacing: 0) {
            header
            switch model.calendarMode {
            case .month:
                // The grid takes what the picked day's list leaves: its weeks share the height down
                // to `DaySection.minHeight`, never under `MonthGridView.minCellHeight` a week.
                // Folded, the cells keep that minimum and the list takes the rest.
                GeometryReader { proxy in
                    let weeks = CGFloat(model.grid.weeks.count)
                    let free = proxy.size.height - MonthGridView.chrome - DaySection.minHeight
                    let folded = model.isMonthFolded
                    let cell = folded ? MonthGridView.minCellHeight
                        : max(MonthGridView.minCellHeight, (free / weeks - Metrics.line).rounded(.down))
                    VStack(spacing: 0) {
                        MonthGridView(model: model, calendars: calendars, memos: memos, cellHeight: cell, folded: folded, width: proxy.size.width)
                        DaySection(model: model, calendars: calendars, memos: memos) { open($0) }
                    }
                    .contentShape(Rectangle())
                    // Up and down folds and opens; mostly sideways turns the month, without the
                    // height animation. Folded, only a drag from the grid opens: in the list it
                    // scrolls, and opens from its top (`DaySection`).
                    .simultaneousGesture(
                        DragGesture(minimumDistance: 20).onEnded { value in
                            if let steps = SwipeStep.of(value.translation) { model.turnMonth(by: steps); return }
                            let dx = value.translation.width, dy = value.translation.height
                            guard abs(dy) > 50, abs(dy) > abs(dx) else { return }
                            let onGrid = value.startLocation.y < MonthGridView.chrome + weeks * (cell + Metrics.line)
                            if dy < 0, !folded {
                                withAnimation(.easeOut(duration: Metrics.motionPanel)) { model.isMonthFolded = true }
                            } else if dy > 0, folded, onGrid {
                                withAnimation(.easeOut(duration: Metrics.motionPanel)) { model.isMonthFolded = false }
                            }
                        }
                    )
                }
            case .week:
                Spine()
                WeekList(model: model, calendars: calendars, todos: memos.todos) { open($0) }
                    .stepSwipe { model.turnWeek(by: $0) }
                    .accessibilityAction(named: "지난주") { model.turnWeek(by: -1) }
                    .accessibilityAction(named: "다음 주") { model.turnWeek(by: 1) }
            }
        }
        .sheet(item: $editor) { item in
            EventSheet(editor: item.model, calendars: calendars, model: model)
        }
        .sheet(item: $detail) { occurrence in
            EventDetailSheet(occurrence: occurrence, calendars: calendars, calendar: model.calendar)
        }
        #if DEBUG && targetEnvironment(simulator)
        .task {
            if PhoneSample.shot == "event" { newEvent() }
            // `event-discard`, `event-delete`: an event of the day open, asking (EventSheet).
            if PhoneSample.shot?.hasPrefix("event-") == true {
                try? await Task.sleep(for: .seconds(1.5))
                if let occurrence = calendars.slots[model.selectedDay]?.lazy.compactMap(\.occurrence).first { open(occurrence) }
            }
        }
        #endif
    }

    private var header: some View {
        PageHeader {
            switch model.calendarMode {
            case .month:
                let c = model.calendar.dateComponents([.year, .month], from: model.month.start)
                StepTitle(main: "\(c.month!)월", small: "\(c.year!)", previous: "지난달", next: "다음 달") { model.turnMonth(by: $0) }
            case .week:
                let title = DayFollow.title(model.selectedDay, scope: .week, calendar: model.calendar)
                StepTitle(main: title.main, small: title.small, previous: "지난주", next: "다음 주") { model.turnWeek(by: $0) }
            }
        } trailing: {
            if calendars.showsUnsentWrites { unsentButton }
            TodayButton(model: model).padding(.trailing, -Metrics.spaceXs)
            SegmentedTabs([(PhoneModel.CalendarMode.month, "월"), (.week, "주")], selection: $model.calendarMode)
                .font(.system(size: 12))
            Button { newEvent() } label: {
                Image(systemName: "plus").font(.system(size: 17, weight: .regular))
                    .frame(width: 34, height: 34)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(calendars.writableSources.isEmpty)
            .accessibilityLabel("일정 추가")
        }
    }

    /// The Mac's title-bar `UnsentWritesButton` in short: a sign and the count, opening the list.
    private var unsentButton: some View {
        let failed = calendars.unsentWrites.filter(\.isFailed).count
        return Button { calendars.showsUnsentList = true } label: {
            HStack(spacing: 2) {
                Image(systemName: failed > 0 ? "exclamationmark.triangle" : "arrow.triangle.2.circlepath")
                Text(verbatim: "\(failed > 0 ? failed : calendars.unsentWrites.count)").monospacedDigit()
            }
            .font(.system(size: 12, weight: failed > 0 ? .semibold : .regular))
            .foregroundStyle(failed > 0 ? Color.ink : Color.inkSoft)
            .frame(minWidth: 28, minHeight: 34)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(failed > 0 ? "보내지 못한 일정 \(failed)건" : "보내기 대기 \(calendars.unsentWrites.count)건")
    }

    private func newEvent() {
        guard let source = calendars.defaultSourceForNewEvent ?? calendars.writableSources.first?.1.first?.id else { return }
        editor = EditorItem(model: EventEditorModel(newOn: model.selectedDay, sourceID: source, calendar: model.calendar))
    }

    /// The editor for an event this phone can change; holidays and read-only calendars get their details.
    private func open(_ occurrence: EventOccurrence) {
        guard calendars.isWritable(occurrence.sourceID) else { detail = occurrence; return }
        guard let event = calendars.event(id: occurrence.eventID) else { detail = occurrence; return }
        editor = EditorItem(model: EventEditorModel(editing: occurrence, event: event, calendar: model.calendar))
    }

    struct EditorItem: Identifiable {
        let id = UUID()
        let model: EventEditorModel
    }
}

// MARK: - Month grid

/// Seven narrow columns, each day listing its event titles as the Mac's month does, sized to the
/// cell (8–10 pt); weekend columns a step off the paper; today a 3 pt ink bar over
/// its cell; the picked day ringed in ink.
private struct MonthGridView: View {
    let model: PhoneModel
    let calendars: CalendarController
    let memos: PhoneMemos
    let cellHeight: CGFloat
    let folded: Bool
    /// The page's width: the titles' size follows the cell's.
    let width: CGFloat
    static let minCellHeight: CGFloat = 54
    /// The weekday row and the spine under it.
    static let chrome: CGFloat = 20 + Metrics.lineSpine

    var body: some View {
        let grid = model.grid
        // A seventh of the grid: 8.5 pt titles on a 6.1" phone, up to 10 pt on the widest.
        let titleSize = min(10, max(8, (width - 2 * Metrics.spaceM) / 7 * 0.16))
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                ForEach(model.calendar.weekdaysInOrder, id: \.self) { weekday in
                    Text(Calendar.weekdayName(weekday)).font(.system(size: 11, weight: .medium))
                        .foregroundStyle(weekday == 1 ? Color.holiday : Color.inkSoft)
                        .frame(maxWidth: .infinity)
                }
            }
            .frame(height: 20)
            Spine()
            ForEach(grid.weeks, id: \.first) { week in
                HStack(spacing: 0) {
                    ForEach(week, id: \.self) { day in
                        DayCellView(day: day, model: model, calendars: calendars, inMonth: grid.isInMonth(day),
                                    hasMemo: memos.has(Period(containing: day, scope: .day, calendar: model.calendar)),
                                    todoCount: memos.todos.remaining(on: day, calendar: model.calendar), height: cellHeight, folded: folded,
                                    titleSize: titleSize)
                    }
                }
                .frame(height: cellHeight)
                Rectangle().fill(.ink).frame(height: Metrics.line)
            }
        }
        .padding(.horizontal, Metrics.spaceM)
        .accessibilityAction(named: "지난달") { model.turnMonth(by: -1) }
        .accessibilityAction(named: "다음 달") { model.turnMonth(by: 1) }
    }
}

private struct DayCellView: View {
    let day: Date
    let model: PhoneModel
    let calendars: CalendarController
    let inMonth: Bool
    let hasMemo: Bool
    let todoCount: Int
    let height: CGFloat
    /// The folded month's 54 pt cell: marks and bands for the titles.
    let folded: Bool
    let titleSize: CGFloat

    /// One title line: 10 pt on 12.5 pt, as `PhoneLedgerCell`, and smaller titles in proportion.
    private var titleLine: CGFloat { titleSize * 1.25 }

    var body: some View {
        let slots = calendars.slots[day] ?? []
        let isRed = model.isRedDay(day) || calendars.holidayDays.contains(day)
        let isToday = day == model.today
        let weekday = model.calendar.component(.weekday, from: day)
        // Under the 5 pt inset and the 16 pt date line.
        let fit = WidgetContent.cellFit(count: slots.count, lines: max(0, Int((height - 23) / titleLine)))
        VStack(alignment: .leading, spacing: 2) {
            HStack(spacing: 2) {
                Text(verbatim: "\(model.calendar.component(.day, from: day))")
                    .font(.system(size: 13, weight: !inMonth ? .regular : isToday ? .bold : .semibold)).monospacedDigit()
                    .foregroundStyle(!inMonth ? Color.inkFaint : isRed ? Color.holiday : Color.ink)
                    .fixedSize()
                if hasMemo { Glyph(.pencil, size: 9).foregroundStyle(.inkSoft) }
                Spacer(minLength: 0)
                if todoCount > 0 {
                    HStack(spacing: 1) {
                        Glyph(.check, size: 8, weight: Metrics.lineBox)
                        Text(verbatim: "\(todoCount)").font(.system(size: 10)).monospacedDigit()
                    }
                    .foregroundStyle(.inkSoft)
                    .fixedSize()
                }
            }
            .frame(height: 16)
            .padding(.leading, 2)
            Group {
                if folded {
                    let timed = slots.filter { !$0.occurrence.isBand }
                    VStack(alignment: .leading, spacing: 3) {
                        ForEach(slots.filter { $0.occurrence.isBand }.prefix(2), id: \.occurrence.id) { slot in
                            Rectangle().fill(look(slot).ink).frame(height: 5).padding(.horizontal, -3)
                        }
                        if !timed.isEmpty {
                            HStack(spacing: 3) {
                                ForEach(timed.prefix(4), id: \.occurrence.id) { slot in
                                    Mark(look(slot).ink, size: 6, outlined: false, shape: look(slot).shape)
                                }
                            }
                            .padding(.leading, 2)
                        }
                    }
                } else {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(slots.prefix(fit.shown), id: \.occurrence.id) { row($0, weekday: weekday) }
                        if fit.more > 0 {
                            Text(verbatim: "+\(fit.more)개 더").font(.system(size: titleSize)).monospacedDigit().foregroundStyle(.inkSoft)
                                .lineLimit(1).frame(height: titleLine).padding(.leading, 2)
                        }
                    }
                }
            }
            .opacity(inMonth ? 1 : Metrics.opacityOutOfMonth)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 3)
        .padding(.top, 5)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(weekday == 1 || weekday == 7 ? Color.raised : Color.clear)
        .overlay(alignment: .top) { if isToday { Rectangle().fill(.ink).frame(height: 3) } }
        .overlay { if day == model.selectedDay { Rectangle().strokeBorder(.ink, lineWidth: 2) } }
        .clipped()
        .contentShape(Rectangle())
        .onTapGesture { model.select(day) }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label(slots))
        .accessibilityAddTraits(day == model.selectedDay ? [.isButton, .isSelected] : .isButton)
        .accessibilityAction { model.select(day) }
    }

    /// As the Mac's month cell: a holiday in red letters; an all-day event a pale band with its
    /// colour on the left (the title again only where a week starts); else a mark and the title.
    @ViewBuilder private func row(_ slot: OccurrenceBuilder.Slot, weekday: Int) -> some View {
        let source = calendars.sources[slot.occurrence.sourceID]
        let look = look(slot)
        let done = slot.occurrence.isCompleted
        let color: Color = done ? .inkSoft : source?.isHoliday == true ? .holiday : .ink
        let title = Text(slot.occurrence.title).font(.system(size: titleSize)).tracking(-0.2).foregroundStyle(color)
            .lineLimit(1).ledgerStrikethrough(done, color: color)
        if source?.isHoliday == true {
            title.frame(height: titleLine).padding(.leading, 2)
        } else if slot.occurrence.isBand, source?.isReminderList != true {
            let starts = !slot.continuesFromPrevious
            title.opacity(starts || weekday == model.calendar.firstWeekday ? 1 : 0)
                .padding(.leading, starts ? 4 : 2)
                .frame(maxWidth: .infinity, minHeight: titleLine - 1, alignment: .leading)
                .background(look.tint)
                .overlay(alignment: .leading) { if starts { Rectangle().fill(look.ink).frame(width: 2) } }
                // Run to the cell edges where the band goes on.
                .padding(.leading, starts ? 0 : -3)
                .padding(.trailing, slot.continuesToNext ? -3 : 0)
                .padding(.vertical, 0.5)
        } else {
            HStack(spacing: 2) {
                if source?.isReminderList == true {
                    ReminderMark(look.ink, size: 6, isCompleted: done)
                } else {
                    Mark(look.ink, size: 5, outlined: false, shape: look.shape)
                }
                title
            }
            .frame(height: titleLine)
            .padding(.leading, 1)
        }
    }

    private func look(_ slot: OccurrenceBuilder.Slot) -> CalendarLook {
        calendars.sources[slot.occurrence.sourceID]?.look ?? CalendarLook(.blue)
    }

    private func label(_ slots: [OccurrenceBuilder.Slot]) -> String {
        let c = model.calendar.dateComponents([.month, .day, .weekday], from: day)
        var parts = ["\(c.month!)월 \(c.day!)일 \(Calendar.weekdayName(c.weekday!))요일"]
        if day == model.today { parts.append("오늘") }
        if !slots.isEmpty { parts.append("일정 \(slots.count)개") }
        if hasMemo { parts.append("메모 있음") }
        if todoCount > 0 { parts.append("할 일 \(todoCount)개") }
        return parts.joined(separator: ", ")
    }
}

// MARK: - The picked day

/// Under the grid: the picked day's events, then 메모 n개 · 할 일 a/b, which opens 메모.
private struct DaySection: View {
    /// The title line, an event or two and 메모 · 할 일 stay in sight under the grid.
    static let minHeight: CGFloat = 160
    let model: PhoneModel
    let calendars: CalendarController
    let memos: PhoneMemos
    let open: (EventOccurrence) -> Void

    var body: some View {
        let slots = calendars.slots[model.selectedDay] ?? []
        let c = model.calendar.dateComponents([.month, .day, .weekday], from: model.selectedDay)
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                HStack {
                    Text("\(c.month!)월 \(c.day!)일 \(Calendar.weekdayName(c.weekday!))요일").font(.system(size: 12, weight: .semibold))
                    Spacer()
                    Text(slots.isEmpty ? "" : "일정 \(slots.count)").font(.system(size: 12)).foregroundStyle(.inkSoft)
                }
                .padding(.bottom, Metrics.spaceS)
                if calendars.accounts.isEmpty {
                    VStack(alignment: .leading, spacing: Metrics.spaceS) {
                        Text("설정에서 캘린더를 연결하면 일정이 보여요").font(.system(size: 14)).foregroundStyle(.inkSoft)
                        Button("설정 열기") { model.tab = .settings }.buttonStyle(DrawnButtonStyle(.plain))
                    }
                    .padding(.vertical, Metrics.spaceS)
                } else if slots.isEmpty {
                    Text("일정 없음").font(.system(size: 14)).foregroundStyle(.inkSoft).padding(.vertical, Metrics.spaceS)
                }
                ForEach(Array(slots.enumerated()), id: \.element.occurrence.id) { index, slot in
                    if index > 0 { Rectangle().fill(.shadeSoft).frame(height: Metrics.line) }
                    EventRow(occurrence: slot.occurrence, source: calendars.sources[slot.occurrence.sourceID],
                             calendar: model.calendar, isUnsent: calendars.isUnsent(slot.occurrence))
                        .contentShape(Rectangle())
                        .onTapGesture { open(slot.occurrence) }
                        .accessibilityAddTraits(.isButton)
                }
                summary
            }
            .padding(.horizontal, Metrics.spaceXl)
            .padding(.top, Metrics.spaceM)
        }
        // Open, the list holds still so a swipe up on it folds the month; folded, it scrolls, and
        // a pull down past its top opens the month again.
        .scrollDisabled(!model.isMonthFolded)
        .onScrollGeometryChange(for: Bool.self) { $0.contentOffset.y + $0.contentInsets.top < -50 } action: { _, pulled in
            if pulled, model.isMonthFolded {
                withAnimation(.easeOut(duration: Metrics.motionPanel)) { model.isMonthFolded = false }
            }
        }
    }

    private var summary: some View {
        let day = Period(containing: model.selectedDay, scope: .day, calendar: model.calendar)
        let entries = memos.todos.entries(for: day)
        // A tap, not a Button: with the list's scroll off a Button fired on letting go of a
        // sideways swipe too, opening 메모 as the month turned.
        return HStack {
            VStack(alignment: .leading, spacing: 1) {
                Text("메모 \(memos.count(in: day))개 · 할 일 \(entries.count { $0.isDone })/\(entries.count)")
                    .font(.system(size: 14)).monospacedDigit()
                Text("누르면 이날 메모로").font(.system(size: 12)).foregroundStyle(.inkSoft)
            }
            Spacer()
            Text("›").font(.system(size: 13)).foregroundStyle(.inkSoft)
        }
        .padding(.vertical, Metrics.spaceM)
        .contentShape(Rectangle())
        .onTapGesture { model.scope = .day; model.tab = .memo }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .overlay(alignment: .top) { Rectangle().fill(.shadeSoft).frame(height: Metrics.line) }
        .padding(.top, Metrics.spaceS)
    }
}

/// `14:00 / 15:00 ■ 디자인 리뷰` with the place under it.
private struct EventRow: View {
    let occurrence: EventOccurrence
    let source: CalendarController.Source?
    let calendar: Calendar
    let isUnsent: Bool

    var body: some View {
        HStack(alignment: .top, spacing: Metrics.spaceM + 2) {
            Group {
                if occurrence.isBand {
                    Text("종일")
                } else {
                    Text("\(DateText.shortClock(occurrence.start, calendar: calendar))\n\(DateText.shortClock(occurrence.end, calendar: calendar))")
                }
            }
            .font(.system(size: 12)).monospacedDigit().foregroundStyle(.inkSoft)
            .frame(width: 44, alignment: .leading)
            VStack(alignment: .leading, spacing: 0) {
                HStack(alignment: .firstTextBaseline, spacing: 7) {
                    Mark(source?.look.ink, size: 8, outlined: false, shape: source?.look.shape)
                    Text(occurrence.title).font(.system(size: 14))
                        .strikethrough(occurrence.isCompleted)
                    if isUnsent { Image(systemName: "arrow.triangle.2.circlepath").font(.system(size: 10)).foregroundStyle(.inkSoft) }
                }
                if let place = occurrence.location, !place.isEmpty {
                    Text(place).font(.system(size: 12)).foregroundStyle(.inkSoft)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 5)
        .accessibilityElement(children: .combine)
    }
}

// MARK: - Week

/// A week as seven rows: the date, the day's bands, its 9–24 strip and a line of its times.
private struct WeekList: View {
    let model: PhoneModel
    let calendars: CalendarController
    let todos: TodoBook
    let open: (EventOccurrence) -> Void

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                ForEach(model.shownWeek.days, id: \.self) { day in
                    WeekRow(day: day, model: model, calendars: calendars, todoCount: todos.remaining(on: day, calendar: model.calendar), open: open)
                    Rectangle().fill(.shadeSoft).frame(height: Metrics.line)
                }
            }
        }
    }
}

private struct WeekRow: View {
    let day: Date
    let model: PhoneModel
    let calendars: CalendarController
    let todoCount: Int
    /// A band or the times line opens its event; the rest of the row picks the day.
    let open: (EventOccurrence) -> Void

    var body: some View {
        let slots = calendars.slots[day] ?? []
        let bands = slots.filter { $0.occurrence.isBand }
        let timed = slots.filter { !$0.occurrence.isBand }
        let weekday = model.calendar.component(.weekday, from: day)
        let isToday = day == model.today
        let isRed = weekday == 1 || calendars.holidayDays.contains(day)
        HStack(alignment: .top, spacing: Metrics.spaceM) {
            VStack(alignment: .leading, spacing: 0) {
                Text(verbatim: "\(model.calendar.component(.day, from: day))").font(.display(20)).monospacedDigit()
                    .foregroundStyle(isRed ? Color.holiday : Color.ink)
                Text(Calendar.weekdayName(weekday)).font(.system(size: 11, weight: .medium)).foregroundStyle(.inkSoft)
            }
            .padding(.top, isToday ? 4 : 0)
            .frame(width: 44, alignment: .leading)
            .overlay(alignment: .top) { if isToday { Rectangle().fill(.ink).frame(height: 3) } }
            VStack(alignment: .leading, spacing: Metrics.spaceXs) {
                ForEach(bands, id: \.occurrence.id) { slot in
                    let look = calendars.sources[slot.occurrence.sourceID]?.look ?? CalendarLook(.blue)
                    Text(slot.occurrence.title).font(.system(size: 12)).lineLimit(1)
                        .padding(.leading, 6)
                        .frame(maxWidth: .infinity, minHeight: 18, alignment: .leading)
                        .background(look.tint)
                        .overlay(alignment: .leading) { Rectangle().fill(look.ink).frame(width: 3) }
                        .contentShape(Rectangle())
                        .onTapGesture { pick(slot.occurrence) }
                }
                timesArea(timed, bandsOnly: !bands.isEmpty, isToday: isToday)
            }
        }
        .padding(.horizontal, Metrics.spaceXl)
        .padding(.vertical, 7)
        .background(weekday == 1 || weekday == 7 ? Color.raised : Color.paper)
        .contentShape(Rectangle())
        .onTapGesture { model.select(day) }
        .overlay { if day == model.selectedDay { Rectangle().strokeBorder(.ink, lineWidth: 2) } }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { model.select(day) }
        .accessibilityActions {
            ForEach(slots, id: \.occurrence.id) { slot in
                Button("\(slot.occurrence.title) 열기") { pick(slot.occurrence) }
            }
        }
    }

    /// The strip and its line are one place to tap: one event opens, more ask which, none picks the day.
    @ViewBuilder private func timesArea(_ timed: [OccurrenceBuilder.Slot], bandsOnly: Bool, isToday: Bool) -> some View {
        let area = VStack(alignment: .leading, spacing: Metrics.spaceXs) {
            DayStrip(items: timed.map { item($0) }, now: isToday ? nowMinutes : nil, height: 16, showsLabels: false)
            HStack(spacing: 0) {
                Text(line(timed, bandsOnly: bandsOnly)).lineLimit(1)
                if todoCount > 0 {
                    Text(" · ")
                    Glyph(.check, size: 9, weight: Metrics.lineBox)
                    Text(verbatim: "\(todoCount)")
                }
            }
            .font(.system(size: 12)).monospacedDigit().foregroundStyle(.inkSoft)
        }
        .contentShape(Rectangle())
        if timed.count > 1 {
            Menu {
                ForEach(timed, id: \.occurrence.id) { slot in
                    Button("\(DateText.shortClock(slot.occurrence.start, calendar: model.calendar)) \(slot.occurrence.title)") { pick(slot.occurrence) }
                }
            } label: { area }
            .buttonStyle(.plain)
        } else if let only = timed.first {
            area.onTapGesture { pick(only.occurrence) }
        } else {
            area
        }
    }

    private func pick(_ occurrence: EventOccurrence) {
        model.select(day)
        open(occurrence)
    }

    private var nowMinutes: Int {
        let c = model.calendar.dateComponents([.hour, .minute], from: .now)
        return c.hour! * 60 + c.minute!
    }

    private func item(_ slot: OccurrenceBuilder.Slot) -> DayStrip.Item {
        let start = model.calendar.dateComponents([.hour, .minute], from: slot.occurrence.start)
        let minutes = start.hour! * 60 + start.minute!
        let length = Int(slot.occurrence.end.timeIntervalSince(slot.occurrence.start) / 60)
        return DayStrip.Item(id: slot.occurrence.id, start: minutes, end: minutes + max(length, 15),
                             look: calendars.sources[slot.occurrence.sourceID]?.look ?? CalendarLook(.blue))
    }

    private func line(_ timed: [OccurrenceBuilder.Slot], bandsOnly: Bool) -> AttributedString {
        guard !timed.isEmpty else { return AttributedString(bandsOnly ? "" : "일정 없음") }
        var text = AttributedString()
        for (index, slot) in timed.enumerated() {
            if index > 0 { text += AttributedString(" · ") }
            var time = AttributedString(DateText.shortClock(slot.occurrence.start, calendar: model.calendar))
            time.foregroundColor = .ink
            time.font = .system(size: 12, weight: .medium)
            text += time + AttributedString(" \(slot.occurrence.title)")
        }
        return text
    }
}
