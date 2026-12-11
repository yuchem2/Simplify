import PhotosUI
import QuickLook
import SwiftUI
import UniformTypeIdentifiers
import SimplifyKit

/// 메모: the picked period's memos under their tabs. Reading shows tables and attachments as the
/// Mac draws them; a tap starts writing, with the format bar over the keyboard
/// (docs/MOBILE_SCREENS.md §1.3).
struct MemoPage: View {
    @Bindable var model: PhoneModel
    let memos: PhoneMemos
    @State private var writing = false
    @State private var finding = false

    var body: some View {
        VStack(spacing: 0) {
            PeriodHeader(model: model) {
                if writing || finding {
                    Button("완료") { finding = false; writing = false }.buttonStyle(DrawnButtonStyle(.plain))
                } else {
                    ScopeSegment(model: model)
                }
            }
            // Writing, sideways belongs to the letters: picking them, moving the caret.
            .stepSwipe(isEnabled: !model.isEditingMemo) { model.step(by: $0) }
            MemoBox(memos: memos, period: model.period, requestedNote: $model.requestedNote, isShown: model.tab == .memo,
                    writing: $writing, finding: $finding, step: { model.step(by: $0) }) { model.isEditingMemo = $0 }
        }
        #if DEBUG && targetEnvironment(simulator)
        .task {
            if PhoneSample.shot == "write" || PhoneSample.shot == "typing" || PhoneSample.shot?.hasPrefix("undo") == true { try? await Task.sleep(for: .seconds(2.5)); writing = true }
            // `undo`: the format bar's changes and a table go back and come again through 되돌리기 · 다시 하기.
            if PhoneSample.shot == "undo" {
                try? await Task.sleep(for: .seconds(1.5))
                let start = memos.text
                @MainActor func log(_ step: String) {
                    let bold = memos.text.runs.contains { $0[MemoAttributes.Bold.self] == true }
                    let manager = memos.undoManager?()
                    NSLog("UNDO-CHECK %@ same-as-start=%@ bold=%@ length=%d canUndo=%@ canRedo=%@", step, "\(memos.text == start)", "\(bold)",
                          memos.text.characters.count, "\(manager?.canUndo == true)", "\(manager?.canRedo == true)")
                }
                @MainActor func step(_ name: String, _ change: () -> Void) async {
                    change()
                    try? await Task.sleep(for: .seconds(0.5))
                    log(name)
                }
                await step("time") { memos.insertTime() }
                await step("bold") { memos.selectedRange = NSRange(location: 0, length: 4); memos.toggle(MemoAttributes.Bold.self) }
                await step("table") { memos.table(.insert) }
                for name in ["undo table", "undo bold", "undo time"] { await step(name) { memos.undoManager?()?.undo() } }
                for name in ["redo time", "redo bold", "redo table"] { await step(name) { memos.undoManager?()?.redo() } }
            }
            // Review #1 check: switch tabs back and forth, then report whether either stored body changed.
            if PhoneSample.shot == "switch" {
                let tabs = memos.tabs(for: model.period)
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
}

/// A memo's bar handed up to the iPad's panel (`MemoBox.pinsBar`). The same bar of the same memo
/// is the same, so the panel keeps the view it first got: the bar must read the memo and the
/// box's state live (the memo, bindings, the box's own methods), never values copied into it.
struct MemoBar: Equatable {
    let isFinding: Bool
    let note: UUID?
    let view: AnyView

    static func == (a: Self, b: Self) -> Bool { a.isFinding == b.isFinding && a.note == b.note }
}

struct MemoBarKey: PreferenceKey {
    static var defaultValue: MemoBar? { nil }
    static func reduce(value: inout MemoBar?, nextValue: () -> MemoBar?) { value = value ?? nextValue() }
}

/// A period's memos under their tabs, read or written, with what writing brings (the format bar,
/// 찾기, 링크, 수식, 첨부): the phone's 메모 page under its header, and the iPad's panel.
struct MemoBox: View {
    @Bindable var memos: PhoneMemos
    let period: Period
    /// A memo a link asked for, opened once its period shows.
    @Binding var requestedNote: UUID?
    /// The page is on screen; when it goes, writing ends with it.
    let isShown: Bool
    /// The editor is shown and has the keyboard (`MemoTextEditor`).
    @Binding var writing: Bool
    /// 찾기 is open under the memo; the editor stays shown while its field has the keyboard.
    @Binding var finding: Bool
    /// A sideways swipe over the memo being read.
    let step: (Int) -> Void
    /// The phone's tab row over the memo; the iPad's panel draws the Mac's (`MemoTabsRow`).
    var showsTabs = true
    /// As tall as the memo's letters, read or written, and never shorter than `minHeight`: nothing
    /// scrolls inside (the iPad's panel, which scrolls as one).
    var fitsText = false
    var minHeight: CGFloat = 0
    /// The bar (서식, 찾기) is handed up as `MemoBarKey` for the iPad's panel to pin at its foot,
    /// over the keyboard, rather than drawn under the letters.
    var pinsBar = false
    /// From the box's sides to the letters (none in the iPad's panel, level with the Mac's tabs).
    var inset = Metrics.spaceXl
    /// The editor came or went (the phone hides its tab bar while it is up).
    let onEditing: (Bool) -> Void
    @State private var replacing = false
    /// 링크's address being asked for, over the letters it goes on.
    @State private var linking: (range: NSRange, address: String?)?
    @State private var linkText = ""
    /// The tab menu's 이름 바꾸기 and 메모 지우기 being asked about.
    @State private var renaming: PhoneMemos.Tab?
    @State private var renameText = ""
    @State private var deleting: PhoneMemos.Tab?
    /// 첨부's pickers, and the file open in Quick Look (from a card while writing: writing goes on after).
    @State private var pickingPhotos = false
    @State private var pickingFiles = false
    /// 할 일 가져오기…: a ToDo picked to go in as a chip.
    @State private var pickingTodo = false
    @State private var photos: [PhotosPickerItem] = []
    @State private var preview: URL?
    /// 다른 이름으로 저장… of a card's file: where in 파일 it goes.
    @State private var saving: AttachedFile?
    @State private var resumesAfterPreview = false

    /// The editor stays on screen while a field of its own (찾기, 링크) has the keyboard, and under
    /// what it opened (the 수식 sheet, a card's choices, 첨부's pickers).
    private var showsEditor: Bool {
        writing || finding || linking != nil || memos.formulaDraft != nil || memos.pickedCard != nil || pickingPhotos || pickingFiles || pickingTodo
            || resumesAfterPreview
    }

    var body: some View {
        VStack(spacing: 0) {
            if showsTabs { tabs(period) }
            Group {
                if memos.isUnreadable {
                    Text("이 메모는 이 버전에서 열 수 없어요. 앱을 업데이트해 주세요.")
                        .font(.system(size: 15)).foregroundStyle(.inkSoft)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .padding(Metrics.spaceXl)
                } else if showsEditor {
                    editor
                } else {
                    MemoReader(text: memos.text, placeholder: placeholder, scrolls: !fitsText, minHeight: minHeight, inset: inset) {
                        // From reading, the caret goes after the last letter (the editor clamps it), not to the top.
                        memos.selectedRange = NSRange(location: Int.max / 2, length: 0)
                        writing = true
                    } toggleChip: { memos.toggleChip($0) } step: { step($0) }
                        status: { memos.status($0) } open: { open($0, resumesWriting: false) }
                }
            }
            if !pinsBar { bar }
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
            if showsTabs, !showsEditor,
               memos.tabs(for: period).contains(where: { $0.id != nil && $0.name != PhoneMemos.periodName(period.scope) }) {
                LongPressHint("hint.memoTabLongPress", "메모 탭을 길게 누르면 이름 바꾸기·옮기기·지우기를 할 수 있어요.")
            }
        }
        .preference(key: MemoBarKey.self, value: pinsBar && (finding || writing)
                    ? MemoBar(isFinding: finding, note: memos.noteID, view: AnyView(bar)) : nil)
        .onChange(of: showsEditor) { _, on in
            onEditing(on)
            if !on { memos.tidyChips(); memos.flush() }
        }
        .onChange(of: finding, initial: true) { _, on in memos.isFinding = on }
        // A link or the tab bar took the page away while writing: writing ends with it.
        .onChange(of: isShown) { _, shown in
            if !shown { endEditing() }
        }
        .onChange(of: period, initial: true) { old, period in
            // Not on appearing: a box taking another's place (the iPad's 모아 보기) keeps the writing it was asked for.
            if old != period { endEditing() }
            memos.open(period, note: requestedNote)
            requestedNote = nil
        }
        .onChange(of: requestedNote) { _, note in
            guard let note else { return }
            memos.open(period, note: note)
            requestedNote = nil
        }
        .alert(linking?.address == nil ? "링크 넣기" : "링크 고치기", isPresented: Binding(get: { linking != nil }, set: { if !$0 { endLinking() } })) {
            TextField("https://", text: $linkText)
                .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
            Button("취소", role: .cancel) { endLinking() }
            if let target = linking, target.address != nil {
                Button("링크 지우기", role: .destructive) { memos.removeLink(on: target.range); endLinking() }
            }
            Button(linking?.address == nil ? "넣기" : "고치기") {
                if let target = linking, !memos.putLink(linkText, on: target.range) { memos.notice = "http, https, mailto 주소만 넣을 수 있어요." }
                endLinking()
            }
        }
        .alert("이름 바꾸기", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
            TextField("이름", text: $renameText)
            Button("취소", role: .cancel) {}
            Button("바꾸기") { if let tab = renaming, let id = tab.id { memos.rename(id, to: renameText, shown: tab.name) } }
        }
        .confirmationDialog(deleting.map { PhoneMemos.deleteQuestion($0.name) } ?? "", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
                            titleVisibility: .visible) {
            Button("지우기", role: .destructive) { if let id = deleting?.id { memos.delete(id) } }
            Button("취소", role: .cancel) {}
        }
        .sheet(item: $memos.formulaDraft, onDismiss: { writing = true }) { draft in
            FormulaSheet(draft: draft) { memos.putFormula($0) }
        }
        .confirmationDialog(memos.pickedCard?.ref.name ?? "", isPresented: Binding(get: { memos.pickedCard != nil }, set: { if !$0 { closeCard() } }),
                            titleVisibility: .visible, presenting: memos.pickedCard) { card in
            Button("열기") { open(card.ref, resumesWriting: true) }
            // As the Mac's card menu: the file itself, for another app or a folder in 파일.
            if case .ready = memos.state(card.ref) {
                let url = memos.attachmentStore.url(for: card.ref)
                Button("복사") { UIPasteboard.general.itemProviders = [NSItemProvider(contentsOf: url)].compactMap { $0 } }
                Button("다른 이름으로 저장…") { saving = AttachedFile(url: url) }
            }
            Button("첨부 지우기", role: .destructive) { memos.removeAttachment(card) }
            Button("취소", role: .cancel) {}
        }
        .sheet(isPresented: $pickingTodo, onDismiss: { writing = true }) {
            TodoPickSheet(memos: memos) { pickingTodo = false }
        }
        // Files and pictures dropped on the memo go in as attachment cards, as the Mac's; a drag of
        // words is the editor's own.
        .onDrop(of: [.item], isTargeted: nil) { providers in
            let files = providers.filter { $0.registeredContentTypes.contains(where: Self.isFile) }
            guard memos.canEdit, !files.isEmpty else { return false }
            Task { await attachDropped(files) }
            return true
        }
        .photosPicker(isPresented: $pickingPhotos, selection: $photos, matching: .images)
        .onChange(of: photos) { _, items in attachPhotos(items) }
        .fileImporter(isPresented: $pickingFiles, allowedContentTypes: [.item], allowsMultipleSelection: true) { result in
            if case .success(let urls) = result { memos.attach(files: urls) }
        }
        .onChange(of: pickingPhotos || pickingFiles) { _, picking in if !picking { writing = true } }
        .fileExporter(isPresented: Binding(get: { saving != nil }, set: { if !$0 { saving = nil } }), document: saving,
                      contentType: .item, defaultFilename: saving?.url.lastPathComponent) { _ in
            saving = nil
            writing = true
        }
        .quickLookPreview($preview)
        .onChange(of: preview) { _, url in
            guard url == nil, resumesAfterPreview else { return }
            resumesAfterPreview = false
            writing = true
        }
        .onDisappear {
            // Only what this box opened: `writing` and `finding` are the owner's, and on the iPad a
            // box in another place may take them over at once (모아 보기's next memo, the layout switch).
            linking = nil
            memos.formulaDraft = nil
            memos.pickedCard = nil
            pickingTodo = false
            resumesAfterPreview = false
            memos.isFinding = false
            // Not left to the writing change: it may not run once the page is gone.
            memos.tidyChips()
            memos.flush()
        }
    }

    /// 찾기, or the format bar while writing.
    @ViewBuilder private var bar: some View {
        if finding {
            FindBar(memos: memos, replacing: $replacing) { closeFind() }
                .padding(.horizontal, Metrics.spaceM).padding(.vertical, Metrics.spaceXs)
                .background(Color.raised)
                .overlay(alignment: .top) { Rectangle().fill(.ink).frame(height: Metrics.line) }
        } else if writing {
            // Over the keyboard: the page's foot rises with it (the tab bar is away while writing).
            FormatBar(memos: memos, find: openFind, link: askForLink, photos: { pickingPhotos = memos.canEdit }, files: { pickingFiles = memos.canEdit },
                      todo: { pickingTodo = memos.canEdit })
                .padding(.vertical, Metrics.spaceXs)
                .background(Color.raised)
                .overlay(alignment: .top) { Rectangle().fill(.ink).frame(height: Metrics.line) }
        }
    }

    /// Writing, 찾기 and a link's address all end: the page went, or moved on.
    private func endEditing() {
        finding = false
        linking = nil
        memos.formulaDraft = nil
        memos.pickedCard = nil
        pickingTodo = false
        resumesAfterPreview = false
        writing = false
    }

    /// A card's file in Quick Look, when it is here; otherwise the memo says why.
    private func open(_ ref: MemoAttachments.Ref, resumesWriting: Bool) {
        guard let url = memos.file(ref) else { return }
        resumesAfterPreview = resumesWriting
        preview = url
    }

    /// The card's choices closed: writing goes on, or after Quick Look when it opened the file.
    private func closeCard() {
        memos.pickedCard = nil
        if !resumesAfterPreview { writing = true }
    }

    /// Dropped files and pictures: each copied out of the drag by its name, then attached as 첨부 › 파일 does.
    private func attachDropped(_ providers: [NSItemProvider]) async {
        // The memo it was dropped on; another opened meanwhile does not take the files.
        let note = memos.noteID
        let folder = URL.temporaryDirectory.appending(path: "dropped-\(UUID().uuidString)", directoryHint: .isDirectory)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var urls: [URL] = []
        for provider in providers {
            if let url = await Self.copy(provider, into: folder) { urls.append(url) }
        }
        defer { try? FileManager.default.removeItem(at: folder) }
        guard memos.noteID == note else { return }
        if urls.count < providers.count { memos.notice = "놓은 파일 중 일부를 넣지 못했어요." }
        memos.attach(files: urls)
    }

    /// A file's or a picture's own data: not words, rich text or a link, which the editor takes as letters.
    private nonisolated static func isFile(_ type: UTType) -> Bool {
        type.conforms(to: .data) && !type.conforms(to: .text) && !type.conforms(to: .url) && !type.conforms(to: .flatRTFD)
    }

    private static func copy(_ provider: NSItemProvider, into folder: URL) async -> URL? {
        guard let type = provider.registeredContentTypes.first(where: isFile) else { return nil }
        let suggested = provider.suggestedName
        return await withCheckedContinuation { done in
            _ = provider.loadFileRepresentation(for: type) { url, _, _ in
                guard let url else { return done.resume(returning: nil) }
                // The drag's name, with the file's own extension when the name has none.
                var name = suggested ?? url.deletingPathExtension().lastPathComponent
                if (name as NSString).pathExtension.isEmpty, !url.pathExtension.isEmpty { name += "." + url.pathExtension }
                let target = folder.appending(path: name)
                done.resume(returning: (try? FileManager.default.copyItem(at: url, to: target)) != nil ? target : nil)
            }
        }
    }

    /// 첨부 › 사진: the pictures' own data, named by their kind.
    private func attachPhotos(_ items: [PhotosPickerItem]) {
        guard !items.isEmpty else { return }
        photos = []
        Task {
            var pictures: [(data: Data, fileExtension: String)] = []
            for item in items {
                guard let data = try? await item.loadTransferable(type: Data.self) else { continue }
                pictures.append((data, item.supportedContentTypes.first?.preferredFilenameExtension ?? "jpg"))
            }
            memos.attach(pictures: pictures, failed: pictures.count < items.count)
        }
    }

    /// 찾기 from the format bar: the picked words within one line are looked for, as the Mac's ⌘F.
    private func openFind() {
        let picked = memos.selectedRange
        let letters = String(memos.text.characters) as NSString
        if picked.length > 0, NSMaxRange(picked) <= letters.length {
            let words = letters.substring(with: picked)
            if !words.contains(where: \.isNewline) { memos.findQuery = words }
        }
        finding = true
    }

    /// Esc or 닫기: the place shown is picked, and writing goes on there.
    private func closeFind() {
        if let place = memos.foundPlace?.range { memos.pick(place) }
        finding = false
        writing = true
    }

    /// 링크: the address asked for over the picked letters, or the link the caret is in.
    private func askForLink() {
        guard let target = memos.linkTarget() else {
            memos.notice = "링크는 한 줄, 한 칸 안의 글자에 넣을 수 있어요."
            return
        }
        linkText = target.address ?? ""
        linking = target
    }

    private func endLinking() {
        guard linking != nil else { return }
        linking = nil
        writing = true
    }

    private var placeholder: String {
        switch period.scope {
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
                    .contextMenu { if let id = tab.id { menu(tab, id: id, in: period) } }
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

    /// A tab's menu, as the Mac's: 이름 바꾸기, 앞으로·뒤로 옮기기, 메모 지우기 (asked first when
    /// it has words).
    @ViewBuilder private func menu(_ tab: PhoneMemos.Tab, id: UUID, in period: Period) -> some View {
        let ids = memos.tabs(for: period).compactMap(\.id)
        let index = ids.firstIndex(of: id) ?? 0
        Button("이름 바꾸기") {
            renameText = tab.name
            renaming = tab
        }
        if ids.count > 1 {
            Button("앞으로 옮기기") { memos.move(id, by: -1) }.disabled(index == 0 || !memos.canMove(id))
            Button("뒤로 옮기기") { memos.move(id, by: 1) }.disabled(index == ids.count - 1 || !memos.canMove(id))
        }
        Divider()
        Button("메모 지우기", role: .destructive) {
            if memos.asksToDelete(id) { deleting = tab } else { memos.delete(id) }
        }
    }

    private var editor: some View {
        MemoTextEditor(memos: memos, isFocused: $writing, inset: inset, fitsText: fitsText, minHeight: minHeight)
    }

    /// `12월 7일`, `12월 2주`, `12월`, for the waiting notice.
    private static func name(_ period: Period) -> String {
        DayFollow.title(period.start, scope: period.scope, calendar: period.calendar).main
    }
}

/// The bar over the keyboard, in the Mac's 서식 menu's order and words, scrolling sideways:
/// letters (굵게 … 수식 … 형광펜), lines (머리말 · 목록 · 정렬 · 서식 지우기), what goes in (할 일 칩,
/// 표, 첨부), then 찾기. A key is `key` (one change) or `menuKey` (a choice); a new one goes into its
/// group, and the bar only grows sideways.
private struct FormatBar: View {
    let memos: PhoneMemos
    let find: () -> Void
    let link: () -> Void
    let photos: () -> Void
    let files: () -> Void
    let todo: () -> Void
    @State private var canUndo = false
    @State private var canRedo = false

    var body: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 0) {
                // The text view's own undo: typing, the keys and every change made here (`PhoneMemos.apply`).
                undoKey("arrow.uturn.backward", label: "되돌리기", enabled: canUndo) { $0.undo() }
                undoKey("arrow.uturn.forward", label: "다시 하기", enabled: canRedo) { $0.redo() }
                rule
                // Letters.
                key("B", label: "굵게", on: memos.isOn(MemoAttributes.Bold.self)) { memos.toggle(MemoAttributes.Bold.self) }
                    .fontWeight(.bold)
                key("I", label: "기울임", on: memos.isOn(MemoAttributes.Italic.self)) { memos.toggle(MemoAttributes.Italic.self) }
                    .italic()
                key("U", label: "밑줄", on: memos.isOn(MemoAttributes.Underline.self)) { memos.toggle(MemoAttributes.Underline.self) }
                    .underline()
                key("S", label: "취소선", on: memos.isOn(MemoAttributes.Strike.self)) { memos.toggle(MemoAttributes.Strike.self) }
                    .strikethrough()
                key("{ }", label: "코드", on: memos.isCode) { memos.toggleCode() }
                    .fontDesign(.monospaced)
                key("fx", label: "수식") { memos.askForFormula() }
                    .italic().fontDesign(.serif)
                key(image: "link", label: "링크", action: link)
                inkMenu
                highlightMenu
                rule
                // Lines.
                paragraphMenu
                listMenu
                alignMenu
                key(image: "eraser", label: "서식 지우기") { memos.clearFormatting() }
                rule
                // What goes in. A tap makes the line a ToDo of the memo's period; holding offers its
                // week or month, as the Mac's ⌘⇧T.
                Menu {
                    if let memo = memos.period {
                        ForEach(TodoTargets.choices(for: memo)) { target in
                            Button("\(target.name) · \(target.detail)") { memos.makeTodo(in: target.period) }
                        }
                    }
                } label: { face("", image: "square", on: false) } primaryAction: { memos.makeTodo() }
                    .buttonStyle(.plain)
                    .accessibilityLabel("할 일로 만들기")
                key(image: "checklist", label: "할 일 가져오기", action: todo)
                key(image: "clock", label: "시각 넣기") { memos.insertTime() }
                if memos.caretInTable {
                    // On the phone's keyboard there is no Tab: this is it, the next cell (a new row after the last).
                    key(image: "arrow.right.to.line", label: "다음 칸") { _ = memos.press(.tab) }
                    tableMenu
                } else {
                    key(image: "tablecells", label: "표 넣기") { memos.table(.insert) }
                }
                menuKey(image: "paperclip", label: "첨부", on: false) {
                    Button("사진", systemImage: "photo", action: photos)
                    Button("파일", systemImage: "doc", action: files)
                }
                rule
                key(image: "magnifyingglass", label: "찾기", action: find)
            }
            .padding(.horizontal, Metrics.spaceS)
        }
        .scrollIndicators(.hidden)
        .onAppear(perform: refreshUndo)
        .onChange(of: memos.editorVersion) { refreshUndo() }
        .onReceive(NotificationCenter.default.publisher(for: .NSUndoManagerCheckpoint)) { _ in refreshUndo() }
        .onReceive(NotificationCenter.default.publisher(for: .NSUndoManagerDidUndoChange)) { _ in refreshUndo() }
        .onReceive(NotificationCenter.default.publisher(for: .NSUndoManagerDidRedoChange)) { _ in refreshUndo() }
    }

    private func refreshUndo() {
        // After the change that posted this has finished (a removed history posts nothing).
        DispatchQueue.main.async {
            let manager = memos.undoManager?()
            canUndo = manager?.canUndo == true
            canRedo = manager?.canRedo == true
        }
    }

    private func undoKey(_ image: String, label: String, enabled: Bool, _ step: @escaping (UndoManager) -> Void) -> some View {
        Button {
            // A syllable still being composed goes in first, so it is undone as a whole.
            memos.commitEditor?()
            if let manager = memos.undoManager?() { step(manager) }
            refreshUndo()
        } label: { face("", image: image, on: false, color: enabled ? nil : .inkFaint) }
            .buttonStyle(.plain)
            .disabled(!enabled)
            .accessibilityLabel(label)
    }

    /// In a table: its rows, columns and the table itself, as the Mac's right-click menu.
    private var tableMenu: some View {
        menuKey(image: "tablecells", label: "표", on: false) {
            Button("위에 행 넣기") { memos.table(.rowAbove) }
            Button("아래에 행 넣기") { memos.table(.rowBelow) }
            Button("왼쪽에 열 넣기") { memos.table(.columnLeft) }
            Button("오른쪽에 열 넣기") { memos.table(.columnRight) }
            Divider()
            Button("행 지우기") { memos.table(.deleteRow) }
            // Two columns are the least a table keeps.
            Button("열 지우기") { memos.table(.deleteColumn) }.disabled(memos.tableColumns <= MemoTables.leastColumns)
            Divider()
            Button("표를 글로 바꾸기") { memos.tableToText() }
            Button("표 지우기", role: .destructive) { memos.table(.deleteTable) }
        }
    }

    /// 제목 · 머리말 · 부머리말 · 본문 (the Mac's ⌥⌘1–3, ⌥⌘0).
    private var paragraphMenu: some View {
        let now = memos.paragraph
        return menuKey("H", label: "문단 모양", on: now != nil) {
            choice("제목", on: now == .title) { memos.setParagraph(.title) }
            choice("머리말", on: now == .heading) { memos.setParagraph(.heading) }
            choice("부머리말", on: now == .sub) { memos.setParagraph(.sub) }
            choice("본문", on: now == nil) { memos.setParagraph(nil) }
        }
    }

    private var listMenu: some View {
        let kind = memos.listKind
        return menuKey(image: "list.bullet", label: "목록", on: kind != nil) {
            choice("글머리 기호 목록", on: kind == .bullet) { memos.setList(.bullet) }
            choice("대시 목록", on: kind == .dash) { memos.setList(.dash) }
            choice("번호 목록", on: kind == .number) { memos.setList(.number) }
            choice("인용문", on: false) { memos.setList(.quote) }
            Divider()
            Button("들여쓰기") { memos.indentLines(by: 1) }
            Button("내어쓰기") { memos.indentLines(by: -1) }
        }
    }

    private var alignMenu: some View {
        let now = memos.align
        return menuKey(image: now == .center ? "text.aligncenter" : now == .right ? "text.alignright" : "text.alignleft", label: "정렬", on: now != nil) {
            choice("왼쪽 정렬", on: now == nil) { memos.setAlign(nil) }
            choice("가운데 정렬", on: now == .center) { memos.setAlign(.center) }
            choice("오른쪽 정렬", on: now == .right) { memos.setAlign(.right) }
        }
    }

    /// 글자색: 기본 and the palette's nine (`c`).
    private var inkMenu: some View {
        let ink = memos.shared(MemoAttributes.Ink.self)
        return menuKey("가", label: "글자색", on: false, color: ink?.ink) {
            choice("기본", on: ink == nil) { memos.set(MemoAttributes.Ink.self, nil) }
            ForEach(Palette.allCases, id: \.self) { palette in
                choice(palette.name, on: ink == palette) { memos.set(MemoAttributes.Ink.self, palette) }
            }
        }
    }

    /// 형광펜: 없음 and the palette's nine (`h`).
    private var highlightMenu: some View {
        let highlight = memos.shared(MemoAttributes.Highlight.self)
        return menuKey(image: "highlighter", label: "형광펜", on: false, ground: highlight?.tint) {
            choice("형광펜 없음", on: highlight == nil) { memos.set(MemoAttributes.Highlight.self, nil) }
            ForEach(Palette.allCases, id: \.self) { palette in
                choice(palette.name, on: highlight == palette) { memos.set(MemoAttributes.Highlight.self, palette) }
            }
        }
    }

    private var rule: some View {
        Rectangle().fill(.shade).frame(width: Metrics.line, height: 18).padding(.horizontal, Metrics.spaceXs)
    }

    private func choice(_ name: String, on: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            if on { Label(name, systemImage: "checkmark") } else { Text(name) }
        }
    }

    private func face(_ text: String, image: String?, on: Bool, color: Color? = nil, ground: Color? = nil) -> some View {
        Group {
            if let image { Image(systemName: image).font(.system(size: 15)) } else { Text(text).font(.system(size: 15, weight: .semibold)) }
        }
        .foregroundStyle(on ? Color.onInk : color ?? Color.ink)
        .frame(width: 40, height: 34)
        .background(on ? Color.ink : ground ?? Color.clear)
        .contentShape(Rectangle())
    }

    private func key(_ text: String = "", image: String? = nil, label: String, on: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) { face(text, image: image, on: on) }
            .buttonStyle(.plain)
            .accessibilityLabel(label)
            .accessibilityAddTraits(on ? .isSelected : [])
    }

    private func menuKey<Items: View>(_ text: String = "", image: String? = nil, label: String, on: Bool, color: Color? = nil, ground: Color? = nil,
                                      @ViewBuilder items: () -> Items) -> some View {
        Menu { items() } label: { face(text, image: image, on: on, color: color, ground: ground) }
            .buttonStyle(.plain)
            .accessibilityLabel(label)
    }
}

/// 찾기 over the keyboard: the words looked for, `3/7`, 이전 · 다음, the replace row (바꿀 글,
/// 바꾸기, 모두 N) and 닫기, as the Mac's find box (`MemoFind`).
private struct FindBar: View {
    @Bindable var memos: PhoneMemos
    @Binding var replacing: Bool
    let close: () -> Void
    private enum Field: Hashable { case find, replace }
    @FocusState private var focused: Field?

    var body: some View {
        VStack(spacing: Metrics.spaceXs) {
            HStack(spacing: Metrics.spaceXs) {
                TextField("찾을 글", text: $memos.findQuery)
                    .textFieldStyle(.plain)
                    .focused($focused, equals: .find)
                    .submitLabel(.next)
                    .onSubmit { memos.stepFound(1); focused = .find }
                    .drawnField(.box, focused: focused == .find)
                    .accessibilityLabel("찾을 글")
                Text(memos.findCount).font(.system(size: 12)).monospacedDigit().foregroundStyle(.inkSoft)
                    .frame(minWidth: 36)
                icon("chevron.up", "이전") { memos.stepFound(-1) }
                icon("chevron.down", "다음") { memos.stepFound(1) }
                if memos.canEdit {
                    icon("arrow.left.arrow.right", replacing ? "바꾸기 닫기" : "바꾸기", on: replacing) {
                        replacing.toggle()
                        focused = replacing ? .replace : .find
                    }
                }
                icon("xmark", "닫기", action: close)
            }
            if replacing && memos.canEdit {
                HStack(spacing: Metrics.spaceS) {
                    TextField("바꿀 글", text: $memos.findReplacement)
                        .textFieldStyle(.plain)
                        .focused($focused, equals: .replace)
                        .drawnField(.box, focused: focused == .replace)
                        .accessibilityLabel("바꿀 글")
                    Button("바꾸기") { memos.replaceFound() }
                        .buttonStyle(DrawnButtonStyle(.plain))
                        .disabled(memos.foundPlace == nil)
                    Button("모두 \(memos.found.count)") { memos.replaceAllFound() }
                        .buttonStyle(DrawnButtonStyle(.plain))
                        .disabled(memos.found.isEmpty)
                        .accessibilityLabel("모두 바꾸기, \(memos.found.count)곳")
                }
            }
        }
        .onAppear { focused = replacing && memos.canEdit ? .replace : .find }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("메모에서 찾기")
    }

    private func icon(_ image: String, _ label: String, on: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: image).font(.system(size: 15))
                .foregroundStyle(on ? Color.onInk : Color.ink)
                .frame(width: 34, height: 34)
                .background(on ? Color.ink : Color.clear)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

// MARK: - Reading

/// A memo as the Mac draws it, read-only: lines in the memo's formatting, timeline lines with the
/// time in its own column, table rows on a grid, attachments as cards, chips that tick, links that open.
struct MemoReader: View {
    let text: AttributedString
    let placeholder: String
    /// Scrolls inside its own height (the page); off, it is as tall as its text, and never shorter
    /// than `minHeight` (the iPad's panel).
    var scrolls = true
    var minHeight: CGFloat = 0
    /// From its sides to the letters, as the editor's (`MemoTextEditor.inset`).
    var inset = Metrics.spaceXl
    let startWriting: () -> Void
    let toggleChip: (MemoTodo) -> Void
    /// A sideways swipe: the period before or after.
    let step: (Int) -> Void
    /// A card's line under its name, and opening its file.
    let status: (MemoAttachments.Ref) -> String
    let open: (MemoAttachments.Ref) -> Void
    /// The tables on screen, which scroll sideways themselves, by block.
    @State private var tables: [Int: CGRect] = [:]
    private nonisolated static let space = "memoReader"

    var body: some View {
        Group {
            if scrolls {
                // The width the page gives, never the letters': a line that cannot wrap would
                // otherwise widen the whole page (the screen, or the iPad's panel).
                GeometryReader { geo in
                    ScrollView { lines.frame(width: geo.size.width, alignment: .leading) }
                }
            } else {
                lines.frame(maxWidth: .infinity, minHeight: minHeight, alignment: .topLeading)
            }
        }
        // Links in the memo's ink, with their underline, not the system's blue.
        .tint(.ink)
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

    private var lines: some View {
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
                case .attachment(let ref): AttachmentCard(ref: ref, status: status(ref)) { open(ref) }
                }
            }
        }
        .padding(.horizontal, inset)
        .padding(.vertical, Metrics.spaceM + 2)
    }

    @ViewBuilder private func lineView(_ line: AttributedSubstring) -> some View {
        let words = String(line.characters)
        if let todo = line.runs.lazy.compactMap({ $0[MemoAttributes.Todo.self] }).first {
            HStack(spacing: Metrics.spaceS) {
                Button { toggleChip(todo) } label: { CheckBox(isOn: todo.isDone, size: 15) }
                    .buttonStyle(.plain)
                    .accessibilityLabel(todo.isDone ? "완료 취소" : "완료")
                Text(Self.linked(AttributedString(line.dropFirstBox())))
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
                Text(Self.linked(AttributedString(line.dropFirst(length + 1))))
            }
            .frame(minHeight: TextStyle.memo.lineHeight)
        } else if let latex = MemoMath.displayLaTeX(words), let image = Self.formula(latex, display: true) {
            // A `$$ ` line: its formula drawn, centred, as the Mac draws it; one wider than the page
            // shrinks to fit, or it would widen the whole page past the screen.
            Image(uiImage: image).resizable().scaledToFit().frame(maxWidth: image.size.width)
                .frame(maxWidth: .infinity).padding(.vertical, Metrics.spaceXxs)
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
                result = result + Text(Self.linked(letters))
            }
            latex = ""
        }
        for run in line.runs {
            if run[MemoAttributes.Math.self] == true {
                if !plain.characters.isEmpty { result = result + Text(Self.linked(plain)); plain = AttributedString() }
                latex += String(line[run.range].characters)
            } else {
                flushFormula()
                plain += AttributedString(line[run.range])
            }
        }
        flushFormula()
        if !plain.characters.isEmpty { result = result + Text(Self.linked(plain)) }
        return result
    }

    /// The memo's look, and a link that opens on a tap (SwiftUI's `openURL`: the browser, or Mail
    /// for `mailto:`), only to an address a link may hold (`MemoLinks.stored`).
    private static func linked(_ letters: AttributedString) -> AttributedString {
        var letters = MemoStyle.rendered(letters)
        for run in letters.runs {
            guard let address = run[MemoAttributes.Link.self].flatMap(MemoLinks.stored), let url = URL(string: address) else { continue }
            letters[run.range].link = url
        }
        return letters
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

/// An attached file by name, with its size or how it stands; a tap opens it (Quick Look).
private struct AttachmentCard: View {
    let ref: MemoAttachments.Ref
    let status: String
    let open: () -> Void

    var body: some View {
        Button(action: open) {
            HStack(spacing: Metrics.spaceL) {
                Text(ref.fileExtension.uppercased().prefix(4)).font(.system(size: 11)).foregroundStyle(.inkSoft)
                    .frame(width: 28, height: 34)
                    .background(Color.raised)
                    .overlay(Rectangle().strokeBorder(.shade, lineWidth: Metrics.line))
                VStack(alignment: .leading, spacing: 2) {
                    Text(ref.name).font(.system(size: 13)).lineLimit(1)
                    Text(status).font(.system(size: 11)).monospacedDigit().foregroundStyle(.inkSoft).lineLimit(1)
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, Metrics.spaceM + 2).padding(.vertical, Metrics.spaceM)
            .overlay(Rectangle().strokeBorder(.shade, lineWidth: Metrics.line))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .padding(.top, Metrics.spaceS)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("첨부 \(ref.name), \(status)")
        .accessibilityHint("열기")
    }
}

/// 수식 넣기·고치기: LaTeX typed, drawn under it as it will show (`FormulaPicture`) or why it
/// cannot be, as the Mac's peek. A new one goes in the line's letters or on a `$$ ` line of its own.
private struct FormulaSheet: View {
    @State var draft: PhoneMemos.FormulaDraft
    let put: (PhoneMemos.FormulaDraft) -> Void
    @Environment(\.dismiss) private var dismiss
    @FocusState private var focused: Bool

    private var latex: String { MemoMath.oneLine(draft.latex) }

    var body: some View {
        VStack(alignment: .leading, spacing: Metrics.spaceL) {
            HStack {
                Button("취소") { dismiss() }.buttonStyle(DrawnButtonStyle(.plain))
                Spacer()
                Text(draft.editing == nil ? "수식 넣기" : "수식 고치기").font(.system(size: 15, weight: .semibold))
                Spacer()
                Button(draft.editing == nil ? "넣기" : "고치기", action: done).buttonStyle(DrawnButtonStyle(.primary)).disabled(latex.isEmpty)
            }
            if draft.editing == nil {
                SegmentedTabs([(false, "글 속에"), (true, "한 줄로")], selection: $draft.isDisplay).font(.system(size: 12))
            }
            TextField("LaTeX", text: $draft.latex, prompt: Text(verbatim: "\\frac{a}{b}"))
                .textFieldStyle(.plain)
                .font(.system(size: 15, design: .monospaced))
                .textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.asciiCapable)
                .submitLabel(.done).onSubmit { if !latex.isEmpty { done() } }
                .focused($focused)
                .drawnField(.box, focused: focused)
                .accessibilityLabel("LaTeX")
            picture.frame(maxWidth: .infinity, minHeight: 44)
            if draft.editing != nil {
                Button("수식 지우기") {
                    draft.latex = ""
                    done()
                }
                .buttonStyle(DrawnButtonStyle(.dangerText))
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, Metrics.spaceXl).padding(.top, Metrics.spaceL)
        .foregroundStyle(.ink)
        .tint(.ink)
        .presentationDetents([.medium])
        .presentationDragIndicator(.visible)
        .presentationBackground(Color.paper)
        .presentationCornerRadius(0)
        .overlay(alignment: .top) { Rectangle().fill(.ink).frame(height: Metrics.lineSpine) }
        .onAppear { focused = true }
    }

    private func done() {
        put(draft)
        dismiss()
    }

    /// The formula as it will be drawn, why it cannot be, or a hint while it is empty.
    @ViewBuilder private var picture: some View {
        let size: CGFloat = draft.isDisplay ? 19 : 16
        if latex.isEmpty {
            Text("LaTeX로 수식을 써요").font(.system(size: 12)).foregroundStyle(.inkSoft)
        } else if case .failure(let unreadable) = FormulaPicture.shape(latex, size: size, display: draft.isDisplay) {
            VStack(spacing: Metrics.spaceXxs) {
                Text("수식을 읽을 수 없어요").font(.system(size: 12))
                Text(unreadable.reason).font(.system(size: 12)).foregroundStyle(.inkSoft)
            }
        } else if let image = FormulaPicture.image(latex, size: size, display: draft.isDisplay, color: UIColor(Color.ink)) {
            Image(uiImage: image).accessibilityLabel("수식 \(latex)")
        }
    }
}

/// An attached file handed to 파일 as it is (`fileExporter`); it is never read back.
struct AttachedFile: FileDocument {
    static let readableContentTypes: [UTType] = [.item]
    let url: URL

    init(url: URL) { self.url = url }

    init(configuration: ReadConfiguration) throws { throw CocoaError(.fileReadUnsupportedScheme) }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        try FileWrapper(url: url)
    }
}

/// 할 일 가져오기…, as the Mac's `[[` box: ToDos found by their words, or a new one with them, to
/// go in at the caret as a chip.
private struct TodoPickSheet: View {
    let memos: PhoneMemos
    let close: () -> Void
    @State private var query = ""
    @FocusState private var focused: Bool

    var body: some View {
        let found = memos.todos.search(query)
        VStack(alignment: .leading, spacing: 0) {
            TextField("할 일 찾기", text: $query)
                .textFieldStyle(.plain)
                .font(.system(size: 17))
                .focused($focused)
                .padding(Metrics.spaceL)
                .overlay(alignment: .bottom) { Rectangle().fill(.ink).frame(height: Metrics.line) }
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    ForEach(found, id: \.id) { item in
                        row(item.title, detail: item.isDone ? "완료" : nil) { put(item.id) }
                    }
                    let typed = query.trimmingCharacters(in: .whitespaces)
                    if !typed.isEmpty, let period = memos.period {
                        row("‘\(typed)’ 새 할 일로 넣기", detail: TodoNames.short(period)) {
                            memos.flush()
                            if let item = memos.todos.add(typed, to: period, sourceNoteID: memos.noteID) { put(item.id) }
                        }
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationBackground(Color.paper)
        .onAppear { focused = true }
    }

    private func row(_ title: String, detail: String?, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Text(title).font(.system(size: 15)).foregroundStyle(.ink).lineLimit(2)
                Spacer(minLength: Metrics.spaceM)
                if let detail { Text(detail).font(.system(size: 13)).foregroundStyle(.inkSoft) }
            }
            .padding(.horizontal, Metrics.spaceL).padding(.vertical, Metrics.spaceM)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private func put(_ id: UUID) {
        close()
        memos.insertChip(id)
    }
}
