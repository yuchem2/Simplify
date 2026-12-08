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
    @State private var addingICloud = false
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
                        Button { shownAccount = account } label: { accountRow(account) }.buttonStyle(.plain)
                    }
                    addRows
                    group("메모·할 일 동기화")
                    syncRows
                    group("보기")
                    settingRow("주 시작 요일") {
                        SegmentedTabs([(1, "일"), (2, "월")], selection: $model.weekStart).font(.system(size: 13))
                    }
                    settingRow("색 대신 무늬도 보기") { InkToggle(isOn: $model.showsPatterns, label: "색 대신 무늬도 보기") }
                }
                .padding(.bottom, Metrics.spaceXxxl)
            }
        }
        .fileImporter(isPresented: $pickingFolder, allowedContentTypes: [.folder]) { result in
            if case .success(let url) = result { sync.use(url) }
        }
        .sheet(isPresented: $addingICloud) { ICloudSheet(calendars: calendars) }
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
            Text("›").font(.system(size: 13)).foregroundStyle(.inkSoft)
        }
        .settingsRow()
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
        Button { addingICloud = true } label: {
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
        radio("끄기", detail: "이 아이폰에만 둬요", isOn: !sync.isOn) { sync.disconnect() }
        radio("iCloud Drive", detail: iCloudDetail, isOn: sync.isOn) { pickingFolder = true }
            .disabled(!memos.isSaved)
        HStack(spacing: Metrics.spaceM + 2) {
            Circle().strokeBorder(Color.inkFaint, lineWidth: Metrics.lineBox).frame(width: 18, height: 18)
            VStack(alignment: .leading, spacing: 1) {
                HStack(spacing: Metrics.spaceS) {
                    Text("Google Drive").font(.system(size: 15)).foregroundStyle(.inkFaint)
                    Text("곧").font(.system(size: 11)).foregroundStyle(.inkSoft)
                        .padding(.horizontal, 5)
                        .overlay(Rectangle().strokeBorder(.shade, lineWidth: Metrics.line))
                }
                Text("Google 계정의 앱 전용 공간").font(.system(size: 12)).foregroundStyle(.inkSoft)
            }
            Spacer()
        }
        .settingsRow()
        .accessibilityElement(children: .combine)
        .accessibilityValue("아직 고를 수 없어요")
        if let problem = sync.problem {
            NoticeBar(problem.message, action: (label: "폴더 고르기", perform: { pickingFolder = true }))
                .padding(.horizontal, Metrics.spaceXl).padding(.vertical, Metrics.spaceS)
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
        if sync.isSyncing { return "\(name) · 맞추는 중…" }
        guard let last = sync.lastSyncedAt else { return name }
        return "\(name) · \(DateText.shortClock(last, calendar: model.calendar))에 맞췄어요"
    }

    private func radio(_ title: String, detail: String, isOn: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: Metrics.spaceM + 2) {
                Circle().strokeBorder(Color.ink, lineWidth: Metrics.lineBox).frame(width: 18, height: 18)
                    .overlay { if isOn { Circle().fill(.ink).frame(width: 8, height: 8) } }
                VStack(alignment: .leading, spacing: 1) {
                    Text(title).font(.system(size: 15))
                    Text(detail).font(.system(size: 12)).foregroundStyle(.inkSoft).monospacedDigit()
                }
                Spacer()
            }
            .settingsRow()
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isOn ? .isSelected : [])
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


/// An account's calendars, each shown or hidden, and 연결 끊기.
private struct AccountSheet: View {
    let account: CalendarController.Account
    let calendars: CalendarController
    @Environment(\.dismiss) private var dismiss
    @State private var confirming = false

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
                            Mark(source.look.ink, size: 10, outlined: false, shape: source.look.shape)
                            Text(source.name).font(.system(size: 15))
                            Spacer()
                            InkToggle(isOn: Binding(get: { source.isVisible }, set: { calendars.setVisible(source.id, $0) }), label: "\(source.name) 보이기")
                        }
                        .settingsRow()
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

/// Apple ID and an app-specific password, checked against iCloud.
private struct ICloudSheet: View {
    let calendars: CalendarController
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var appleID = ""
    @State private var password = ""

    var body: some View {
        VStack(alignment: .leading, spacing: Metrics.spaceL) {
            HStack {
                Button("취소") { dismiss() }.buttonStyle(DrawnButtonStyle(.plain))
                Spacer()
                Text("iCloud 계정 추가").font(.system(size: 15, weight: .semibold))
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
