import AppKit
import SwiftUI
import SimplifyKit

/// The Mac's memo section in the day panel: the period's memos under their tabs or one under
/// another, and the panel scrolling to the caret. The iPad's is Apps/iOS/DayPanelMemo.swift.
extension DayPanel {
    /// The period's memos: under their tabs one at a time, the open one to the panel's foot
    /// (하나씩), or all of them one under another, each as tall as its text (모아 보기).
    @ViewBuilder
    func memoSection(_ section: Section, period: Period) -> some View {
        let draft = memos.draft
        let tabs = memos.tabs(for: period)
        if let id = draft.confirmingDelete, let tab = tabs.first(where: { $0.id == id }) {
            MemoDeleteQuestion(draft: draft, id: id, name: tab.name)
        }
        if model.memoLayout == .one {
            MemoTabsRow(draft: draft, tabs: tabs)
            editor(section, period: period, height: memoHeight)
                .onGeometryChange(for: CGFloat.self) { $0.frame(in: .named(Self.content)).minY } action: { memoTop = $0 }
        } else {
            // To the panel's foot, as 하나씩's memo is, and scrolled inside: the events and ToDos stay put.
            ScrollArea(position: $memosScroll) {
                allMemos(section, period: period, tabs: tabs)
                    .coordinateSpace(.named(Self.memos))
            }
            .frame(height: memoHeight)
            .onGeometryChange(for: CGFloat.self) { $0.frame(in: .named(Self.content)).minY } action: { memoTop = $0 }
            .onScrollGeometryChange(for: CGFloat.self) { $0.contentOffset.y } action: { _, offset in memosScrolledTo = offset }
        }
    }

    /// 모아 보기: every memo of the period one under another, each as tall as its text.
    private func allMemos(_ section: Section, period: Period, tabs: [MemoBook.Tab]) -> some View {
        let draft = memos.draft
        let ids = tabs.compactMap(\.id)
        return VStack(alignment: .leading, spacing: Metrics.spaceXl) {
            ForEach(Array(tabs.enumerated()), id: \.element.id) { index, tab in
                VStack(alignment: .leading, spacing: Metrics.spaceXs) {
                    MemoTabLabel(draft: draft, tab: tab, isOn: tab.id == draft.noteID, font: .display(17), nsFont: Self.headerFont, isHeader: true,
                                 place: MemoTabLabel.Place(index: index, ids: ids, reorder: headerReorder))
                    if tab.id == draft.noteID {
                        // A line to spare under the last, so a new line does not scroll inside the memo first.
                        editor(section, period: period, height: max(draft.contentHeight, MemoStyle.lineHeight) + MemoStyle.lineHeight)
                            .onGeometryChange(for: CGFloat.self) { $0.frame(in: .named(Self.memos)).minY } action: { editorTop = $0 }
                    } else {
                        // Not while the open memo's bars may hang over this one.
                        MemoReadOnly(text: memos.shownText(note: tab.id) ?? AttributedString(), label: tab.name,
                                     canPick: { memos.todos.pop == nil && !model.isModalOpen && !draft.showsParagraphBar && !draft.hasSelectedText }) {
                            // The editor leaves its memo for this one's place.
                            guard tab.id != draft.noteID else { return }
                            draft.resignEditor?()
                            draft.focusOnAppear = true
                            draft.select(tab.id)
                            // Not opened (no period): no editor is coming to take the focus.
                            if draft.noteID != tab.id { draft.focusOnAppear = false }
                        }
                    }
                }
                // A header is dragged up or down by its whole memo's place; the letters stay open.
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.memos)) } action: { frame in
                    if let id = tab.id { headerReorder.frames[id] = frame }
                }
            }
        }
        .overlay(alignment: .topLeading) {
            MemoReorderMarks(reorder: headerReorder, name: tabs.first { $0.id == headerReorder.dragging }?.name,
                             font: .display(17), isHeader: true)
        }
        // Under the last memo, room for the caret line's spare line when scrolled to the end.
        .padding(.bottom, Metrics.spaceXs)
    }

    private static var headerFont: NSFont { NSFont(name: "GowunBatang-Bold", size: 17) ?? .boldSystemFont(ofSize: 17) }

    private func editor(_ section: Section, period: Period, height: CGFloat) -> some View {
        MemoEditor(draft: memos.draft, period: period, chosenDay: model.selectedDay, height: height,
                   title: section.title, placeholder: section.empty, onCaretLine: reveal)
    }

    /// Scrolls just enough that the memo's caret line, `line` in the memo's own place, shows with
    /// a line to spare above or under it; a line already in view stays put. In 모아 보기 the memos'
    /// own scroll moves first, then the panel, if the memos are partly under its foot.
    private func reveal(_ line: CGRect) {
        guard model.memoLayout == .all else { return revealInPanel(line) }
        let room = MemoStyle.lineHeight
        let top = editorTop + line.minY, bottom = editorTop + line.maxY
        var offset = memosScrolledTo
        if top - room < offset {
            offset = max(0, top - room)
        } else if bottom + room > offset + memoHeight {
            offset = bottom + room - memoHeight
        }
        if offset != memosScrolledTo { memosScroll.scrollTo(y: offset) }
        revealInPanel(line.offsetBy(dx: 0, dy: editorTop - offset))
    }

    /// The panel's own scroll: `line` is in the memo area's place (하나씩's memo, 모아 보기's memos).
    private func revealInPanel(_ line: CGRect) {
        let room = MemoStyle.lineHeight
        let top = memoTop + line.minY, bottom = memoTop + line.maxY
        if top - room < scrolledTo {
            scroll.scrollTo(y: max(0, top - room))
        } else if bottom + room > scrolledTo + viewport {
            scroll.scrollTo(y: bottom + room - viewport)
        }
    }
}
