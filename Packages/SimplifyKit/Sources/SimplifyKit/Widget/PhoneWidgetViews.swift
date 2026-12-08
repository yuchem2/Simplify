import AppIntents
import SwiftUI
import WidgetKit

// The iPhone widgets (docs/MOBILE_SCREENS.md §4): the Mac's frame C "lights off" (surface and a
// round mask, no lines) around the app's ink ledger. Taps open the app's tab for that day
// (`AppLink`). In the kit beside the Mac's, so tests and snapshots can draw them too.

private let pad: CGFloat = 14

/// `12월 7일 월` in the nest-tone oval.
private struct Oval: View {
    let text: String
    let ink: WidgetInk

    var body: some View {
        Text(text).font(.system(size: 12, weight: .semibold)).monospacedDigit()
            .foregroundStyle(ink.ink)
            .padding(.horizontal, 10).padding(.vertical, 2)
            .background(ink.nest, in: Capsule())
            .widgetAccentable()
    }
}

private struct Section: View {
    let text: String
    let ink: WidgetInk

    var body: some View {
        Text(text).font(.system(size: 11, weight: .semibold)).monospacedDigit().foregroundStyle(ink.soft).lineLimit(1)
    }
}

/// A 7 pt mark, a time and a title on one 16 pt line.
private struct Line: View {
    var mark: CalendarLook?
    var time: String?
    let title: String
    let ink: WidgetInk

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 6) {
            if let mark { Rectangle().fill(ink.mark(mark)).frame(width: 7, height: 7).widgetAccentable() }
            if let time { Text(time).foregroundStyle(ink.soft).fixedSize() }
            Text(title).foregroundStyle(ink.ink).lineLimit(1)
        }
        .font(.system(size: 12)).monospacedDigit()
    }
}

private extension WidgetMoment {
    var dayTitle: String {
        let c = calendar.dateComponents([.month, .day, .weekday], from: date)
        return "\(c.month!)월 \(c.day!)일 \(Calendar.weekdayName(c.weekday!))"
    }

    func monthDay(_ date: Date) -> String {
        let c = calendar.dateComponents([.month, .day, .weekday], from: date)
        return "\(c.month!).\(c.day!) \(Calendar.weekdayName(c.weekday!))"
    }

    /// Today's events still to come, then the next days' when none are left: what 다음 일정 shows.
    var next: [WidgetEvent] {
        let left = WidgetContent.upNext(today, now: date, limit: 2)
        return left.isEmpty ? WidgetContent.upcoming(events: data.events, now: date, calendar: calendar, limit: 2) : left
    }

    func link(_ tab: AppLink.Tab, _ day: Date? = nil, note: UUID? = nil) -> URL {
        AppLink.url(tab, day: day ?? date, note: note, calendar: calendar)
    }
}

/// A ToDo with its box; with an intent the line ticks it in place. One-tone modes keep the done
/// box open with the check drawn, as the Mac's widgets do.
private struct TodoLine: View {
    let entry: TodoEntry
    let ink: WidgetInk
    let intent: (any AppIntent)?

    var body: some View {
        if let intent {
            Button(intent: intent) { line }
                .buttonStyle(.plain)
                .accessibilityLabel(entry.title)
                .accessibilityValue(entry.isDone ? "완료" : "안 함")
        } else {
            line
        }
    }

    private var line: some View {
        HStack(spacing: 6) {
            ZStack {
                if ink.isFullColor {
                    Rectangle().fill(entry.isDone ? ink.ink : .clear)
                    if entry.isDone { Glyph(.check, size: 8, weight: Metrics.lineBox).foregroundStyle(Color.onInk) }
                } else if entry.isDone {
                    Glyph(.check, size: 8, weight: Metrics.lineBox).foregroundStyle(ink.ink)
                }
                Rectangle().strokeBorder(ink.ink, lineWidth: Metrics.lineBox)
            }
            .frame(width: 13, height: 13)
            .widgetAccentable()
            Text(entry.title).font(.system(size: 12))
                .foregroundStyle(entry.isDone ? ink.soft : ink.ink)
                .strikethrough(entry.isDone, color: ink.faint)
                .lineLimit(1)
        }
        .contentShape(Rectangle())
    }
}

// MARK: - Small

/// 다음 일정: the date, the next event's time large, it and the one after.
public struct PhoneNextView: View {
    let moment: WidgetMoment
    let override: WidgetRenderingMode?
    @Environment(\.widgetRenderingMode) private var mode

    public init(_ moment: WidgetMoment, renderingMode: WidgetRenderingMode? = nil) {
        self.moment = moment
        override = renderingMode
    }

    public var body: some View {
        let ink = WidgetInk(override ?? mode)
        let next = moment.next
        VStack(alignment: .leading, spacing: 6) {
            Oval(text: moment.dayTitle, ink: ink)
            if let problem = moment.eventProblem {
                Text(problem).font(.system(size: 12)).foregroundStyle(ink.soft).fixedSize(horizontal: false, vertical: true)
            } else if let first = next.first {
                Text(first.isBand ? "종일" : moment.time(first)).font(.display(30)).monospacedDigit().foregroundStyle(ink.ink)
                    .widgetAccentable()
                Line(mark: first.look, title: first.title, ink: ink)
                if !moment.calendar.isDate(first.start, inSameDayAs: moment.date) || first.isBand {
                    Text(moment.monthDay(first.start)).font(.system(size: 11)).foregroundStyle(ink.soft)
                }
                if next.count > 1 { Line(time: next[1].isBand ? "종일" : moment.time(next[1]), title: next[1].title, ink: ink) }
            } else {
                Text("다가오는 일정이 없어요").font(.system(size: 12)).foregroundStyle(ink.soft)
            }
            Spacer(minLength: 0)
        }
        .padding(pad)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .widgetURL(moment.link(.calendar, next.first.map { moment.calendar.startOfDay(for: max($0.start, moment.date)) }))
        .environment(\.showsPalettePatterns, moment.data.showsPatterns)
    }
}

/// 오늘 할 일: today's ToDos, ticked in the widget.
public struct PhoneTodoView: View {
    let moment: WidgetMoment
    let override: WidgetRenderingMode?
    let intent: TodoIntentMaker
    @Environment(\.widgetRenderingMode) private var mode

    public init(_ moment: WidgetMoment, renderingMode: WidgetRenderingMode? = nil, todoIntent: @escaping TodoIntentMaker = { _ in nil }) {
        self.moment = moment
        override = renderingMode
        intent = todoIntent
    }

    public var body: some View {
        let ink = WidgetInk(override ?? mode)
        let todos = moment.todos
        VStack(alignment: .leading, spacing: 7) {
            HStack(spacing: 6) {
                Section(text: "오늘 할 일", ink: ink)
                if let todos, !todos.isEmpty {
                    Section(text: "\(todos.count { !$0.isDone })개 남음", ink: ink)
                }
            }
            if let todos {
                if todos.isEmpty { Text("할 일이 없어요").font(.system(size: 12)).foregroundStyle(ink.soft) }
                let shown = todos.prefix(todos.count > 5 ? 4 : 5)
                ForEach(shown) { TodoLine(entry: $0, ink: ink, intent: intent($0)) }
                if todos.count > shown.count {
                    Text("+\(todos.count - shown.count)개 더").font(.system(size: 11)).foregroundStyle(ink.soft)
                }
            } else {
                Text("할 일을 읽지 못했어요").font(.system(size: 12)).foregroundStyle(ink.soft)
            }
            Spacer(minLength: 0)
        }
        .padding(pad)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .widgetURL(moment.link(.todo))
    }
}

// MARK: - Medium

/// 오늘: the date, 남은 일정 | 다가오는 일정.
public struct PhoneTodayView: View {
    let moment: WidgetMoment
    let override: WidgetRenderingMode?
    @Environment(\.widgetRenderingMode) private var mode

    public init(_ moment: WidgetMoment, renderingMode: WidgetRenderingMode? = nil) {
        self.moment = moment
        override = renderingMode
    }

    public var body: some View {
        let ink = WidgetInk(override ?? mode)
        HStack(alignment: .top, spacing: pad) {
            VStack(alignment: .leading, spacing: 4) {
                Text(verbatim: "\(moment.dayNumber)").font(.display(40)).monospacedDigit().foregroundStyle(ink.ink).widgetAccentable()
                Oval(text: moment.weekday, ink: ink)
            }
            .fixedSize()
            if let problem = moment.eventProblem {
                Text(problem).font(.system(size: 12)).foregroundStyle(ink.soft).frame(maxWidth: .infinity, alignment: .leading)
            } else {
                let left = WidgetContent.upNext(moment.today, now: moment.date, limit: 5)
                VStack(alignment: .leading, spacing: 5) {
                    Section(text: "남은 일정", ink: ink)
                    if left.isEmpty { Text("없어요").font(.system(size: 12)).foregroundStyle(ink.soft) }
                    ForEach(left) { Line(mark: $0.look, time: moment.time($0), title: $0.title, ink: ink) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                VStack(alignment: .leading, spacing: 5) {
                    Section(text: "다가오는 일정", ink: ink)
                    ForEach(WidgetContent.upcoming(events: moment.data.events, now: moment.date, calendar: moment.calendar, limit: 5)) {
                        Line(time: moment.monthDay($0.start), title: $0.title, ink: ink)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .padding(pad)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .widgetURL(moment.link(.calendar))
        .environment(\.showsPalettePatterns, moment.data.showsPatterns)
    }
}

/// 오늘 메모: today's first memo, its first lines.
public struct PhoneMemoView: View {
    let moment: WidgetMoment
    let override: WidgetRenderingMode?
    @Environment(\.widgetRenderingMode) private var mode

    public init(_ moment: WidgetMoment, renderingMode: WidgetRenderingMode? = nil) {
        self.moment = moment
        override = renderingMode
    }

    public var body: some View {
        let ink = WidgetInk(override ?? mode)
        let memo = moment.data.memo(on: moment.date, calendar: moment.calendar)
        VStack(alignment: .leading, spacing: 4) {
            Section(text: "오늘 메모 · \(memo?.name ?? WidgetMemo.dayName)", ink: ink)
            if let memo {
                if memo.lines.isEmpty { Text("오늘의 메모를 적어요").font(.system(size: 12)).foregroundStyle(ink.faint) }
                ForEach(Array(memo.lines.enumerated()), id: \.offset) { _, line in row(line, ink: ink) }
                if memo.more > 0 { Text("+ \(memo.more)줄 더").font(.system(size: 12)).foregroundStyle(ink.soft) }
            } else {
                Text("메모를 읽지 못했어요").font(.system(size: 12)).foregroundStyle(ink.soft)
            }
            Spacer(minLength: 0)
        }
        .padding(pad)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .widgetURL(moment.link(.memo, note: memo?.noteID))
    }

    @ViewBuilder private func row(_ line: WidgetMemo.Line, ink: WidgetInk) -> some View {
        switch line.kind {
        case .todo(let done):
            TodoLine(entry: TodoEntry(todoID: UUID(), linkID: nil, title: line.text, isDone: done, label: nil, order: 0,
                                      home: PeriodRef(scope: .day, key: ""), elsewhere: [], sourceNoteID: nil), ink: ink, intent: nil)
        case .heading, .plain:
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                if let time = line.time { Text(time).foregroundStyle(ink.soft) }
                Text(line.text).fontWeight(line.kind == .heading ? .bold : .regular).foregroundStyle(ink.ink)
            }
            .font(.system(size: 12)).monospacedDigit().lineLimit(1)
        }
    }
}

// MARK: - Large

/// 이번 달's two looks, picked when editing the widget.
public enum PhoneMonthLook: String, Sendable {
    /// The ledger with marks, then 다가오는 일정 and 오늘 할 일.
    case withEvents
    /// The ledger alone, each day listing its titles.
    case calendarOnly
}

public struct PhoneMonthView: View {
    let moment: WidgetMoment
    let look: PhoneMonthLook
    let override: WidgetRenderingMode?
    let intent: TodoIntentMaker
    let linksDays: Bool
    @Environment(\.widgetRenderingMode) private var mode

    /// `linksDays` false leaves out the days' links, which only a widget host can draw (snapshots).
    public init(_ moment: WidgetMoment, look: PhoneMonthLook, renderingMode: WidgetRenderingMode? = nil, linksDays: Bool = true,
                todoIntent: @escaping TodoIntentMaker = { _ in nil }) {
        self.moment = moment
        self.look = look
        override = renderingMode
        self.linksDays = linksDays
        intent = todoIntent
    }

    public var body: some View {
        let ink = WidgetInk(override ?? mode)
        let titles = look == .calendarOnly
        VStack(alignment: .leading, spacing: titles ? 4 : 6) {
            HStack(alignment: .firstTextBaseline) {
                Text(moment.monthName).font(.display(22)).foregroundStyle(ink.ink).widgetAccentable()
                Spacer()
                Oval(text: "\(moment.dayNumber)일 \(moment.weekday)", ink: ink)
            }
            .padding(.horizontal, titles ? 4 : 0)
            PhoneLedger(moment: moment, titles: titles, linksDays: linksDays, ink: ink)
            if !titles {
                HStack(alignment: .top, spacing: 10) {
                    VStack(alignment: .leading, spacing: 4) {
                        Section(text: "다가오는 일정", ink: ink)
                        if let problem = moment.eventProblem {
                            Text(problem).font(.system(size: 11)).foregroundStyle(ink.soft).lineLimit(2)
                        }
                        ForEach(WidgetContent.upcoming(events: moment.data.events, now: moment.date, calendar: moment.calendar, limit: 2)) {
                            Line(time: moment.monthDay($0.start), title: $0.title, ink: ink)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    VStack(alignment: .leading, spacing: 4) {
                        let todos = moment.todos ?? []
                        Section(text: "오늘 할 일 \(todos.count { !$0.isDone })", ink: ink)
                        ForEach(todos.prefix(2)) { TodoLine(entry: $0, ink: ink, intent: intent($0)) }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(.top, 4)
            }
        }
        .padding(.horizontal, titles ? 8 : pad)
        .padding(.top, titles ? 12 : pad)
        .padding(.bottom, titles ? 10 : pad)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .widgetURL(moment.link(.calendar))
        .environment(\.showsPalettePatterns, moment.data.showsPatterns)
    }
}

/// The month in the app's ledger rules, without weekend ground: 1.75 ink under the weekdays, 1 pt
/// ink under each week, a 3 pt ink bar over today's cell, red numbers for Sundays and holidays.
/// With `titles` each day lists its events (`WidgetContent.cellFit`), else bands and marks.
private struct PhoneLedger: View {
    let moment: WidgetMoment
    let titles: Bool
    let linksDays: Bool
    let ink: WidgetInk

    var body: some View {
        let weeks = WidgetContent.ledger(month: moment.date, today: moment.date,
                                         events: moment.data.state == .ready ? moment.data.events : [], calendar: moment.calendar)
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                ForEach(moment.calendar.weekdaysInOrder, id: \.self) { weekday in
                    Text(Calendar.weekdayName(weekday)).font(.system(size: titles ? 12 : 11))
                        .foregroundStyle(ink.soft).frame(maxWidth: .infinity)
                }
            }
            .padding(.bottom, 2)
            Rectangle().fill(ink.ink).frame(height: Metrics.lineSpine)
            ForEach(weeks.indices, id: \.self) { index in
                HStack(spacing: 0) {
                    ForEach(weeks[index]) { day in
                        let cell = PhoneLedgerCell(day: day, titles: titles, ink: ink)
                        if linksDays {
                            Link(destination: AppLink.url(.calendar, day: day.date, calendar: moment.calendar)) { cell }
                        } else {
                            cell
                        }
                    }
                }
                .frame(maxHeight: .infinity)
                Rectangle().fill(ink.ink).frame(height: Metrics.line)
            }
        }
        .frame(maxHeight: .infinity)
    }
}

private struct PhoneLedgerCell: View {
    let day: WidgetContent.LedgerDay
    let titles: Bool
    let ink: WidgetInk
    @Environment(\.showsPalettePatterns) private var showsPatterns

    /// One title line: 10 pt on 12.5 pt.
    static let titleLine: CGFloat = 12.5

    var body: some View {
        let number = Text(verbatim: "\(day.number)").font(.system(size: titles ? 13 : 11, weight: day.isToday ? .bold : .regular)).monospacedDigit()
            .foregroundStyle(!day.isInMonth ? ink.faint : day.isRed ? ink.holiday : ink.ink)
        Group {
            if titles {
                GeometryReader { proxy in
                    let lines = max(0, min(WidgetContent.markLimit, Int((proxy.size.height - 17) / Self.titleLine)))
                    let items = day.isInMonth ? day.titled : []
                    let fit = WidgetContent.cellFit(count: items.count, lines: lines)
                    VStack(alignment: .leading, spacing: 0) {
                        number.padding(.leading, 2).padding(.bottom, 1)
                        ForEach(items.prefix(fit.shown)) { item($0) }
                        if fit.more > 0 {
                            Text(verbatim: "+\(fit.more)").font(.system(size: 10)).monospacedDigit().foregroundStyle(ink.soft).padding(.leading, 1)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            } else {
                VStack(alignment: .leading, spacing: 2) {
                    number
                    if day.isInMonth {
                        ForEach(day.titled.filter(\.isBand).prefix(1)) { band in
                            Rectangle().fill(band.isHoliday ? ink.holiday : ink.mark(band.look)).frame(height: 3).padding(.horizontal, -2).widgetAccentable()
                        }
                        HStack(spacing: 2) {
                            ForEach(day.marks.filter { !$0.isBand }) { event in
                                Mark(ink.mark(event.look), size: 5, outlined: false, shape: event.look.shape).widgetAccentable()
                            }
                        }
                    }
                }
                .padding(.horizontal, 2)
            }
        }
        .padding(.top, 3)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .clipped()
        .overlay(alignment: .top) { if day.isToday { Rectangle().fill(ink.ink).frame(height: 3) } }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(day.number)일" + (day.isToday ? ", 오늘" : "") + (day.titled.first.map { ", \($0.title)" } ?? "")
                            + (day.titled.count > 1 ? ", 외 \(day.titled.count - 1)개" : ""))
    }

    /// A timed event: a 2 pt colour bar and its title. An all-day event or holiday: a pale band
    /// with a 2 pt line on its left.
    @ViewBuilder private func item(_ event: WidgetEvent) -> some View {
        let color = event.isHoliday ? (ink.isFullColor ? Tokens.redInk : Color.primary) : ink.mark(event.look)
        let title = Text(event.title).font(.system(size: 10)).tracking(-0.2).foregroundStyle(ink.ink).lineLimit(1)
        if event.isBand {
            title.padding(.leading, 2)
                .frame(maxWidth: .infinity, minHeight: Self.titleLine, alignment: .leading)
                .background(event.isHoliday ? (ink.isFullColor ? Tokens.redTint : Color.primary.opacity(0.1)) : ink.tint(event.look))
                .overlay(alignment: .leading) { Rectangle().fill(color).frame(width: 2).widgetAccentable() }
        } else {
            HStack(spacing: 2) {
                Rectangle().fill(color).frame(width: 2, height: 9).widgetAccentable()
                title
            }
            .frame(height: Self.titleLine)
            .padding(.leading, 1)
        }
    }
}

// MARK: - Lock screen

/// Circular: the day's number over its weekday.
public struct PhoneLockDateView: View {
    let moment: WidgetMoment

    public init(_ moment: WidgetMoment) { self.moment = moment }

    public var body: some View {
        VStack(spacing: 0) {
            Text(verbatim: "\(moment.dayNumber)").font(.system(size: 18, weight: .bold)).monospacedDigit()
            Text(Calendar.weekdayName(moment.calendar.component(.weekday, from: moment.date))).font(.system(size: 12))
        }
        .widgetURL(moment.link(.calendar))
        .accessibilityElement(children: .combine)
    }
}

/// Rectangular: the next event. A 3 pt line on the left says "event"; which calendar is said by
/// name, since the lock screen paints everything one colour.
public struct PhoneLockEventView: View {
    let moment: WidgetMoment

    public init(_ moment: WidgetMoment) { self.moment = moment }

    public var body: some View {
        let next = moment.next.first
        HStack(spacing: 6) {
            RoundedRectangle(cornerRadius: 1.5).frame(width: 3)
            VStack(alignment: .leading, spacing: 2) {
                if let next {
                    Text("\(next.isBand ? "종일" : moment.time(next)) \(next.title)").font(.system(size: 13, weight: .semibold)).monospacedDigit()
                        .lineLimit(1)
                    Text([next.calendarName, next.location].compactMap { $0?.isEmpty == false ? $0 : nil }.joined(separator: " · "))
                        .font(.system(size: 12)).opacity(0.75).lineLimit(1)
                } else {
                    Text(moment.eventProblem ?? "다가오는 일정이 없어요").font(.system(size: 12)).lineLimit(2)
                }
            }
            Spacer(minLength: 0)
        }
        .widgetURL(moment.link(.calendar, next.map { moment.calendar.startOfDay(for: max($0.start, moment.date)) }))
        .accessibilityElement(children: .combine)
    }
}

/// Rectangular: `할 일 1/3` and the first boxes.
public struct PhoneLockTodoView: View {
    let moment: WidgetMoment

    public init(_ moment: WidgetMoment) { self.moment = moment }

    public var body: some View {
        let todos = moment.todos ?? []
        VStack(alignment: .leading, spacing: 2) {
            Text("할 일 \(todos.count(where: \.isDone))/\(todos.count)").font(.system(size: 13, weight: .semibold)).monospacedDigit()
            ForEach(todos.prefix(2)) { entry in
                HStack(spacing: 6) {
                    ZStack {
                        Rectangle().strokeBorder(lineWidth: Metrics.lineBox)
                        if entry.isDone { Glyph(.check, size: 6, weight: Metrics.lineBox) }
                    }
                    .frame(width: 9, height: 9)
                    Text(entry.title).font(.system(size: 12)).lineLimit(1)
                }
            }
            if todos.isEmpty { Text("할 일이 없어요").font(.system(size: 12)).opacity(0.75) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .widgetURL(moment.link(.todo))
        .accessibilityElement(children: .combine)
    }
}
