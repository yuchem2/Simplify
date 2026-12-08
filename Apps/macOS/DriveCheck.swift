#if DEBUG
import Foundation
import SwiftData
import SimplifyKit

/// Debug-only: this build syncing through Google Drive with a test account, away from the real
/// diary the installed app shares. Run with
/// `open --env SIMPLIFY_DRIVE_CHECK=1 build/mac.noindex/Build/Products/Debug/Simplify.app`, then
/// 설정 › 일반 › 기기 › 고르기… › 다른 계정으로 로그인… with the test account. Each value is a
/// device of its own (`open -n --env SIMPLIFY_DRIVE_CHECK=2 …` beside `=1`), so two runs sync with
/// each other through Drive.
///
/// The memos are in memory: each launch starts empty and takes in what Drive has. The device id,
/// the sync choice and the histories keep to their own defaults suite, the Google tokens to their
/// own keychain service, attachments to a folder in tmp, and the calendars to an in-memory cache
/// with no accounts; the real `Diary.store`, sync settings and accounts' tokens are never opened.
/// The view settings (주 시작 요일 and the like) are still the shared ones: leave them be here.
///
/// 설정 › 계정 › 계정 추가 › iCloud works here too, to try the iCloud calendars read through
/// EventKit: they land in that in-memory cache, their colours in this run's defaults, and no real
/// account is replaced. They are the Mac's real calendars though: an event saved or deleted here
/// changes the Calendar app and iCloud.
@MainActor
enum DriveCheck {
    static let slot = ProcessInfo.processInfo.environment["SIMPLIFY_DRIVE_CHECK"]
    static let isOn = slot != nil
    /// This run's own place for its defaults, tokens and files: `dev.yoom.simplify.drive-check-1`.
    static let name = "dev.yoom.simplify.drive-check-\(slot ?? "1")"
    static let defaults = UserDefaults(suiteName: name)!

    /// `diary`: the app's in-memory store, as the real store is not opened in this run.
    static func books(diary: ModelContainer, calendar: Calendar) -> (MemoBook, CalendarController) {
        let temporary = FileManager.default.temporaryDirectory
        AttachmentShelf.shared.store = AttachmentStore(root: temporary.appending(path: name + "-attachments", directoryHint: .isDirectory))
        let memos = MemoBook(container: diary, isSaved: true, sweepsAttachments: true)
        let calendars = CalendarController(container: try! SimplifyStore.makeCacheContainer(inMemory: true), calendar: calendar,
                                           tokens: KeychainTokenStore(service: name),
                                           credentials: KeychainCredentialStore(service: name),
                                           defaults: defaults,
                                           writer: EventWriter(fileURL: temporary.appending(path: name + "-pending.json")))
        return (memos, calendars)
    }
}
#endif
