import Foundation
import SimplifyKit

/// Korean date and time strings from cached formatters. A formatter is costly to make and views
/// redraw often, so each pattern and time zone gets one, made on first use.
enum DateText {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var formatters: [String: DateFormatter] = [:]

    /// `date` in `format` (a DateFormatter pattern such as `a h:mm`), in Korean, in `timeZone`.
    static func string(_ date: Date, _ format: String, timeZone: TimeZone) -> String {
        lock.lock()
        defer { lock.unlock() }
        let key = format + "|" + timeZone.identifier
        if let formatter = formatters[key] { return formatter.string(from: date) }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "ko_KR")
        formatter.timeZone = timeZone
        formatter.dateFormat = format
        formatters[key] = formatter
        return formatter.string(from: date)
    }

    /// `오후 7:00`
    static func clock(_ date: Date, calendar: Calendar) -> String {
        string(date, "a h:mm", timeZone: calendar.timeZone)
    }

    /// `19:00`, for tight places such as day cells.
    static func shortClock(_ date: Date, calendar: Calendar) -> String {
        string(date, "HH:mm", timeZone: calendar.timeZone)
    }
}

/// How an event's time and repeat read in the event's details (the Mac's popover, the phone's sheet).
enum EventText {
    /// `10월 28일 (수)`, with the year when it is not this year.
    static func day(_ date: Date, calendar: Calendar) -> String {
        let thisYear = calendar.component(.year, from: .now) == calendar.component(.year, from: date)
        return DateText.string(date, thisYear ? "M월 d일 (E)" : "yyyy년 M월 d일 (E)", timeZone: calendar.timeZone)
    }

    /// `오후 7:00`
    static func time(_ date: Date, calendar: Calendar) -> String {
        DateText.clock(date, calendar: calendar)
    }

    /// `10월 28일 (수) 오후 7:00 – 8:00`, `10월 22일 (목) – 23일 (금) 종일`; a reminder shows its time alone.
    static func when(_ occurrence: EventOccurrence, isReminder: Bool, calendar: Calendar) -> String {
        let start = occurrence.start
        if occurrence.isAllDay {
            let last = calendar.date(byAdding: .day, value: -1, to: occurrence.end) ?? start
            guard !calendar.isDate(last, inSameDayAs: start), last > start else { return day(start, calendar: calendar) + " 종일" }
            return "\(day(start, calendar: calendar)) – \(day(last, calendar: calendar)) 종일"
        }
        if isReminder || occurrence.end <= start {
            return "\(day(start, calendar: calendar)) \(time(start, calendar: calendar))"
        }
        // An event ending at midnight ends on the day it started.
        let endDay = calendar.date(byAdding: .second, value: -1, to: occurrence.end)!
        if calendar.isDate(endDay, inSameDayAs: start) {
            return "\(day(start, calendar: calendar)) \(time(start, calendar: calendar)) – \(time(occurrence.end, calendar: calendar))"
        }
        return "\(day(start, calendar: calendar)) \(time(start, calendar: calendar)) – \(day(occurrence.end, calendar: calendar)) \(time(occurrence.end, calendar: calendar))"
    }

    /// `매주 (수요일)` with where it ends (`12월 16일까지`, `10회`), `반복 (사용자 지정)`, or nil for
    /// an event that does not repeat.
    static func repeats(_ event: EventSnapshot, start: Date, calendar: Calendar) -> (text: String, end: String?)? {
        if event.recurringEventID != nil { return ("반복 일정 중 이날만 바뀐 일정", nil) }
        if event.recurrenceUnsupported { return ("반복 (사용자 지정)", nil) }
        guard let recurrence = event.recurrence else { return nil }
        let choice = EventEditorModel.RepeatChoice(recurrence, start: start, calendar: calendar)
        if choice == .custom { return ("반복 (사용자 지정)", nil) }
        let end: String? = switch RepeatEnd(of: event, calendar: calendar) {
        case .never: nil
        case .until(let day): endDay(day, calendar: calendar) + "까지"
        case .count(let count): "\(count)회"
        }
        return (choice.label(start: start, calendar: calendar), end)
    }

    /// `12월 16일`, with the year when it is more than about ten months off.
    static func endDay(_ date: Date, calendar: Calendar) -> String {
        let near = abs(date.timeIntervalSinceNow) < 300 * 86_400
        return DateText.string(date, near ? "M월 d일" : "yyyy년 M월 d일", timeZone: calendar.timeZone)
    }
}
