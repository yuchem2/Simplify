import SwiftUI
import SimplifyKit

/// The iPad's memo section in the day panel, as the Mac's (Apps/macOS/DayPanelMemo.swift): the
/// period's memos under the Mac's tabs one at a time (하나씩), or all of them one under another with
/// their names as headers (모아 보기). The letters are the phone's `MemoBox`. Unlike the Mac's,
/// nothing scrolls inside: a touch drags only the scroll it starts in, so the memos stand as tall
/// as their letters (at least to the panel's foot) and the panel scrolls as one.
extension DayPanel {
    @ViewBuilder
    func memoSection(_ section: Section, period: Period) -> some View {
        let tabs = memos.tabs(for: period)
        if let id = memos.confirmingDelete, let tab = tabs.first(where: { $0.id == id }) {
            MemoDeleteQuestion(draft: memos, id: id, name: tab.name)
        }
        if model.memoLayout == .one {
            MemoTabsRow(draft: memos, tabs: tabs)
            box(period, minHeight: memoHeight)
                .onGeometryChange(for: CGFloat.self) { $0.frame(in: .named(Self.content)).minY } action: { memoTop = $0 }
        } else {
            allMemos(period: period, tabs: tabs)
                .coordinateSpace(.named(Self.memos))
                .frame(minHeight: memoHeight, alignment: .top)
                .onGeometryChange(for: CGFloat.self) { $0.frame(in: .named(Self.content)).minY } action: { memoTop = $0 }
        }
    }

    /// 모아 보기: every memo of the period one under another, each as tall as its letters; a tap on
    /// one moves the writing to it.
    private func allMemos(period: Period, tabs: [PhoneMemos.Tab]) -> some View {
        let ids = tabs.compactMap(\.id)
        return VStack(alignment: .leading, spacing: Metrics.spaceXl) {
            ForEach(Array(tabs.enumerated()), id: \.element.id) { index, tab in
                VStack(alignment: .leading, spacing: Metrics.spaceXs) {
                    MemoTabLabel(draft: memos, tab: tab, isOn: tab.id == memos.noteID, font: .display(17), nsFont: Self.headerFont, isHeader: true,
                                 place: MemoTabLabel.Place(index: index, ids: ids, reorder: headerReorder))
                    if tab.id == memos.noteID {
                        box(period)
                    } else {
                        MemoReader(text: memos.shownText(note: tab.id) ?? AttributedString(), placeholder: "", scrolls: false, inset: 0) {
                            memos.select(tab.id)
                            memoWriting = true
                        } toggleChip: { _ in } step: { _ in } status: { memos.status($0) } open: { _ in }
                    }
                }
                // A header is dragged up or down by its whole memo's place.
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.memos)) } action: { frame in
                    if let id = tab.id { headerReorder.frames[id] = frame }
                }
            }
        }
        .overlay(alignment: .topLeading) {
            MemoReorderMarks(reorder: headerReorder, name: tabs.first { $0.id == headerReorder.dragging }?.name,
                             font: .display(17), isHeader: true)
        }
        .padding(.bottom, Metrics.spaceXs)
    }

    private func box(_ period: Period, minHeight: CGFloat = 0) -> some View {
        MemoBox(memos: memos, period: period, requestedNote: $requestedNote, isShown: true, writing: $memoWriting,
                finding: $memoFinding, step: { _ in }, showsTabs: false, fitsText: true, minHeight: minHeight,
                pinsBar: true, inset: 0) { _ in }
    }

    private static var headerFont: UIFont { UIFont(name: "GowunBatang-Bold", size: 17) ?? .boldSystemFont(ofSize: 17) }
}

/// A field for a memo's name inside its tab, as the Mac's: no box, the caret at the end of the
/// name. Return keeps the name and goes on to the memo, Esc puts it back; losing focus keeps it.
struct InlineNameField: View {
    @Binding var text: String
    let font: UIFont
    let commit: (_ toBody: Bool) -> Void
    let cancel: () -> Void
    @FocusState private var focused: Bool

    var body: some View {
        TextField("", text: $text)
            .textFieldStyle(.plain)
            .font(Font(font))
            .foregroundStyle(.ink)
            .focused($focused)
            .onSubmit { commit(true) }
            .onKeyPress(.escape) {
                cancel()
                return .handled
            }
            .onChange(of: focused) { _, now in if !now { commit(false) } }
            .onAppear { focused = true }
    }
}
