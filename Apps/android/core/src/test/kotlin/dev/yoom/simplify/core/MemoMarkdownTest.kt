package dev.yoom.simplify.core

import dev.yoom.simplify.core.store.MemoMarkdown
import dev.yoom.simplify.core.store.MemoTimeline
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Port of MemoMarkdownTests.swift, the telling cases. Skipped (MemoMarkdown.memoText needs a
 * CommonMark parser, not ported without a new dependency): headingsBecomeParagraphStyles,
 * emphasisCodeAndStrike, codeBlocksAreWholeLinesWithoutTheirLanguage, listsBecomeMemoListLetters,
 * levelsAreTabsWhateverTheIndent, numbersByLevel, quotesAndListsInThem, todoLinesAreDashItemsNotChips,
 * linksOnlyWithAddressesTheMemoTakes, picturesAreTheirDescriptionLinked, tablesBecomeMemoTables,
 * inlineFormulasKeepTheirMarksOut, displayFormulasBecomeFormulaLines, formulasInHeadingsHtmlAndBetweenLines,
 * moneyIsNotAFormula, formulasInCodeStayAsWritten, blankLinesBetweenBlocksAreOne,
 * linesInAnItemOrQuoteStayInIt, htmlAndFootnotesStayLetters, storedAndReadBack. rulesBecomeRuleLines
 * keeps only its rule check.
 */
class MemoMarkdownTest {
    @Test fun sureSignsAreMarkdown() {
        for (words in listOf("# 제목", "### 소제목\n글", "```\ncode\n```", "~~~swift\nx\n~~~", "이건 **굵게** 써요", "__굵게__ 글", "~~취소~~",
            "*기울임* 글", "_기울임_ 글", "`npm i` 실행", "[문서](https://a.com)", "![그림](https://a.com/x.png)",
            "- [ ] 할 일", "* [x] 끝", "$$\nx^2\n$$", "**강조**는 이렇게")) {
            assertTrue(MemoMarkdown.looks(words), words)
        }
    }

    @Test fun otherWordsAreNot() {
        for (words in listOf("그냥 글", "a*b*c", "2*3*4 = 24", "snake_case_name", "my_var_name 값", "/usr/local/my_file_name.txt",
            "C:\\Users\\me\\*.txt", "2026-11-11", "$5와 $10", "$10 and $20", "가격 $3.50", "#해시태그", "#1 이슈",
            "• 목록\n• 둘", "- 대시\n- 둘", "1. 하나\n2. 둘", "> 인용", "----", "x * y * z", "__init__.py", "__굵게__는",
            "if __name__ == \"__main__\":", "def __init__(self):", "__note__ 한 단어", "a ~~ b", "[참고]")) {
            assertTrue(!MemoMarkdown.looks(words), words)
        }
    }

    @Test fun rulesBecomeRuleLines() {
        assertTrue(MemoTimeline.isRule(MemoMarkdown.RULE))
    }
}
