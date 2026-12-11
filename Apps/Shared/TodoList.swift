#if os(macOS)
import AppKit
#endif
import SwiftUI
import SimplifyKit

/// A period's ToDos in the panel: tick with the box, double-click or Return to rename, ⌫ to
/// delete (or, for a linked row, to leave this period), drag to reorder, right-click for the
/// colour label and 넘기기. The last row takes a new ToDo on Return.
///
/// A click picks a row and the keys act on it through `TodoKeyHost`: SwiftUI focus on a plain
/// row does not take the keyboard from the calendar beside it. On the iPad the menu is a long
/// press, and a hardware keyboard's keys reach the picked row through SwiftUI focus.
///
/// The rows stand at most three rows tall (`cap`: the first three rows as laid out, a row with a
/// line under its title taller) and scroll inside that, so a long list does not push the memo
/// down; the add row stays under them. On the iPad they all stand, and the panel scrolls: a
/// touch drags only the scroll it starts in.
struct TodoList: View {
    let period: Period
    let model: AppModel
    let memos: PanelMemos
    #if !os(macOS)
    /// The panel's scroll, which brings a row into view in place of the rows' own.
    let panelScroll: Binding<ScrollPosition>
    #endif
    @State private var newTitle = ""
    @State private var editing: UUID?
    @State private var editTitle = ""
    @State private var dropTarget: UUID?
    /// The row whose right-click menu is open: grey while it is.
    @State private var menuRow: UUID?
    @FocusState private var focus: Field?
    #if !os(macOS)
    @FocusState private var keysFocused: Bool
    #endif
    @Environment(\.isRenderingSnapshot) private var isRenderingSnapshot
    /// The rows' own scroll, how tall all the rows are, and which ends have rows hidden past them.
    @State private var rowsScroll = ScrollPosition()
    @State private var rowsHeight: CGFloat = 0
    /// The bottom of the third row, so the cap shows three whole rows however tall they are.
    @State private var thirdRowBottom: CGFloat = 0
    @State private var hidden = HiddenEnds()
    /// Where the rows are scrolled and each row's place: read to scroll to a row, never drawn.
    @State private var places = RowPlaces()
    /// A row just added from the add row, scrolled to once it is laid out.
    @State private var pendingReveal: UUID?

    private enum Field: Hashable { case edit, add }
    /// The add row's drop slot.
    private static let endSlot = UUID()
    private nonisolated static let rowsSpace = "todoRows"

    /// A plain row (no line under its title): its 16 pt box `spaceXxs` down, taller than the item
    /// letters beside it, and `spaceXs` above and under.
    static let rowHeight = 16 + Metrics.spaceXxs + 2 * Metrics.spaceXs
    /// Three plain rows: the least the cap is, and the snapshot's cap (it lays out no rows to measure).
    static let listCap = 3 * rowHeight

    private var todos: TodoBook { memos.todos }
    /// The rows show their first three whole at most; more scroll inside.
    private var cap: CGFloat { max(Self.listCap, thirdRowBottom) }
    /// More rows than the list shows at once; never on the iPad.
    private var scrolls: Bool {
        #if os(macOS)
        rowsHeight > cap + 0.5
        #else
        false
        #endif
    }

    var body: some View {
        let rows = todos.entries(for: period)
        VStack(alignment: .leading, spacing: 0) {
            rowsArea(rows)
            if isRenderingSnapshot {
                addRow
            } else {
                addRow
                    .overlay(alignment: .top) { if dropTarget == Self.endSlot { DropLine() } }
                    .dropDestination(for: String.self) { items, _ in
                        drop(items, at: rows.count, rows: rows)
                    } isTargeted: { dropTarget = $0 ? Self.endSlot : (dropTarget == Self.endSlot ? nil : dropTarget) }
            }
        }
        #if os(macOS)
        .background {
            if !isRenderingSnapshot {
                TodoKeyHost(book: todos) { key in handleKey(key, rows: rows) }
            }
        }
        #else
        // A hardware keyboard on the iPad: the picked row takes the keys, as the Mac's `TodoKeyHost` gives them.
        .focusable(todos.selectedRow != nil && editing == nil)
        .focused($keysFocused)
        .focusEffectDisabled()
        .onChange(of: todos.selectedRow) { _, id in keysFocused = id != nil }
        // A field taking the keyboard lets the row go, as a click into it does on the Mac.
        .onChange(of: focus) { _, field in if field != nil { todos.selectedRow = nil } }
        .onKeyPress(keys: [.delete, .deleteForward, .return, .space, .escape]) { press in
            // Typing in the add or rename field is the field's.
            guard focus == nil else { return .ignored }
            let key: TodoListKey = switch press.key {
            case .delete, .deleteForward: .delete
            case .return: .rename
            case .space: .tick
            default: .release
            }
            return handleKey(key, rows: rows) ? .handled : .ignored
        }
        #endif
        .onChange(of: period) {
            editing = nil
            todos.selectedRow = nil
            pendingReveal = nil
            places.offset = 0
            rowsScroll.scrollTo(edge: .top)
        }
        // Rows short enough to stand unscrolled leave no offset behind for the next scroll view.
        .onChange(of: scrolls) { _, now in if !now { places.offset = 0 } }
        // A row picked (a click, a rename finished) or being renamed is scrolled into view.
        .onChange(of: todos.selectedRow) { _, id in if let id { reveal(id) } }
        .onChange(of: editing) { _, id in if let id { reveal(id) } }
        .onChange(of: rowsHeight) { revealPending() }
    }

    /// The rows: as tall as they are up to `cap`, scrolled inside past it, with a `shade` line
    /// at an end that has rows hidden past it. The snapshot draws the top `listCap` cut off.
    @ViewBuilder
    private func rowsArea(_ rows: [TodoEntry]) -> some View {
        if isRenderingSnapshot {
            rowStack(rows)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxHeight: Self.listCap, alignment: .top)
                .clipped()
        } else if scrolls {
            ScrollArea(position: $rowsScroll) {
                // Room at the sides for the rows' fill, which reaches past their edges.
                rowStack(rows).padding(.horizontal, Metrics.spaceXs)
            }
            .frame(height: cap)
            .onScrollGeometryChange(for: CGFloat.self) { $0.contentOffset.y } action: { _, offset in places.offset = offset }
            .onScrollGeometryChange(for: HiddenEnds.self) { geometry in
                HiddenEnds(above: geometry.contentOffset.y > 0.5,
                           below: geometry.contentOffset.y + geometry.containerSize.height < geometry.contentSize.height - 0.5)
            } action: { _, ends in hidden = ends }
            .padding(.horizontal, -Metrics.spaceXs)
            .overlay(alignment: .top) { if hidden.above { EndLine() } }
            .overlay(alignment: .bottom) { if hidden.below { EndLine() } }
            .barFrame("할 일 목록")
        } else {
            rowStack(rows).barFrame("할 일 목록")
        }
    }

    private func rowStack(_ rows: [TodoEntry]) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(rows.enumerated()), id: \.element.id) { index, entry in
                // ImageRenderer cannot draw drag sources, drop targets or menus.
                if isRenderingSnapshot {
                    rowContent(entry)
                } else {
                    row(entry)
                    .overlay(alignment: .top) { if dropTarget == entry.id { DropLine() } }
                    .draggable(entry.id.uuidString)
                    .dropDestination(for: String.self) { items, _ in
                        drop(items, at: index, rows: rows)
                    } isTargeted: { dropTarget = $0 ? entry.id : (dropTarget == entry.id ? nil : dropTarget) }
                    .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.rowsSpace)) } action: { frame in
                        places.frames[entry.id] = frame
                        if index == 2 { thirdRowBottom = frame.maxY }
                        if pendingReveal == entry.id { revealPending() }
                    }
                }
            }
        }
        .coordinateSpace(.named(Self.rowsSpace))
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { rowsHeight = $0 }
    }

    /// Scrolls the rows just enough that `id`'s row shows whole; a row in view stays put.
    private func reveal(_ id: UUID) {
        #if !os(macOS)
        panelScroll.wrappedValue.scrollTo(id: id)
        #endif
        guard scrolls, let frame = places.frames[id] else { return }
        if frame.minY < places.offset {
            rowsScroll.scrollTo(y: max(0, frame.minY))
        } else if frame.maxY > places.offset + cap {
            rowsScroll.scrollTo(y: min(frame.maxY, rowsHeight) - cap)
        }
    }

    /// The row just added, once it and the rows' height are laid out.
    private func revealPending() {
        guard let id = pendingReveal, let frame = places.frames[id], frame.maxY <= rowsHeight + 0.5 else { return }
        pendingReveal = nil
        reveal(id)
    }

    /// ⌫ deletes the picked row, Return renames it, Space ticks it, Esc lets it go.
    private func handleKey(_ key: TodoListKey, rows: [TodoEntry]) -> Bool {
        guard editing == nil, let id = todos.selectedRow, let entry = rows.first(where: { $0.id == id }) else { return false }
        switch key {
        case .delete: todos.remove(entry)
        case .rename: startEditing(entry)
        case .tick: todos.setDone(entry.todoID, !entry.isDone)
        case .release: todos.selectedRow = nil
        }
        return true
    }

    // MARK: Rows

    private func row(_ entry: TodoEntry) -> some View {
        rowContent(entry)
            .contentShape(Rectangle())
            .onTapGesture(count: 2) { startEditing(entry) }
            .onTapGesture {
                // The add field lets go, so the keys come to the row.
                focus = nil
                todos.selectedRow = entry.id
            }
            .inkContextMenu(isEnabled: !model.isModalOpen && todos.pop == nil,
                            isOpen: Binding(get: { menuRow == entry.id }, set: { if $0 { menuRow = entry.id } else if menuRow == entry.id { menuRow = nil } })) { menu(entry) }
            .accessibilityElement(children: .combine)
            .accessibilityAction(named: entry.isLink ? "이 칸에서 빼기" : "지우기") { todos.remove(entry) }
    }

    private func rowContent(_ entry: TodoEntry) -> some View {
        let isEditing = editing == entry.id
        // Picked from the list: ink; being renamed: grey.
        let isChosen = todos.selectedRow == entry.id && !isEditing
        return HStack(alignment: .top, spacing: Metrics.spaceM) {
            Button { todos.setDone(entry.todoID, !entry.isDone) } label: { EmptyView() }
                .buttonStyle(CheckBoxButtonStyle(isOn: entry.isDone, onInk: isChosen))
                .padding(.top, Metrics.spaceXxs)
                .accessibilityLabel(entry.title)
                .accessibilityValue(entry.isDone ? "완료" : "미완료")
                .accessibilityAddTraits(.isToggle)
            VStack(alignment: .leading, spacing: 0) {
                if isEditing {
                    TextField("할 일", text: $editTitle)
                        .textStyle(.item)
                        .drawnField(.inline, focused: focus == .edit)
                        .focused($focus, equals: .edit)
                        .onSubmit { finishEditing(entry) }
                        #if os(macOS)
                        .onExitCommand { editing = nil; focus = nil }
                        #else
                        .onKeyPress(.escape) { editing = nil; focus = nil; return .handled }
                        #endif
                        .onChange(of: focus) { _, now in if now != .edit, editing == entry.id { finishEditing(entry) } }
                } else {
                    HStack(alignment: .firstTextBaseline, spacing: Metrics.spaceS) {
                        if let label = entry.label {
                            // Its middle on the middle of the first line's letters (half the item
                            // font's capital height over the baseline), not sitting on the baseline.
                            Mark(label.ink, size: 8).alignmentGuide(.firstTextBaseline) {
                                $0[VerticalAlignment.center] + PlatformFont.systemFont(ofSize: 14).capHeight / 2
                            }
                        }
                        let color = isChosen ? Color.onInk : entry.isDone ? Color.inkSoft : Color.ink
                        Text(entry.title)
                            .textStyle(.item)
                            .foregroundStyle(color)
                            .ledgerStrikethrough(entry.isDone, color: color)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                meta(entry, onInk: isChosen)
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, Metrics.spaceXs)
        .selectableRow(chosen: isChosen, active: isEditing || menuRow == entry.id)
    }

    /// Where else the ToDo shows, and the memo it came from.
    @ViewBuilder
    private func meta(_ entry: TodoEntry, onInk: Bool) -> some View {
        let places = entry.elsewhere.compactMap { $0.period(calendar: model.calendar) }
        let source = entry.sourceNoteID.flatMap { id in memos.period(ofNote: id, calendar: model.calendar).map { (id: id, period: $0) } }
        if !places.isEmpty || source != nil {
            HStack(spacing: Metrics.spaceM) {
                if let source {
                    Button { show(source.period, note: source.id) } label: {
                        HStack(spacing: Metrics.spaceXxs) {
                            Image(systemName: "arrow.up.right").font(.system(size: 8, weight: .semibold))
                            Text(memos.label(ofNote: source.id, calendar: model.calendar).map { "\(TodoNames.short(source.period, now: model.today)) · \($0)" }
                                ?? "\(TodoNames.short(source.period, now: model.today)) 메모").underline()
                        }
                    }
                    .buttonStyle(FocusOnlyStyle())
                    .help("메모 열기")
                }
                if !places.isEmpty {
                    HStack(spacing: Metrics.spaceXxs) {
                        Image(systemName: "link").font(.system(size: 9, weight: .medium))
                        Text(places.map { TodoNames.short($0, now: model.today) }.joined(separator: " · ") + "에 연결됨")
                    }
                    .foregroundStyle(onInk ? Color.onInk : Color.inkSoft)
                }
            }
            .textStyle(.meta)
            .foregroundStyle(onInk ? Color.onInk : Color.ink)
            .lineLimit(1)
        }
    }

    /// 고치기 · 색 라벨 › · 넘기기 › · 지우기 (or, for a linked row, 이 칸에서 빼기).
    private func menu(_ entry: TodoEntry) -> [InkMenuEntry] {
        let labels: [InkMenuEntry] = [.item("없음", checked: entry.label == nil) { todos.setLabel(entry.todoID, nil) }]
            + Palette.allCases.map { palette in
                .item(palette.name, swatch: InkMenuSwatch(palette.ink, shape: palette.markShape), checked: entry.label == palette) {
                    todos.setLabel(entry.todoID, palette)
                }
            }
        var targets: [InkMenuEntry] = []
        for group in TodoNames.passTargets(from: period) {
            targets += group.map { target in .item(target.name, detail: TodoNames.menuDetail(target.period)) { todos.pass(entry, to: target.period) } }
            targets.append(.divider)
        }
        targets.append(.item("다른 날짜…") { todos.pop = .pickDay(.pass(entry, from: period)) })
        return [
            .item("고치기") { startEditing(entry) },
            .submenu("색 라벨", labels),
            .submenu("넘기기", targets),
            .divider,
            .item(entry.isLink ? "이 칸에서 빼기" : "지우기", isDanger: true) { todos.remove(entry) },
        ]
    }

    // MARK: Adding and editing

    private var addRow: some View {
        HStack(spacing: Metrics.spaceM) {
            Image(systemName: "plus").font(.system(size: 12, weight: .medium)).foregroundStyle(.inkFaint).frame(width: 16)
            if isRenderingSnapshot {
                Text("할 일 추가").textStyle(.item).foregroundStyle(.inkFaint)
            } else {
                addField
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, Metrics.spaceXs)
        .selectableRow(chosen: false)
        .barFrame("할 일 추가 줄")
    }

    private var addField: some View {
            TextField("할 일 추가", text: $newTitle)
                .textFieldStyle(.plain)
                .textStyle(.item)
                .focused($focus, equals: .add)
                .onSubmit {
                    // The new row comes in last, scrolled into view.
                    pendingReveal = todos.add(newTitle, to: period)?.id
                    newTitle = ""
                    // Stays in the field for the next one.
                    focus = .add
                }
                .accessibilityLabel("할 일 추가")
    }

    private func startEditing(_ entry: TodoEntry) {
        editTitle = entry.title
        editing = entry.id
        focus = .edit
    }

    private func finishEditing(_ entry: TodoEntry) {
        guard editing == entry.id else { return }
        todos.rename(entry.todoID, to: editTitle)
        editing = nil
        if focus == .edit { focus = nil }
        todos.selectedRow = entry.id
    }

    private func drop(_ items: [String], at index: Int, rows: [TodoEntry]) -> Bool {
        dropTarget = nil
        guard let id = items.first.flatMap(UUID.init(uuidString:)), let entry = rows.first(where: { $0.id == id }) else { return false }
        todos.move(entry, to: index, in: period)
        return true
    }

    /// Opens the memo a ToDo was made from: its period, and that memo among the period's.
    private func show(_ period: Period, note: UUID) {
        memos.choose(note, in: period)
        #if os(macOS)
        if memos.draft.period == period { memos.draft.select(note) }
        #endif
        model.select(period.start)
        model.panelScope = period.scope
    }
}

/// What the keys do to the picked row.
enum TodoListKey { case delete, rename, tick, release }

/// Where a dragged row will land.
private struct DropLine: View {
    var body: some View {
        Rectangle().fill(.ink).frame(height: 2).offset(y: -1).allowsHitTesting(false)
    }
}

/// Which ends of the scrolled rows have rows past them.
private struct HiddenEnds: Equatable {
    var above = false
    var below = false
}

/// The rows' scroll offset and each row's frame in the rows' own space. A reference, so the
/// scroll and the rows' layout write it without drawing the list again.
private final class RowPlaces {
    var offset: CGFloat = 0
    var frames: [UUID: CGRect] = [:]
}

/// At an end of the scrolled rows with rows hidden past it: a 1 pt `shade` line, no fade.
private struct EndLine: View {
    var body: some View {
        Rectangle().fill(.shade).frame(height: Metrics.line).allowsHitTesting(false)
    }
}

#if os(macOS)
/// The ToDo list's keys, read from the window's events before anything else gets them, the way
/// the memo box reads ⌘⇧T. Only while a row is picked and no text is being typed.
struct TodoKeyHost: NSViewRepresentable {
    typealias Key = TodoListKey

    let book: TodoBook
    let handle: (Key) -> Bool

    func makeNSView(context: Context) -> HostView {
        let view = HostView()
        view.book = book
        view.handle = handle
        return view
    }

    func updateNSView(_ view: HostView, context: Context) {
        view.book = book
        view.handle = handle
    }

    static func dismantleNSView(_ view: HostView, coordinator: ()) {
        view.stop()
    }

    final class HostView: NSView {
        var book: TodoBook?
        var handle: ((Key) -> Bool)?
        private var monitor: Any?

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            stop()
            guard window != nil else { return }
            monitor = NSEvent.addLocalMonitorForEvents(matching: [.keyDown, .leftMouseDown]) { [weak self] event in
                let handled = MainActor.assumeIsolated { () -> Bool in
                    guard let self, let window = self.window, event.window === window, let book = self.book,
                          book.selectedRow != nil, book.pop == nil else { return false }
                    if event.type == .leftMouseDown {
                        // A click outside the list lets the row go; a click on a row picks it again.
                        if !self.visibleRect.contains(self.convert(event.locationInWindow, from: nil)) { book.selectedRow = nil }
                        return false
                    }
                    // Typing goes to the field or memo that has it.
                    if window.firstResponder is NSText || (window.firstResponder as? NSTextInputClient)?.hasMarkedText() == true { return false }
                    guard event.modifierFlags.intersection([.command, .option, .control, .shift]).isEmpty else { return false }
                    let key: Key? = switch event.keyCode {
                    case 51, 117: .delete   // ⌫, ⌦
                    case 36, 76: .rename    // Return, Enter
                    case 49: .tick          // Space
                    case 53: .release       // Esc
                    default: nil
                    }
                    guard let key else { return false }
                    return self.handle?(key) ?? false
                }
                return handled ? nil : event
            }
        }

        func stop() {
            if let monitor { NSEvent.removeMonitor(monitor) }
            monitor = nil
        }

        override func hitTest(_ point: NSPoint) -> NSView? { nil }
    }
}
#endif
