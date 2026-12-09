package dev.yoom.simplify.core

import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoMath
import dev.yoom.simplify.core.store.MemoScript
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of MemoMathTests.swift. */
class MemoMathTest {
    private fun t(s: String, a: MemoAttrs = MemoAttrs.NONE) = AttributedText(s, a)
    private val math = MemoAttrs(math = true)

    @Test fun oldScriptsInAFormulaBecomeLaTeX() {
        val text = t("w = 0.9w", math) + t("0", MemoAttrs(math = true, script = MemoScript.LOWERED)) + t(" 그리고 ") +
            t("x", math) + t("10", MemoAttrs(math = true, script = MemoScript.RAISED))
        val upgraded = MemoMath.upgradingScripts(text)
        assertEquals("w = 0.9w_{0} 그리고 x^{10}", upgraded.string)
        assertTrue(upgraded.runs.none { it.attributes.script != null })
        assertEquals(listOf("w = 0.9w_{0}", "x^{10}"), MemoMath.formulas(upgraded).map { it.latex })
    }

    @Test fun scriptsOutsideFormulasStay() {
        val text = t("H") + t("2", MemoAttrs(script = MemoScript.LOWERED)) + t("O")
        assertEquals(text, MemoMath.upgradingScripts(text))
    }

    @Test fun otherFormattingOfAScriptIsKept() {
        val upgraded = MemoMath.upgradingScripts(t("2", MemoAttrs(math = true, script = MemoScript.RAISED, ink = Palette.BLUE)))
        assertEquals("^{2}", upgraded.string)
        assertTrue(upgraded.runs.all { it.attributes.ink == Palette.BLUE && it.attributes.math })
    }

    @Test fun aScriptAcrossLinesWrapsEachLine() {
        assertEquals("_{a}\n_{b}", MemoMath.upgradingScripts(t("a\nb", MemoAttrs(math = true, script = MemoScript.LOWERED))).string)
    }

    @Test fun formulasStopAtLineBreaksAndPlainLetters() {
        val text = t("a", math) + t("b", MemoAttrs(math = true, bold = true)) + t(" 와 ") + t("c\nd", math)
        assertEquals(listOf("ab", "c", "d"), MemoMath.formulas(text).map { it.latex })
        assertTrue(MemoMath.formulas(text).none { it.isDisplay })
    }

    @Test fun aDollarLineIsAFormulaOfItsOwn() {
        val text = t("위\n$$ \\sum_i p_i\n아래 ") + t("$$ 코드", MemoAttrs(code = true))
        val formulas = MemoMath.formulas(text)
        assertEquals(1, formulas.size)
        assertEquals("\\sum_i p_i", formulas.first().latex)
        assertTrue(formulas.first().isDisplay)
        assertEquals("\\sum_i p_i", text.substring(formulas.first().range))
        assertNull(MemoMath.displayLaTeX("$\$x"))
    }

    @Test fun plainTextMarksFormulas() {
        val text = t("값: ") + t("x^2", math) + t(" 끝\n$$ \\frac{a}{b}")
        assertEquals("값: \$x^2$ 끝\n$$\\frac{a}{b}$$", MemoMath.plainText(text))
        assertEquals("수식 없음", MemoMath.plainText(t("수식 없음")))
    }

    @Test fun theFormulaSheetPutsInAndChangesFormulas() {
        val text = t("넓이는 \n끝")
        val caret = MemoMath.insert(" \\pi r^2 \n", false, text, 4, MemoAttrs(bold = true))
        assertTrue(text.string == "넓이는 \\pi r^2\n끝" && caret == 11)
        val inline = assertNotNull(MemoMath.formulas(text).firstOrNull())
        assertTrue(inline.latex == "\\pi r^2" && !inline.isDisplay)
        assertTrue(text.runs(inline.range).all { it.attributes.math && it.attributes.bold })
        val lines = t("위")
        assertTrue(MemoMath.insert("x", true, lines, 1) == 7 && lines.string == "위\n$$ x\n")
        val empty = t("위\n\n아래")
        assertTrue(MemoMath.insert("y", true, empty, 2) == 7 && empty.string == "위\n$$ y\n아래")
        assertNull(MemoMath.insert("  ", false, empty, 0))
        val display = t("$$ a\n끝")
        assertTrue(MemoMath.insert("b", false, display, 0) == 6 && display.string == "$$ a\nb\n끝")
        val beside = t("보기 ") + t("x", math)
        assertTrue(MemoMath.insert("y", false, beside, 4) == 6 && beside.string == "보기 x y")
        assertEquals(2, MemoMath.formulas(beside).size)

        val stored = assertNotNull(MemoMath.formulas(text, TextRange.of(0, 12)).firstOrNull())
        val changed = text.copy()
        assertTrue(MemoMath.replace(stored, "\\pi d", changed) == 9 && changed.string == "넓이는 \\pi d\n끝")
        val changedFormula = assertNotNull(MemoMath.formulas(changed).firstOrNull())
        assertTrue(changed.runs(changedFormula.range).all { it.attributes.bold })
        val cleared = text.copy()
        assertTrue(MemoMath.replace(stored, "", cleared) == 4 && cleared.string == "넓이는 \n끝")
        val line = assertNotNull(MemoMath.formulas(empty, TextRange.of(2, 5)).firstOrNull())
        val newLine = empty.copy()
        MemoMath.replace(line, "z^2", newLine)
        assertEquals("위\n$$ z^2\n아래", newLine.string)
        val noLine = empty.copy()
        assertTrue(MemoMath.replace(line, "", noLine) == 2 && noLine.string == "위\n아래")
        val moved = t("앞") + text
        assertTrue(MemoMath.replace(stored, "q", moved) == null && moved.string == "앞넓이는 \\pi r^2\n끝")
    }

    @Test fun formulasSurviveTheRoundTripUnchanged() {
        val text = t("근의 공식: ") + t("x = \\frac{-b}{2a}", math)
        assertEquals(text, MemoText.decode(MemoText.encode(text)))
        assertTrue(MemoText.encode(text)!!.toString(Charsets.UTF_8).contains(""""v":1"""))
    }

    /** `\r\n` is one letter in Swift, so it does not split the formula. */
    @Test fun aScriptKeepsACarriageReturnLineFeedInside() {
        assertEquals("_{a\r\nb}", MemoMath.upgradingScripts(t("a\r\nb", MemoAttrs(math = true, script = MemoScript.LOWERED))).string)
    }
}
