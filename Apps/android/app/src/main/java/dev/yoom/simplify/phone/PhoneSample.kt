package dev.yoom.simplify.phone

import android.content.Context
import dev.yoom.simplify.core.calendar.CalendarAccount
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.CalendarSource
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoChips
import dev.yoom.simplify.core.store.MemoParagraph
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.data.AppServices
import dev.yoom.simplify.wide.WideModel
import dev.yoom.simplify.wide.event.EventAnchor
import dev.yoom.simplify.wide.event.EventPopoverState
import dev.yoom.simplify.wide.event.edit
import dev.yoom.simplify.wide.event.newEvent
import dev.yoom.simplify.wide.event.openEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * The mockup's December 2026 (Swift's `PhoneSample`, docs/MOBILE_SCREENS.md) for side-by-side screenshots with
 * the iPhone. Debug builds only (MainActivity checks `BuildConfig.DEBUG`); everything lives in memory
 * ([AppServices.isSample]): no sync, no account, nothing of the app's own data opened. 오늘 is 12월 7일.
 */
object PhoneSample {
    /**
     * Which screen the run opens: `month`, `folded`, `week`, `event`, `memo`, `write`, `todo`, `todofolded`, `adding`, `import`,
     * `settings`, `icloud`; `hints` is 할 일 with the one-time hints showing. On the wide screen (the Fold unfolded in
     * landscape) `wide`, `wide-event`, `wide-editor`, `wide-scope`, `wide-write`, `wide-all`, `wide-settings`, `wide-general` ([openWide]).
     */
    var shot: String? = null
        private set

    fun app(context: Context, shot: String): PhoneApp {
        this.shot = shot
        val services = AppServices(context, isSample = true)
        val calendar = SimplifyCalendar(1)
        seed(services, calendar)
        return PhoneApp(services, calendar.instant(2026, 12, 7, 9)).also {
            open(it.model, shot)
            openWide(it, shot)
        }
    }

    /**
     * The wide screen's shots (Swift's `PhoneSample.openWide`), once the month's events are read in: the second
     * event of 12월 7일 in the panel for the popover. `wide-write` (a memo being written in the panel) and
     * `wide-general` (설정 › 일반) are for the panel and the settings box to pick up from [shot].
     */
    private fun openWide(app: PhoneApp, shot: String) {
        if (!shot.startsWith("wide")) return
        val wide = app.wide
        val day = wide.calendar.instant(2026, 12, 7)
        wide.select(day)
        wide.memoLayout = if (shot == "wide-all") WideModel.MemoLayout.ALL else WideModel.MemoLayout.ONE
        // Settings needs no events: open it now, so its shots never wait on the month being read.
        if (shot == "wide-settings" || shot == "wide-general" || shot == "wide-calendars") {
            wide.isSettingsOpen = true
            return
        }
        app.scope.launch {
            // The day's events, read in behind the screen: wait for them up to 5 s.
            var occurrence: dev.yoom.simplify.core.calendar.EventOccurrence? = null
            for (i in 0 until 50) {
                occurrence = app.calendars.slots[day]?.drop(1)?.firstOrNull()?.occurrence
                if (occurrence != null) break
                delay(100)
            }
            delay(300)
            occurrence ?: return@launch
            val anchor = EventAnchor.row(occurrence.id, day, EventAnchor.Place.PANEL)
            when (shot) {
                "wide-event" -> wide.openEvent(occurrence, day, anchor, app.calendars)
                "wide-editor" -> wide.newEvent(day, app.calendars)
                "wide-scope" -> {
                    wide.openEvent(occurrence, day, anchor, app.calendars)
                    wide.edit(occurrence, app.calendars)
                    wide.popover = wide.popover?.copy(question = EventPopoverState.Question.SAVE_SCOPE)
                }
            }
        }
    }

    private fun open(model: PhoneModel, shot: String) {
        when (shot) {
            "memo", "write" -> model.tab = PhoneModel.Tab.MEMO
            "todo", "adding", "import", "hints" -> model.tab = PhoneModel.Tab.TODO
            "todofolded" -> { model.tab = PhoneModel.Tab.TODO; model.foldedTodos = setOf(PeriodScope.WEEK) }
            "week" -> model.calendarMode = PhoneModel.CalendarMode.WEEK
            "folded" -> { model.calendarMode = PhoneModel.CalendarMode.MONTH; model.isMonthFolded = true }
            "settings", "icloud" -> model.tab = PhoneModel.Tab.SETTINGS
            else -> model.calendarMode = PhoneModel.CalendarMode.MONTH
        }
    }

    private fun seed(services: AppServices, calendar: SimplifyCalendar) {
        val cache = services.cache
        val account = "icloud:sample"
        cache.putAccount(CalendarAccount(account, CalendarProviderKind.ICLOUD, "iCloud", lastSyncedAt = Instant.now()))
        listOf("업무" to Palette.BLUE, "개인" to Palette.GREEN, "가족" to Palette.ORANGE, "운동" to Palette.TEAL, "대한민국 공휴일" to Palette.RED)
            .forEachIndexed { index, (name, palette) ->
                val holiday = palette == Palette.RED
                cache.putSource(CalendarSource(account, name, name, order = index, palette = palette, isHoliday = holiday, isReadOnly = holiday))
            }
        var number = 0
        fun date(day: Int, hour: Double) = calendar.instant(2026, 12, day, hour.toInt(), ((hour * 60) % 60).toInt())
        fun timed(day: Int, start: Double, end: Double, name: String, title: String, place: String? = null) {
            number++
            cache.putEvent(EventSnapshot("sample-$number", "$account|$name", "sample-$number", title, false, location = place,
                start = date(day, start), end = date(day, end)))
        }
        fun allDay(day: Int, name: String, title: String, days: Int = 1) {
            number++
            cache.putEvent(EventSnapshot("sample-$number", "$account|$name", "sample-$number", title, true,
                startDay = "2026-12-%02d".format(day), endDay = "2026-12-%02d".format(day + days)))
        }
        timed(1, 10.0, 11.0, "업무", "주간 회의")
        timed(3, 19.5, 20.5, "운동", "필라테스")
        allDay(5, "가족", "엄마 생신")
        timed(7, 9.5, 9.75, "업무", "스탠드업")
        timed(7, 14.0, 15.0, "업무", "디자인 리뷰", place = "3층 회의실")
        timed(7, 19.0, 21.0, "개인", "저녁 약속", place = "성수 · 지은이랑")
        timed(8, 10.0, 11.0, "업무", "주간 회의")
        timed(9, 12.5, 13.5, "개인", "치과")
        timed(10, 19.5, 20.5, "운동", "필라테스")
        allDay(12, "가족", "강릉 여행", days = 2)
        timed(15, 10.0, 11.0, "업무", "주간 회의")
        timed(17, 19.5, 20.5, "운동", "필라테스")
        timed(18, 18.5, 21.0, "업무", "송년회")
        timed(22, 10.0, 11.0, "업무", "주간 회의")
        timed(24, 19.0, 21.5, "가족", "크리스마스 이브 저녁")
        allDay(25, "대한민국 공휴일", "성탄절")
        timed(29, 10.0, 11.0, "업무", "주간 회의")
        allDay(31, "업무", "연차")

        val diary = services.diary
        val today = Period(date(7, 0.0), PeriodScope.DAY, calendar)
        val week = Period(date(7, 0.0), PeriodScope.WEEK, calendar)
        fun add(title: String, period: Period, done: Boolean = false, label: Palette? = null) = Todos.add(title, period, store = diary)?.also {
            if (done) Todos.setDone(it.id, true, diary)
            if (label != null) Todos.setLabel(it.id, label, diary)
        }
        val quote = add("견적서 보내기", today, label = Palette.BLUE)
        add("디자인 리뷰 자료 정리", today, done = true, label = Palette.BLUE)
        add("치과 예약 시간 확인", today)
        add("주간 회의 안건 올리기", Period(date(8, 0.0), PeriodScope.DAY, calendar), label = Palette.BLUE)
        add("강릉 렌터카 예약", week, done = true, label = Palette.ORANGE)
        // Linked to today as well, so both groups show its "…에 연결됨" line.
        add("연말 정산 서류 모으기", week)?.let { Todos.link(it.id, today, diary) }
        add("필라테스 10회권 연장", week, label = Palette.TEAL)

        fun t(s: String, attrs: MemoAttrs = MemoAttrs.NONE) = AttributedText(s, attrs)
        val memo = t("12.07 08:30 출근길에 견적서 금액 다시 확인\n")
        if (quote != null) memo.append(MemoChips.chip(quote.id, quote.title, false) + t("\n"))
        memo.append(t("디자인 리뷰", MemoAttrs(paragraph = MemoParagraph.HEADING)))
        memo.append(t("\n12.07 14:00 아이폰은 "))
        memo.append(t("아래 탭으로 넘기기", MemoAttrs(bold = true)))
        memo.append(t("로\n• 달은 옆으로 밀어 넘기기\n• 위젯은 "))
        memo.append(t("불 끈 갤러리", MemoAttrs(highlight = Palette.YELLOW)))
        memo.append(t(" 그대로\n\t- 홈 화면과 잠금 화면\n1. 달력\n2. 메모\n> 시안은 A안으로 정했어요\n────────\n원의 넓이 "))
        memo.append(t("\\pi r^{2}", MemoAttrs(math = true)))
        memo.append(t("\n$$ \\sum_{k=1}^{n} k = \\frac{n(n+1)}{2}\n"))
        for (row in listOf("항목\t견적\t확정", "디자인\t1,200,000\t—", "개발\t3,400,000\t3,400,000", "유지보수 1년 (선택, 견적 별도)\t별도 협의\t—")) {
            memo.append(t(row, MemoAttrs(table = "sample-table")) + t("\n"))
        }
        memo.append(t(MemoAttachments.PLACEHOLDER, MemoAttrs(attachment = "6F1C1C55-0000-4000-8000-000000000001/견적서_12월.pdf")))
        Memos.saveFirst(memo, today, diary)
        val minutes = Memos.create(today, diary)
        Memos.rename(minutes.id, "회의록", diary)
        Memos.save(t("디자인 리뷰 회의록\n• 탭 구조 확정\n[ ] 회의록 팀에 공유하기"), minutes.id, diary)
        for (day in listOf(3, 5)) Memos.saveFirst(t("메모"), Period(date(day, 0.0), PeriodScope.DAY, calendar), diary)
    }
}
