package dev.yoom.simplify.core

import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.Letters
import dev.yoom.simplify.core.store.MemoTodoLines
import dev.yoom.simplify.core.store.TextRange
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoParagraph
import dev.yoom.simplify.core.store.MemoScript
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.MemoryDiaryStore
import dev.yoom.simplify.core.store.DiaryNote
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import java.time.Instant
import dev.yoom.simplify.core.sync.SyncMerge
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of MemoTests.swift. The store cases run over [MemoryDiaryStore];
 * otherAttributesAreDropped keeps only its memo half (no SwiftUI font/colour attributes here).
 */
class MemoTest {
    private fun t(s: String, a: MemoAttrs = MemoAttrs.NONE) = AttributedText(s, a)
    private fun json(text: AttributedText) = MemoText.encode(text)!!.toString(Charsets.UTF_8)
    private fun data(s: String) = s.toByteArray()

    @Test fun formattingSurvivesTheRoundTrip() {
        var text = t("다음 주까지 ")
        text += t("견적서", MemoAttrs(bold = true, ink = Palette.RED, highlight = Palette.YELLOW))
        text += t(" 최종본", MemoAttrs(italic = true))
        text += t(" 보내기\n")
        text += t("brew upgrade", MemoAttrs(code = true))
        text += t("\n")
        text += t("w = 0.9w", MemoAttrs(math = true))
        text += t("0", MemoAttrs(math = true, script = MemoScript.LOWERED))
        val back = MemoText.decode(MemoText.encode(text))
        assertEquals(text, back)
        val bold = back.runs.first { it.attributes.bold }
        assertEquals("견적서", back.substring(bold.range))
        assertEquals(Palette.RED, bold.attributes.ink)
        assertEquals(Palette.YELLOW, bold.attributes.highlight)
    }

    @Test fun otherAttributesAreDropped() {
        val back = MemoText.decode(MemoText.encode(t("링크와 글꼴", MemoAttrs(bold = true))))
        assertEquals(1, back.runs.size)
        assertTrue(back.runs.first().attributes.bold)
    }

    @Test fun codeBlocksKeepNoHighlight() {
        val back = MemoText.decode(MemoText.encode(t("let x = 1", MemoAttrs(code = true, highlight = Palette.PINK))))
        assertNull(back.runs.first().attributes.highlight)
        assertTrue(back.runs.first().attributes.code)
    }

    @Test fun unknownColourNamesAndBadDataAreIgnored() {
        val text = MemoText.decode(data("""{"v":1,"runs":[{"t":"가","c":"gold","h":"blue","x":1},{"t":"나"}]}"""))
        assertEquals("가나", text.string)
        assertNull(text.runs.first().attributes.ink)
        assertEquals(Palette.BLUE, text.runs.first().attributes.highlight)
        assertEquals(AttributedText(), MemoText.decode(data("not json")))
        assertEquals(AttributedText(), MemoText.decode(null))
    }

    @Test fun unreadableBodiesAreToldApart() {
        assertEquals(AttributedText(), MemoText.decodeIfReadable(null))
        assertNull(MemoText.decodeIfReadable(data("not json")))
        assertNull(MemoText.decodeIfReadable(data("""{"v":3,"runs":[{"t":"새 형식"}]}""")))
        assertEquals("가", MemoText.decodeIfReadable(MemoText.encode(t("가")))?.string)
    }

    @Test fun underlineStrikeAndParagraphsSurviveTheRoundTrip() {
        var text = t("11월 정리", MemoAttrs(paragraph = MemoParagraph.TITLE))
        text += t("\n")
        text += t("밑줄", MemoAttrs(underline = true))
        text += t(" 지운 말", MemoAttrs(strike = true))
        text += t("\n")
        text += t("회의", MemoAttrs(paragraph = MemoParagraph.HEADING))
        text += t("\n")
        text += t("결정", MemoAttrs(paragraph = MemoParagraph.SUB, bold = true))
        val data = MemoText.encode(text)!!
        val json = data.toString(Charsets.UTF_8)
        assertTrue(json.contains(""""p":"title"""") && json.contains(""""p":"heading"""") && json.contains(""""p":"sub""""))
        assertTrue(json.contains(""""u":true""") && json.contains(""""x":true"""))
        assertEquals(text, MemoText.decode(data))
        assertEquals(text, MemoText.decodeIfReadable(data))
    }

    @Test fun versionTwoOnlyForTheNewKeys() {
        fun version(text: AttributedText) = Json.parseToJsonElement(json(text)).jsonObject["v"]!!.jsonPrimitive.content.toInt()
        assertEquals(1, version(t("• 하나\n1. 둘\n> 셋")))
        assertEquals(1, version(t("굵게", MemoAttrs(bold = true))))
        assertEquals(2, version(t("밑줄", MemoAttrs(underline = true))))
        assertEquals(2, version(t("취소", MemoAttrs(strike = true))))
        assertEquals(2, version(t("제목", MemoAttrs(paragraph = MemoParagraph.HEADING))))
        assertEquals(2, version(t("가\t나", MemoAttrs(table = "t"))))
        assertEquals(1, version(t("가\t나")))
    }

    @Test fun versionOneMemosStillRead() {
        val text = MemoText.decodeIfReadable(data("""{"v":1,"runs":[{"t":"예전 ","b":true},{"t":"메모","c":"blue"}]}"""))
        assertEquals("예전 메모", text?.string)
        assertTrue(text!!.runs.first().attributes.bold)
    }

    @Test fun badValuesUnderTheNewKeysAreDropped() {
        val text = MemoText.decode(data("""{"v":2,"runs":[{"t":"가","u":"yes","p":"poster"},{"t":"나","x":true}]}"""))
        assertEquals("가나", text.string)
        assertTrue(!text.runs.first().attributes.underline)
        assertNull(text.runs.first().attributes.paragraph)
        assertTrue(text.runs.last().attributes.strike)
    }

    @Test fun neighbouringRunsWithTheSameFormattingJoin() {
        assertEquals("""{"runs":[{"t":"하나둘"}],"v":1}""", json(t("하나") + t("둘")))
    }

    @Test fun blankTextEncodesToNothing() {
        assertNull(MemoText.encode(AttributedText()))
        assertNull(MemoText.encode(t(" \n\t")))
    }

    /** Kotlin only: the sync fixture's memo bodies (every format key) decode and encode back to the same bytes (docs/SYNC_FORMAT.md §8). */
    @Test fun fixtureBodiesRoundTripByteForByte() {
        val notes = javaClass.getResource("/sync-format3/notes.json")!!.readText()
        val bodies = Json.parseToJsonElement(notes).jsonObject["data"]!!.jsonObject["notes"]!!.jsonArray
            .mapNotNull { it.jsonObject["body"]?.jsonPrimitive?.content?.takeIf(String::isNotEmpty) }
            .map { Base64.getDecoder().decode(it) }
        assertTrue(bodies.isNotEmpty())
        for (body in bodies) {
            val text = assertNotNull(MemoText.decodeIfReadable(body))
            assertEquals(body.toString(Charsets.UTF_8), MemoText.encode(text)!!.toString(Charsets.UTF_8))
        }
    }

    @Test fun controlLettersAndSlashesAreEscapedAsSwiftDoes() {
        assertEquals("""{"runs":[{"t":"a\/b\"\\\n\t\u0001"}],"v":1}""", json(t("a/b\"\\\n\t\u0001")))
    }

    /** Kotlin only: letters are counted as Swift's Characters (emoji sequences, Hangul jamo and `\r\n` one letter each). */
    @Test fun lettersCountAsSwiftCharacters() {
        assertEquals(4, Letters.count("👨‍👩‍👧한\u1100\u1161\r\n"))
        assertEquals(listOf(TextRange(0, 1), TextRange(3, 4)), MemoTodoLines.lines("a\r\nb"))
        assertTrue(Letters.isBlank(" \u3000\n\u00A0") && !Letters.isBlank("\u200B"))
    }

    @Test fun damagedUtf8IsUnreadable() {
        val bytes = """{"runs":[{"t":"가"}],"v":1}""".toByteArray().toMutableList()
        bytes.add(bytes.indexOf('}'.code.toByte()) - 1, 0xFF.toByte())
        assertNull(MemoText.decodeIfReadable(bytes.toByteArray()))
    }

    @Test fun formattingHalfAnEmojiKeepsTheEmoji() {
        val text = AttributedText("a😀b")
        text.update(TextRange(0, 2)) { it.copy(bold = true) }
        assertEquals("a😀b", MemoText.decode(MemoText.encode(text)).string)
    }

    @Test fun aDecomposedCopyIsNotJoinedAgain() {
        val winner = MemoText.encode(t("한글 메모"))!!
        val loser = MemoText.encode(t(java.text.Normalizer.normalize("한글 메모", java.text.Normalizer.Form.NFD)))!!
        assertEquals(winner.toList(), SyncMerge.joined(winner, loser)?.toList())
    }

    // The store

    private val cal = PeriodTest.calendar()

    @Test fun saveMakesUpdatesAndDeletesTheNote() {
        val store = MemoryDiaryStore()
        val day = Period(PeriodTest.date(2026, 10, 26), PeriodScope.DAY, cal)
        val first = Instant.ofEpochSecond(1_000)

        assertEquals(false, Memos.save(t(""), day, store))
        assertTrue(store.notes().isEmpty())

        assertTrue(Memos.save(t("워크숍 준비"), day, store, first))
        assertEquals("워크숍 준비", Memos.text(day, store).string)

        // Saving the same text keeps the old time.
        Memos.save(t("워크숍 준비"), day, store, first.plusSeconds(60))
        assertEquals(first, Memos.note(day, store)?.updatedAt)

        Memos.save(t("워크숍 준비 끝"), day, store, first.plusSeconds(120))
        assertEquals(first.plusSeconds(120), Memos.note(day, store)?.updatedAt)

        assertEquals(false, Memos.save(t("  \n"), day, store))
        assertTrue(store.notes().isEmpty())
    }

    @Test fun aPeriodsMemosStaySeparate() {
        val store = MemoryDiaryStore()
        val day = Period(PeriodTest.date(2026, 10, 26), PeriodScope.DAY, cal)
        for ((offset, body) in listOf("옛 메모", "새 메모").withIndex()) {
            store.put(DiaryNote.of(day).copy(body = MemoText.encode(t(body)), updatedAt = Instant.ofEpochSecond(offset * 100L)))
        }

        // Both stay; the first made is the period's first memo.
        Memos.save(t("새 메모 고침"), day, store)
        assertEquals(2, Memos.notes(day, store).size)
    }

    @Test fun dayWeekAndMonthMemosAreKeptApart() {
        val store = MemoryDiaryStore()
        val date = PeriodTest.date(2026, 10, 26)
        val day = Period(date, PeriodScope.DAY, cal)
        val week = Period(date, PeriodScope.WEEK, cal)
        val month = Period(date, PeriodScope.MONTH, cal)
        Memos.save(t("하루"), day, store)
        Memos.save(t("한 주"), week, store)
        Memos.save(t("한 달"), month, store)

        assertEquals(setOf("2026-10-26", "2026-W44", "2026-10"), Memos.keys(store))
        assertEquals("한 주", Memos.text(week, store).string)
        assertEquals("한 달", Memos.text(month, store).string)
        assertEquals(AttributedText(), Memos.text(day.advanced(1), store))

        Memos.save(AttributedText(), week, store)
        assertEquals(setOf("2026-10-26", "2026-10"), Memos.keys(store))
    }
}
