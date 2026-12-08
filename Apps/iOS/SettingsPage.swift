import AuthenticationServices
import SwiftUI
import UniformTypeIdentifiers
import SimplifyKit

/// 설정: calendar accounts, where memos and ToDos sync, and the two shared view settings
/// (docs/MOBILE_SCREENS.md §1.6).
struct SettingsPage: View {
    @Bindable var model: PhoneModel
    @Bindable var calendars: CalendarController
    let sync: PhoneSync
    let memos: PhoneMemos
    @Environment(\.webAuthenticationSession) private var webAuth
    @State private var pickingFolder = false
    @State private var choosingDriveAccount = false
    @State private var addingICloud = false
    /// The Apple ID of an iCloud account being connected again; it stays as it is in the sheet.
    @State private var reconnectingAppleID: String?
    @State private var shownAccount: CalendarController.Account?

    var body: some View {
        VStack(spacing: 0) {
            PageHeader {
                Text("설정").font(.display(22))
            } trailing: {
                EmptyView()
            }
            .padding(.vertical, Metrics.spaceXs + 1)
            Spine()
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    group("캘린더 계정")
                    ForEach(calendars.accounts.filter { $0.provider != .reminders }) { account in
                        HStack(spacing: Metrics.spaceM) {
                            Button { shownAccount = account } label: { accountRow(account) }.buttonStyle(.plain)
                            if account.status == .needsReauth {
                                Button("다시 연결") { reconnect(account) }
                                    .buttonStyle(DrawnButtonStyle(.primary))
                                    .disabled(account.provider == .google && !calendars.canUseGoogle || calendars.addState == .signingIn)
                            }
                        }
                        .settingsRow()
                    }
                    addRows
                    group("메모·할 일 동기화")
                    syncRows
                    group("보기")
                    settingRow("주 시작 요일") {
                        SegmentedTabs([(1, "일"), (2, "월")], selection: $model.weekStart).font(.system(size: 13))
                    }
                    settingRow("색 대신 무늬도 보기") { InkToggle(isOn: $model.showsPatterns, label: "색 대신 무늬도 보기") }
                    group("새 일정")
                    settingRow("기본 캘린더") { newEventCalendarMenu }
                }
                .padding(.bottom, Metrics.spaceXxxl)
            }
        }
        .fileImporter(isPresented: $pickingFolder, allowedContentTypes: [.folder]) { result in
            if case .success(let url) = result { sync.use(url) }
        }
        .confirmationDialog("Google Drive에 쓸 계정", isPresented: $choosingDriveAccount, titleVisibility: .visible) {
            ForEach(googleAccounts) { account in
                Button(account.email) { useDrive((account.id, account.email)) }
            }
            Button("다른 계정으로 로그인") { useDrive(nil) }
        }
        .sheet(isPresented: $addingICloud) { ICloudSheet(calendars: calendars, knownAppleID: reconnectingAppleID) }
        .sheet(item: $shownAccount) { account in AccountSheet(account: account, calendars: calendars) }
        #if DEBUG && targetEnvironment(simulator)
        .task { if PhoneSample.shot == "icloud" { addingICloud = true } }
        #endif
    }

    // MARK: Accounts

    private func accountRow(_ account: CalendarController.Account) -> some View {
        HStack(spacing: Metrics.spaceM + 2) {
            Text(account.provider == .google ? "G" : "i").font(.system(size: 12, weight: .semibold))
                .frame(width: 26, height: 26)
                .overlay(Rectangle().strokeBorder(.ink, lineWidth: Metrics.line))
            VStack(alignment: .leading, spacing: 1) {
                Text(account.provider == .icloud ? "iCloud" : account.email).font(.system(size: 15))
                Text(accountDetail(account)).font(.system(size: 12)).foregroundStyle(.inkSoft)
            }
            Spacer()
            if account.status != .needsReauth { Text("›").font(.system(size: 13)).foregroundStyle(.inkSoft) }
        }
        .contentShape(Rectangle())
    }

    /// As the Mac's 다시 연결: Google signs in again to the same account, iCloud asks for a new
    /// app-specific password under the same Apple ID.
    private func reconnect(_ account: CalendarController.Account) {
        switch account.provider {
        case .google:
            Task {
                await calendars.addGoogleAccount(loginHint: account.email) { url, scheme in
                    try await webAuth.authenticate(using: url, callbackURLScheme: scheme, preferredBrowserSession: .shared)
                }
            }
        case .icloud:
            reconnectingAppleID = account.email
            addingICloud = true
        case .reminders: break
        }
    }

    /// 마지막으로 쓴 캘린더, or one of the calendars a new event can go to (the Mac's 설정 › 일반 › 새 일정).
    private var newEventCalendarMenu: some View {
        let chosen = calendars.chosenNewEventSource
        let shown = chosen ?? calendars.defaultSourceForNewEvent.flatMap { calendars.sources[$0] }
        return Menu {
            Button { calendars.preferredNewEventSource = nil } label: {
                if chosen == nil { Label("마지막으로 쓴 캘린더", systemImage: "checkmark") } else { Text("마지막으로 쓴 캘린더") }
            }
            ForEach(calendars.writableSources, id: \.0.id) { account, sources in
                Section("\(account.provider.label) · \(account.email)") {
                    ForEach(sources) { source in
                        Button { calendars.preferredNewEventSource = source.id } label: {
                            if chosen?.id == source.id { Label(source.name, systemImage: "checkmark") } else { Text(source.name) }
                        }
                    }
                }
            }
        } label: {
            HStack(spacing: Metrics.spaceS) {
                if let shown { Mark(shown.look.ink, size: 10, outlined: false, shape: shown.look.shape) }
                Text(chosen?.name ?? "마지막으로 쓴 캘린더").font(.system(size: 15)).lineLimit(1)
                Text("›").font(.system(size: 13)).foregroundStyle(.inkSoft)
            }
            .foregroundStyle(.ink)
        }
        .disabled(calendars.writableSources.isEmpty)
        .accessibilityLabel("기본 캘린더")
    }

    private func accountDetail(_ account: CalendarController.Account) -> String {
        if account.status == .needsReauth { return "다시 연결해야 해요" }
        if let problem = calendars.problems[account.id] { return problem }
        let kind = account.provider == .google ? "Google · " : ""
        if case .offline(let last) = calendars.status {
            return kind + "오프라인" + (last.map { " · \(DateText.shortClock($0, calendar: model.calendar))에 맞췄어요" } ?? "")
        }
        return kind + "캘린더 \(account.calendarCount)개"
    }

    @ViewBuilder private var addRows: some View {
        Button { addGoogle() } label: {
            Text("+ Google 계정 추가").font(.system(size: 15)).foregroundStyle(calendars.canUseGoogle ? Color.ink : Color.inkFaint)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, Metrics.spaceXl).padding(.top, Metrics.spaceM + 2)
                .padding(.bottom, calendars.canUseGoogle ? Metrics.spaceM + 2 : 0)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!calendars.canUseGoogle || calendars.addState == .signingIn)
        // Outside the button, so the reason reads in soft ink rather than the disabled faint.
        Group {
            if !calendars.canUseGoogle {
                Text("이 빌드에는 iPhone용 Google 로그인 정보가 없어서 Google 캘린더를 연결할 수 없어요.")
                    .font(.system(size: 12)).foregroundStyle(.inkSoft)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, Metrics.spaceXl).padding(.bottom, Metrics.spaceM + 2)
            }
        }
        .overlay(alignment: .bottom) { Rectangle().fill(.shadeSoft).frame(height: Metrics.line) }
        Button { reconnectingAppleID = nil; addingICloud = true } label: {
            Text("+ iCloud 계정 추가").font(.system(size: 15)).frame(maxWidth: .infinity, alignment: .leading).settingsRow()
        }
        .buttonStyle(.plain)
        addStatus
    }

    @ViewBuilder private var addStatus: some View {
        switch calendars.addState {
        case .idle: EmptyView()
        case .signingIn: status("로그인하는 중…")
        case .importing(let email): status("\(email)의 캘린더를 가져오는 중…")
        case .done(let email, let count): status("\(email) · 캘린더 \(count)개를 가져왔어요")
        case .failed(let message): NoticeBar(message).padding(.horizontal, Metrics.spaceXl).padding(.vertical, Metrics.spaceS)
        }
    }

    private func status(_ text: String) -> some View {
        Text(text).font(.system(size: 12)).foregroundStyle(.inkSoft).padding(.horizontal, Metrics.spaceXl).padding(.vertical, Metrics.spaceS)
    }

    private func addGoogle() {
        Task {
            await calendars.addGoogleAccount { url, scheme in
                try await webAuth.authenticate(using: url, callbackURLScheme: scheme, preferredBrowserSession: .shared)
            }
        }
    }

    // MARK: Sync

    @ViewBuilder private var syncRows: some View {
        // Not while signing in: the sign-in finishing would connect Google Drive over what was picked.
        radio("끄기", detail: "이 아이폰에만 둬요", isOn: !sync.isOn) { sync.disconnect() }
            .disabled(sync.isSigningIn)
        radio("iCloud Drive", detail: iCloudDetail, isOn: sync.folderName != nil) { pickingFolder = true }
            .disabled(!memos.isSaved || sync.isSigningIn)
        // As a calendar account's row: 다시 연결 beside it when Google wants the sign-in again.
        HStack(spacing: Metrics.spaceM) {
            Button(action: chooseDrive) { radioFace("Google Drive", detail: driveDetail, isOn: sync.driveEmail != nil) }
                .buttonStyle(.plain)
                .accessibilityAddTraits(sync.driveEmail != nil ? .isSelected : [])
                .disabled(!memos.isSaved || !calendars.canUseGoogle || sync.isSigningIn)
            if sync.problem?.needsSignIn == true {
                Button("다시 연결") { useDrive(nil, loginHint: sync.driveEmail) }
                    .buttonStyle(DrawnButtonStyle(.primary))
                    .disabled(sync.isSigningIn)
            }
        }
        .settingsRow()
        if let message = sync.signInProblem {
            NoticeBar(message).padding(.horizontal, Metrics.spaceXl).padding(.vertical, Metrics.spaceS)
        }
        // A sign-in that failed for the reason the last pass did says it once.
        if let problem = sync.problem, problem.message != sync.signInProblem {
            if sync.driveEmail != nil {
                NoticeBar(problem.message).padding(.horizontal, Metrics.spaceXl).padding(.vertical, Metrics.spaceS)
            } else {
                NoticeBar(problem.message, action: (label: "폴더 고르기", perform: { pickingFolder = true }))
                    .padding(.horizontal, Metrics.spaceXl).padding(.vertical, Metrics.spaceS)
            }
        }
        Text("모든 기기가 같은 저장소를 골라야 서로 보여요. Android는 Google Drive만 쓸 수 있어요.")
            .font(.system(size: 12)).foregroundStyle(.inkSoft)
            .padding(.horizontal, Metrics.spaceXl).padding(.vertical, Metrics.spaceM)
        if !memos.isSaved {
            NoticeBar("메모 저장소를 열지 못해서 이번에는 저장하지도, 맞추지도 않아요.").padding(.horizontal, Metrics.spaceXl)
        }
    }

    private var iCloudDetail: String {
        guard let name = sync.folderName else { return "폴더를 골라서 맞춰요" }
        return syncDetail(name)
    }

    private var driveDetail: String {
        if sync.isSigningIn { return "로그인하는 중…" }
        guard let email = sync.driveEmail else {
            return calendars.canUseGoogle ? "Google 계정의 앱 전용 공간" : "이 빌드에는 Google 로그인 정보가 없어요"
        }
        return syncDetail(email)
    }

    private func syncDetail(_ name: String) -> String {
        if sync.isSyncing { return "\(name) · 맞추는 중…" }
        guard let last = sync.lastSyncedAt else { return name }
        return "\(name) · \(DateText.shortClock(last, calendar: model.calendar))에 맞췄어요"
    }

    private var googleAccounts: [CalendarController.Account] { calendars.accounts.filter { $0.provider == .google } }

    /// Which account: a connected Google calendar account or another; with none, straight to sign-in.
    private func chooseDrive() {
        if googleAccounts.isEmpty { useDrive(nil) } else { choosingDriveAccount = true }
    }

    private func useDrive(_ account: (id: String, email: String)?, loginHint: String? = nil) {
        Task {
            await sync.useDrive(account, loginHint: loginHint) { url, scheme in
                try await webAuth.authenticate(using: url, callbackURLScheme: scheme, preferredBrowserSession: .shared)
            }
        }
    }

    private func radio(_ title: String, detail: String, isOn: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) { radioFace(title, detail: detail, isOn: isOn).settingsRow() }
            .buttonStyle(.plain)
            .accessibilityAddTraits(isOn ? .isSelected : [])
    }

    private func radioFace(_ title: String, detail: String, isOn: Bool) -> some View {
        HStack(spacing: Metrics.spaceM + 2) {
            Circle().strokeBorder(Color.ink, lineWidth: Metrics.lineBox).frame(width: 18, height: 18)
                .overlay { if isOn { Circle().fill(.ink).frame(width: 8, height: 8) } }
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(.system(size: 15))
                Text(detail).font(.system(size: 12)).foregroundStyle(.inkSoft).monospacedDigit()
            }
            Spacer()
        }
        .contentShape(Rectangle())
    }

    // MARK: Parts

    private func group(_ title: String) -> some View {
        Text(title).font(.system(size: 12, weight: .semibold)).foregroundStyle(.inkSoft)
            .padding(.horizontal, Metrics.spaceXl).padding(.top, Metrics.spaceL).padding(.bottom, Metrics.spaceXs)
            .accessibilityAddTraits(.isHeader)
    }

    private func settingRow<Control: View>(_ title: String, @ViewBuilder control: () -> Control) -> some View {
        HStack {
            Text(title).font(.system(size: 15))
            Spacer()
            control()
        }
        .settingsRow()
    }
}

private extension View {
    func settingsRow() -> some View {
        padding(.horizontal, Metrics.spaceXl)
            .padding(.vertical, Metrics.spaceM + 2)
            .frame(minHeight: 46)
            .contentShape(Rectangle())
            .overlay(alignment: .bottom) { Rectangle().fill(.shadeSoft).frame(height: Metrics.line) }
    }
}


/// An account's calendars, each shown or hidden and drawn in its own colour and shape, and 연결 끊기.
private struct AccountSheet: View {
    let account: CalendarController.Account
    let calendars: CalendarController
    @Environment(\.dismiss) private var dismiss
    @State private var confirming = false
    /// The calendar whose colours and shapes are open under it.
    @State private var styling: String?

    var body: some View {
        let sources = calendars.sourcesByAccount.first { $0.0.id == account.id }?.1 ?? []
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text(account.provider == .icloud ? "iCloud" : account.email).font(.display(20))
                Spacer()
                Button("닫기") { dismiss() }.buttonStyle(DrawnButtonStyle(.plain))
            }
            .padding(Metrics.spaceXl)
            Spine()
            ScrollView {
                VStack(spacing: 0) {
                    ForEach(sources) { source in
                        HStack(spacing: Metrics.spaceM + 2) {
                            // A holiday calendar stays red words; its look is not the person's to pick.
                            Button { withAnimation(.easeOut(duration: Metrics.motionQuick)) { styling = styling == source.id ? nil : source.id } } label: {
                                HStack(spacing: Metrics.spaceM + 2) {
                                    Mark(source.look.ink, size: 10, outlined: false, shape: source.look.shape)
                                    VStack(alignment: .leading, spacing: 1) {
                                        Text(source.name).font(.system(size: 15))
                                        if !source.isHoliday { Text(source.styleLabel).font(.system(size: 12)).foregroundStyle(.inkSoft) }
                                    }
                                    Spacer()
                                }
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .disabled(source.isHoliday)
                            .accessibilityLabel("\(source.name) 색과 모양")
                            .accessibilityValue(source.styleLabel)
                            InkToggle(isOn: Binding(get: { source.isVisible }, set: { calendars.setVisible(source.id, $0) }), label: "\(source.name) 보이기")
                        }
                        .settingsRow()
                        if styling == source.id {
                            StylePicker(sourceID: source.id, provider: account.provider, calendars: calendars)
                                .overlay(alignment: .bottom) { Rectangle().fill(.shadeSoft).frame(height: Metrics.line) }
                        }
                    }
                    Button("연결 끊기") { confirming = true }
                        .buttonStyle(DrawnButtonStyle(.dangerText))
                        .padding(.top, Metrics.spaceXxl)
                }
            }
        }
        .foregroundStyle(.ink)
        .presentationBackground(Color.paper)
        .confirmationDialog("이 계정의 캘린더를 이 아이폰에서 지울까요?", isPresented: $confirming, titleVisibility: .visible) {
            Button("연결 끊기", role: .destructive) {
                Task { await calendars.disconnect(account.id) }
                dismiss()
            }
        } message: {
            Text("캘린더 서비스의 일정은 그대로 남아요.")
        }
    }
}

/// A calendar's colour (자동, the nine palette colours, or any from the colour picker) and the
/// shape its marks take with patterns on, as the Mac's `StylePop`. Kept as a synced setting
/// (`CalendarStyles`), so the Mac draws it the same.
private struct StylePicker: View {
    let sourceID: String
    let provider: CalendarProviderKind
    let calendars: CalendarController
    @Environment(\.showsPalettePatterns) private var showsPatterns
    private static let swatch: CGFloat = 28

    var body: some View {
        if let source = calendars.sources[sourceID] {
            VStack(alignment: .leading, spacing: Metrics.spaceM) {
                Text("개인 색").font(.system(size: 12, weight: .semibold))
                grid([nil] + Palette.allCases.map(Optional.some)) { palette in
                    swatch(palette.map(\.name) ?? "자동 색", chosen: source.style.hex == nil && source.style.palette == palette) {
                        if let palette { Rectangle().fill(palette.ink) } else { auto }
                    } pick: {
                        set(source) { $0.palette = palette; $0.hex = nil }
                    }
                }
                ColorPicker(selection: Binding(get: { source.look.ink }, set: { color in set(source) { $0.hex = Self.hex(color) } }),
                            supportsOpacity: false) {
                    Text(source.style.hex == nil ? "다른 색" : "직접 고른 색 · 바꾸기").font(.system(size: 13))
                }
                Text("자동은 \(provider.label) 색(\(source.autoPalette.name))에 가장 가까운 색이에요.")
                    .font(.system(size: 12)).foregroundStyle(.inkSoft)
                if !source.isReminderList {
                    Text("모양").font(.system(size: 12, weight: .semibold)).padding(.top, Metrics.spaceXs)
                    grid([nil] + MarkShape.allCases.map(Optional.some)) { shape in
                        swatch(shape?.name ?? "자동 모양", chosen: source.style.shape == shape) {
                            if let shape {
                                Rectangle().strokeBorder(.shade, lineWidth: Metrics.line)
                                // In the calendar's own colour, as its marks will show.
                                Mark(source.look.ink, size: 14, outlined: false, shape: shape).environment(\.showsPalettePatterns, true)
                            } else { auto }
                        } pick: {
                            set(source) { $0.shape = shape }
                        }
                    }
                    Text(showsPatterns ? "자동은 색에 맞는 모양이에요." : "보기 › 색 대신 무늬도 보기를 켜면 달력에 보여요.")
                        .font(.system(size: 12)).foregroundStyle(.inkSoft)
                }
            }
            .padding(.horizontal, Metrics.spaceXl)
            .padding(.vertical, Metrics.spaceM)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color.raised)
        }
    }

    private var auto: some View {
        ZStack {
            Rectangle().strokeBorder(Color.inkSoft, style: StrokeStyle(lineWidth: Metrics.line, dash: [2, 2]))
            Text("자동").font(.system(size: 10, weight: .semibold)).foregroundStyle(.inkSoft)
        }
    }

    private func grid<Item: Hashable, Cell: View>(_ items: [Item], @ViewBuilder cell: @escaping (Item) -> Cell) -> some View {
        LazyVGrid(columns: Array(repeating: GridItem(.fixed(Self.swatch), spacing: Metrics.spaceL), count: 5), alignment: .leading, spacing: Metrics.spaceM) {
            ForEach(items, id: \.self, content: cell)
        }
        // Room for the chosen one's ring, which stands outside its swatch.
        .padding(Metrics.spaceXs)
    }

    private func swatch(_ name: String, chosen: Bool, @ViewBuilder face: () -> some View, pick: @escaping () -> Void) -> some View {
        Button(action: pick) {
            ZStack { face() }
                .frame(width: Self.swatch, height: Self.swatch)
                // The one in use stands in an ink square, as on the Mac.
                .overlay { if chosen { Rectangle().strokeBorder(.ink, lineWidth: 2).padding(-4) } }
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(name)
        .accessibilityAddTraits(chosen ? .isSelected : [])
    }

    private func set(_ source: CalendarController.Source, _ change: (inout CalendarStyle) -> Void) {
        var style = source.style
        change(&style)
        calendars.setStyle(source.id, style)
    }

    /// `#rrggbb` in sRGB, as the Mac's colour wheel sends.
    private static func hex(_ color: Color) -> String {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        UIColor(color).getRed(&r, green: &g, blue: &b, alpha: &a)
        func byte(_ value: CGFloat) -> Int { Int((min(max(value, 0), 1) * 255).rounded()) }
        return String(format: "#%02x%02x%02x", byte(r), byte(g), byte(b))
    }
}

/// Apple ID and an app-specific password, checked against iCloud. Connecting a known account
/// again (`knownAppleID`) keeps its Apple ID and asks only for a new password, as on the Mac.
private struct ICloudSheet: View {
    let calendars: CalendarController
    let knownAppleID: String?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var appleID: String
    @State private var password = ""

    init(calendars: CalendarController, knownAppleID: String?) {
        self.calendars = calendars
        self.knownAppleID = knownAppleID
        _appleID = State(initialValue: knownAppleID ?? "")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Metrics.spaceL) {
            HStack {
                Button("취소") { dismiss() }.buttonStyle(DrawnButtonStyle(.plain))
                Spacer()
                Text(knownAppleID == nil ? "iCloud 계정 추가" : "iCloud 다시 연결").font(.system(size: 15, weight: .semibold))
                Spacer()
                Button("연결") {
                    Task {
                        await calendars.addICloudAccount(appleID: appleID, password: password)
                        if case .done = calendars.addState { dismiss() }
                    }
                }
                .buttonStyle(DrawnButtonStyle(.primary))
                .disabled(appleID.isEmpty || password.isEmpty || calendars.addState == .signingIn)
            }
            // The Mac's guide (SettingsModal `iCloudForm`), scrolling under the bar above.
            ScrollView {
                VStack(alignment: .leading, spacing: Metrics.spaceL) {
                    Text("iCloud 캘린더 일정을 이 iPhone으로 가져와요. Apple ID 암호 대신, 이 앱에만 쓰는 앱 전용 암호로 연결해요.")
                    VStack(alignment: .leading, spacing: Metrics.spaceXs) {
                        Text("앱 전용 암호 만들기").fontWeight(.semibold)
                        HStack(spacing: Metrics.spaceM) {
                            Text("1. account.apple.com에 로그인해요.")
                            Button("열기") { openURL(URL(string: "https://account.apple.com/account/manage")!) }
                                .buttonStyle(DrawnButtonStyle(.text))
                        }
                        Text("2. 로그인 및 보안 › 앱 전용 암호에서 새 암호를 만들어요. 이름은 \"Simplify\"면 돼요.")
                        Text("3. 나온 암호를 아래에 붙여 넣어요.")
                        Text("이중 인증을 켠 계정에서만 앱 전용 암호를 만들 수 있어요.")
                            .font(.system(size: 12)).foregroundStyle(.inkSoft)
                            .padding(.top, Metrics.spaceXxs)
                    }
                    TextField("name@icloud.com", text: $appleID).textContentType(.username).keyboardType(.emailAddress).textInputAutocapitalization(.never)
                        .padding(Metrics.spaceM).overlay(Rectangle().strokeBorder(.ink, lineWidth: Metrics.line))
                        .disabled(knownAppleID != nil)
                        .foregroundStyle(knownAppleID == nil ? Color.ink : Color.inkSoft)
                        .accessibilityLabel("Apple ID")
                    SecureField("abcd-efgh-ijkl-mnop", text: $password)
                        .padding(Metrics.spaceM).overlay(Rectangle().strokeBorder(.ink, lineWidth: Metrics.line))
                        .accessibilityLabel("앱 전용 암호")
                    // `KeychainCredentialStore` keeps it out of iCloud Keychain (not synchronizable).
                    Text("암호는 이 iPhone의 키체인에만 저장해요.").font(.system(size: 12)).foregroundStyle(.inkSoft)
                    if case .failed(let message) = calendars.addState { NoticeBar(message) }
                }
                .fixedSize(horizontal: false, vertical: true)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .font(.system(size: 15))
        .padding(Metrics.spaceXl)
        .foregroundStyle(.ink)
        .presentationDetents([.large])
        .presentationBackground(Color.paper)
    }
}
