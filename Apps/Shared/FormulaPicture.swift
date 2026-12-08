#if os(macOS)
import AppKit
#else
import UIKit
#endif
import SwiftMath
import SimplifyKit

// Formulas: a memo's `m` letters and `$$ ` lines read as LaTeX and drawn by SwiftMath (CoreText).
// Shared by the Mac's and the phone's memo drawing; the letters themselves are never changed.

/// A formula typeset from its LaTeX, or why it cannot be.
@MainActor
enum FormulaPicture {
    struct Shape {
        var width: CGFloat
        var ascent: CGFloat
        var descent: CGFloat
        var height: CGFloat { ascent + descent }
    }

    /// What the LaTeX typesets to at `size`, or the reason it cannot, in words for the memo.
    static func shape(_ latex: String, size: CGFloat, display: Bool) -> Result<Shape, Unreadable> {
        label(latex, size: size, display: display).map { label in
            let descent = label.displayList?.descent ?? 0
            return Shape(width: label.frame.width, ascent: label.frame.height - descent, descent: descent)
        }
    }

    #if os(macOS)
    /// The formula drawn in `color`, its baseline `shape.descent` above the image's foot.
    static func image(_ latex: String, size: CGFloat, display: Bool, color: NSColor) -> NSImage? {
        let rgba = color.usingColorSpace(.sRGB).map { "\($0.redComponent),\($0.greenComponent),\($0.blueComponent),\($0.alphaComponent)" } ?? "\(color)"
        let key = "\(display ? "D" : "T")\(size)|\(rgba)|\(latex)"
        if let image = images[key] { return image }
        guard case .success(let label) = label(latex, size: size, display: display) else { return nil }
        let image = NSImage(size: label.frame.size, flipped: false) { _ in
            // The label is shared by every colour of the formula.
            label.textColor = color
            label.draw(label.bounds)
            return true
        }
        if images.count > 400 { images.removeAll() }
        images[key] = image
        return image
    }
    #else
    /// The formula drawn in `color`, its baseline `shape.descent` above the image's foot.
    static func image(_ latex: String, size: CGFloat, display: Bool, color: UIColor) -> UIImage? {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        color.getRed(&r, green: &g, blue: &b, alpha: &a)
        let key = "\(display ? "D" : "T")\(size)|\(r),\(g),\(b),\(a)|\(latex)"
        if let image = images[key] { return image }
        guard case .success(let label) = label(latex, size: size, display: display) else { return nil }
        // The label is shared by every colour of the formula.
        label.textColor = color
        let image = UIGraphicsImageRenderer(size: label.frame.size).image { context in
            // SwiftMath draws as CoreText does, from the foot up; an image context runs from the top down.
            context.cgContext.translateBy(x: 0, y: label.frame.height)
            context.cgContext.scaleBy(x: 1, y: -1)
            label.draw(label.bounds)
        }
        if images.count > 400 { images.removeAll() }
        images[key] = image
        return image
    }
    #endif

    /// Why the LaTeX cannot be read, or nil when it can; at any size.
    static func unreadableReason(_ latex: String) -> String? {
        if let known = reasons[latex] { return known.isEmpty ? nil : known }
        let reason = if case .failure(let unreadable) = typeset(latex, size: 16, display: false) { unreadable.reason } else { "" }
        if reasons.count > 400 { reasons.removeAll() }
        reasons[latex] = reason
        return reason.isEmpty ? nil : reason
    }

    /// Each LaTeX's reason, empty when it reads.
    private static var reasons: [String: String] = [:]

    struct Unreadable: Error {
        var reason: String
    }

    private static var labels: [String: Result<MTMathUILabel, Unreadable>] = [:]
    #if os(macOS)
    private static var images: [String: NSImage] = [:]
    #else
    private static var images: [String: UIImage] = [:]
    #endif

    private static func label(_ latex: String, size: CGFloat, display: Bool) -> Result<MTMathUILabel, Unreadable> {
        let key = "\(display ? "D" : "T")\(size)|\(latex)"
        if let made = labels[key] { return made }
        let made = typeset(latex, size: size, display: display)
        if labels.count > 400 { labels.removeAll() }
        labels[key] = made
        return made
    }

    private static func typeset(_ latex: String, size: CGFloat, display: Bool) -> Result<MTMathUILabel, Unreadable> {
        // SwiftMath drops letters its fonts lack (Korean among them, `\text{원}` too) without a
        // word. Each stands in as a Cyrillic letter, which it keeps as an ordinary symbol, and is
        // put back once read; CoreText then draws it in a face that has it.
        var stand: [Character: Character] = [:]
        var back: [String: String] = [:]
        var spare = standIns.filter { !latex.contains($0) }.makeIterator()
        var read = ""
        for character in latex {
            if character.isASCII || MTMathAtomFactory.atom(forCharacter: character) != nil {
                read.append(character)
            } else if let known = stand[character] {
                read.append(known)
            } else if let next = spare.next() {
                stand[character] = next
                back[String(next)] = String(character)
                read.append(next)
            } else {
                return .failure(Unreadable(reason: "글자가 너무 여러 가지예요"))
            }
        }
        var error: NSError?
        guard let list = MTMathListBuilder.build(fromString: read, error: &error), error == nil else {
            return .failure(Unreadable(reason: reason(error)))
        }
        if !back.isEmpty { visit(list) { atom in if let letter = back[atom.nucleus] { atom.nucleus = letter } } }
        let label = MTMathUILabel()
        label.labelMode = display ? .display : .text
        label.textAlignment = .left
        label.fontSize = size
        label.mathList = list
        // Laid out against a wide frame once to measure, then against its own size, which puts
        // its baseline `descent` up from the foot.
        label.frame = CGRect(x: 0, y: 0, width: 4000, height: 400)
        relayout(label)
        guard let measured = label.displayList else { return .failure(Unreadable(reason: "그릴 수 없는 수식이에요")) }
        // SwiftMath centres anything shorter than half the size in that much height, so the frame
        // is at least that tall and the baseline stays `descent` up from its foot.
        label.frame = CGRect(x: 0, y: 0, width: max(1, ceil(measured.width)), height: max(1, ceil(max(measured.ascent + measured.descent, size / 2))))
        relayout(label)
        return .success(label)
    }

    /// The label laid out against its frame now (AppKit's `layout`, UIKit's `layoutSubviews`).
    private static func relayout(_ label: MTMathUILabel) {
        #if os(macOS)
        label.layout()
        #else
        label.layoutSubviews()
        #endif
    }

    /// SwiftMath's parse errors in the memo's words; the command itself where it names one.
    private static func reason(_ error: NSError?) -> String {
        let message = error?.localizedDescription ?? ""
        switch error?.code {
        case 1: return "{ }의 짝이 맞지 않아요"
        case 2:
            let command = message.split(separator: " ").last.map(String.init) ?? ""
            return command.hasPrefix("\\") ? "\(command)는 모르는 명령이에요" : "모르는 명령이 있어요"
        case 3: return message.contains("{") || message.contains("}") ? "{ }가 빠졌어요" : "쓸 수 없는 글자가 있어요"
        case 4, 5: return "괄호 명령 뒤에 괄호가 없거나 맞지 않아요"
        case 6: return "\\left에 짝이 되는 \\right가 없어요"
        case 7: return "\\right 앞에 \\left가 없어요"
        case 8, 9, 10, 11: return "\\begin과 \\end가 맞지 않아요"
        case 12: return "표의 칸 수가 맞지 않아요"
        case 14: return "\\limits는 합·적분 같은 기호 뒤에만 써요"
        default: return "LaTeX로 읽을 수 없어요"
        }
    }

    /// Letters SwiftMath keeps as they are: Cyrillic.
    private static let standIns = Array("абвгдежзийклмнопрстуфхцчшщъыьэюяАБВГДЕЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ")

    private static func visit(_ list: MTMathList?, _ body: (MTMathAtom) -> Void) {
        guard let list else { return }
        for atom in list.atoms {
            body(atom)
            visit(atom.subScript, body)
            visit(atom.superScript, body)
            switch atom {
            case let atom as MTFraction: visit(atom.numerator, body); visit(atom.denominator, body)
            case let atom as MTRadical: visit(atom.radicand, body); visit(atom.degree, body)
            case let atom as MTInner: visit(atom.innerList, body)
            case let atom as MTOverLine: visit(atom.innerList, body)
            case let atom as MTUnderLine: visit(atom.innerList, body)
            case let atom as MTAccent: visit(atom.innerList, body)
            case let atom as MTMathColor: visit(atom.innerList, body)
            case let atom as MTMathTextColor: visit(atom.innerList, body)
            case let atom as MTMathColorbox: visit(atom.innerList, body)
            case let atom as MTMathTable: atom.cells.forEach { $0.forEach { visit($0, body) } }
            default: break
            }
        }
    }
}
