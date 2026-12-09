package dev.yoom.simplify.core

import dev.yoom.simplify.core.mobile.MemoEditGate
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
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Port of MobileTests.swift, its memo lock cases (MemoLocks, MemoEditGate) and the chip refresh
 * case. Skipped: openingAnotherMemoNeverWritesTheFirstOnesLettersIntoIt (SwiftData store); and,
 * outside this port's scope, linksRoundTripWithTabScopeAndNote, theMacDayLinkOpensTheCalendarTab,
 * badLinksAreRefusedOrReadPlainly (AppLink), arrowsMoveByThePeriodOnScreen,
 * headersNameTheDayWeekAndMonth (mobile screen headers), theMemoWidgetFollowsTheEntrysDay,
 * titlesOnlyCellsShowThreeOrTwoAndMore, titlesOnlyCellsListHolidaysThenAllDayThenTimed,
 * theMemoWidgetReadsFirstLinesInPlainWords (widgets).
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
}
