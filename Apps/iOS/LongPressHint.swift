import SwiftUI
import SimplifyKit

/// A quiet one-time hint that something has a long-press menu: shown until 닫기, then never again
/// on this phone (app defaults, not synced). Kept out of sample runs so screenshots stay clean.
struct LongPressHint: View {
    @AppStorage private var closed: Bool
    let text: String

    init(_ key: String, _ text: String) {
        _closed = AppStorage(wrappedValue: false, key)
        self.text = text
    }

    var body: some View {
        if !closed, !Self.isSample {
            NoticeBar(text, tone: .info, action: (label: "닫기", perform: { closed = true }))
                .padding(.horizontal, Metrics.spaceL).padding(.bottom, Metrics.spaceS)
        }
    }

    private static var isSample: Bool {
        #if DEBUG && targetEnvironment(simulator)
        PhoneSample.isOn && ProcessInfo.processInfo.environment["SIMPLIFY_HINTS"] == nil
        #else
        false
        #endif
    }
}
