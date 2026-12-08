import Foundation

/// The phone apps' links (docs/MOBILE_SCREENS.md): a tab and a day, plus the period scope and the
/// memo for 메모 and 할 일.
///
/// `simplify://calendar/2026-12-07`, `simplify://memo/2026-12-07?scope=week&note=<UUID>`,
/// `simplify://todo/2026-12-07?scope=day`. The Mac's `simplify://day/2026-12-07` (`DayLink`) opens
/// the calendar tab there. A missing or unknown scope reads as `day`, an unreadable note as none.
public enum AppLink {
    public enum Tab: String, CaseIterable, Sendable {
        case calendar, memo, todo
    }

    public struct Target: Equatable, Sendable {
        public var tab: Tab
        /// The start of the linked day.
        public var day: Date
        public var scope: PeriodScope
        public var note: UUID?

        public init(tab: Tab, day: Date, scope: PeriodScope = .day, note: UUID? = nil) {
            self.tab = tab
            self.day = day
            self.scope = scope
            self.note = note
        }
    }

    public static func url(_ tab: Tab, day: Date, scope: PeriodScope = .day, note: UUID? = nil, calendar: Calendar) -> URL {
        var components = URLComponents()
        components.scheme = DayLink.scheme
        components.host = tab.rawValue
        components.path = "/" + DayKey.key(day, calendar: calendar)
        var query: [URLQueryItem] = []
        if scope != .day { query.append(URLQueryItem(name: "scope", value: scope.rawValue)) }
        if let note { query.append(URLQueryItem(name: "note", value: note.uuidString)) }
        components.queryItems = query.isEmpty ? nil : query
        return components.url!
    }

    public static func target(from url: URL, calendar: Calendar) -> Target? {
        guard url.scheme == DayLink.scheme, let host = url.host() else { return nil }
        let tab: Tab
        if host == "day" {
            tab = .calendar
        } else if let named = Tab(rawValue: host) {
            tab = named
        } else {
            return nil
        }
        let key = url.path().trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        // As DayLink: 2026-02-31 would roll into March; only a key that comes back unchanged is a day.
        guard let day = DayKey.date(key, calendar: calendar), DayKey.key(day, calendar: calendar) == key else { return nil }
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let scope = query.first { $0.name == "scope" }?.value.flatMap(PeriodScope.init(rawValue:)) ?? .day
        let note = query.first { $0.name == "note" }?.value.flatMap(UUID.init(uuidString:))
        return Target(tab: tab, day: day, scope: scope, note: note)
    }
}

/// The phone's picked day, which 달력, 메모 and 할 일 share: ‹ › move it by the period on screen,
/// and the headers name it.
public enum DayFollow {
    /// One ‹ or › in 메모 or 할 일: a day, a week (same weekday), or a month keeping the day number
    /// (clamped to the shorter month, 31 Jan → 28 Feb), as the Mac's month paging does.
    public static func step(_ day: Date, scope: PeriodScope, by steps: Int, calendar: Calendar) -> Date {
        let start = calendar.startOfDay(for: day)
        let moved = switch scope {
        case .day: calendar.date(byAdding: .day, value: steps, to: start)!
        case .week: calendar.date(byAdding: .day, value: 7 * steps, to: start)!
        case .month: calendar.date(byAdding: .month, value: steps, to: start)!
        }
        return calendar.startOfDay(for: moved)
    }

    /// The header between ‹ and ›: `12월 7일 월`, `12월 2주`, `12월 2026`. A week is named by the
    /// month and week of its first day.
    public static func title(_ day: Date, scope: PeriodScope, calendar: Calendar) -> (main: String, small: String) {
        switch scope {
        case .day:
            let c = calendar.dateComponents([.month, .day, .weekday], from: day)
            return ("\(c.month!)월 \(c.day!)일", Calendar.weekdayName(c.weekday!))
        case .week:
            let period = Period(containing: day, scope: .week, calendar: calendar)
            let first = period.start
            let last = calendar.date(byAdding: .day, value: 6, to: first)!
            let c = calendar.dateComponents([.month, .weekOfMonth], from: first)
            let span = "\(calendar.component(.month, from: first)).\(calendar.component(.day, from: first)) – \(calendar.component(.month, from: last)).\(calendar.component(.day, from: last))"
            return ("\(c.month!)월 \(c.weekOfMonth!)주", span)
        case .month:
            let c = calendar.dateComponents([.year, .month], from: day)
            return ("\(c.month!)월", "\(c.year!)")
        }
    }
}
