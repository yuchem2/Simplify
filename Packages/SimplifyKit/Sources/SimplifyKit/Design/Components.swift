import SwiftUI
#if os(macOS)
import AppKit
#endif

// The ink ledger: one sheet of paper, hairline edges, a single heavy spine, and nothing that casts a
// shadow except what floats above the paper. Every control answers the pointer (hover) and the
// keyboard (a paper gap, then an ink ring).

/// `isFocused` in a button style also answers for a focused container around the button (a page or
/// grid that takes the keys). A button only takes focus itself with full keyboard access on, so only
/// then is the ring its own.
@MainActor func ownsFocus(_ isFocused: Bool) -> Bool {
    #if os(macOS)
    isFocused && NSApplication.shared.isFullKeyboardAccessEnabled
    #else
    isFocused
    #endif
}

public extension View {
    /// The font of a step on the type scale.
    func textStyle(_ style: TextStyle) -> some View {
        font(style.font)
    }

    /// The main paper: no outline of its own, just a hairline where it meets the wall.
    func paperSheet() -> some View {
        background(.paper)
            .overlay(Rectangle().strokeBorder(.shade, lineWidth: Metrics.line))
    }

    /// What floats above the paper (popovers, menus, the settings modal): paper, an ink hairline and
    /// a flat offset shadow. Over a dimmed window pass a darker `shadow`, since the usual one is lighter than the dim.
    func floatingFrame(shadow: Color = Tokens.shadowFloat) -> some View {
        background(.paper)
            .overlay(Rectangle().strokeBorder(.ink, lineWidth: Metrics.line))
            .background(Rectangle().fill(shadow).offset(x: Metrics.shadowOffset, y: Metrics.shadowOffset))
    }

    /// The keyboard focus mark: a paper gap, then an ink ring, outside the view's bounds. Rounded
    /// like the control under `controlCornerRadius`.
    func focusRing(_ isShown: Bool) -> some View {
        modifier(FocusRing(isShown: isShown))
    }

    /// A list row that answers the pointer and shows how it is picked: ink when chosen from many,
    /// grey while it is being edited or its menu is open, a quiet step off the paper under the pointer.
    /// Text on a chosen row should be `onInk`; read `isChosen` where the row draws it.
    func selectableRow(chosen: Bool, active: Bool = false, inset: CGFloat = Metrics.spaceXs) -> some View {
        modifier(SelectableRow(chosen: chosen, active: active, inset: inset))
    }
}

private struct FocusRing: ViewModifier {
    var isShown: Bool
    @Environment(\.controlCornerRadius) private var radius

    func body(content: Content) -> some View {
        content.overlay {
            if isShown && radius > 0 {
                // Round, the gap and the ring each one step out from the control's corners
                // (insetting outward grows the radius by the same step).
                RoundedRectangle(cornerRadius: radius + Metrics.focusGap)
                    .strokeBorder(.paper, lineWidth: Metrics.focusGap)
                    .overlay(RoundedRectangle(cornerRadius: radius + Metrics.focusGap).inset(by: -Metrics.focusRing)
                        .strokeBorder(Tokens.focusRing, lineWidth: Metrics.focusRing))
                    .padding(-Metrics.focusGap)
                    .allowsHitTesting(false)
            } else if isShown {
                Rectangle()
                    .strokeBorder(.paper, lineWidth: Metrics.focusGap)
                    .overlay(Rectangle().inset(by: -Metrics.focusRing).strokeBorder(Tokens.focusRing, lineWidth: Metrics.focusRing))
                    .padding(-Metrics.focusGap)
                    .allowsHitTesting(false)
            }
        }
    }
}

public extension EnvironmentValues {
    /// The corner radius of drawn controls (buttons, segments, their hover fills and focus rings).
    /// 0, square, everywhere but the title bar, whose controls are 6 pt round (DESIGN.md).
    @Entry var controlCornerRadius: CGFloat = 0
}

private struct SelectableRow: ViewModifier {
    var chosen: Bool
    var active: Bool
    var inset: CGFloat
    @State private var hovering = false

    func body(content: Content) -> some View {
        content
            .padding(.horizontal, inset)
            .background(fill)
            .padding(.horizontal, -inset)
            .contentShape(Rectangle())
            .onHover { hovering = $0 }
            .animation(.easeOut(duration: Metrics.motionQuick), value: hovering)
    }

    private var fill: Color {
        if chosen { return Tokens.selection }
        if active { return .rowActive }
        return hovering ? .hover : .clear
    }
}

/// Square segments joined by ink lines; the chosen one is filled with ink.
public struct SegmentedTabs<Value: Hashable>: View {
    let options: [(value: Value, label: String)]
    @Binding var selection: Value
    var disabled: Set<Value> = []
    /// Segments that get a `MemoMark` after their label.
    var marked: Set<Value> = []
    var fills = false

    public init(_ options: [(value: Value, label: String)], selection: Binding<Value>, disabled: Set<Value> = [], marked: Set<Value> = [], fillsWidth: Bool = false) {
        self.options = options
        _selection = selection
        self.disabled = disabled
        self.marked = marked
        fills = fillsWidth
    }

    public var body: some View {
        HStack(spacing: 0) {
            ForEach(Array(options.enumerated()), id: \.offset) { index, option in
                if index > 0 { Rectangle().fill(.ink).frame(width: Metrics.line) }
                let isOn = option.value == selection
                Button { selection = option.value } label: {
                    HStack(spacing: 5) {
                        Text(option.label)
                        if marked.contains(option.value) { MemoMark(color: isOn ? .onInk : .inkSoft) }
                    }
                }
                .buttonStyle(SegmentStyle(isOn: isOn, fills: fills, first: index == 0, last: index == options.count - 1))
                .disabled(disabled.contains(option.value))
                .accessibilityAddTraits(isOn ? .isSelected : [])
                .accessibilityValue(marked.contains(option.value) ? Text("메모 있음") : Text(verbatim: ""))
            }
        }
        .fixedSize(horizontal: !fills, vertical: true)
        .modifier(SegmentOutline())
    }
}

/// The ink outline around a row of segments, square or rounded by `controlCornerRadius`.
private struct SegmentOutline: ViewModifier {
    var isShown = true
    @Environment(\.controlCornerRadius) private var radius

    func body(content: Content) -> some View {
        content.overlay { if isShown { RoundedRectangle(cornerRadius: radius).strokeBorder(.ink, lineWidth: Metrics.line) } }
    }
}

/// The same square segments with a small picture in each instead of a word; the name is for
/// VoiceOver and `help` for the pointer. The picture draws in the foreground style, so it turns to
/// paper on the chosen (ink) segment.
public struct IconSegments<Value: Hashable, Icon: View>: View {
    public struct Option {
        public var value: Value
        public var label: String
        public var help: String

        public init(_ value: Value, label: String, help: String) {
            self.value = value
            self.label = label
            self.help = help
        }
    }

    let options: [Option]
    @Binding var selection: Value
    /// Drawn without the ink outline and the lines between: only the chosen segment's fill and
    /// the hover step show (the title bar's panel switch).
    var isBare: Bool
    let icon: (Value) -> Icon

    public init(_ options: [Option], selection: Binding<Value>, bare: Bool = false, @ViewBuilder icon: @escaping (Value) -> Icon) {
        self.options = options
        _selection = selection
        isBare = bare
        self.icon = icon
    }

    public var body: some View {
        HStack(spacing: isBare ? Metrics.spaceXxs : 0) {
            ForEach(Array(options.enumerated()), id: \.offset) { index, option in
                if index > 0 && !isBare { Rectangle().fill(.ink).frame(width: Metrics.line) }
                let isOn = option.value == selection
                Button { selection = option.value } label: { icon(option.value) }
                    // Bare segments stand apart, each with its own corners.
                    .buttonStyle(SegmentStyle(isOn: isOn, fills: false, first: isBare || index == 0, last: isBare || index == options.count - 1,
                                              bare: isBare))
                    .help(option.help)
                    .accessibilityLabel(option.label)
                    .accessibilityAddTraits(isOn ? .isSelected : [])
            }
        }
        .fixedSize()
        .modifier(SegmentOutline(isShown: !isBare))
    }
}

private struct SegmentStyle: ButtonStyle {
    var isOn: Bool
    var fills: Bool
    /// The row's ends, which take the outline's rounded corners when it has them.
    var first = false
    var last = false
    /// No outline around it: unchosen segments are clear on whatever is behind, not paper.
    var bare = false

    func makeBody(configuration: Configuration) -> some View {
        SegmentBody(configuration: configuration, isOn: isOn, fills: fills, first: first, last: last, bare: bare)
    }

    private struct SegmentBody: View {
        let configuration: Configuration
        var isOn: Bool
        var fills: Bool
        var first: Bool
        var last: Bool
        var bare: Bool
        @Environment(\.isEnabled) private var isEnabled
        @Environment(\.isFocused) private var isFocused
        @Environment(\.controlCornerRadius) private var radius
        @State private var hovering = false

        private var shape: UnevenRoundedRectangle {
            UnevenRoundedRectangle(topLeadingRadius: first ? radius : 0, bottomLeadingRadius: first ? radius : 0,
                                   bottomTrailingRadius: last ? radius : 0, topTrailingRadius: last ? radius : 0)
        }

        var body: some View {
            configuration.label
                .textStyle(.body)
                .fontWeight(isOn ? .semibold : .regular)
                .foregroundStyle(isOn ? Color.onInk : isEnabled ? Color.ink : Color.inkFaint)
                .padding(.horizontal, Metrics.spaceL)
                .frame(maxWidth: fills ? .infinity : nil)
                .frame(height: 28)
                .background(isOn ? Tokens.selection : (hovering || configuration.isPressed) && isEnabled ? Color.hover : bare ? Color.clear : Color.paper, in: shape)
                .contentShape(shape)
                .onHover { hovering = $0 }
                .focusRing(ownsFocus(isFocused))
                .zIndex(ownsFocus(isFocused) ? 1 : 0)
        }
    }
}

/// Buttons drawn as outlined boxes. `.primary` is filled with ink (one per screen), `.toggled` is a
/// plain button shown switched on, `.text` is an underlined word. `.danger` and `.dangerText` (a red
/// underlined word) do what cannot be undone: delete, drop edits, disconnect. `active`: the menu or
/// box the button opened is showing, so it stays grey (`rowActive`) until it closes.
public struct DrawnButtonStyle: ButtonStyle {
    public enum Kind: Sendable { case plain, primary, toggled, text, dangerText, danger, icon, bare }
    var kind: Kind
    var active: Bool

    public init(_ kind: Kind = .plain, active: Bool = false) {
        self.kind = kind
        self.active = active
    }

    public func makeBody(configuration: Configuration) -> some View {
        DrawnButtonBody(configuration: configuration, kind: kind, active: active)
    }
}

private struct DrawnButtonBody: View {
    let configuration: ButtonStyleConfiguration
    let kind: DrawnButtonStyle.Kind
    let active: Bool
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.isFocused) private var isFocused
    @Environment(\.controlCornerRadius) private var radius
    @State private var hovering = false

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: radius)
        Group {
            switch kind {
            case .text, .dangerText:
                configuration.label
                    .textStyle(.small)
                    .underline()
                    .foregroundStyle(!isEnabled ? Color.inkFaint : kind == .dangerText ? Color.danger : Color.ink)
                    .padding(.horizontal, Metrics.spaceXxs)
                    .background(active ? Color.rowActive : hovering && isEnabled ? Color.hover : Color.clear, in: shape)
                    .opacity(configuration.isPressed ? 0.6 : 1)
                    // A taller target around the small word without changing the layout.
                    .contentShape(Rectangle().inset(by: -4))
            case .bare:
                // Words or a glyph with no outline or fill of their own, hover and pressed fills only,
                // as the title bar's panel switch: the title bar's 캘린더 연결.
                configuration.label
                    .textStyle(.body)
                    .foregroundStyle(isEnabled ? Color.ink : Color.inkFaint)
                    .padding(.horizontal, Metrics.spaceM)
                    .frame(minWidth: 28, minHeight: 28)
                    .background(configuration.isPressed ? Color.rowActive : hovering && isEnabled ? Color.hover : Color.clear, in: shape)
                    .contentShape(shape)
            case .icon:
                // A bare glyph (×, ‹ ›) in a 28 pt square: no outline, hover fill only.
                configuration.label
                    .foregroundStyle(isEnabled ? Color.ink : Color.inkFaint)
                    .frame(width: 28, height: 28)
                    .background(configuration.isPressed ? Color.rowActive : hovering && isEnabled ? Color.hover : Color.clear, in: shape)
                    .contentShape(shape)
            case .plain, .primary, .toggled, .danger:
                configuration.label
                    .textStyle(.body)
                    .fontWeight(kind == .primary ? .semibold : .regular)
                    .foregroundStyle(foreground)
                    .padding(.horizontal, Metrics.spaceL)
                    .frame(minWidth: 28, minHeight: 28)
                    .background(background(pressed: configuration.isPressed), in: shape)
                    // Switched on reads by its heavier edge as well as its fill, so it never looks like hover.
                    .overlay(shape.strokeBorder(outline, lineWidth: kind == .toggled && isEnabled ? Metrics.lineBox : Metrics.line))
                    .contentShape(shape)
            }
        }
        .onHover { hovering = $0 }
        .animation(.easeOut(duration: Metrics.motionQuick), value: hovering)
        .focusRing(ownsFocus(isFocused))
        .zIndex(ownsFocus(isFocused) ? 1 : 0)
    }

    private var foreground: Color {
        guard isEnabled else { return .inkFaint }
        switch kind {
        case .primary: return .onInk
        case .danger: return .danger
        default: return .ink
        }
    }

    private var outline: Color {
        guard isEnabled else { return .inkFaint }
        return kind == .danger ? .danger : .ink
    }

    private func background(pressed: Bool) -> Color {
        if kind == .primary && isEnabled { return pressed || hovering ? Color.ink.opacity(Metrics.opacityPrimaryHover) : .ink }
        guard isEnabled else { return .paper }
        if kind == .toggled || active || pressed { return .rowActive }
        return hovering ? .hover : .paper
    }
}

/// A square box, empty when off and filled with ink and a check when on. 16 pt in lists, smaller in
/// pickers and memos. The one checkbox drawing in the app: ToDos, settings and the event editor.
public struct CheckBox: View {
    var isOn: Bool
    var size: CGFloat
    /// Pointer over it: the empty box takes the hover fill.
    var isHovered: Bool
    /// On a chosen (ink) row: drawn in on-ink so it still reads.
    var onInk: Bool

    public init(isOn: Bool, size: CGFloat = 16, isHovered: Bool = false, onInk: Bool = false) {
        self.isOn = isOn
        self.size = size
        self.isHovered = isHovered
        self.onInk = onInk
    }

    public var body: some View {
        let line: Color = onInk ? .onInk : .ink
        ZStack {
            Rectangle().fill(isOn ? line : onInk ? Color.clear : isHovered ? Color.hover : Color.paper)
            Rectangle().strokeBorder(line, lineWidth: size < 14 ? Metrics.lineMark : Metrics.lineBox)
            if isOn {
                Glyph(.check, size: size * 0.62, weight: size < 14 ? Metrics.lineBox : 1.8)
                    .foregroundStyle(onInk ? Color.ink : Color.onInk)
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

/// A button drawn as a `CheckBox`; its label is not shown, so pass `EmptyView()` and name it for VoiceOver.
/// Hover fills the empty box, focus rings it.
public struct CheckBoxButtonStyle: ButtonStyle {
    var isOn: Bool
    var size: CGFloat
    var onInk: Bool

    public init(isOn: Bool, size: CGFloat = 16, onInk: Bool = false) {
        self.isOn = isOn
        self.size = size
        self.onInk = onInk
    }

    public func makeBody(configuration: Configuration) -> some View {
        CheckBoxButtonBody(isOn: isOn, size: size, onInk: onInk, isPressed: configuration.isPressed)
    }

    private struct CheckBoxButtonBody: View {
        var isOn: Bool
        var size: CGFloat
        var onInk: Bool
        var isPressed: Bool
        @Environment(\.isFocused) private var isFocused
        @State private var hovering = false

        var body: some View {
            CheckBox(isOn: isOn, size: size, isHovered: hovering, onInk: onInk)
                .opacity(isPressed ? 0.7 : 1)
                .focusRing(ownsFocus(isFocused))
                .padding(3)
                .contentShape(Rectangle())
                .padding(-3)
                .onHover { hovering = $0 }
        }
    }
}

/// A toggle drawn as a `CheckBox` before its label.
public struct DrawnCheckboxStyle: ToggleStyle {
    public init() {}

    public func makeBody(configuration: Configuration) -> some View {
        CheckboxToggle(configuration: configuration)
    }

    private struct CheckboxToggle: View {
        let configuration: ToggleStyleConfiguration
        @State private var hovering = false

        var body: some View {
            Button { configuration.isOn.toggle() } label: {
                HStack(alignment: .firstTextBaseline, spacing: Metrics.spaceM) {
                    CheckBox(isOn: configuration.isOn, isHovered: hovering)
                        .alignmentGuide(.firstTextBaseline) { $0[.bottom] - 3 }
                    configuration.label
                }
                .contentShape(Rectangle())
                .onHover { hovering = $0 }
            }
            .buttonStyle(FocusOnlyStyle())
            .accessibilityValue(configuration.isOn ? "완료" : "미완료")
        }
    }
}

/// A plain button that only adds the focus ring. For rows and labels that draw their own look.
public struct FocusOnlyStyle: ButtonStyle {
    public init() {}

    public func makeBody(configuration: Configuration) -> some View {
        FocusOnlyBody(configuration: configuration)
    }

    private struct FocusOnlyBody: View {
        let configuration: ButtonStyleConfiguration
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            configuration.label
                .opacity(configuration.isPressed ? 0.7 : 1)
                .focusRing(ownsFocus(isFocused))
        }
    }
}

/// How a text field is drawn: `.box` in forms, `.inline` inside a list row, `.title` for the big name
/// at the top of an editor.
public enum FieldKind: Sendable { case box, inline, title }

public extension View {
    /// The one input look. Put it on a `.plain` TextField; pass whether it has keyboard focus and
    /// whether its value is wrong. Disabled comes from the environment. A box that opens a menu or
    /// a date passes `active` while that is showing.
    func drawnField(_ kind: FieldKind = .box, focused: Bool, error: Bool = false, active: Bool = false) -> some View {
        modifier(DrawnField(kind: kind, focused: focused, error: error, active: active))
    }
}

private struct DrawnField: ViewModifier {
    var kind: FieldKind
    var focused: Bool
    var error: Bool
    var active: Bool
    @Environment(\.isEnabled) private var isEnabled
    @State private var hovering = false

    func body(content: Content) -> some View {
        switch kind {
        case .box:
            content
                .textFieldStyle(.plain)
                .textStyle(.body)
                .foregroundStyle(isEnabled ? Color.ink : Color.inkFaint)
                .padding(.horizontal, Metrics.spaceM)
                .frame(minHeight: 28)
                .background(error ? Color.errorTint : !isEnabled ? Color.shadeSoft : active ? Color.rowActive : hovering && !focused ? Color.hover : Color.paper)
                .overlay(Rectangle().strokeBorder(isEnabled ? Color.ink : Color.inkFaint, lineWidth: error ? Metrics.lineBox : Metrics.line))
                .focusRing(focused)
                .onHover { hovering = $0 }
        case .inline:
            content
                .textFieldStyle(.plain)
                .foregroundStyle(isEnabled ? Color.ink : Color.inkFaint)
                .padding(.horizontal, Metrics.spaceXs)
                .background(error ? Color.errorTint : focused ? Color.rowActive : hovering ? Color.hover : Color.clear)
                .overlay(alignment: .bottom) {
                    if focused { Rectangle().fill(.ink).frame(height: Metrics.line) }
                }
                .onHover { hovering = $0 }
        case .title:
            content
                .textFieldStyle(.plain)
                .textStyle(.subheading)
                .foregroundStyle(isEnabled ? Color.ink : Color.inkFaint)
                .padding(.bottom, Metrics.spaceXs)
                .background(error ? Color.errorTint : Color.clear)
                .overlay(alignment: .bottom) {
                    Rectangle().fill(focused || error ? Color.ink : hovering ? Color.inkFaint : Color.shade)
                        .frame(height: focused ? Metrics.lineBox : Metrics.line)
                }
                .onHover { hovering = $0 }
        }
    }
}

/// A short word in an ink box: 오늘, 읽기 전용. A warning (다시 연결 필요) passes `fill: .errorTint`.
public struct Tag: View {
    var text: String
    var color: Color
    var fill: Color

    public init(_ text: String, color: Color = .ink, fill: Color = .clear) {
        self.text = text
        self.color = color
        self.fill = fill
    }

    public var body: some View {
        Text(text)
            .textStyle(.meta)
            .fontWeight(.semibold)
            .foregroundStyle(color)
            .padding(.horizontal, Metrics.spaceS)
            .padding(.vertical, 1)
            .background(fill)
            .overlay(Rectangle().strokeBorder(color, lineWidth: Metrics.line))
            .fixedSize()
    }
}

/// A notice across the top of a panel or popover. `.warning` is for something that went wrong:
/// the error tint and a warning sign, never red. `action` puts a text button at its end.
public struct NoticeBar: View {
    public enum Tone: Sendable { case info, warning }
    var title: String?
    var message: String
    var tone: Tone
    var icon: String?
    var action: (label: String, perform: () -> Void)?

    public init(_ message: String, title: String? = nil, tone: Tone = .warning, icon: String? = nil,
                action: (label: String, perform: () -> Void)? = nil) {
        self.title = title
        self.message = message
        self.tone = tone
        self.icon = icon
        self.action = action
    }

    public var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: Metrics.spaceM) {
            Image(systemName: icon ?? (tone == .warning ? "exclamationmark.triangle" : "info.circle"))
                .textStyle(.small)
                .accessibilityHidden(true)
            Text("\(Text(title.map { $0 + " " } ?? "").fontWeight(.semibold))\(message)")
                .textStyle(.small)
                .fixedSize(horizontal: false, vertical: true)
            if let action {
                Spacer(minLength: Metrics.spaceS)
                Button(action.label, action: action.perform)
                    .buttonStyle(DrawnButtonStyle(.text))
            }
        }
        .foregroundStyle(Tokens.error)
        .padding(.horizontal, Metrics.spaceM)
        .padding(.vertical, Metrics.spaceS)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(tone == .warning ? Color.errorTint : Color.raised)
        .overlay(Rectangle().strokeBorder(.ink, lineWidth: Metrics.line))
        // With a button, its button stays one of its own to reach.
        .accessibilityElement(children: action == nil ? .combine : .contain)
    }
}

/// A small square in a calendar's or label's colour, outlined in ink. `nil` draws an empty box.
/// Widgets pass `outlined: false`: there the colour stands alone.
///
/// A calendar's mark passes its `shape` too: with `showsPalettePatterns` on (설정 › 일반) it is
/// drawn in that shape, so calendars read apart without telling colours apart.
public struct Mark: View {
    var color: Color?
    var size: CGFloat
    var outlined: Bool
    var shape: MarkShape?
    @Environment(\.showsPalettePatterns) private var showsPatterns

    public init(_ color: Color?, size: CGFloat = 10, outlined: Bool = true, shape: MarkShape? = nil) {
        self.color = color
        self.size = size
        self.outlined = outlined
        self.shape = shape
    }

    public var body: some View {
        if showsPatterns, let shape, shape != .square {
            MarkShapeView(shape: shape, color: color ?? .ink, size: size)
        } else {
            Rectangle()
                .fill(color ?? .clear)
                // A thinner edge on small marks leaves more of the colour showing.
                .overlay { if outlined { Rectangle().strokeBorder(.ink, lineWidth: size <= 9 ? Metrics.line : Metrics.lineMark) } }
                .frame(width: size, height: size)
                .accessibilityHidden(true)
        }
    }
}

public extension EnvironmentValues {
    /// Calendar marks take their calendar's shape as well (설정 › 일반 › 색과 함께 패턴도 표시).
    @Entry var showsPalettePatterns = false
}

/// The shapes a calendar's marks can take when patterns are on, picked per calendar or following
/// its colour (`Palette.markShape`). Nothing round: rings are reminders.
public enum MarkShape: String, Codable, Sendable, CaseIterable {
    case square, triangle, diamond, cross, hollowSquare, verticalBar, horizontalBar, halfSquare, x

    /// For VoiceOver and help tags.
    public var name: String {
        switch self {
        case .square: "네모"
        case .triangle: "세모"
        case .diamond: "마름모"
        case .cross: "십자"
        case .hollowSquare: "속 빈 네모"
        case .verticalBar: "세로 막대"
        case .horizontalBar: "가로 막대"
        case .halfSquare: "반 채운 네모"
        case .x: "엑스"
        }
    }

    /// The filled outline in `rect`; `hollowSquare` and `halfSquare` add an edge to it.
    public func path(in rect: CGRect) -> Path {
        func polygon(_ points: [(CGFloat, CGFloat)]) -> Path {
            Path { path in
                path.addLines(points.map { CGPoint(x: rect.minX + $0.0 * rect.width, y: rect.minY + $0.1 * rect.height) })
                path.closeSubpath()
            }
        }
        switch self {
        case .square, .hollowSquare: return Path(rect)
        case .triangle: return polygon([(0.5, 0), (1, 1), (0, 1)])
        case .diamond: return polygon([(0.5, 0), (1, 0.5), (0.5, 1), (0, 0.5)])
        case .cross:
            return polygon([(0.35, 0), (0.65, 0), (0.65, 0.35), (1, 0.35), (1, 0.65), (0.65, 0.65),
                            (0.65, 1), (0.35, 1), (0.35, 0.65), (0, 0.65), (0, 0.35), (0.35, 0.35)])
        case .verticalBar: return polygon([(0.3, 0), (0.7, 0), (0.7, 1), (0.3, 1)])
        case .horizontalBar: return polygon([(0, 0.3), (1, 0.3), (1, 0.7), (0, 0.7)])
        case .halfSquare: return polygon([(0, 0), (1, 0), (0, 1)])
        case .x:
            return polygon([(0, 0.15), (0.15, 0), (0.5, 0.35), (0.85, 0), (1, 0.15), (0.65, 0.5),
                            (1, 0.85), (0.85, 1), (0.5, 0.65), (0.15, 1), (0, 0.85), (0.35, 0.5)])
        }
    }

    /// The edge drawn around the shape, or nil for none.
    public func edgeWidth(size: CGFloat) -> CGFloat? {
        switch self {
        case .hollowSquare: max(Metrics.lineBox, (size * 0.25).rounded())
        case .halfSquare: Metrics.line
        default: nil
        }
    }

    /// Only the hollow square leaves its inside empty.
    public var isFilled: Bool { self != .hollowSquare }
}

public extension Palette {
    /// The shape a calendar in this colour takes unless one is picked for it.
    var markShape: MarkShape {
        switch self {
        case .red: .square
        case .orange: .triangle
        case .yellow: .diamond
        case .green: .cross
        case .teal: .hollowSquare
        case .blue: .verticalBar
        case .purple: .horizontalBar
        case .pink: .halfSquare
        case .grey: .x
        }
    }
}

/// One `MarkShape` in a colour, without an ink outline: the shape is the difference.
struct MarkShapeView: View {
    private struct Outline: Shape {
        let shape: MarkShape
        func path(in rect: CGRect) -> Path { shape.path(in: rect) }
    }

    let shape: MarkShape
    let color: Color
    let size: CGFloat

    var body: some View {
        Outline(shape: shape)
            .fill(shape.isFilled ? color : .clear)
            .overlay { if let edge = shape.edgeWidth(size: size) { Rectangle().strokeBorder(color, lineWidth: edge) } }
            .frame(width: size, height: size)
            .accessibilityHidden(true)
    }
}

/// The mark of a reminder: a ring in its list's colour, filled and ticked once completed. Round
/// where event marks are square, so reminders read apart from events at a glance.
public struct ReminderMark: View {
    var color: Color?
    var size: CGFloat
    var isCompleted: Bool

    public init(_ color: Color?, size: CGFloat = 10, isCompleted: Bool = false) {
        self.color = color
        self.size = size
        self.isCompleted = isCompleted
    }

    public var body: some View {
        let tint = color ?? .ink
        ZStack {
            if isCompleted {
                Circle().fill(tint)
                Path { path in
                    path.move(to: CGPoint(x: size * 0.28, y: size * 0.52))
                    path.addLine(to: CGPoint(x: size * 0.44, y: size * 0.68))
                    path.addLine(to: CGPoint(x: size * 0.72, y: size * 0.34))
                }
                .stroke(.onInk, style: StrokeStyle(lineWidth: max(1, size * 0.14), lineCap: .round, lineJoin: .round))
            } else {
                Circle().strokeBorder(tint, lineWidth: size <= 9 ? 1.4 : Metrics.lineBox)
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

/// Unfinished ToDos left on a day: a small check mark and the count, beside the date.
public struct TodoCount: View {
    var count: Int

    public init(_ count: Int) {
        self.count = count
    }

    public var body: some View {
        HStack(spacing: 2) {
            Glyph(.check, size: 9, weight: Metrics.lineBox)
            Text("\(count)").textStyle(.meta)
        }
        .foregroundStyle(.inkSoft)
        // Never squeezed: the date and weekday beside it give way first.
        .fixedSize()
        .layoutPriority(1)
        .accessibilityHidden(true)
    }
}

/// The app's own small glyphs, drawn with the same crisp ink lines as everything else (SF Symbols
/// read heavier and rounder than the ledger). Coloured by the foreground style.
public struct Glyph: View {
    public enum Kind: Sendable { case pencil, check }
    var kind: Kind
    var size: CGFloat
    var weight: CGFloat

    public init(_ kind: Kind, size: CGFloat = 12, weight: CGFloat = Metrics.lineMark) {
        self.kind = kind
        self.size = size
        self.weight = weight
    }

    public var body: some View {
        GlyphShape(kind: kind)
            .stroke(style: StrokeStyle(lineWidth: weight, lineCap: kind == .check ? .square : .butt, lineJoin: .miter))
            .frame(width: size, height: size)
            .accessibilityHidden(true)
    }

    /// Drawn on a 12 × 12 grid and scaled to the frame.
    private struct GlyphShape: Shape {
        var kind: Kind

        func path(in rect: CGRect) -> Path {
            let u = rect.width / 12
            let p = { (x: CGFloat, y: CGFloat) in CGPoint(x: rect.minX + x * u, y: rect.minY + y * u) }
            var path = Path()
            switch kind {
            case .pencil:
                // A straight pencil from bottom left to top right, with the line where the tip begins.
                path.addLines([p(2, 10), p(2.6, 7.4), p(8.4, 1.6), p(10.4, 3.6), p(4.6, 9.4)])
                path.closeSubpath()
                path.move(to: p(2.6, 7.4))
                path.addLine(to: p(4.6, 9.4))
            case .check:
                path.addLines([p(2, 6.4), p(4.8, 9.2), p(10, 3.2)])
            }
            return path
        }
    }
}

/// A small pencil: this day, week or month has a memo.
public struct MemoMark: View {
    var color: Color

    public init(color: Color = .inkSoft) {
        self.color = color
    }

    public var body: some View {
        Glyph(.pencil, size: 11)
            .foregroundStyle(color)
            .accessibilityHidden(true)
    }
}

/// A section name followed by an ink rule that runs to the trailing edge. `lineWidth` goes up to the
/// spine's while what is under it has keyboard focus (the memo being written). `detail` is a meta
/// note after the title (a folded list's count), read aloud as `detailLabel`.
public struct SectionRule<Trailing: View>: View {
    var title: String
    var detail: String?
    var detailLabel: String?
    var lineWidth: CGFloat
    var trailing: Trailing

    public init(_ title: String, detail: String? = nil, detailLabel: String? = nil, lineWidth: CGFloat = Metrics.line,
                @ViewBuilder trailing: () -> Trailing = { EmptyView() }) {
        self.title = title
        self.detail = detail
        self.detailLabel = detailLabel
        self.lineWidth = lineWidth
        self.trailing = trailing()
    }

    public var body: some View {
        HStack(spacing: Metrics.spaceM) {
            Text(title)
                .textStyle(.section)
                .accessibilityAddTraits(.isHeader)
            if let detail {
                Text(detail)
                    .textStyle(.meta)
                    .foregroundStyle(.inkSoft)
                    .fixedSize()
                    .accessibilityLabel(detailLabel ?? detail)
            }
            // The same room for either weight, so the line under it never moves.
            Rectangle().fill(.ink).frame(height: lineWidth).frame(height: Metrics.lineSpine)
            trailing
        }
    }
}

/// The day strip: 9 to 24 o'clock on one line, events as blocks in their calendar's tint with an
/// ink edge and a stripe of their colour, reminders as rings, and an ink line at the current time.
/// It shows at a glance where the free hours are.
public struct DayStrip: View {
    public struct Item: Identifiable, Sendable {
        public var id: String
        /// Minutes after midnight.
        public var start: Int
        public var end: Int
        public var look: CalendarLook
        public var isReminder: Bool

        public init(id: String, start: Int, end: Int, look: CalendarLook, isReminder: Bool = false) {
            self.id = id
            self.start = start
            self.end = end
            self.look = look
            self.isReminder = isReminder
        }

        public init(id: String, start: Int, end: Int, palette: Palette, isReminder: Bool = false) {
            self.init(id: id, start: start, end: end, look: CalendarLook(palette), isReminder: isReminder)
        }
    }

    public static let hours = 9...24
    var items: [Item]
    /// Minutes after midnight; nil on days other than today.
    var now: Int?
    var height: CGFloat
    var showsLabels: Bool

    public init(items: [Item], now: Int?, height: CGFloat = 34, showsLabels: Bool = true) {
        self.items = items
        self.now = now
        self.height = height
        self.showsLabels = showsLabels
    }

    public var body: some View {
        VStack(spacing: Metrics.spaceXs) {
            Canvas { context, size in
                let first = CGFloat(Self.hours.lowerBound * 60), last = CGFloat(Self.hours.upperBound * 60)
                let x = { (minutes: Int) in (CGFloat(minutes) - first) / (last - first) * size.width }
                let mid = size.height / 2
                context.fill(Path(CGRect(x: 0, y: mid - 1, width: size.width, height: 2)), with: .color(.shade))
                for item in shown {
                    let start = max(x(item.start), 0)
                    if item.isReminder {
                        let ring = CGRect(x: min(max(x(item.start) - 4.5, 0), size.width - 9), y: mid - 4.5, width: 9, height: 9)
                        context.fill(Path(ellipseIn: ring), with: .color(.paper))
                        context.stroke(Path(ellipseIn: ring.insetBy(dx: 0.75, dy: 0.75)), with: .color(item.look.ink), lineWidth: Metrics.lineBox)
                    } else {
                        let width = max(min(x(item.end), size.width) - start, 6)
                        let block = CGRect(x: min(start, size.width - width), y: mid - 9, width: width, height: 18)
                        context.fill(Path(block), with: .color(item.look.tint))
                        context.stroke(Path(block.insetBy(dx: 0.5, dy: 0.5)), with: .color(.ink), lineWidth: Metrics.line)
                        context.fill(Path(CGRect(x: block.minX, y: mid - 9, width: 3, height: 18)), with: .color(item.look.ink))
                    }
                }
                if let now, now >= Int(first), now <= Int(last) {
                    context.fill(Path(CGRect(x: x(now) - 1, y: 0, width: 2, height: size.height)), with: .color(Tokens.now))
                }
            }
            .frame(height: height)
            if showsLabels {
                // Each hour's label centred on its place on the line; the two ends hug the edges.
                GeometryReader { geo in
                    let span = CGFloat(Self.hours.upperBound - Self.hours.lowerBound)
                    ForEach(Array(stride(from: Self.hours.lowerBound, through: Self.hours.upperBound, by: 3)), id: \.self) { hour in
                        let fraction = CGFloat(hour - Self.hours.lowerBound) / span
                        Text("\(hour)시")
                            .fixedSize()
                            .frame(width: 40, alignment: fraction == 0 ? .leading : fraction == 1 ? .trailing : .center)
                            .position(x: min(max(fraction * geo.size.width, 20), geo.size.width - 20), y: geo.size.height / 2)
                    }
                }
                .frame(height: TextStyle.meta.lineHeight)
                .textStyle(.meta)
                .foregroundStyle(.inkSoft)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(accessibilityText)
    }

    /// Events that touch 9–24 o'clock; a reminder only when it falls inside, so none is drawn at the wrong hour.
    private var shown: [Item] {
        let first = Self.hours.lowerBound * 60, last = Self.hours.upperBound * 60
        return items.filter { $0.isReminder ? $0.start >= first && $0.start <= last : $0.end > first && $0.start < last }
    }

    private var accessibilityText: String {
        let busy = shown.filter { !$0.isReminder }.count
        let reminders = shown.count - busy
        var text = "9시부터 24시까지 일정 \(busy)개"
        if reminders > 0 { text += ", 미리알림 \(reminders)개" }
        return text
    }
}

public extension View {
    /// The desktop widget's surface (C · lights off): no outline, a tone step off the desktop and a
    /// rounded mask. Widgets that use the system container background pass this colour there instead.
    func widgetSurface() -> some View {
        background(.widgetSurface, in: RoundedRectangle(cornerRadius: Metrics.radiusWidget, style: .continuous))
    }
}

/// The small widget's date: a filled oval in the nest tone with today's number in the display face.
public struct DateOval: View {
    var day: Int
    var fill: Color

    /// `fill` changes only where the system draws the widget in one tone (accented, vibrant).
    public init(day: Int, fill: Color = .widgetNest) {
        self.day = day
        self.fill = fill
    }

    public var body: some View {
        ZStack {
            Ellipse().fill(fill).frame(width: 76, height: 62)
            Text("\(day)").textStyle(.bigDate)
        }
        .frame(width: 84, height: 72)
    }
}

public extension View {
    /// A strikethrough through the middle of Hangul. The system line sits at half the Latin
    /// x-height, which runs through the lower part of Korean letters; this one sits at half the
    /// cap height, through the middle of both. Put it on a Text, with the colour the text is drawn in.
    func ledgerStrikethrough(_ isOn: Bool, color: Color) -> some View {
        textRenderer(LedgerStrikethrough(isOn: isOn, color: color))
    }
}

private struct LedgerStrikethrough: TextRenderer {
    var isOn: Bool
    var color: Color

    func draw(layout: Text.Layout, in context: inout GraphicsContext) {
        for line in layout {
            context.draw(line)
            guard isOn else { continue }
            for run in line {
                let bounds = run.typographicBounds
                // Cap height is about 0.73 of the ascent in SF Pro and Apple SD Gothic Neo; half of it.
                let y = bounds.origin.y - bounds.ascent * 0.365
                context.fill(Path(CGRect(x: bounds.rect.minX, y: y - Metrics.line / 2, width: bounds.width, height: Metrics.line)), with: .color(color))
            }
        }
    }
}
