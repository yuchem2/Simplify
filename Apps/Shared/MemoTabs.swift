import SwiftUI
import SimplifyKit

// A period's several memos in the panel: the tabs under the "메모" rule (하나씩), or the memos one
// under another (모아 보기), with names changed in place and 메모 지우기 asked in the panel. The Mac
// and the iPad draw the same; `PanelDraft` is the Mac's `MemoDraft` or the iPad's `PhoneMemos`.

/// The tabs of the period's memos in their order, then `+ 새 메모`. The open memo's name is ink
/// with a line under it; double-click or 이름 바꾸기 changes a name in place, and a tab dragged a
/// few points goes to another place (never after `+ 새 메모`).
struct MemoTabsRow: View {
    @Bindable var draft: PanelDraft
    let tabs: [PanelMemos.Tab]
    @State private var reorder = MemoReorder(axis: .horizontal, gap: Metrics.spaceL)

    var body: some View {
        FlowRow(spacing: Metrics.spaceL, lineSpacing: Metrics.spaceXs) {
            ForEach(Array(tabs.enumerated()), id: \.element.id) { index, tab in
                MemoTabLabel(draft: draft, tab: tab, isOn: tab.id == draft.noteID, font: TextStyle.item.font,
                             nsFont: .systemFont(ofSize: TextStyle.item.size),
                             place: MemoTabLabel.Place(index: index, ids: tabs.compactMap(\.id), reorder: reorder))
            }
            Button("+ 새 메모") { draft.newMemo() }
                .buttonStyle(.plain)
                .textStyle(.item)
                .foregroundStyle(.inkFaint)
                .padding(.bottom, Metrics.spaceXs + Metrics.lineSpine)
                .help("이 기간에 새 메모를 만들어요")
                .disabled(draft.isUnreadable && draft.noteID == nil)
        }
        .coordinateSpace(.named(MemoReorder.tabsSpace))
        .overlay(alignment: .topLeading) {
            MemoReorderMarks(reorder: reorder, name: tabs.first { $0.id == reorder.dragging }?.name, font: TextStyle.item.font, isHeader: false)
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("메모 목록")
    }
}

/// A memo's tab (하나씩) or header (모아 보기) being dragged to another place among its period's
/// memos: where each one is, where the pointer is, and the gap it would go into.
@MainActor
@Observable
final class MemoReorder {
    enum Axis { case horizontal, vertical }

    nonisolated static let tabsSpace = "memoTabs"
    /// 모아 보기's memos, the panel's space for them.
    nonisolated static let memosSpace = "panelMemos"

    let axis: Axis
    /// The room between two tabs or two memos, where the line stands.
    let gap: CGFloat
    /// The memo being dragged.
    private(set) var dragging: UUID?
    /// The pointer, in the tabs' or memos' own space.
    private(set) var location: CGPoint = .zero
    /// From the pointer to the dragged name's top-left corner, as it was picked up.
    private(set) var grab: CGSize = .zero
    /// The gap it would be put into: its index among the memos (counted before the move) and the
    /// line drawn there. Nil over its own place, where letting go moves nothing.
    private(set) var slot: (index: Int, line: CGRect)?
    /// Each memo's tab or whole memo (header and letters), in the same space; not observed, since
    /// every layout pass writes them.
    @ObservationIgnored var frames: [UUID: CGRect] = [:]

    init(axis: Axis, gap: CGFloat) {
        self.axis = axis
        self.gap = gap
    }

    func drag(_ id: UUID, start: CGPoint, at point: CGPoint, ids: [UUID]) {
        if dragging != id {
            dragging = id
            let frame = frames[id] ?? CGRect(origin: start, size: .zero)
            grab = CGSize(width: frame.minX - start.x, height: frame.minY - start.y)
        }
        location = point
        let found = Self.slot(for: point, dragging: id, ids: ids, frames: frames, axis: axis, gap: gap)
        if found?.index != slot?.index || found?.line != slot?.line { slot = found }
    }

    /// Lets go: the index to move to, if any.
    func drop() -> Int? {
        defer { cancel() }
        return slot?.index
    }

    func cancel() {
        dragging = nil
        slot = nil
    }

    /// The gap nearest `point`: in 하나씩, among the tabs of the line the pointer is on (tabs wrap
    /// onto several lines), before the first tab whose middle is past it; in 모아 보기, before the
    /// first memo whose middle is under it. Nil when that is the dragged memo's own place.
    static func slot(for point: CGPoint, dragging: UUID, ids: [UUID], frames: [UUID: CGRect], axis: Axis,
                     gap: CGFloat) -> (index: Int, line: CGRect)? {
        let items = ids.enumerated().compactMap { index, id in frames[id].map { (index: index, frame: $0) } }
        guard let from = ids.firstIndex(of: dragging), !items.isEmpty else { return nil }
        let index: Int
        let line: CGRect
        switch axis {
        case .horizontal:
            // Tabs of one line share a bottom edge (FlowRow lines them up by it).
            var lines: [[(index: Int, frame: CGRect)]] = []
            for item in items {
                if let last = lines.last?.last, abs(last.frame.maxY - item.frame.maxY) < 2 {
                    lines[lines.count - 1].append(item)
                } else {
                    lines.append([item])
                }
            }
            func distance(_ row: [(index: Int, frame: CGRect)]) -> CGFloat {
                let top = row.map(\.frame.minY).min()!, bottom = row.map(\.frame.maxY).max()!
                return point.y < top ? top - point.y : point.y > bottom ? point.y - bottom : 0
            }
            let row = lines.min { distance($0) < distance($1) }!
            let top = row.map(\.frame.minY).min()!, bottom = row.map(\.frame.maxY).max()!
            if let next = row.first(where: { point.x < $0.frame.midX }) {
                index = next.index
                line = CGRect(x: next.frame.minX - gap / 2 - 1, y: top, width: 2, height: bottom - top)
            } else {
                let last = row.last!
                index = last.index + 1
                line = CGRect(x: last.frame.maxX + gap / 2 - 1, y: top, width: 2, height: bottom - top)
            }
        case .vertical:
            let left = items.map(\.frame.minX).min()!, right = items.map(\.frame.maxX).max()!
            if let next = items.first(where: { point.y < $0.frame.midY }) {
                index = next.index
                line = CGRect(x: left, y: next.frame.minY - gap / 2 - 1, width: right - left, height: 2)
            } else {
                let last = items.last!
                index = last.index + 1
                line = CGRect(x: left, y: last.frame.maxY + gap / 2 - 1, width: right - left, height: 2)
            }
        }
        return index == from || index == from + 1 ? nil : (index, line)
    }
}

/// The marks of a drag: an ink line where the memo would go (upright between tabs, across with
/// round ends between memos) and the name lifted under the pointer like a scrap of paper; with
/// reduced motion, the line alone.
struct MemoReorderMarks: View {
    let reorder: MemoReorder
    let name: String?
    let font: Font
    let isHeader: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack(alignment: .topLeading) {
            if let line = reorder.slot?.line {
                Rectangle().fill(.ink)
                    .frame(width: line.width, height: line.height)
                    .overlay(alignment: .leading) {
                        if isHeader {
                            Circle().fill(.paper).overlay(Circle().strokeBorder(.ink, lineWidth: Metrics.lineSpine))
                                .frame(width: 8, height: 8)
                                .offset(x: -4)
                        }
                    }
                    .offset(x: line.minX, y: line.minY)
            }
            if reorder.dragging != nil, let name, !reduceMotion {
                Text(name)
                    .font(font)
                    .fontWeight(isHeader ? nil : .semibold)
                    .foregroundStyle(.ink)
                    .lineLimit(1)
                    .fixedSize()
                    .padding(.horizontal, Metrics.spaceS)
                    .padding(.top, 1)
                    .padding(.bottom, 3)
                    .floatingFrame()
                    .rotationEffect(.degrees(isHeader ? -1.5 : -2))
                    .offset(x: reorder.location.x + reorder.grab.width - Metrics.spaceS,
                            y: reorder.location.y + reorder.grab.height - 1)
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// One memo's name: a tab in 하나씩, a header in 모아 보기. While renamed it is a field with only a
/// caret at the end of the name: no box, no highlight.
struct MemoTabLabel: View {
    @Bindable var draft: PanelDraft
    let tab: PanelMemos.Tab
    let isOn: Bool
    let font: Font
    let nsFont: PlatformFont
    /// 모아 보기's header: the name is its title, and the line under it runs across the memo.
    var isHeader = false
    /// Where it stands among the period's memos, for dragging it and for 앞으로/뒤로 옮기기.
    var place: Place?
    @State private var menuOpen = false

    struct Place {
        var index: Int
        /// The period's memos in order.
        var ids: [UUID]
        let reorder: MemoReorder
    }

    var body: some View {
        let renaming = tab.id != nil && draft.renaming == tab.id
        Group {
            if renaming {
                // The name as the tab shows it holds the place, so the field's letters and the line
                // under them stand where the tab's do, level with the other tabs.
                Text(draft.renameText.isEmpty ? " " : draft.renameText)
                    .font(font)
                    .fontWeight(isHeader ? nil : .semibold)
                    .lineLimit(1)
                    .hidden()
                    .overlay(alignment: .leading) {
                        InlineNameField(text: $draft.renameText, font: fieldFont) { toBody in
                            draft.commitRename(toBody: toBody)
                        } cancel: {
                            draft.cancelRename()
                        }
                        .fixedSize()
                        .accessibilityLabel("메모 이름")
                    }
            } else {
                Text(tab.name)
                    .font(font)
                    .fontWeight(isOn && !isHeader ? .semibold : nil)
                    .foregroundStyle(isOn || isHeader ? Color.ink : Color.inkSoft)
                    .lineLimit(1)
            }
        }
        // Room under the letters for the line: with less, letters that reach lower (`(1)`, `g`) come
        // nearer to it than the rest, and the line reads as sloping.
        .padding(.bottom, Metrics.spaceXs + (isHeader ? 0 : Metrics.lineSpine))
        .frame(maxWidth: isHeader ? .infinity : nil, alignment: .leading)
        .overlay(alignment: .bottom) {
            if isHeader {
                Rectangle().fill(isOn ? Color.ink : Color.shade).frame(height: isOn ? Metrics.lineSpine : Metrics.line)
            } else if isOn || renaming || menuOpen {
                Rectangle().fill(isOn || renaming ? Color.ink : Color.shade).frame(height: Metrics.lineSpine)
            }
        }
        .opacity(isLifted ? 0.35 : 1)
        .contentShape(Rectangle())
        .onTapGesture { if !renaming { draft.select(tab.id) } }
        // Not exclusive: the first click opens the memo at once, the second starts the rename.
        .simultaneousGesture(TapGesture(count: 2).onEnded { if !renaming { draft.startRenaming(tab.id) } })
        // A few points of movement first, so a click still opens and a double-click still renames.
        .gesture(dragGesture, isEnabled: canMove)
        // Switched off mid-drag (a pop, a rename): the drag ends without a drop.
        .onChange(of: canMove) { if !canMove, isLifted { place?.reorder.cancel() } }
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(MemoReorder.tabsSpace)) } action: { frame in
            // A header's place is its whole memo's, which 모아 보기 reports.
            if !isHeader, let id = tab.id { place?.reorder.frames[id] = frame }
        }
        .inkContextMenu(isEnabled: draft.book.todos.pop == nil && !renaming, isOpen: $menuOpen) { menu }
        .barFrame((isHeader ? "메모 머리글 " : "메모 탭 ") + tab.name)
        .accessibilityElement(children: renaming ? .contain : .ignore)
        .accessibilityLabel(tab.name)
        .accessibilityAddTraits(isOn ? [.isButton, .isSelected] : .isButton)
        .accessibilityAction { draft.select(tab.id) }
        .accessibilityAction(named: "이름 바꾸기") { draft.startRenaming(tab.id) }
        .accessibilityActions {
            if canMove, let place {
                if place.index > 0 { Button("앞으로 옮기기") { move(by: -1) } }
                if place.index < place.ids.count - 1 { Button("뒤로 옮기기") { move(by: 1) } }
            }
        }
    }

    private var isLifted: Bool { tab.id != nil && place?.reorder.dragging == tab.id }

    /// Not while a name is being changed, with one memo, or for a memo that cannot be read.
    private var canMove: Bool {
        guard let place, place.ids.count > 1, draft.renaming == nil, draft.book.todos.pop == nil else { return false }
        return draft.book.canMove(tab.id)
    }

    private var dragGesture: some Gesture {
        let space = isHeader ? MemoReorder.memosSpace : MemoReorder.tabsSpace
        return DragGesture(minimumDistance: 4, coordinateSpace: .named(space))
            .onChanged { value in
                guard let id = tab.id, let place else { return }
                place.reorder.drag(id, start: value.startLocation, at: value.location, ids: place.ids)
            }
            .onEnded { _ in
                guard let id = tab.id, let place, let index = place.reorder.drop() else {
                    place?.reorder.cancel()
                    return
                }
                draft.book.move(id, to: index)
            }
    }

    /// 앞으로 옮기기 (-1) and 뒤로 옮기기 (1): one place over.
    private func move(by step: Int) {
        guard let id = tab.id else { return }
        draft.book.move(id, by: step)
    }

    /// The tab's own face: semibold, as the open tab is drawn.
    private var fieldFont: PlatformFont {
        isHeader ? nsFont : PlatformFont.systemFont(ofSize: nsFont.pointSize, weight: .semibold)
    }

    private var menu: [InkMenuEntry] {
        var entries: [InkMenuEntry] = [.item("이름 바꾸기") { draft.startRenaming(tab.id) }]
        if let place, place.ids.count > 1 {
            entries += [.item("앞으로 옮기기", isEnabled: canMove && place.index > 0) { move(by: -1) },
                        .item("뒤로 옮기기", isEnabled: canMove && place.index < place.ids.count - 1) { move(by: 1) }]
        }
        if let id = tab.id {
            entries += [.divider, .item("메모 지우기", isDanger: true) { draft.askToDelete(id) }]
        }
        return entries
    }
}

/// 메모 지우기 on a memo with words: asked once more, in the panel under the tabs.
struct MemoDeleteQuestion: View {
    let draft: PanelDraft
    let id: UUID
    let name: String

    var body: some View {
        HStack(spacing: Metrics.spaceM) {
            Text("‘\(name)’ 메모를 지우면 쓴 글도 함께 지워져요.")
                .textStyle(.item)
                .foregroundStyle(.ink)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: Metrics.spaceS)
            Button("취소") { draft.confirmingDelete = nil }
                .buttonStyle(DrawnButtonStyle())
                .keyboardShortcut(.cancelAction)
            Button("지우기") { draft.delete(id) }
                .buttonStyle(DrawnButtonStyle(.danger))
        }
        .padding(.vertical, Metrics.spaceXs)
        .accessibilityElement(children: .contain)
    }
}

/// `하나씩 | 모아 보기` on the "메모" rule.
struct MemoLayoutSwitch: View {
    @Binding var layout: AppModel.MemoLayout
    let draft: PanelDraft

    var body: some View {
        HStack(spacing: 0) {
            segment(.one, "하나씩")
            Rectangle().fill(.ink).frame(width: Metrics.line)
            segment(.all, "모아 보기")
        }
        .fixedSize()
        .overlay(Rectangle().strokeBorder(.ink, lineWidth: Metrics.line))
        .accessibilityElement(children: .contain)
        .accessibilityLabel("메모 보기")
    }

    private func segment(_ value: AppModel.MemoLayout, _ label: String) -> some View {
        let isOn = layout == value
        return Button {
            guard layout != value else { return }
            // The editor moves to another place in the panel.
            draft.resignEditor?()
            layout = value
        } label: {
            Text(label)
                .textStyle(.meta)
                .foregroundStyle(isOn ? Color.onInk : Color.ink)
                .padding(.horizontal, Metrics.spaceS)
                .frame(height: 18)
        }
        .buttonStyle(FormatButtonStyle(isOn: isOn))
        .focusable(false)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}

/// 모아 보기's `+`: a new memo, named in its header.
struct MemoAddButton: View {
    let draft: PanelDraft

    var body: some View {
        Button { draft.newMemo() } label: {
            Text("+")
                .textStyle(.meta)
                .foregroundStyle(.ink)
                .frame(width: 20, height: 18)
                .overlay(Rectangle().strokeBorder(.ink, lineWidth: Metrics.line))
        }
        .buttonStyle(FormatButtonStyle(isOn: false))
        .focusable(false)
        .help("새 메모")
        .accessibilityLabel("새 메모")
    }
}

/// Lays its views out left to right, starting a new line when the next one does not fit.
struct FlowRow: Layout {
    var spacing: CGFloat
    var lineSpacing: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        let rows = arrange(subviews, width: width)
        let height = rows.map(\.height).reduce(0, +) + lineSpacing * CGFloat(max(0, rows.count - 1))
        let used = rows.map(\.width).max() ?? 0
        return CGSize(width: proposal.width ?? used, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for row in arrange(subviews, width: bounds.width) {
            var x = bounds.minX
            for index in row.items {
                let size = subviews[index].sizeThatFits(.unspecified)
                subviews[index].place(at: CGPoint(x: x, y: y + row.height - size.height), proposal: ProposedViewSize(size))
                x += size.width + spacing
            }
            y += row.height + lineSpacing
        }
    }

    private struct Row {
        var items: [Int] = []
        var width: CGFloat = 0
        var height: CGFloat = 0
    }

    private func arrange(_ subviews: Subviews, width: CGFloat) -> [Row] {
        var rows: [Row] = [Row()]
        for index in subviews.indices {
            let size = subviews[index].sizeThatFits(.unspecified)
            let added = rows[rows.count - 1].items.isEmpty ? size.width : rows[rows.count - 1].width + spacing + size.width
            if added > width, !rows[rows.count - 1].items.isEmpty {
                rows.append(Row(items: [index], width: size.width, height: size.height))
            } else {
                rows[rows.count - 1].items.append(index)
                rows[rows.count - 1].width = added
                rows[rows.count - 1].height = max(rows[rows.count - 1].height, size.height)
            }
        }
        return rows
    }
}
