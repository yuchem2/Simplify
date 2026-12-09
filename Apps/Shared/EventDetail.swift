import SwiftUI
import SimplifyKit

/// An event's details in the popover: when, how it repeats, its calendar, where. Events in
/// calendars Simplify can write get 편집 and 삭제; holidays, read-only calendars and reminders say why not.
struct EventDetailView: View {
    let model: AppModel
    let calendars: CalendarController
    let occurrence: EventOccurrence

    var body: some View {
        let source = calendars.sources[occurrence.sourceID]
        let event = calendars.event(id: occurrence.eventID)
        let writable = calendars.isWritable(occurrence.sourceID)
        VStack(alignment: .leading, spacing: Metrics.spaceL) {
            HStack(alignment: .firstTextBaseline, spacing: Metrics.spaceM) {
                if source?.isHoliday != true {
                    // Its middle on the middle of the title's letters, as the 할 일 rows.
                    EventMark(occurrence: occurrence, source: source, size: 11)
                        .alignmentGuide(.firstTextBaseline) { $0[VerticalAlignment.center] + (PlatformFont(name: "GowunBatang-Bold", size: 20) ?? .systemFont(ofSize: 20)).capHeight / 2 }
                }
                Text(occurrence.title)
                    .textStyle(.subheading)
                    .foregroundStyle(EventTime.titleColor(occurrence, source: source))
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
            }
            VStack(alignment: .leading, spacing: Metrics.spaceS) {
                fact("clock", EventText.when(occurrence, isReminder: source?.isReminderList == true, calendar: model.calendar))
                if let repeats = event.flatMap({ EventText.repeats($0, start: occurrence.start, calendar: model.calendar) }) {
                    fact("repeat", repeats.text, soft: repeats.end)
                }
                if let source {
                    fact("calendar", source.name, soft: providerLabel(source))
                }
                if let location = occurrence.location, !location.isEmpty {
                    fact("mappin.and.ellipse", location)
                }
            }
            if let notes = event?.notes?.trimmingCharacters(in: .whitespacesAndNewlines), !notes.isEmpty {
                Rectangle().fill(.ink).frame(height: Metrics.line)
                Text(notes)
                    .textStyle(.body)
                    .lineLimit(8)
                    .fixedSize(horizontal: false, vertical: true)
                    .textSelection(.enabled)
            }
            if let write = calendars.unsentWrite(for: occurrence) {
                if case .failed(let error) = write.status {
                    NoticeBar(error.message, title: "보내지 못했어요.", tone: .warning)
                } else {
                    NoticeBar("이 변경은 아직 캘린더에 보내지 않았어요. 연결되면 보내요.", tone: .info, icon: "arrow.triangle.2.circlepath")
                }
            }
            VStack(spacing: Metrics.spaceL) {
                Rectangle().fill(.ink).frame(height: Metrics.line)
                HStack(spacing: Metrics.spaceM) {
                    if writable {
                        Spacer()
                        Button("삭제") { ask(.delete) }
                            .buttonStyle(DrawnButtonStyle(.danger))
                        Button("편집") { model.edit(occurrence, calendars: calendars) }
                            .buttonStyle(DrawnButtonStyle(.primary))
                    } else {
                        Label(calendars.readOnlyReason(occurrence.sourceID), systemImage: "lock")
                            .textStyle(.meta)
                            .foregroundStyle(.inkSoft)
                        Spacer()
                    }
                }
            }
        }
        .padding(Metrics.spaceXl)
        .onKeyPress(.delete) {
            guard writable else { return .ignored }
            ask(.delete)
            return .handled
        }
        .onKeyPress(.return) {
            guard writable else { return .ignored }
            model.edit(occurrence, calendars: calendars)
            return .handled
        }
    }

    private func fact(_ icon: String, _ text: String, soft: String? = nil) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: Metrics.spaceM) {
            Image(systemName: icon)
                .font(.system(size: 11))
                .foregroundStyle(.inkSoft)
                .frame(width: 14)
            Text("\(text)\(Text(soft.map { " · " + $0 } ?? "").foregroundStyle(.inkSoft))")
                .textStyle(.body)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func ask(_ question: EventPopoverState.Question) {
        model.popover?.question = question
    }

    private func providerLabel(_ source: CalendarController.Source) -> String? {
        guard let account = calendars.accounts.first(where: { $0.id == source.accountID }) else { return nil }
        return account.provider == .reminders ? "이 Mac 미리알림" : account.provider.label
    }
}
