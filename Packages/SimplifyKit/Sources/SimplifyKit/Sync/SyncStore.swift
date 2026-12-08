import Foundation

/// Where the devices' sync files live: a folder the person picked (`FolderSyncStore`, normally in
/// iCloud Drive) or Google Drive's hidden app folder (`DriveSyncStore`). Both hold the same layout,
/// `Simplify Sync/…` (docs/SYNC_FORMAT.md), named here by paths inside it: `<device>/notes.json`,
/// `<device>.json`. The store only moves files; what is in them, what to read and how it joins
/// stays with `DiarySync` and `AttachmentSync`.
///
/// One pass at a time is assumed (the apps run theirs one after another, `isBusy`): a store need
/// not keep two writes of one file at once apart, and Google Drive could make two files of it.
public protocol SyncStore: Sendable {
    /// The other devices' files: everything but `own`'s, and a format 2 file only for a device
    /// with no folder of parts.
    func list(except own: String) async throws -> SyncListing
    /// A file's bytes; nil when it cannot be read (gone since the list, say).
    func read(_ path: String) async throws -> Data?
    /// Replaces one of this device's files. One there in a format this version does not know (a
    /// newer version of the app wrote it under the same id) is left alone: `DiarySync.Failure.newerFormat`.
    func write(_ data: Data, to path: String) async throws
    func remove(_ path: String) async throws

    /// `Attachments/` as `AttachmentStore.list` reads a folder: the attachment ids with a file, the
    /// ones here in full to copy, and the `<id>.deleted` marks.
    func attachments() async throws -> (ids: Set<String>, downloaded: Set<String>, marks: Set<String>)
    func upload(_ ref: MemoAttachments.Ref, from file: URL) async throws
    /// Copies the attachment to `file`; false when it is not here to copy yet (asked for).
    func download(_ ref: MemoAttachments.Ref, to file: URL) async throws -> Bool
    /// Removes the attachment's file, not its mark.
    func removeAttachment(_ id: String) async throws
    func mark(_ id: String) async throws
    func unmark(_ id: String) async throws
}

public enum SyncPresence: Equatable, Sendable {
    case here(modified: Date)
    /// Still being brought down (iCloud Drive): the next pass reads it.
    case coming
}

/// The other devices' files in a store, before any is read.
public struct SyncListing: Equatable, Sendable {
    /// Format 3 devices by id, with the parts there or coming; a part missing is left out.
    public var folders: [String: [SyncPart: SyncPresence]] = [:]
    /// Format 2 devices with no folder, by id: their `<id>.json`.
    public var oldFiles: [String: SyncPresence] = [:]

    public init(folders: [String: [SyncPart: SyncPresence]] = [:], oldFiles: [String: SyncPresence] = [:]) {
        self.folders = folders
        self.oldFiles = oldFiles
    }
}
