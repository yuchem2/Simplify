import SwiftUI
import SimplifyKit

/// The sync state in the toolbar, beside 새 일정. Quiet when fine; ink with a warning sign and
/// clickable when an account needs signing in again.
struct SyncStatusView: View {
    let calendars: CalendarController
    let openSettings: () -> Void

    var body: some View {
        switch calendars.status {
        case .noAccounts:
            Button(action: openSettings) { Label("캘린더 연결", systemImage: "plus") }
                // No outline, as the panel switch beside it.
                .buttonStyle(DrawnButtonStyle(.bare))
        case .syncing:
            HStack(spacing: Metrics.spaceS) {
                ProgressView().controlSize(.mini)
                Text("맞추는 중…")
            }
            .modifier(StatusText())
        case .upToDate(let last):
            Button(action: openSettings) {
                Label("계정 \(calendars.accounts.count)개 · \(Self.syncedText(last))", systemImage: "arrow.triangle.2.circlepath")
            }
            .contentShape(Rectangle())
            .buttonStyle(FocusOnlyStyle())
            .modifier(StatusText())
        case .needsReauth(let email):
            Button(action: openSettings) {
                Label("\(email) 다시 연결 필요", systemImage: "exclamationmark.triangle")
                    .underline()
            }
            .contentShape(Rectangle())
            .buttonStyle(FocusOnlyStyle())
            .modifier(StatusText(color: Tokens.error))
        case .offline(let last):
            Text("오프라인 · \(Self.syncedText(last))").modifier(StatusText())
        case .failed(let email):
            Button(action: openSettings) {
                Label("\(email) 동기화 실패", systemImage: "exclamationmark.triangle").underline()
            }
            .contentShape(Rectangle())
            .buttonStyle(FocusOnlyStyle())
            .modifier(StatusText(color: Tokens.error))
        }
    }

    /// `방금 맞춤` within a minute, otherwise `10:42에 맞춤`.
    static func syncedText(_ date: Date?) -> String {
        guard let date else { return "아직 맞추지 않음" }
        if Date.now.timeIntervalSince(date) < 60 { return "방금 맞춤" }
        return date.formatted(.dateTime.hour().minute().locale(Locale(identifier: "ko_KR"))) + "에 맞춤"
    }

    private struct StatusText: ViewModifier {
        var color: Color = .inkSoft
        func body(content: Content) -> some View {
            content.textStyle(.meta).foregroundStyle(color)
        }
    }
}

/// Stands in the toolbar instead of the sync status while event changes have not reached their
/// calendar (`CalendarController.showsUnsentWrites`): `보내기 대기 2건`, or with a warning sign
/// `보내지 못한 일정 1건`. A click lists them in a box under it.
struct UnsentWritesButton: View {
    @Bindable var calendars: CalendarController

    var body: some View {
        let failed = calendars.unsentWrites.filter(\.isFailed).count
        Button { calendars.showsUnsentList.toggle() } label: {
            Label(failed > 0 ? "보내지 못한 일정 \(failed)건" : "보내기 대기 \(calendars.unsentWrites.count)건",
                  systemImage: failed > 0 ? "exclamationmark.triangle" : "arrow.triangle.2.circlepath")
                .fontWeight(failed > 0 ? .semibold : .regular)
        }
        // Errors stay in ink: the warning sign and the weight tell them apart, red is for holidays and delete.
        .buttonStyle(DrawnButtonStyle(.text, active: calendars.showsUnsentList))
        .help(calendars.isOffline ? "인터넷에 연결되면 저장돼요" : "보낼 변경 목록")
        .anchoredPop(isPresented: $calendars.showsUnsentList) {
            // A pop stays square, though the title bar's controls are round.
            UnsentWritesList(calendars: calendars)
                .environment(\.controlCornerRadius, 0)
        }
    }
}

struct UnsentWritesList: View {
    let calendars: CalendarController

    var body: some View {
        VStack(alignment: .leading, spacing: Metrics.spaceXs) {
            SectionRule("보내기 대기")
                .padding(.bottom, Metrics.spaceXs)
            ForEach(calendars.unsentWrites) { write in
                row(write)
            }
            if calendars.unsentWrites.isEmpty {
                Text("모두 보냈어요.").textStyle(.body).foregroundStyle(.inkSoft)
            }
        }
        .padding(Metrics.spaceXl)
        .frame(width: 320, alignment: .leading)
    }

    private func row(_ write: PendingWrite) -> some View {
        let source = calendars.sources[write.calendar.sourceID]
        let title = write.draft?.title ?? write.event?.title ?? ""
        return HStack(alignment: .firstTextBaseline, spacing: Metrics.spaceM) {
            Mark(source?.look.ink, size: 10, shape: source?.look.shape)
            VStack(alignment: .leading, spacing: Metrics.spaceXxs) {
                Text(title.isEmpty ? "(제목 없음)" : title)
                    .textStyle(.body)
                    .fontWeight(.semibold)
                    .lineLimit(1)
                Group {
                    if write.isFailed {
                        Text("\(Image(systemName: "exclamationmark.triangle")) \(detail(write, calendarName: source?.name))")
                    } else {
                        Text(detail(write, calendarName: source?.name))
                    }
                }
                .textStyle(.small)
                .foregroundStyle(write.isFailed ? Tokens.error : Color.inkSoft)
                .fixedSize(horizontal: false, vertical: true)
                HStack(spacing: Metrics.spaceL) {
                    if write.isFailed {
                        Button("다시 시도") { calendars.retryWrite(write.id) }
                    }
                    Button("버리기") { calendars.discardWrite(write.id) }
                        .buttonStyle(DrawnButtonStyle(.dangerText))
                }
                .buttonStyle(DrawnButtonStyle(.text))
                .padding(.top, Metrics.spaceXxs)
            }
        }
        .padding(.vertical, Metrics.spaceXs)
    }

    /// `고침 · 운동 · 연결되면 보내요`, or why the calendar refused it.
    private func detail(_ write: PendingWrite, calendarName: String?) -> String {
        let action = switch write.kind {
        case .create: "새 일정"
        case .update: "고침"
        case .delete: "지움"
        }
        let state = switch write.status {
        case .failed(let error): "보내지 못했어요: \(error.message)"
        case .waiting: calendars.isOffline ? "연결되면 보내요" : "곧 보내요"
        case .sent: "보냈어요"
        }
        return [action, calendarName, state].compactMap(\.self).joined(separator: " · ")
    }
}

/// A word at the foot of the window when the calendar refuses a change saved here (a conflict, a
/// read-only calendar). It goes by itself; the change itself waits in 보내지 못한 일정.
struct WriteFailureToast: View {
    let calendars: CalendarController
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack {
            if let failure = calendars.newFailure {
                NoticeBar(failure.message, tone: .warning, action: (label: "보기", perform: {
                    // Discarded meanwhile, there is no list to open.
                    if calendars.showsUnsentWrites { calendars.showsUnsentList = true }
                    calendars.dismissFailure(failure)
                }))
                .frame(maxWidth: 420)
                .padding(Metrics.spaceXl)
                .transition(reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity))
                .task(id: failure.id) {
                    AccessibilityNotification.Announcement(failure.message).post()
                    try? await Task.sleep(for: .seconds(6))
                    calendars.dismissFailure(failure)
                }
            }
        }
        .animation(.easeOut(duration: Metrics.motionPanel), value: calendars.newFailure)
    }
}

extension PendingWrite {
    var isFailed: Bool {
        if case .failed = status { true } else { false }
    }
}
