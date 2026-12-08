import Foundation

/// A calendar's name across devices and engines: `apple:icloud:집`, `apple:reminders:장보기`,
/// `google:me@example.com:업무`. Calendar ids (`<account id>|<remote id>`) differ between an iCloud
/// calendar read over CalDAV and the same one read through EventKit, and between devices; the key
/// does not, so the picked colours and the new event's calendar follow it (`docs/SYNC_FORMAT.md`).
///
/// The name is NFC and trimmed. Two calendars of one account with the same name get `#2`, `#3` in
/// the provider's order; shortcut: that order may differ per device or engine, so such twins can
/// swap styles between devices. Renaming a calendar loses its style.
public enum CalendarKey {
    /// Every calendar's key, by calendar id.
    public static func keys(sources: [CalendarSource], accounts: [CalendarAccount]) -> [String: String] {
        let accounts = Dictionary(accounts.map { ($0.id, $0) }) { first, _ in first }
        var result: [String: String] = [:]
        var taken: [String: Int] = [:]
        for source in sources.sorted(by: { ($0.order, $0.remoteID) < ($1.order, $1.remoteID) }) {
            guard let account = accounts[source.accountID] else { continue }
            let name = name(source.name)
            // Numbered per account in (order, remote id) order, which may differ by engine or device.
            let seen = taken[source.accountID + "|" + name, default: 0] + 1
            taken[source.accountID + "|" + name] = seen
            result[source.id] = prefix(account) + ":" + name + (seen > 1 ? "#\(seen)" : "")
        }
        return result
    }

    /// `apple:icloud` for iCloud however it is read, `apple:reminders`, `google:<email>`.
    static func prefix(_ account: CalendarAccount) -> String {
        switch account.provider {
        case .icloud: "apple:icloud"
        case .reminders: "apple:reminders"
        case .google: "google:" + account.email.lowercased()
        }
    }

    static func name(_ name: String) -> String {
        name.precomposedStringWithCanonicalMapping.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
