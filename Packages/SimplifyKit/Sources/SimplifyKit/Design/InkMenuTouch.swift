#if os(iOS)
import SwiftUI

// The iPad's ink menus and boxes: the Mac shows them in panels of its own over the window
// (InkMenuPanel, AnchoredPop); here the system popover carries the same drawn list, picked with a
// finger, and a long press stands in for the right-click.

public extension View {
    /// A dropdown ink menu under this view while `isPresented` is true; it sets it back to false
    /// when it closes. `typeahead` is for keys the Mac's menu takes and is not used here.
    func inkMenu(isPresented: Binding<Bool>, maxItems: Int? = nil, typeahead: ((String) -> Int?)? = nil,
                 entries: @escaping () -> [InkMenuEntry]) -> some View {
        popover(isPresented: isPresented) {
            TouchMenu(entries: entries(), maxItems: maxItems) { isPresented.wrappedValue = false }
                .presentationCompactAdaptation(.popover)
                .presentationBackground(Color.paper)
        }
    }

    /// The same lines in the system's context menu on a long press, while `isEnabled`. `isOpen` is
    /// left alone: the system menu says nothing reliable about when it shows, and its own lift
    /// already marks the row it is about.
    func inkContextMenu(isEnabled: Bool = true, isOpen: Binding<Bool>? = nil, entries: @escaping () -> [InkMenuEntry]) -> some View {
        contextMenu {
            if isEnabled { SystemMenuLines(entries: entries()) }
        }
    }

    /// A box under this view while `isPresented` is true; it closes on a tap outside. The content
    /// brings its own padding.
    func anchoredPop<PopContent: View>(isPresented: Binding<Bool>, @ViewBuilder content: @escaping () -> PopContent) -> some View {
        popover(isPresented: isPresented) {
            content()
                .presentationCompactAdaptation(.popover)
                .presentationBackground(Color.paper)
        }
    }
}

/// The drawn menu (`InkMenuView`) answering a tap on a line; a submenu takes the box's place.
/// VoiceOver reads its lines as buttons. A line's action runs once the popover has gone, so it
/// may present something of its own.
private struct TouchMenu: View {
    let entries: [InkMenuEntry]
    let maxItems: Int?
    let close: () -> Void
    @State private var shown: [InkMenuEntry]?
    @State private var picked: (@MainActor () -> Void)?

    var body: some View {
        let entries = shown ?? self.entries
        let list = InkMenuView(entries: entries, cursor: nil)
            .contentShape(Rectangle())
            .gesture(SpatialTapGesture().onEnded { tap in
                let y = tap.location.y - InkMenuMetrics.padding
                if let index = InkMenuMetrics.index(at: y, in: entries) { pick(entries[index]) }
            })
            .accessibilityRepresentation {
                VStack {
                    ForEach(entries.indices, id: \.self) { index in
                        switch entries[index] {
                        case .divider: EmptyView()
                        case .section(let title): Text(title).accessibilityAddTraits(.isHeader)
                        case .item(let item):
                            Button(item.title) { pick(entries[index]) }
                                .disabled(!item.isEnabled)
                                .accessibilityValue(item.checked == true ? "선택됨" : (item.detail ?? ""))
                        }
                    }
                }
            }
            .onDisappear {
                let action = picked
                picked = nil
                action?()
            }
        // A long list scrolls, as tall as the Mac shows it.
        if let maxItems, InkMenuMetrics.contentHeight(entries) > CGFloat(maxItems) * InkMenuMetrics.itemHeight {
            ScrollView { list }
                .frame(height: CGFloat(maxItems) * InkMenuMetrics.itemHeight + InkMenuMetrics.padding * 2)
        } else {
            list
        }
    }

    private func pick(_ entry: InkMenuEntry) {
        guard let item = entry.item, item.isEnabled else { return }
        if let submenu = item.submenu {
            shown = submenu
        } else if let action = item.action {
            picked = action
            close()
        }
    }
}

/// Ink menu lines as the system menu's buttons, sections and submenus.
private struct SystemMenuLines: View {
    let entries: [InkMenuEntry]

    var body: some View {
        ForEach(entries.indices, id: \.self) { index in
            switch entries[index] {
            case .divider: Divider()
            case .section(let title): Text(title)
            case .item(let item):
                if let submenu = item.submenu {
                    Menu(item.title) { SystemMenuLines(entries: submenu) }.disabled(!item.isEnabled)
                } else {
                    Button(role: item.isDanger ? .destructive : nil) { item.action?() } label: {
                        if item.checked == true { Label(item.title, systemImage: "checkmark") } else { Text(item.title) }
                    }
                    .disabled(!item.isEnabled)
                }
            }
        }
    }
}
#endif
