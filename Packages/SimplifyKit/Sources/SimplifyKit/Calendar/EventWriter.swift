import Foundation

/// Where the app saves events. Every change is kept in `PendingWrites.json` first and shows on the
/// calendar at once (`overlay`); `flush` then sends the queue to the providers in order, at once
/// when online, otherwise once the connection is back.
///
/// The queue lives in its own file next to the cache rather than in it: the cache is thrown
/// away and downloaded again when it cannot be opened, and these changes exist nowhere else.
public actor EventWriter {
    private let fileURL: URL?
    public private(set) var pending: [PendingWrite]
    private var isFlushing = false
    /// A `flush` asked for while one runs: that one goes round again, so nothing saved meanwhile waits.
    private var flushAgain = false
    /// The write on its way to the provider now.
    private var sending: UUID?

    /// `fileURL` nil keeps the queue in `<App Group>/Library/Application Support/PendingWrites.json`.
    public init(fileURL: URL? = nil) {
        let url = fileURL ?? (try? SimplifyStore.storeURL(named: "PendingWrites.json"))
        self.fileURL = url
        pending = []
        guard let url, FileManager.default.fileExists(atPath: url.path) else { return }
        if let data = try? Data(contentsOf: url), let saved = try? JSONDecoder().decode([PendingWrite].self, from: data) {
            pending = saved
        } else {
            // Unreadable (a newer format?): set aside rather than overwritten by the next save.
            let aside = url.appendingPathExtension("unreadable")
            try? FileManager.default.removeItem(at: aside)
            try? FileManager.default.moveItem(at: url, to: aside)
        }
    }

    /// The queue as saved, for readers outside the app (widgets). Leaves an unreadable file alone.
    public static func storedWrites(fileURL: URL? = nil) -> [PendingWrite] {
        guard let url = fileURL ?? (try? SimplifyStore.storeURL(named: "PendingWrites.json")),
              let data = try? Data(contentsOf: url) else { return [] }
        return (try? JSONDecoder().decode([PendingWrite].self, from: data)) ?? []
    }

    public func create(_ draft: EventDraft, in source: RemoteCalendar.Reference, accountID: String) {
        enqueue(PendingWrite(id: UUID(), accountID: accountID, calendar: source, kind: .create(id: EventDraft.newID()),
                             event: nil, draft: draft, createdAt: .now))
    }

    public func update(_ event: EventSnapshot, to draft: EventDraft, scope: EditScope, in source: RemoteCalendar.Reference,
                       accountID: String) {
        enqueue(PendingWrite(id: UUID(), accountID: accountID, calendar: source, kind: .update(scope),
                             event: event, draft: draft, createdAt: .now))
    }

    public func delete(_ event: EventSnapshot, scope: EditScope, in source: RemoteCalendar.Reference, accountID: String) {
        let write = PendingWrite(id: UUID(), accountID: accountID, calendar: source, kind: .delete(scope),
                                 event: event, draft: nil, createdAt: .now)
        // Deleting a whole event that never reached the provider: forget it and what followed it.
        // One being sent right now is deleted for real once it gets there.
        if !event.isSeriesMember || scope == .allOccurrences,
           let made = pending.first(where: { !$0.isSent && $0.eventKey == write.eventKey && $0.kind == .create(id: event.seriesRemoteID) }),
           made.id != sending {
            pending.removeAll { $0.eventKey == write.eventKey && !$0.isSent }
            save()
            return
        }
        enqueue(write)
    }

    /// Sends what waits, oldest first, and returns the accounts something reached; sync those.
    ///
    /// Being offline stops the round. A server hiccup or a lost sign-in holds that account's
    /// writes for the next round. A refusal (a conflict, a read-only calendar) marks that write
    /// failed and holds later writes to the same event behind it, while the rest go on.
    public func flush(calendar: Calendar, provider: @Sendable (String) async throws -> any CalendarProvider) async -> [String] {
        guard !isFlushing else {
            flushAgain = true
            return []
        }
        isFlushing = true
        defer { isFlushing = false }

        var reached: [String] = []
        repeat {
            flushAgain = false
            var heldAccounts: Set<String> = []
            var heldEvents = Set(pending.filter { if case .failed = $0.status { true } else { false } }.map(\.eventKey))
            // Round after round: writes made while one was being sent queue behind it and go too.
            var progress = true
            rounds: while progress {
                progress = false
                for id in pending.filter(\.isWaiting).map(\.id) {
                    // Looked up again after every await: the queue may have changed meanwhile.
                    guard let write = pending.first(where: { $0.id == id }), write.isWaiting, !heldAccounts.contains(write.accountID),
                          !heldEvents.contains(write.eventKey) else { continue }
                    sending = id
                    defer { sending = nil }
                    do {
                        try await send(write, provider: try await provider(write.accountID), calendar: calendar)
                        mark(id, .sent(at: .now))
                        if !reached.contains(write.accountID) { reached.append(write.accountID) }
                        progress = true
                    } catch CalendarSyncError.offline {
                        return reached
                    } catch is CancellationError {
                        return reached
                    } catch let error as CalendarSyncError where error.needsReconnect || Self.isTransient(error) {
                        heldAccounts.insert(write.accountID)
                    } catch {
                        // A new event deleted while it was on its way: refused, there is nothing left to do.
                        if case .create = write.kind, pending.contains(where: { $0.eventKey == write.eventKey && $0.isWaiting && { if case .delete = $0 { true } else { false } }($0.kind) }) {
                            pending.removeAll { $0.eventKey == write.eventKey && !$0.isSent }
                            save()
                            continue
                        }
                        mark(id, .failed(error as? CalendarSyncError ?? .invalidResponse))
                        heldEvents.insert(write.eventKey)
                    }
                }
            }
        } while flushAgain
        return reached
    }

    /// Call when a sync of the account that started at `started` has finished: what was sent
    /// before then is in the cache now and no longer needs showing on top of it.
    public func didSync(_ accountID: String, startedAt started: Date) {
        let before = pending.count
        pending.removeAll { write in
            guard write.accountID == accountID, case .sent(let at) = write.status else { return false }
            return at <= started
        }
        if pending.count != before { save() }
    }

    /// `snapshots` from the cache with the changes that have not come back from the provider yet.
    public func overlay(_ snapshots: [EventSnapshot], calendar: Calendar) -> [EventSnapshot] {
        PendingOverlay.apply(pending.filter { $0.isWaiting || $0.isSent }, to: snapshots, calendar: calendar)
    }

    /// Gives up a failed (or waiting) write, and the later writes to the same event that depend on it.
    /// One on its way to the provider right now is not given up: it may already be there.
    public func discard(_ id: UUID) {
        guard id != sending, let index = pending.firstIndex(where: { $0.id == id }) else { return }
        let key = pending[index].eventKey
        let later = pending[index...].filter { $0.eventKey == key && !$0.isSent }.map(\.id)
        pending.removeAll { later.contains($0.id) }
        save()
    }

    /// Puts a failed write back in line for the next `flush`.
    public func retry(_ id: UUID) {
        mark(id, .waiting)
    }

    // MARK: -

    private func enqueue(_ write: PendingWrite) {
        pending.append(write)
        save()
    }

    private func send(_ write: PendingWrite, provider: any CalendarProvider, calendar: Calendar) async throws {
        switch write.kind {
        case .create(let id):
            try await provider.createEvent(write.draft!, id: id, in: write.calendar, calendar: calendar)
        case .update(let scope):
            try await provider.updateEvent(write.event!, to: write.draft!, scope: scope, in: write.calendar, calendar: calendar)
        case .delete(let scope):
            try await provider.deleteEvent(write.event!, scope: scope, in: write.calendar, calendar: calendar)
        }
    }

    /// Saved at once: a write sent and then sent again after a quit could move a series twice.
    private func mark(_ id: UUID, _ status: PendingWrite.Status) {
        guard let index = pending.firstIndex(where: { $0.id == id }) else { return }
        pending[index].status = status
        save()
    }

    /// Worth trying again later as it is: a timeout, a rate limit, a server hiccup.
    private static func isTransient(_ error: CalendarSyncError) -> Bool {
        guard case .http(let status, _) = error else { return false }
        return status == 408 || status == 429 || (500...599).contains(status)
    }

    private func save() {
        guard let fileURL else { return }
        do {
            try JSONEncoder().encode(pending).write(to: fileURL, options: .atomic)
        } catch {
            // Kept in memory; the next save tries again.
        }
    }
}
