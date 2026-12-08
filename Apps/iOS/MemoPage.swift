import SwiftUI
import SimplifyKit

/// 메모: the picked period's memos under their tabs. Reading shows tables and attachments as the
/// Mac draws them; a tap starts writing, with the format bar over the keyboard
/// (docs/MOBILE_SCREENS.md §1.3).
struct MemoPage: View {
    @Bindable var model: PhoneModel
    @Bindable var memos: PhoneMemos
    /// The editor is shown and has the keyboard (`MemoTextEditor`).
    @State private var writing = false

    var body: some View {
        let period = model.period
        VStack(spacing: 0) {
            PeriodHeader(model: model) {
                if writing {
                    Button("완료") { writing = false }.buttonStyle(DrawnButtonStyle(.plain))
                } else {
                    ScopeSegment(model: model)
                }
            }
            // Writing, sideways belongs to the letters: picking them, moving the caret.
            .stepSwipe(isEnabled: !writing) { model.step(by: $0) }
            tabs(period)
            Group {
                if memos.isUnreadable {
                    Text("이 메모는 이 버전에서 열 수 없어요. 앱을 업데이트해 주세요.")
                        .font(.system(size: 15)).foregroundStyle(.inkSoft)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .padding(Metrics.spaceXl)
                } else if writing {
                    editor
                } else {
                    MemoReader(text: memos.text, placeholder: placeholder) { writing = true } toggleChip: { memos.toggleChip($0) } step: { model.step(by: $0) }
                }
            }
            if writing {
                // Over the keyboard: the page's foot rises with it (the tab bar is away while writing).
                FormatBar(memos: memos)
                    .padding(.horizontal, Metrics.spaceM).padding(.vertical, Metrics.spaceXs)
                    .background(Color.raised)
                    .overlay(alignment: .top) { Rectangle().fill(.ink).frame(height: Metrics.line) }
            }
            if memos.isDiverged {
                // First: it stays resolvable whatever the page moved on to.
                VStack(alignment: .leading, spacing: Metrics.spaceS) {
                    NoticeBar(PhoneMemos.diverged, tone: .warning)
                    if let notice = memos.notice, notice != PhoneMemos.diverged {
                        NoticeBar(notice, tone: .info, action: (label: "닫기", perform: { memos.notice = nil }))
                    }
                    HStack(spacing: Metrics.spaceM) {
                        Button("내 글을 새 메모로") { memos.resolveDiverged(.saveAsNewMemo) }.buttonStyle(DrawnButtonStyle(.primary))
                        Button("다른 기기 것 따르기") { memos.resolveDiverged(.takeTheirs) }.buttonStyle(DrawnButtonStyle(.dangerText))
                    }
                }
                .padding(.horizontal, Metrics.spaceL).padding(.bottom, Metrics.spaceS)
            }
            if let waiting = memos.waitingPeriod, let open = memos.period {
                // The page moved on, but the open memo's letters are not saved yet: said plainly, and
                // the memo takes no typing until they are.
                NoticeBar("\(Self.name(open)) 메모를 아직 저장하지 못해 이 메모를 보여 주고 있어요. 저장되면 \(Self.name(waiting))로 넘어가요.", tone: .warning)
                    .padding(.horizontal, Metrics.spaceL).padding(.bottom, Metrics.spaceS)
            } else if !memos.isDiverged, let notice = memos.notice {
                NoticeBar(notice, tone: .info, action: (label: "닫기", perform: { memos.notice = nil }))
                    .padding(.horizontal, Metrics.spaceL).padding(.bottom, Metrics.spaceS)
            }
        }
        .onChange(of: writing) { _, on in
            model.isEditingMemo = on
            if !on { memos.tidyChips(); memos.flush() }
        }
        // A link or the tab bar took the page away while writing: writing ends with it.
        .onChange(of: model.tab) { _, tab in
            if tab != .memo { writing = false }
        }
        .onChange(of: period, initial: true) { _, period in
            writing = false
            memos.open(period, note: model.requestedNote)
            model.requestedNote = nil
        }
        .onChange(of: model.requestedNote) { _, note in
            guard let note else { return }
            memos.open(period, note: note)
            model.requestedNote = nil
        }
        .onDisappear {
            writing = false
            // Not left to the writing change: it may not run once the page is gone.
            memos.tidyChips()
            memos.flush()
        }
        #if DEBUG && targetEnvironment(simulator)
        .task {
            if PhoneSample.shot == "write" || PhoneSample.shot == "typing" { try? await Task.sleep(for: .seconds(2.5)); writing = true }
            // Review #1 check: switch tabs back and forth, then report whether either stored body changed.
            if PhoneSample.shot == "switch" {
                let tabs = memos.tabs(for: period)
                let before = memos.storedBodies(tabs.compactMap(\.id))
                for id in [tabs.last?.id, tabs.first?.id, tabs.last?.id] {
                    try? await Task.sleep(for: .milliseconds(600))
                    memos.choose(id)
                }
                try? await Task.sleep(for: .seconds(2))
                memos.flush()
                NSLog("SWITCH-CHECK bodies unchanged: %@ notes: %d", "\(before == memos.storedBodies(tabs.compactMap(\.id)))", tabs.count)
            }
        }
        #endif
    }

    private var placeholder: String {
        switch model.scope {
        case .day: "이날의 메모를 적어요"
        case .week: "이번 주의 메모를 적어요"
        case .month: "이번 달의 메모를 적어요"
        }
    }

    /// 하루 · 회의록 · + 새 메모, the open one underlined with a 3 pt ink bar.
    private func tabs(_ period: Period) -> some View {
        ScrollView(.horizontal) {
            HStack(spacing: 0) {
                ForEach(memos.tabs(for: period), id: \.id) { tab in
                    let isOn = tab.id == memos.noteID
                    Button { memos.choose(tab.id) } label: {
                        Text(tab.name).font(.system(size: 13, weight: isOn ? .semibold : .regular))
                            .foregroundStyle(isOn ? Color.ink : Color.inkSoft)
                            .padding(.horizontal, Metrics.spaceL).padding(.top, Metrics.spaceS).padding(.bottom, 7)
                            .overlay(alignment: .bottom) { if isOn { Rectangle().fill(.ink).frame(height: 3) } }
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(isOn ? .isSelected : [])
                }
                Button { memos.create() } label: {
                    Text("+ 새 메모").font(.system(size: 13)).foregroundStyle(.inkSoft)
                        .padding(.horizontal, Metrics.spaceL).padding(.top, Metrics.spaceS).padding(.bottom, 7)
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, Metrics.spaceXs)
        }
        .scrollIndicators(.hidden)
        .overlay(alignment: .bottom) { Rectangle().fill(.ink).frame(height: Metrics.line) }
    }

    private var editor: some View {
        MemoTextEditor(memos: memos, isFocused: $writing)
    }

    /// `12월 7일`, `12월 2주`, `12월`, for the waiting notice.
    private static func name(_ period: Period) -> String {
        DayFollow.title(period.start, scope: period.scope, calendar: period.calendar).main
    }
}

/// The bar over the keyboard: bold, italic, heading, list, ToDo chip, table, attachment.
private struct FormatBar: View {
    let memos: PhoneMemos

    var body: some View {
        HStack(spacing: 0) {
            key("B", label: "굵게", on: memos.isOn(MemoAttributes.Bold.self)) { memos.toggle(MemoAttributes.Bold.self) }
                .fontWeight(.bold)
            key("I", label: "기울임", on: memos.isOn(MemoAttributes.Italic.self)) { memos.toggle(MemoAttributes.Italic.self) }
                .italic()
            key("H", label: "머리말") { memos.toggleHeading() }
            key("•", label: "글머리 목록") { memos.toggleList() }
            key(image: "square", label: "할 일로 만들기") { memos.makeTodo() }
            if memos.caretInTable {
                // On the phone's keyboard there is no Tab: this is it, the next cell (a new row after the last).
                key(image: "arrow.right.to.line", label: "다음 칸") { _ = memos.press(.tab) }
            } else {
                key(image: "tablecells", label: "표") { memos.notice = "새 표는 이 버전에서 Mac에서 넣어 주세요. 있는 표의 칸은 여기서 고칠 수 있어요." }
            }
            key(image: "paperclip", label: "첨부") { memos.notice = "첨부는 이 버전에서 보기만 해요. Mac에서 넣어 주세요." }
        }
        .frame(maxWidth: .infinity)
    }

    private func key(_ text: String = "", image: String? = nil, label: String, on: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Group {
                if let image { Image(systemName: image).font(.system(size: 15)) } else { Text(text).font(.system(size: 15, weight: .semibold)) }
            }
            .foregroundStyle(on ? Color.onInk : Color.ink)
            .frame(maxWidth: .infinity, minHeight: 34)
            .background(on ? Color.ink : Color.clear)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

// MARK: - Reading

/// A memo as the Mac draws it, read-only: lines in the memo's formatting, timeline lines with the
/// time in its own column, table rows on a grid, attachments as cards, chips that tick.
struct MemoReader: View {
    let text: AttributedString
    let placeholder: String
    let startWriting: () -> Void
    let toggleChip: (MemoTodo) -> Void
    /// A sideways swipe: the period before or after.
    let step: (Int) -> Void
    /// The tables on screen, which scroll sideways themselves, by block.
    @State private var tables: [Int: CGRect] = [:]
    private nonisolated static let space = "memoReader"

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                if text.characters.isEmpty {
                    Text(placeholder).font(.system(size: 15)).foregroundStyle(.inkFaint)
                }
                ForEach(Array(MemoBlocks.of(text).enumerated()), id: \.offset) { index, block in
                    switch block {
                    case .line(let line): lineView(line)
                    case .table(_, let rows):
                        TableBlock(rows: rows)
                            .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.space)) } action: { tables[index] = $0 }
                            .onDisappear { tables[index] = nil }
                    case .attachment(let ref): AttachmentCard(ref: ref)
                    }
                }
            }
            .padding(.horizontal, Metrics.spaceXl)
            .padding(.vertical, Metrics.spaceM + 2)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .coordinateSpace(.named(Self.space))
        .contentShape(Rectangle())
        .onTapGesture(perform: startWriting)
        .simultaneousGesture(DragGesture(minimumDistance: 20, coordinateSpace: .named(Self.space)).onEnded { value in
            guard !tables.values.contains(where: { $0.contains(value.startLocation) }),
                  let steps = SwipeStep.of(value.translation) else { return }
            step(steps)
        })
        .accessibilityAction(named: "메모 쓰기", startWriting)
    }

    @ViewBuilder private func lineView(_ line: AttributedSubstring) -> some View {
        let words = String(line.characters)
        if let todo = line.runs.lazy.compactMap({ $0[MemoAttributes.Todo.self] }).first {
            HStack(spacing: Metrics.spaceS) {
                Button { toggleChip(todo) } label: { CheckBox(isOn: todo.isDone, size: 15) }
                    .buttonStyle(.plain)
                    .accessibilityLabel(todo.isDone ? "완료 취소" : "완료")
                Text(MemoStyle.rendered(AttributedString(line.dropFirstBox())))
                    .padding(.horizontal, Metrics.spaceS)
                    .background(Color.chip)
            }
            .frame(minHeight: TextStyle.memo.lineHeight)
        } else if MemoTimeline.isRule(words) {
            Rectangle().fill(.ink).frame(height: Metrics.line).frame(height: TextStyle.memo.lineHeight)
        } else if let length = MemoTimeline.stampLength(words) {
            HStack(alignment: .firstTextBaseline, spacing: 0) {
                Text(String(words.dropFirst(6).prefix(length - 6))).font(.system(size: 12)).monospacedDigit().foregroundStyle(.inkSoft)
                    .frame(width: length > 11 ? 78 : 44, alignment: .leading)
                Text(MemoStyle.rendered(AttributedString(line.dropFirst(length + 1))))
            }
            .frame(minHeight: TextStyle.memo.lineHeight)
        } else if let latex = MemoMath.displayLaTeX(words), let image = Self.formula(latex, display: true) {
            // A `$$ ` line: its formula drawn, centred, as the Mac draws it.
            Image(uiImage: image).frame(maxWidth: .infinity).padding(.vertical, Metrics.spaceXxs)
                .accessibilityLabel("수식 \(latex)")
        } else {
            Self.drawn(AttributedString(line))
                .frame(minHeight: TextStyle.memo.lineHeight, alignment: .leading)
        }
    }

    /// A line's letters, its formula runs drawn (`FormulaPicture`); one that cannot be read stays as its LaTeX.
    private static func drawn(_ line: AttributedString) -> Text {
        var result = Text("")
        var plain = AttributedString()
        var latex = ""
        func flushFormula() {
            guard !latex.isEmpty else { return }
            if let image = formula(latex, display: false) {
                result = result + Text(Image(uiImage: image)).baselineOffset(-(shape(latex)?.descent ?? 0))
            } else {
                var letters = AttributedString(latex)
                letters[MemoAttributes.Math.self] = true
                result = result + Text(MemoStyle.rendered(letters))
            }
            latex = ""
        }
        for run in line.runs {
            if run[MemoAttributes.Math.self] == true {
                if !plain.characters.isEmpty { result = result + Text(MemoStyle.rendered(plain)); plain = AttributedString() }
                latex += String(line[run.range].characters)
            } else {
                flushFormula()
                plain += AttributedString(line[run.range])
            }
        }
        flushFormula()
        if !plain.characters.isEmpty { result = result + Text(MemoStyle.rendered(plain)) }
        return result
    }

    private static func shape(_ latex: String) -> FormulaPicture.Shape? {
        if case .success(let shape) = FormulaPicture.shape(latex, size: 16, display: false) { shape } else { nil }
    }

    private static func formula(_ latex: String, display: Bool) -> UIImage? {
        FormulaPicture.image(latex, size: display ? 19 : 16, display: display, color: UIColor(Color.ink))
    }
}

private extension AttributedSubstring {
    /// A chip line without its box letter and the space after it.
    func dropFirstBox() -> AttributedSubstring {
        var start = startIndex
        while start < endIndex, [MemoChips.openBox, MemoChips.doneBox, " "].contains(characters[start]) {
            start = characters.index(after: start)
        }
        return self[start..<endIndex]
    }

    func dropFirst(_ count: Int) -> AttributedSubstring {
        let start = characters.index(startIndex, offsetBy: Swift.min(count, characters.count))
        return self[start..<endIndex]
    }
}

/// The memo cut into what the reader draws differently: plain lines, a table's rows, an attachment.
enum MemoBlocks {
    enum Block {
        case line(AttributedSubstring)
        case table(id: String, rows: [[String]])
        case attachment(MemoAttachments.Ref)
    }

    static func of(_ text: AttributedString) -> [Block] {
        var blocks: [Block] = []
        var start = text.startIndex
        while start < text.endIndex {
            var end = start
            while end < text.endIndex, !text.characters[end].isNewline { end = text.characters.index(after: end) }
            let line = text[start..<end]
            if let id = line.runs.lazy.compactMap({ $0[MemoAttributes.Table.self] }).first {
                let cells = MemoTables.cells(String(line.characters))
                // Two tables one under another stay two.
                if case .table(id, let rows)? = blocks.last {
                    blocks[blocks.count - 1] = .table(id: id, rows: rows + [cells])
                } else {
                    blocks.append(.table(id: id, rows: [cells]))
                }
            } else if let value = line.runs.lazy.compactMap({ $0[MemoAttributes.Attachment.self] }).first,
                      let ref = MemoAttachments.Ref(value: value) {
                blocks.append(.attachment(ref))
            } else {
                blocks.append(.line(line))
            }
            start = end < text.endIndex ? text.characters.index(after: end) : end
        }
        return blocks
    }
}

/// Table rows on a grid between two ink rules; numbers against the right edge. Scrolls sideways
/// when wider than the page.
private struct TableBlock: View {
    let rows: [[String]]

    var body: some View {
        let columns = rows.map(\.count).max() ?? 0
        ScrollView(.horizontal) {
            Grid(alignment: .leading, horizontalSpacing: 0, verticalSpacing: 0) {
                ForEach(Array(rows.enumerated()), id: \.offset) { index, row in
                    GridRow {
                        ForEach(0..<columns, id: \.self) { column in
                            let cell = column < row.count ? row[column] : ""
                            Text(cell).font(.system(size: 13, weight: index == 0 ? .semibold : .regular)).monospacedDigit()
                                .padding(.horizontal, Metrics.spaceS).padding(.vertical, 3)
                                .frame(minWidth: 80, alignment: MemoTables.isNumber(cell) ? .trailing : .leading)
                                .gridColumnAlignment(MemoTables.isNumber(cell) ? .trailing : .leading)
                        }
                    }
                    if index < rows.count - 1 { Rectangle().fill(.shadeSoft).frame(height: Metrics.line).gridCellUnsizedAxes(.horizontal) }
                }
            }
            .overlay(alignment: .top) { Rectangle().fill(.ink).frame(height: Metrics.line) }
            .overlay(alignment: .bottom) { Rectangle().fill(.ink).frame(height: Metrics.line) }
        }
        .scrollIndicators(.hidden)
        .padding(.vertical, Metrics.spaceXs)
    }
}

/// An attached file by name; the file itself stays on the Mac in this version.
private struct AttachmentCard: View {
    let ref: MemoAttachments.Ref

    var body: some View {
        HStack(spacing: Metrics.spaceL) {
            Text(ref.fileExtension.uppercased().prefix(4)).font(.system(size: 11)).foregroundStyle(.inkSoft)
                .frame(width: 28, height: 34)
                .background(Color.raised)
                .overlay(Rectangle().strokeBorder(.shade, lineWidth: Metrics.line))
            Text(ref.name).font(.system(size: 13)).lineLimit(1)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, Metrics.spaceM + 2).padding(.vertical, Metrics.spaceM)
        .overlay(Rectangle().strokeBorder(.shade, lineWidth: Metrics.line))
        .padding(.top, Metrics.spaceS)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("첨부 \(ref.name)")
    }
}
