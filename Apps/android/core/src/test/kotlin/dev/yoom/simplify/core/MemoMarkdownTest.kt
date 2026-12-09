package dev.yoom.simplify.core

import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoLists
import dev.yoom.simplify.core.store.MemoMarkdown
import dev.yoom.simplify.core.store.MemoParagraph
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.MemoTimeline
import dev.yoom.simplify.core.store.MemoTodoLines
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Port of MemoMarkdownTests.swift. */
class MemoMarkdownTest {
    private fun memo(markdown: String) = MemoMarkdown.memoText(markdown) { "t1" }

    private fun letters(text: AttributedText) = text.string

    /** The letters carrying [key] (true or a value), in order, joined by `|`. */
    private fun marked(text: AttributedText, key: (MemoAttrs) -> Any?) =
        text.runs(value = key).filter { it.first != null && it.first != false }.joinToString("|") { text.substring(it.second) }

    private fun links(text: AttributedText) = text.runs { it.link }.mapNotNull { it.first }

    // Telling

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

    // Paragraph styles and letters

    @Test fun headingsBecomeParagraphStyles() {
        val text = memo("# 제목\n## 머리말\n### 부\n#### 더 작은")
        assertEquals("제목\n머리말\n부\n더 작은", letters(text))
        val styles = MemoTodoLines.lines(text).map { text.attributesAt(it.start).paragraph }
        assertEquals(listOf(MemoParagraph.TITLE, MemoParagraph.HEADING, MemoParagraph.SUB, MemoParagraph.SUB), styles)
        // The line breaks are not styled.
        assertTrue(text.runs.filter { it.attributes.paragraph != null }.all { '\n' !in text.substring(it.range) })
    }

    @Test fun emphasisCodeAndStrike() {
        val text = memo("글 **굵게** *기울* _또_ __굵__ ~~취소~~ `코드` ***둘 다***")
        assertEquals("글 굵게 기울 또 굵 취소 코드 둘 다", letters(text))
        assertEquals("굵게|굵|둘 다", marked(text) { it.bold })
        assertEquals("기울|또|둘 다", marked(text) { it.italic })
        assertEquals("취소", marked(text) { it.strike })
        assertEquals("코드", marked(text) { it.inlineCode })
    }

    @Test fun codeBlocksAreWholeLinesWithoutTheirLanguage() {
        val text = memo("앞\n\n```swift\nlet a = 1\n\nlet b = *2*\n```\n\n    들여쓴 코드\n")
        assertEquals("앞\n\nlet a = 1\n\nlet b = *2*\n\n들여쓴 코드", letters(text))
        assertEquals("let a = 1\n\nlet b = *2*|들여쓴 코드", marked(text) { it.code })
        assertTrue(text.runs.none { it.attributes.italic })
    }

    // Lists and quotes

    @Test fun listsBecomeMemoListLetters() {
        val text = memo("- 대시\n* 별\n+ 더하기\n\n1. 하나\n2. 둘\n\n글\n\n5. 다섯\n6. 여섯")
        assertEquals("- 대시\n• 별\n• 더하기\n\n1. 하나\n2. 둘\n\n글\n\n5. 다섯\n6. 여섯", letters(text))
        // A blank line between items keeps one list, numbered on as Markdown shows it.
        assertEquals("1. 하나\n\n2. 둘", letters(memo("1. 하나\n\n7. 둘")))
    }

    @Test fun levelsAreTabsWhateverTheIndent() {
        val expected = "- 하나\n\t- 둘\n\t\t- 셋\n- 넷"
        assertEquals(expected, letters(memo("- 하나\n  - 둘\n    - 셋\n- 넷")))
        assertEquals(expected, letters(memo("- 하나\n    - 둘\n        - 셋\n- 넷")))
        assertEquals(expected, letters(memo("- 하나\n\t- 둘\n\t\t- 셋\n- 넷")))
    }

    @Test fun numbersByLevel() {
        val text = memo("1. 하나\n   1. 가\n   2. 나\n      1. 첫\n2. 둘")
        assertEquals("1. 하나\n\ta. 가\n\tb. 나\n\t\ti. 첫\n2. 둘", letters(text))
        // As the memo reads them back.
        val markers = MemoTodoLines.lines(text).map { MemoLists.marker(text.substring(it))?.number }
        assertEquals(listOf(1, 1, 2, 1, 2), markers)
    }

    @Test fun quotesAndListsInThem() {
        val text = memo("> 인용 글\n> - 안의 목록\n> 1. 번호")
        assertEquals("> 인용 글\n> - 안의 목록\n> 1. 번호", letters(text))
        val kinds = MemoTodoLines.lines(text).map { MemoLists.marker(text.substring(it)) }
        assertEquals(listOf(MemoLists.Kind.QUOTE, MemoLists.Kind.DASH, MemoLists.Kind.NUMBER), kinds.map { it?.kind })
        assertTrue(kinds.drop(1).all { it?.quoted == true })
    }

    @Test fun todoLinesAreDashItemsNotChips() {
        val text = memo("- [ ] 할 일\n- [x] 끝난 일\n- [X] 또 끝")
        assertEquals("- 할 일\n- 끝난 일\n- 또 끝", letters(text))
        assertEquals("끝난 일|또 끝", marked(text) { it.strike })
        assertTrue(text.runs.all { it.attributes.todo == null })
    }

    // Links, rules, tables

    @Test fun linksOnlyWithAddressesTheMemoTakes() {
        val text = memo("[문서](https://a.com/x) [나쁜](javascript:alert(1)) [상대](docs/x.md) <https://b.com> [메일](mailto:me@a.com)")
        assertEquals("문서 나쁜 상대 https://b.com 메일", letters(text))
        assertEquals(listOf("https://a.com/x", "https://b.com", "mailto:me@a.com"), links(text))
    }

    // Not in the Swift tests: Foundation's output on macOS, run by hand.
    @Test fun addressesAreWrittenAsURLWritesThem() {
        assertEquals(listOf("https://a.com/%ED%95%9C", "https://a.com/%ED%95%9C?q=a%20b"),
            links(memo("[a](https://a.com/한) [b](<https://a.com/%ED%95%9C?q=a b>)")))
    }

    @Test fun bareAddressesAreLinks() {
        val text = memo("see https://x.com now, not `https://y.com`")
        assertEquals("see https://x.com now, not https://y.com", letters(text))
        assertEquals(listOf("https://x.com" to "https://x.com"), text.runs { it.link }.mapNotNull { (link, range) -> link?.let { text.substring(range) to it } })
        assertEquals("x", marked(memo("~x~")) { it.strike })
    }

    @Test fun picturesAreTheirDescriptionLinked() {
        val text = memo("![설명](https://a.com/x.png) ![](https://a.com/y.png) ![로컬](file:///x.png)")
        assertEquals("설명 https://a.com/y.png 로컬", letters(text))
        assertEquals(listOf("https://a.com/x.png", "https://a.com/y.png"), links(text))
    }

    @Test fun rulesBecomeRuleLines() {
        for (mark in listOf("---", "***", "___")) {
            val text = memo("위\n\n$mark\n\n아래")
            assertEquals("위\n\n────\n\n아래", letters(text), mark)
            assertTrue(MemoTimeline.isRule(MemoMarkdown.RULE))
        }
        // First, with no place of its own given by the parser.
        assertEquals("────\n\n아래", letters(memo("---\n\n**아래**")))
    }

    @Test fun tablesBecomeMemoTables() {
        val text = memo("# 표\n\n| 항목 | **값** |\n|---|---|\n| [링크](https://a.com) | ~~2~~ |\n| `c` | \$x_1\$ |\n\n끝")
        assertEquals("표\n\n항목\t값\n링크\t2\nc\t\$x_1\$\n\n끝", letters(text))
        assertTrue(text.runs.any { it.attributes.table == "t1" })
        assertEquals("값", marked(text) { it.bold })
        assertEquals("2", marked(text) { it.strike })
        assertEquals(listOf("https://a.com"), links(text))
        assertTrue(text.runs.none { it.attributes.math })
    }

    // Formulas

    @Test fun inlineFormulasKeepTheirMarksOut() {
        val text = memo("넓이는 \$\\pi r_1^2\$ 이고 *기울임*과 \$a_b * c_d\$")
        assertEquals("넓이는 \\pi r_1^2 이고 기울임과 a_b * c_d", letters(text))
        assertEquals("\\pi r_1^2|a_b * c_d", marked(text) { it.math })
        assertEquals("기울임", marked(text) { it.italic })
    }

    @Test fun displayFormulasBecomeFormulaLines() {
        assertEquals("위\n\n\$\$ \\sum_i p_i = 1\n\n아래", letters(memo("위\n\n\$\$\n\\sum_i p_i\n= 1\n\$\$\n\n아래")))
        assertEquals("\$\$ x_1 + x_2", letters(memo("\$\$x_1 + x_2\$\$")))
    }

    @Test fun formulasInHeadingsHtmlAndBetweenLines() {
        val heading = memo("# 에너지 \$E=mc^2\$")
        assertTrue(letters(heading) == "에너지 E=mc^2" && marked(heading) { it.math } == "E=mc^2")
        assertEquals("a\n\n<div>\$x\$</div>", letters(memo("**a**\n\n<div>\$x\$</div>")))
        // `$$` lines with words right above and below are still a formula line.
        assertEquals("식은\n\$\$ E=mc^2\n입니다", letters(memo("식은\n\$\$\nE=mc^2\n\$\$\n입니다")))
        // An unclosed `$$` takes nothing past a blank line.
        assertEquals("\$\$ 열림\n\n아래 끝\$\$", letters(memo("\$\$ 열림\n\n**아래** 끝\$\$")))
        assertTrue(letters(memo("# \$x\$ <b>\$y\$</b>")).none { it == MemoMarkdown.OPEN_MARK || it == MemoMarkdown.CLOSE_MARK })
    }

    @Test fun moneyIsNotAFormula() {
        val text = memo("**값** \$5와 \$10, \$10 and \$20, 가격 \$3.50")
        assertEquals("값 \$5와 \$10, \$10 and \$20, 가격 \$3.50", letters(text))
        assertTrue(text.runs.none { it.attributes.math })
    }

    @Test fun formulasInCodeStayAsWritten() {
        val text = memo("`\$HOME` 과 \$x\$\n\n```\necho \$a_b\$\n```")
        assertEquals("\$HOME 과 x\n\necho \$a_b\$", letters(text))
        assertEquals("x", marked(text) { it.math })
    }

    // Lines

    @Test fun blankLinesBetweenBlocksAreOne() {
        assertEquals("하나\n\n둘\n셋", letters(memo("**하나**\n\n\n\n둘\n셋\n\n\n")))
        assertEquals("제목\n본문", letters(memo("\n\n# 제목\n본문\n")))
    }

    @Test fun linesInAnItemOrQuoteStayInIt() {
        // A line break in the source stays one; under an item it is indented to its words.
        assertEquals("글 하나\n둘", letters(memo("**글** 하나\n둘")))
        assertEquals("- 하나\n\t이어서\n\n\t다음 문단\n- 둘", letters(memo("- **하나**\n  이어서\n\n  다음 문단\n- 둘")))
        assertEquals("> a\n> b", letters(memo("> **a**\n> b")))
    }

    @Test fun htmlAndFootnotesStayLetters() {
        assertEquals("a <b>굵게</b> 각주[^1]\n\n<div>블록</div>", letters(memo("**a** <b>굵게</b> 각주[^1]\n\n<div>블록</div>")))
    }

    @Test fun storedAndReadBack() {
        // Only keys the memo knows: it encodes and decodes as it is.
        val text = memo("# 제목\n- **굵게** [링크](https://a.com)\n\n```\ncode\n```\n\$x\$")
        val data = assertNotNull(MemoText.encode(text))
        assertEquals(text, MemoText.decode(data))
    }
}
