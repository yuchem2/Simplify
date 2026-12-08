import Foundation

/// Which calendar a new event starts in (설정 › 일반 › 새 일정).
public enum NewEventCalendar {
    /// Where the choice is kept, in the shared defaults: a calendar key (`CalendarKey`), a calendar
    /// id from before keys, or nothing for the last one used.
    public static let preferredKey = "newEventSourceID"
    /// The calendar saved to last, by calendar id (this device only).
    public static let lastKey = "lastEventSourceID"

    /// The chosen calendar while it can still be written to; otherwise the one saved to last, while
    /// that can; otherwise the first writable one. Nil when there is nothing to write to.
    public static func pick(preferred: String?, last: String?, writable: [String]) -> String? {
        if let preferred, writable.contains(preferred) { return preferred }
        if let last, writable.contains(last) { return last }
        return writable.first
    }

    /// The calendar id `choice` (a key, or an id from before keys) means on this device: a writable
    /// one first, as iCloud read by both CalDAV and EventKit has two calendars with one key.
    public static func sourceID(for choice: String?, keys: [String: String], writable: [String]) -> String? {
        guard let choice else { return nil }
        let named = keys.filter { $0.value == choice }.map(\.key).sorted()
        return named.first(where: writable.contains) ?? named.first ?? choice
    }

    /// Rewrites a choice kept as a calendar id as that calendar's key, stamped 1 ms after the old
    /// choice: it wins only the tie with a device still holding the old id, while a newer choice
    /// made elsewhere still wins. Safe to run on every reload.
    public static func migrate(keys: [String: String], in defaults: UserDefaults) {
        guard let choice = defaults.string(forKey: preferredKey), let key = keys[choice],
              let picked = SyncedSettings.snapshot(in: defaults)[preferredKey]?.changedAt else { return }
        SyncedSettings.set(.string(key), forKey: preferredKey, in: defaults, now: picked.addingTimeInterval(0.001))
    }
}
