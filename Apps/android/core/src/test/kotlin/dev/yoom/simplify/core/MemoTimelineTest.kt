package dev.yoom.simplify.core

import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.Letters
import dev.yoom.simplify.core.store.MemoLists
import dev.yoom.simplify.core.store.MemoTimeline
import dev.yoom.simplify.core.store.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of MemoTimelineTests.swift, with the two memo cases of its PanelLayoutTests
 * (linesWithATabUnderATimeLineAreItsChildren, returnOnAChildKeepsItUnderTheTimeLine). Skipped:
 * PanelLayoutTests' other five cases (PanelLayout, the Mac window's panel widths).
 */
class MemoTimelineTest {
    private val cal = PeriodTest.calendar()

    @Test fun rulesAreOneLetterMoreThanThreeTimes() {
        for (rule in listOf("────────────", "━━━━", "----", "====================", "  ────  ", "____\t")) assertTrue(MemoTimeline.isRule(rule), rule)
        for (words in listOf("───", "---", "──━━", "── ──", "──── 회의", "****", "", "    ")) assertTrue(!MemoTimeline.isRule(words), words)
    }

    @Test fun timelineLinesStartWithTheirTime() {
        assertEquals(11, MemoTimeline.stampLength("11.02 08:30 AI 허브 배포 확인"))
        assertEquals(11, MemoTimeline.stampLength("11.02 08:30"))
        assertEquals(17, MemoTimeline.stampLength("11.02 08:30-09:15 회의"))
        assertEquals(11, MemoTimeline.stampLength("01.31 23:59\t끝"))
        for (line in listOf("11.02 08:30-9 회의", "11.02 08:30회의", "11.2 08:30 회의", " 11.02 08:30 회의", "13.02 08:30 회의",
            "11.32 08:30 회의", "11.02 24:00 회의", "11.02 08:60 회의", "１１.02 08:30 회의", "회의 11.02 08:30")) {
            assertNull(MemoTimeline.stampLength(line), line)
        }
    }

    @Test fun stampsAreZeroPadded() {
        assertEquals("03.04 09:05", MemoTimeline.stamp(PeriodTest.date(2026, 3, 4), cal.instant(2026, 11, 3, 9, 5), cal))
    }

    @Test fun aDayMemoNamesItsOwnDay() {
        val memo = Period(PeriodTest.date(2026, 11, 2), PeriodScope.DAY, cal)
        assertEquals(memo.start, MemoTimeline.stampDay(memo, PeriodTest.date(2026, 11, 3), memo.start))
    }

    @Test fun weekAndMonthMemosNameTodayInsideThemAndTheChosenDayOutside() {
        val today = cal.startOfDay(PeriodTest.date(2026, 11, 3))
        val chosen = cal.startOfDay(PeriodTest.date(2026, 11, 5))
        assertEquals(today, MemoTimeline.stampDay(Period(chosen, PeriodScope.WEEK, cal), today, chosen))
        assertEquals(today, MemoTimeline.stampDay(Period(chosen, PeriodScope.MONTH, cal), today, chosen))
        val later = cal.startOfDay(PeriodTest.date(2026, 12, 9))
        assertEquals(later, MemoTimeline.stampDay(Period(later, PeriodScope.WEEK, cal), today, later))
        assertEquals(later, MemoTimeline.stampDay(Period(later, PeriodScope.MONTH, cal), today, later))
    }

    @Test fun anEmptyLineTakesTheTimeAtItsFront() {
        assertEquals(MemoTimeline.Insertion(3, "11.03 14:25 ", 15), MemoTimeline.insertion("회의\n\n끝", 3, "11.03 14:25"))
        assertEquals(MemoTimeline.Insertion(0, "11.03 14:25 ", 12), MemoTimeline.insertion("", 0, "11.03 14:25"))
    }

    @Test fun aLineWithWordsGetsANewLineUnderIt() {
        val memo = "11.02 09:30 배포 확인\n다음 줄"
        val put = MemoTimeline.insertion(memo, 4, "11.03 14:25")
        assertEquals(MemoTimeline.Insertion(17, "\n11.03 14:25 ", 30), put)
        val letters = Letters.split(memo).toMutableList().also { it.add(put.offset, put.text) }.joinToString("")
        assertEquals("11.02 09:30 배포 확인\n11.03 14:25 \n다음 줄", letters)
        val count = Letters.count(memo)
        val last = MemoTimeline.insertion(memo, count, "11.03 14:25")
        assertTrue(last.offset == count && last.text == "\n11.03 14:25 ")
        assertEquals(11, MemoTimeline.stampLength(letters.split("\n")[1]))
    }

    @Test fun linesWithATabUnderATimeLineAreItsChildren() {
        val string = "11.02 08:30 회의\n\t안건 정리\n\t• 견적서\n\t\t• 시안\n그냥 줄\n\t탭 줄\n11.02 09:00\n\n\t빈 줄 다음"
        fun line(index: Int): TextRange {
            var start = 0
            repeat(index) { start = Letters.lineRange(string, start).end }
            return MemoLists.lineContent(Letters.lineRange(string, start), string)
        }
        assertEquals(listOf(false, true, true, true, false, false, false, false, false), (0 until 9).map { MemoTimeline.isChild(line(it), string) })
        assertEquals(listOf(1, 2, 3), MemoTimeline.childLines(string))
        val item = MemoLists.marker(string, line(2))
        assertTrue(item?.level == 1 && item.offset == 1 && item.labelLevel == 0)
        assertEquals(1, MemoLists.marker(string, line(3))?.labelLevel)
        assertEquals(1, MemoLists.marker("11.02 08:30 회의\n\t1. 하나", TextRange.of(15, 6))?.number)
    }

    @Test fun returnOnAChildKeepsItUnderTheTimeLine() {
        fun applied(change: MemoLists.Change?, text: String): String? {
            if (change == null) return null
            val s = StringBuilder(text)
            for (e in change.edits) s.replace(e.range.start, e.range.end, e.text)
            return s.toString()
        }
        val plain = "11.02 08:30 회의\n\t안건"
        val next = MemoLists.returnKey(plain, plain.length)
        assertEquals(plain + "\n\t", applied(next, plain))
        assertEquals(plain.length + 2, next?.selection?.start)
        val empty = "11.02 08:30 회의\n\t안건\n\t"
        assertEquals("11.02 08:30 회의\n\t안건\n", applied(MemoLists.returnKey(empty, empty.length), empty))
        assertNull(MemoLists.returnKey("11.02 08:30 회의", 14))
        assertNull(MemoLists.returnKey("그냥\n\t탭", 5))
        val list = "11.02 08:30 회의\n\t1. 하나"
        assertEquals(list + "\n\t2. ", applied(MemoLists.returnKey(list, list.length), list))
        val emptyItem = "11.02 08:30 회의\n\t1. 하나\n\t2. "
        assertEquals("11.02 08:30 회의\n\t1. 하나\n\t", applied(MemoLists.returnKey(emptyItem, emptyItem.length), emptyItem))
        val tabbed = MemoLists.indent(list + "\n\t2. 둘", TextRange.of(list.length + 3, 0), 1)
        assertEquals(list + "\n\t\ta. 둘", applied(tabbed, list + "\n\t2. 둘"))
        assertNull(MemoLists.indent(list, TextRange.of(list.length, 0), -1))
        val made = MemoLists.setKind(MemoLists.Kind.NUMBER, plain, TextRange.of(plain.length, 0))
        assertEquals("11.02 08:30 회의\n\t1. 안건", applied(made, plain))
    }

    /** The stamp is in ASCII figures whatever the device's language, or it would not read back as a stamp. */
    @Test fun theStampIgnoresTheDeviceLocale() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"))
            val cal = dev.yoom.simplify.core.period.SimplifyCalendar(1, java.time.ZoneId.of("Asia/Seoul"))
            assertEquals("11.03 09:05", MemoTimeline.stamp(cal.instant(2026, 11, 3), cal.instant(2026, 11, 3, 9, 5), cal))
        } finally {
            java.util.Locale.setDefault(before)
        }
    }
}
