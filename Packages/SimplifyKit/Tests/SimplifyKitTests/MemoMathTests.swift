import Foundation
import Testing
@testable import SimplifyKit

/// Formulas: where they are, old formulas read as LaTeX, and the clipboard's plain text.
struct MemoMathTests {
    private func styled(_ string: String, _ build: (inout AttributeContainer) -> Void = { _ in }) -> AttributedString {
        var container = AttributeContainer()
        build(&container)
        return AttributedString(string, attributes: container)
    }

    private let math: (inout AttributeContainer) -> Void = { $0[MemoAttributes.Math.self] = true }

    @Test func oldScriptsInAFormulaBecomeLaTeX() {
        var text = styled("w = 0.9w", math)
        text += styled("0") { $0[MemoAttributes.Math.self] = true; $0[MemoAttributes.Script.self] = .lowered }
        text += styled(" 그리고 ")
        text += styled("x", math)
        text += styled("10") { $0[MemoAttributes.Math.self] = true; $0[MemoAttributes.Script.self] = .raised }
        let upgraded = MemoMath.upgradingScripts(text)
        #expect(String(upgraded.characters) == "w = 0.9w_{0} 그리고 x^{10}")
        #expect(!upgraded.runs.contains { $0[MemoAttributes.Script.self] != nil })
        #expect(MemoMath.formulas(in: upgraded).map(\.latex) == ["w = 0.9w_{0}", "x^{10}"])
    }

    @Test func scriptsOutsideFormulasStay() {
        var text = styled("H")
        text += styled("2") { $0[MemoAttributes.Script.self] = .lowered }
        text += styled("O")
        #expect(MemoMath.upgradingScripts(text) == text)
    }

    @Test func otherFormattingOfAScriptIsKept() {
        let text = styled("2") { $0[MemoAttributes.Math.self] = true; $0[MemoAttributes.Script.self] = .raised; $0[MemoAttributes.Ink.self] = .blue }
        let upgraded = MemoMath.upgradingScripts(text)
        #expect(String(upgraded.characters) == "^{2}")
        #expect(upgraded.runs.allSatisfy { $0[MemoAttributes.Ink.self] == .blue && $0[MemoAttributes.Math.self] == true })
    }

    @Test func aScriptAcrossLinesWrapsEachLine() {
        let text = styled("a\nb") { $0[MemoAttributes.Math.self] = true; $0[MemoAttributes.Script.self] = .lowered }
        #expect(String(MemoMath.upgradingScripts(text).characters) == "_{a}\n_{b}")
    }

    @Test func formulasStopAtLineBreaksAndPlainLetters() {
        var text = styled("a", math)
        text += styled("b") { $0[MemoAttributes.Math.self] = true; $0[MemoAttributes.Bold.self] = true }
        text += styled(" 와 ")
        text += styled("c\nd", math)
        #expect(MemoMath.formulas(in: text).map(\.latex) == ["ab", "c", "d"])
        #expect(MemoMath.formulas(in: text).allSatisfy { !$0.isDisplay })
    }

    @Test func aDollarLineIsAFormulaOfItsOwn() {
        var text = styled("위\n$$ \\sum_i p_i\n아래 ")
        text += styled("$$ 코드", { $0[MemoAttributes.Code.self] = true })
        let formulas = MemoMath.formulas(in: text)
        #expect(formulas.count == 1)
        #expect(formulas.first?.latex == "\\sum_i p_i")
        #expect(formulas.first?.isDisplay == true)
        #expect(formulas.first.map { String(text[$0.range].characters) } == "\\sum_i p_i")
        #expect(MemoMath.displayLaTeX("$$x") == nil)
    }

    @Test func plainTextMarksFormulas() {
        var text = styled("값: ")
        text += styled("x^2", math)
        text += styled(" 끝\n$$ \\frac{a}{b}")
        #expect(MemoMath.plainText(text) == "값: $x^2$ 끝\n$$\\frac{a}{b}$$")
        #expect(MemoMath.plainText(styled("수식 없음")) == "수식 없음")
    }

    /// The phone's 수식 sheet: formulas put in and changed as the Mac stores them.
    @Test func theFormulaSheetPutsInAndChangesFormulas() throws {
        var text = AttributedString("넓이는 \n끝")
        var bold = AttributeContainer()
        bold[MemoAttributes.Bold.self] = true
        let caret = MemoMath.insert(" \\pi r^2 \n", display: false, in: &text, at: 4, typing: bold)
        #expect(String(text.characters) == "넓이는 \\pi r^2\n끝" && caret == 11)
        let inline = try #require(MemoMath.formulas(in: text).first)
        #expect(inline.latex == "\\pi r^2" && !inline.isDisplay)
        #expect(text[inline.range].runs.allSatisfy { $0[MemoAttributes.Math.self] == true && $0[MemoAttributes.Bold.self] == true })
        // A formula line: under a line with words, with a plain line after it for the caret.
        var lines = AttributedString("위")
        #expect(MemoMath.insert("x", display: true, in: &lines, at: 1) == 7 && String(lines.characters) == "위\n$$ x\n")
        // On an empty line, that line; the line break already there is the one after it.
        var empty = AttributedString("위\n\n아래")
        #expect(MemoMath.insert("y", display: true, in: &empty, at: 2) == 7 && String(empty.characters) == "위\n$$ y\n아래")
        #expect(MemoMath.insert("  ", display: false, in: &empty, at: 0) == nil)
        // Not into a `$$ ` line: a line of its own under it.
        var display = AttributedString("$$ a\n끝")
        #expect(MemoMath.insert("b", display: false, in: &display, at: 0) == 6 && String(display.characters) == "$$ a\nb\n끝")
        // Against a formula, a space keeps the two apart.
        var x = AttributedString("x")
        x[MemoAttributes.Math.self] = true
        var beside = AttributedString("보기 ") + x
        #expect(MemoMath.insert("y", display: false, in: &beside, at: 4) == 6 && String(beside.characters) == "보기 x y")
        #expect(MemoMath.formulas(in: beside).count == 2)

        // Changed: the letters take the new LaTeX in the formula's look; emptied, it goes.
        let stored = try #require(MemoMath.formulas(in: MemoNSText.make(text), paragraph: NSRange(location: 0, length: 12)).first)
        var changed = text
        #expect(MemoMath.replace(stored, with: "\\pi d", in: &changed) == 9 && String(changed.characters) == "넓이는 \\pi d\n끝")
        let changedFormula = try #require(MemoMath.formulas(in: changed).first)
        #expect(changed[changedFormula.range].runs.allSatisfy { $0[MemoAttributes.Bold.self] == true })
        var cleared = text
        #expect(MemoMath.replace(stored, with: "", in: &cleared) == 4 && String(cleared.characters) == "넓이는 \n끝")
        let line = try #require(MemoMath.formulas(in: MemoNSText.make(empty), paragraph: NSRange(location: 2, length: 5)).first)
        var newLine = empty
        _ = MemoMath.replace(line, with: "z^2", in: &newLine)
        #expect(String(newLine.characters) == "위\n$$ z^2\n아래")
        var noLine = empty
        #expect(MemoMath.replace(line, with: "", in: &noLine) == 2 && String(noLine.characters) == "위\n아래")
        // The letters moved meanwhile: not that formula any more, and nothing changes.
        var moved = AttributedString("앞") + text
        #expect(MemoMath.replace(stored, with: "q", in: &moved) == nil && String(moved.characters) == "앞넓이는 \\pi r^2\n끝")
    }

    @Test func formulasSurviveTheRoundTripUnchanged() throws {
        var text = styled("근의 공식: ")
        text += styled("x = \\frac{-b}{2a}", math)
        let decoded = MemoText.decode(try #require(MemoText.encode(text)))
        #expect(decoded == text)
        #expect(String(decoding: try #require(MemoText.encode(text)), as: UTF8.self).contains(#""v":1"#))
    }
}
