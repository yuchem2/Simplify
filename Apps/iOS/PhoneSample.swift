#if DEBUG && targetEnvironment(simulator)
import Foundation
import SwiftData
import SimplifyKit

/// The mockup's December 2026 (docs/MOBILE_SCREENS.md), written into in-memory stores when the app
/// runs with `SIMPLIFY_SAMPLE=1`, for screenshots. Only in Debug builds for the simulator. In this
/// mode the app neither syncs calendars nor opens a memo sync folder; the simulator's own diary,
/// calendar cache and accounts are not touched.
enum PhoneSample {
    static var isOn: Bool { ProcessInfo.processInfo.environment["SIMPLIFY_SAMPLE"] != nil }
    /// Which screen a screenshot run opens: `memo`, `todo`, `todofolded`, `adding`, `import`, `week`, `folded`, `settings`, `icloud`, `event`, `write`; checks: `memo-tabs`, `event-discard`, `event-delete`, `import-discard`, `pass-discard`, `undo`.
    static var shot: String? { ProcessInfo.processInfo.environment["SIMPLIFY_SHOT"] }

    @MainActor static func open(_ model: PhoneModel) {
        switch shot {
        case "memo", "write", "switch", "typing", "undo", "undo-typing": model.tab = .memo
        // The sample's memos are on 12월 7일 (the mockup's today): its named tab 회의록.
        case "memo-tabs":
            model.tab = .memo
            model.select(model.calendar.date(from: DateComponents(year: 2026, month: 12, day: 7))!)
        case "todo", "adding", "import", "import-discard", "pass-discard": model.tab = .todo
        case "todofolded": model.tab = .todo; model.foldedTodos = [.week]
        case "week": model.calendarMode = .week
        case "folded": model.calendarMode = .month; model.isMonthFolded = true
        case "settings", "icloud": model.tab = .settings
        default: model.calendarMode = .month
        }
    }

    /// The iPad's wide screen on 12월 7일: `wide` as it opens, `wide-event` (an event's details),
    /// `wide-editor` (a new event), `wide-scope` (how far a change reaches), `wide-write` (the
    /// panel's memo being written, DayPanel), `wide-all` (모아 보기),
    /// `wide-settings` and `wide-general` (the settings box on 계정 or 일반).
    @MainActor static func openWide(_ model: AppModel, calendars: CalendarController) async {
        guard let shot, shot.hasPrefix("wide") else { return }
        let day = model.calendar.date(from: DateComponents(year: 2026, month: 12, day: 7))!
        model.select(day)
        // Remembered in the simulator's defaults, so every shot sets it.
        model.memoLayout = shot == "wide-all" ? .all : .one
        // The events are read in once the month shows.
        try? await Task.sleep(for: .seconds(1.5))
        guard let occurrence = calendars.slots[day]?.dropFirst().first?.occurrence else { return }
        let anchor = EventAnchor.row(occurrence.id, day: day, in: .panel)
        switch shot {
        case "wide-event":
            model.openEvent(occurrence, day: day, anchor: anchor, calendars: calendars)
        case "wide-editor":
            model.newEvent(on: day, calendars: calendars)
        case "wide-settings", "wide-general":
            model.isSettingsOpen = true
        case "wide-scope":
            model.openEvent(occurrence, day: day, anchor: anchor, calendars: calendars)
            model.edit(occurrence, calendars: calendars)
            model.popover?.question = .saveScope
        default: break
        }
    }

    static func seed(diary: ModelContainer, cache: ModelContainer, calendar: Calendar) {
        let context = ModelContext(cache)
        guard ((try? context.fetchCount(FetchDescriptor<CalendarAccount>())) ?? 1) == 0 else { return }
        let account = CalendarAccount(id: "icloud:sample", provider: .icloud, email: "iCloud")
        account.lastSyncedAt = .now
        context.insert(account)
        let calendars: [(String, Palette, Bool)] = [("업무", .blue, false), ("개인", .green, false), ("가족", .orange, false),
                                                    ("운동", .teal, false), ("대한민국 공휴일", .red, true)]
        for (index, (name, palette, holiday)) in calendars.enumerated() {
            let source = CalendarSource(accountID: account.id, remoteID: name, name: name)
            source.paletteRaw = palette.rawValue
            source.isHoliday = holiday
            source.isReadOnly = holiday
            source.order = index
            context.insert(source)
        }
        func date(_ day: Int, _ hour: Double) -> Date {
            calendar.date(from: DateComponents(year: 2026, month: 12, day: day, hour: Int(hour), minute: Int((hour * 60).truncatingRemainder(dividingBy: 60))))!
        }
        var number = 0
        func timed(_ day: Int, _ start: Double, _ end: Double, _ name: String, _ title: String, place: String? = nil) {
            number += 1
            var event = EventSnapshot(id: "sample-\(number)", sourceID: "icloud:sample|\(name)", remoteID: "sample-\(number)", title: title, isAllDay: false)
            event.start = date(day, start)
            event.end = date(day, end)
            event.location = place
            context.insert(EventRecord(event))
        }
        func allDay(_ day: Int, days: Int = 1, _ name: String, _ title: String) {
            number += 1
            var event = EventSnapshot(id: "sample-\(number)", sourceID: "icloud:sample|\(name)", remoteID: "sample-\(number)", title: title, isAllDay: true)
            event.startDay = String(format: "2026-12-%02d", day)
            event.endDay = String(format: "2026-12-%02d", day + days)
            context.insert(EventRecord(event))
        }
        timed(1, 10, 11, "업무", "주간 회의")
        timed(3, 19.5, 20.5, "운동", "필라테스")
        allDay(5, "가족", "엄마 생신")
        timed(7, 9.5, 9.75, "업무", "스탠드업")
        timed(7, 14, 15, "업무", "디자인 리뷰", place: "3층 회의실")
        timed(7, 19, 21, "개인", "저녁 약속", place: "성수 · 지은이랑")
        timed(8, 10, 11, "업무", "주간 회의")
        timed(9, 12.5, 13.5, "개인", "치과")
        timed(10, 19.5, 20.5, "운동", "필라테스")
        allDay(12, days: 2, "가족", "강릉 여행")
        timed(15, 10, 11, "업무", "주간 회의")
        timed(17, 19.5, 20.5, "운동", "필라테스")
        timed(18, 18.5, 21, "업무", "송년회")
        timed(22, 10, 11, "업무", "주간 회의")
        timed(24, 19, 21.5, "가족", "크리스마스 이브 저녁")
        allDay(25, "대한민국 공휴일", "성탄절")
        timed(29, 10, 11, "업무", "주간 회의")
        allDay(31, "업무", "연차")
        try? context.save()

        let diaryContext = ModelContext(diary)
        let today = Period(containing: date(7, 0), scope: .day, calendar: calendar)
        let week = Period(containing: date(7, 0), scope: .week, calendar: calendar)
        func add(_ title: String, _ period: Period, done: Bool = false, label: Palette? = nil) -> TodoItem? {
            guard let item = try? Todos.add(title, to: period, in: diaryContext) else { return nil }
            if done { try? Todos.setDone(item.id, true, in: diaryContext) }
            if let label { try? Todos.setLabel(item.id, label, in: diaryContext) }
            return item
        }
        let quote = add("견적서 보내기", today, label: .blue)
        _ = add("디자인 리뷰 자료 정리", today, done: true, label: .blue)
        _ = add("치과 예약 시간 확인", today)
        _ = add("주간 회의 안건 올리기", Period(containing: date(8, 0), scope: .day, calendar: calendar), label: .blue)
        _ = add("강릉 렌터카 예약", week, done: true, label: .orange)
        // Linked to today as well, so both groups show its "…에 연결됨" line.
        if let tax = add("연말 정산 서류 모으기", week) { _ = try? Todos.link(tax.id, to: today, in: diaryContext) }
        _ = add("필라테스 10회권 연장", week, label: .teal)

        var memo = AttributedString("12.07 08:30 출근길에 견적서 금액 다시 확인\n")
        if let quote { memo += MemoChips.chip(id: quote.id, title: quote.title, isDone: false) + AttributedString("\n") }
        var heading = AttributedString("디자인 리뷰")
        heading[MemoAttributes.Paragraph.self] = .heading
        memo += heading + AttributedString("\n12.07 14:00 아이폰은 ")
        var bold = AttributedString("아래 탭으로 넘기기")
        bold[MemoAttributes.Bold.self] = true
        memo += bold + AttributedString("로\n• 달은 옆으로 밀어 넘기기\n• 위젯은 ")
        var marked = AttributedString("불 끈 갤러리")
        marked[MemoAttributes.Highlight.self] = .yellow
        memo += marked + AttributedString(" 그대로\n\t- 홈 화면과 잠금 화면\n1. 달력\n2. 메모\n> 시안은 A안으로 정했어요\n────────\n")
        memo += AttributedString("원의 넓이 ")
        var formula = AttributedString("\\pi r^{2}")
        formula[MemoAttributes.Math.self] = true
        memo += formula + AttributedString("\n$$ \\sum_{k=1}^{n} k = \\frac{n(n+1)}{2}\n")
        for row in ["항목\t견적\t확정", "디자인\t1,200,000\t—", "개발\t3,400,000\t3,400,000", "유지보수 1년 (선택, 견적 별도)\t별도 협의\t—"] {
            var line = AttributedString(row)
            line[MemoAttributes.Table.self] = "sample-table"
            memo += line + AttributedString("\n")
        }
        var file = AttributedString(String(MemoAttachments.placeholder))
        file[MemoAttributes.Attachment.self] = "6F1C1C55-0000-4000-8000-000000000001/견적서_12월.pdf"
        memo += file
        _ = try? Memos.saveFirst(memo, for: today, in: diaryContext)
        if let minutes = try? Memos.create(in: today, in: diaryContext) {
            _ = try? Memos.rename(minutes.id, to: "회의록", in: diaryContext)
            _ = try? Memos.save(AttributedString("디자인 리뷰 회의록\n• 탭 구조 확정\n[ ] 회의록 팀에 공유하기"), note: minutes.id, in: diaryContext)
        }
        for day in [3, 5] {
            _ = try? Memos.saveFirst(AttributedString("메모"), for: Period(containing: date(day, 0), scope: .day, calendar: calendar), in: diaryContext)
        }
        try? diaryContext.save()
    }
}
#endif
