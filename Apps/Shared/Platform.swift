#if os(macOS)
import AppKit
#else
import UIKit
#endif
import SwiftUI

// The Mac's window and the iPad's wide screen draw the same calendar views (Apps/Shared); these name
// what each platform hands them.

#if os(macOS)
/// The memos behind the calendar's marks and the panel: the Mac's `MemoBook`.
typealias PanelMemos = MemoBook
/// The panel's open memo, which its tabs and headers ask (`MemoTabsRow`).
typealias PanelDraft = MemoDraft
/// For measuring text the way the platform draws it.
typealias PlatformFont = NSFont

/// This device, in the app's words (`이 Mac에 맡겨 두었다가`).
@MainActor let thisDevice = "이 Mac"
/// The same with its particle (`이 Mac으로 가져와요`).
@MainActor let thisDeviceTo = "이 Mac으로"
#else
/// The phone's `PhoneMemos`, so the wide screen and the narrow one never write memos from two books.
typealias PanelMemos = PhoneMemos
/// The phone's memos answer the Mac's draft's questions for the iPad's tabs.
typealias PanelDraft = PhoneMemos
typealias PlatformFont = UIFont

@MainActor let thisDevice = UIDevice.current.userInterfaceIdiom == .pad ? "이 iPad" : "이 아이폰"
@MainActor let thisDeviceTo = UIDevice.current.userInterfaceIdiom == .pad ? "이 iPad로" : "이 아이폰으로"

extension View {
    /// The Mac's memo format check notes these places (MemoBlocks); nothing reads them here.
    func barFrame(_ name: String) -> some View { self }
}
#endif
