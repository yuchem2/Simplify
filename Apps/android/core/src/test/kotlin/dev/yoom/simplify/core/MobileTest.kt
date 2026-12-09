package dev.yoom.simplify.core

import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.mobile.AppLink
import dev.yoom.simplify.core.mobile.DayFollow
import dev.yoom.simplify.core.mobile.MemoEditGate
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.MemoParagraph
import dev.yoom.simplify.core.widget.DayLink
import dev.yoom.simplify.core.widget.WidgetContent
import dev.yoom.simplify.core.widget.WidgetEvent
import dev.yoom.simplify.core.widget.WidgetMemo
import dev.yoom.simplify.core.mobile.MemoEditGate.Outcome
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoChips
import dev.yoom.simplify.core.store.MemoScript
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.TextRange
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Port of MobileTests.swift. Skipped (SwiftData store): openingAnotherMemoNeverWritesTheFirstOnesLettersIntoIt,
 * theMemoWidgetFollowsTheEntrysDay.
 */
class MobileTest {
    private fun t(s: String, a: MemoAttrs = MemoAttrs.NONE) = AttributedText(s, a)

    /** A memo with a plain line, a table, a formula, an attachment and a ToDo chip. */
    private fun richMemo(): AttributedText {
        var text = t("출근길에 견적서 확인\n") + t("굵게", MemoAttrs(bold = true)) + t("\n")
        for (row in listOf("항목\t견적", "디자인\t1,200,000")) text += t(row, MemoAttrs(table = "t1")) + t("\n")
        text += t("E=mc", MemoAttrs(math = true)) + t("2", MemoAttrs(math = true, script = MemoScript.RAISED)) + t("\n")
        text += t(MemoAttachments.PLACEHOLDER, MemoAttrs(attachment = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE/견적서.pdf")) + t("\n")
        text += MemoChips.chip(UUID.fromString("11111111-2222-3333-4444-555555555555"), "견적서 보내기", false)
        return text
    }

    private fun runs(data: ByteArray?): List<JsonObject> =
        Json.parseToJsonElement(data!!.toString(Charsets.UTF_8)).jsonObject["runs"]!!.jsonArray.map { it.jsonObject }

    private fun judged(change: (AttributedText) -> Unit): Outcome {
        val old = richMemo()
        val gate = MemoEditGate()
        gate.load(old)
        val edited = old.copy()
        change(edited)
        return gate.edit(edited)
    }

    @Test fun anEditElsewhereKeepsTablesFormulasAttachmentsAndChipsAsStored() {
        val stored = MemoText.encode(richMemo())
        val gate = MemoEditGate()
        gate.load(MemoText.decode(stored))
        val text = MemoText.decode(stored)
        text.insert(text.string.indexOf('\n'), t(" 다시"))
        val kept = (gate.edit(text) as? Outcome.Accepted)?.text ?: fail("edit refused")
        val before = runs(stored)
        val after = runs(MemoText.encode(kept))
        val keptRun = { o: JsonObject -> listOf("tl", "m", "fa", "td", "b").any { it in o } }
        assertEquals(before.filter(keptRun), after.filter(keptRun))
        assertEquals(8, before.filter(keptRun).size)
        assertEquals("출근길에 견적서 확인 다시\n", after.first()["t"]!!.jsonPrimitive.content)
    }

    @Test fun editsChangingALockedLineAreRefused() {
        assertNotEquals(Outcome.Refused, judged { it.insert(it.string.indexOf('\t'), t("x", MemoAttrs(table = "t1"))) })
        assertEquals(Outcome.Refused, judged { it.insert(it.string.indexOf('\t'), t("\t")) })
        val formula = MemoEditGate()
        val before = t("a ") + t("xy", MemoAttrs(math = true))
        formula.load(before)
        assertNotEquals(Outcome.Refused, formula.edit(before.copy().also { it.insert(2, t("x")) }))
        val display = MemoEditGate()
        val line = t("$$ \\frac{a}{b}\n끝")
        display.load(line)
        assertEquals(Outcome.Refused, display.edit(line.copy().also { it.insert(10, t("\n")) }))
        assertEquals(Outcome.Refused, judged { val at = it.string.indexOf(MemoAttachments.PLACEHOLDER); it.remove(TextRange(at, at + 1)) })
        assertNotEquals(Outcome.Refused, judged { text ->
            text.update(text.runs.first { it.attributes.table != null }.range) { it.copy(bold = true) }
        })
        assertEquals(Outcome.Refused, judged { text ->
            text.update(text.runs.first { it.attributes.math }.range) { it.copy(bold = true) }
        })
        assertEquals(Outcome.Refused, judged { text ->
            val row = text.runs.first { it.attributes.table != null }.range
            text.remove(TextRange(row.end, row.end + 1))
        })
        assertEquals(Outcome.Refused, judged { text ->
            text.update(text.runs.first { it.attributes.script == MemoScript.RAISED }.range) { it.copy(script = null) }
        })
        assertNotEquals(Outcome.Refused, judged { text ->
            text.insert(text.runs.first { it.attributes.table != null }.range.start, t("표 위에 한 줄\n"))
        })
    }

    @Test fun typingBesideAFormulaIsKeptAndIntoItRefused() {
        val line = t("식 ") + t("E=mc^2", MemoAttrs(math = true)) + t(" 끝")
        val gate = MemoEditGate()
        gate.load(line)
        assertNotEquals(Outcome.Refused, gate.edit(line.copy().also { it.append(t(" 더")) }))
        val into = gate.accepted.copy()
        val math = into.runs.first { it.attributes.math }.range
        into.insert(math.start + 1, t("x"))
        assertEquals(Outcome.Refused, gate.edit(into))
    }

    @Test fun lettersTypedAfterATableOrFileLoseTheirMarks() {
        val table = t("표\n") + t("가\t나", MemoAttrs(table = "t1"))
        val file = t("첨부\n") + t(MemoAttachments.PLACEHOLDER, MemoAttrs(attachment = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE/a.pdf"))
        for (memo in listOf(table, file)) {
            val gate = MemoEditGate()
            gate.load(memo)
            val typing = memo.attributesAt(memo.length - 1)
            val edited = memo + t("\n다음 줄", typing)
            val kept = (gate.edit(edited) as? Outcome.Accepted)?.text ?: fail("typing after a locked line was refused")
            assertTrue(kept.runs(TextRange(kept.length - 5, kept.length)).all { it.attributes.table == null && it.attributes.attachment == null })
            assertEquals(memo.length + 5, MemoText.decode(MemoText.encode(kept)).length)
            assertEquals(Outcome.Unchanged, gate.edit(kept))
        }
    }

    @Test fun lettersTypedAfterAChipSurviveTheChipsRefresh() {
        val id = UUID.randomUUID()
        val chip = MemoChips.chip(id, "견적서 보내기", false)
        val text = chip + t(" 오늘 안에", chip.attributesAt(chip.length - 1))
        val lost = MemoChips.refreshed(text) { MemoChips.Current("견적서 보내기", false) } ?: text
        assertTrue(!lost.string.contains("오늘 안에"))
        val saved = text.copy()
        assertTrue(MemoChips.keepWhole(saved) { "견적서 보내기" })
        val reopened = MemoChips.refreshed(MemoText.decode(MemoText.encode(saved))) { MemoChips.Current("견적서 보내기", true) }
        assertEquals("☑ 견적서 보내기 오늘 안에", (reopened ?: saved).string)
        assertTrue(!MemoChips.keepWhole(saved) { "견적서 보내기" })
    }

    // Links

    private val cal = PeriodTest.calendar()

    private fun day(month: Int, day: Int, year: Int = 2026) = cal.instant(year, month, day)

    @Test fun linksRoundTripWithTabScopeAndNote() {
        val note = UUID.randomUUID()
        val url = AppLink.url(AppLink.Tab.MEMO, day(12, 7), PeriodScope.WEEK, note, cal)
        assertEquals("simplify://memo/2026-12-07?scope=week&note=${note.toString().uppercase()}", url)
        assertEquals(AppLink.Target(AppLink.Tab.MEMO, day(12, 7), PeriodScope.WEEK, note), AppLink.target(url, cal))
        assertEquals("simplify://todo/2026-12-07", AppLink.url(AppLink.Tab.TODO, day(12, 7), calendar = cal))
    }

    @Test fun theMacDayLinkOpensTheCalendarTab() {
        assertEquals(AppLink.Target(AppLink.Tab.CALENDAR, day(12, 25)), AppLink.target(DayLink.url(day(12, 25), cal), cal))
    }

    @Test fun badLinksAreRefusedOrReadPlainly() {
        assertNull(AppLink.target("simplify://memo/2026-02-31", cal))
        assertNull(AppLink.target("simplify://settings/2026-12-07", cal))
        assertNull(AppLink.target("https://memo/2026-12-07", cal))
        // An unknown scope or a note that is no UUID reads as the day without a note.
        assertEquals(AppLink.Target(AppLink.Tab.TODO, day(12, 7)), AppLink.target("simplify://todo/2026-12-07?scope=year&note=x", cal))
    }

    // The shared day

    @Test fun arrowsMoveByThePeriodOnScreen() {
        assertEquals(day(12, 6), DayFollow.step(day(12, 7), PeriodScope.DAY, -1, cal))
        assertEquals(day(12, 14), DayFollow.step(day(12, 7), PeriodScope.WEEK, 1, cal))
        assertEquals(day(1, 1, year = 2027), DayFollow.step(day(12, 31), PeriodScope.DAY, 1, cal))
        // A month keeps the day number, clamped to the shorter month.
        assertEquals(day(2, 28), DayFollow.step(day(1, 31), PeriodScope.MONTH, 1, cal))
        assertEquals(day(11, 7), DayFollow.step(day(12, 7), PeriodScope.MONTH, -1, cal))
    }

    @Test fun headersNameTheDayWeekAndMonth() {
        assertEquals("12월 7일" to "월", DayFollow.title(day(12, 7), PeriodScope.DAY, cal))
        assertEquals("12월 1주차" to "12.6 – 12.12", DayFollow.title(day(12, 9), PeriodScope.WEEK, cal))
        assertEquals("12월" to "2026", DayFollow.title(day(12, 7), PeriodScope.MONTH, cal))
    }

    // Widgets

    @Test fun titlesOnlyCellsShowThreeOrTwoAndMore() {
        assertEquals(0 to 0, WidgetContent.cellFit(0))
        assertEquals(3 to 0, WidgetContent.cellFit(3))
        assertEquals(2 to 2, WidgetContent.cellFit(4))
        assertEquals(2 to 7, WidgetContent.cellFit(9))
        assertEquals(0 to 2, WidgetContent.cellFit(2, lines = 1))
    }

    @Test fun titlesOnlyCellsListHolidaysThenAllDayThenTimed() {
        val start = day(12, 25)
        fun event(title: String, hour: Long?, holiday: Boolean = false): WidgetEvent {
            val from = hour?.let { start.plusSeconds(it * 3600) } ?: start
            return WidgetEvent(title, title, from, if (hour == null) day(12, 26) else from.plusSeconds(3600), hour == null, hour == null,
                Palette.BLUE, isHoliday = holiday)
        }
        val events = listOf(event("저녁", 19), event("성탄절", null, holiday = true), event("여행", null), event("점심", 12))
        val cell = WidgetContent.ledger(start, day(12, 7), events, cal).flatten().first { it.date == start }
        assertEquals(listOf("성탄절", "여행", "점심", "저녁"), cell.titled.map { it.title })
        assertTrue(cell.isRed && cell.count == 3)
    }

    @Test fun theMemoWidgetReadsFirstLinesInPlainWords() {
        val text = t("12.07 08:30 출근길 확인\n\n") + t("디자인 리뷰", MemoAttrs(paragraph = MemoParagraph.HEADING)) + t("\n────────\n") +
            MemoChips.chip(UUID.randomUUID(), "견적서 보내기", true) + t("\n셋째\n넷째")
        val (lines, more) = WidgetMemo.lines(text, 3)
        assertEquals(listOf(
            WidgetMemo.Line(WidgetMemo.Kind.Plain, "08:30", "출근길 확인"),
            WidgetMemo.Line(WidgetMemo.Kind.Heading, null, "디자인 리뷰"),
            WidgetMemo.Line(WidgetMemo.Kind.Todo(true), null, "견적서 보내기"),
        ), lines)
        assertEquals(2, more)
    }

    /** Swift reads the link's path as written, so an encoded date is not a day. */
    @Test fun anEncodedPathIsNotADay() {
        assertNull(AppLink.target("simplify://day/2026%2D12%2D25", cal))
    }
}
