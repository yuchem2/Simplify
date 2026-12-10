package dev.yoom.simplify.phone.memo

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface

/**
 * A formula typeset from its LaTeX, or why it cannot be (Swift's `FormulaPicture`, which SwiftMath
 * draws). Android has no SwiftMath: this is a small typesetter of its own for what memos hold —
 * letters, scripts, fractions, roots, big operators with limits, `\left…\right`, accents, `\text`,
 * Greek and the usual symbols. The letters themselves are never changed.
 *
 * shortcut: no matrices (`\begin`), `\color`, `\overbrace` or SwiftMath's exact spacing; add them here if memos use them.
 */
object FormulaPicture {
    class Unreadable(val reason: String) : Exception(reason)

    /** A typeset formula: [width], and [ascent] above and [descent] under its baseline, in pixels. */
    class Picture internal constructor(private val box: Box) {
        val width: Float get() = box.width
        val ascent: Float get() = box.ascent
        val descent: Float get() = box.descent
        val height: Float get() = ascent + descent

        /** Drawn with its baseline at [baseline] from [x]. */
        fun draw(canvas: Canvas, x: Float, baseline: Float, color: Int) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
            box.draw(canvas, x, baseline, paint)
        }
    }

    private val made = LinkedHashMap<String, Result<Picture>>()

    /** What [latex] typesets to at [size] pixels, or the reason it cannot, in words for the memo. */
    fun shape(latex: String, size: Float, display: Boolean): Result<Picture> {
        val key = "${if (display) "D" else "T"}$size|$latex"
        made[key]?.let { return it }
        val result = runCatching { Typesetter(latex, size, display).build() }
        if (made.size > 400) made.clear()
        made[key] = result
        return result
    }

    /** Why the LaTeX cannot be read, or null when it can. */
    fun unreadableReason(latex: String): String? = shape(latex, 16f, false).exceptionOrNull()?.message

    // Boxes

    internal abstract class Box {
        abstract val width: Float
        abstract val ascent: Float
        abstract val descent: Float
        abstract fun draw(canvas: Canvas, x: Float, y: Float, paint: Paint)
    }

    private class Glyphs(val text: String, val size: Float, val face: Typeface) : Box() {
        private val measure = Paint(Paint.ANTI_ALIAS_FLAG).also { it.textSize = size; it.typeface = face }
        override val width = measure.measureText(text)
        override val ascent = size * 0.72f
        override val descent = size * 0.24f
        override fun draw(canvas: Canvas, x: Float, y: Float, paint: Paint) {
            paint.textSize = size
            paint.typeface = face
            paint.style = Paint.Style.FILL
            canvas.drawText(text, x, y, paint)
        }
    }

    private class Space(override val width: Float) : Box() {
        override val ascent = 0f
        override val descent = 0f
        override fun draw(canvas: Canvas, x: Float, y: Float, paint: Paint) {}
    }

    private class Row(val items: List<Box>) : Box() {
        override val width = items.sumOf { it.width.toDouble() }.toFloat()
        override val ascent = items.maxOfOrNull { it.ascent } ?: 0f
        override val descent = items.maxOfOrNull { it.descent } ?: 0f
        override fun draw(canvas: Canvas, x: Float, y: Float, paint: Paint) {
            var at = x
            for (item in items) {
                item.draw(canvas, at, y, paint)
                at += item.width
            }
        }
    }

    /** A box moved up (negative [shift] moves it down). */
    private class Shifted(val box: Box, val shift: Float) : Box() {
        override val width = box.width
        override val ascent = box.ascent + shift
        override val descent = box.descent - shift
        override fun draw(canvas: Canvas, x: Float, y: Float, paint: Paint) = box.draw(canvas, x, y - shift, paint)
    }

    private class Fraction(val over: Box, val under: Box, size: Float, val rule: Boolean) : Box() {
        private val thickness = maxOf(1f, size * 0.05f)
        private val axis = size * 0.26f
        private val gap = size * 0.18f
        private val pad = size * 0.12f
        override val width = maxOf(over.width, under.width) + 2 * pad
        override val ascent = axis + gap + over.descent + over.ascent
        override val descent = maxOf(0f, gap + under.ascent + under.descent - axis)
        override fun draw(canvas: Canvas, x: Float, y: Float, paint: Paint) {
            over.draw(canvas, x + (width - over.width) / 2, y - axis - gap - over.descent, paint)
            under.draw(canvas, x + (width - under.width) / 2, y - axis + gap + under.ascent, paint)
            if (rule) canvas.drawRect(x + pad / 2, y - axis - thickness / 2, x + width - pad / 2, y - axis + thickness / 2, paint)
        }
    }

    private class Root(val body: Box, val degree: Box?, val size: Float) : Box() {
        private val thickness = maxOf(1f, size * 0.05f)
        private val sign = size * 0.6f
        private val degreeWidth = degree?.let { maxOf(0f, it.width - sign * 0.4f) } ?: 0f
        override val width = degreeWidth + sign + body.width + size * 0.1f
        override val ascent = body.ascent + size * 0.18f
        override val descent = body.descent
        override fun draw(canvas: Canvas, x: Float, y: Float, paint: Paint) {
            val left = x + degreeWidth
            val top = y - ascent + thickness / 2
            val path = Path().apply {
                moveTo(left, y - body.ascent * 0.4f)
                lineTo(left + sign * 0.3f, y - body.ascent * 0.55f)
                lineTo(left + sign * 0.6f, y + body.descent)
                lineTo(left + sign, top)
                lineTo(x + width, top)
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = thickness
            canvas.drawPath(path, paint)
            paint.style = Paint.Style.FILL
            degree?.draw(canvas, x, y - body.ascent * 0.5f, paint)
            body.draw(canvas, left + sign, y, paint)
        }
    }

    /** A base with scripts beside it, or (display limits) over and under it. */
    private class Scripts(val base: Box, val sup: Box?, val sub: Box?, val size: Float, val limits: Boolean) : Box() {
        private val upShift = if (limits) 0f else maxOf(base.ascent - size * 0.3f, size * 0.35f)
        private val downShift = if (limits) 0f else maxOf(base.descent, size * 0.18f)
        private val gap = size * 0.12f
        override val width = if (limits) maxOf(base.width, sup?.width ?: 0f, sub?.width ?: 0f)
        else base.width + maxOf(sup?.width ?: 0f, sub?.width ?: 0f) + size * 0.04f
        override val ascent = if (limits) base.ascent + (sup?.let { gap + it.ascent + it.descent } ?: 0f)
        else maxOf(base.ascent, sup?.let { upShift + it.ascent } ?: 0f)
        override val descent = if (limits) base.descent + (sub?.let { gap + it.ascent + it.descent } ?: 0f)
        else maxOf(base.descent, sub?.let { downShift + it.descent } ?: 0f)
        override fun draw(canvas: Canvas, x: Float, y: Float, paint: Paint) {
            if (limits) {
                base.draw(canvas, x + (width - base.width) / 2, y, paint)
                sup?.draw(canvas, x + (width - sup.width) / 2, y - base.ascent - gap - sup.descent, paint)
                sub?.draw(canvas, x + (width - sub.width) / 2, y + base.descent + gap + sub.ascent, paint)
                return
            }
            base.draw(canvas, x, y, paint)
            val right = x + base.width + size * 0.04f
            sup?.draw(canvas, right, y - upShift, paint)
            sub?.draw(canvas, right, y + downShift, paint)
        }
    }

    private class Accent(val body: Box, val kind: String, val size: Float) : Box() {
        private val room = size * 0.22f
        override val width = body.width
        override val ascent = body.ascent + if (kind == "underline") 0f else room
        override val descent = body.descent + if (kind == "underline") room else 0f
        override fun draw(canvas: Canvas, x: Float, y: Float, paint: Paint) {
            body.draw(canvas, x, y, paint)
            val thickness = maxOf(1f, size * 0.05f)
            val top = y - body.ascent - room * 0.5f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = thickness
            val mid = x + width / 2
            when (kind) {
                "bar", "overline" -> canvas.drawLine(x, top, x + width, top, paint)
                "underline" -> canvas.drawLine(x, y + body.descent + room * 0.5f, x + width, y + body.descent + room * 0.5f, paint)
                "vec" -> {
                    canvas.drawLine(x, top, x + width, top, paint)
                    canvas.drawLine(x + width, top, x + width - room * 0.6f, top - room * 0.4f, paint)
                    canvas.drawLine(x + width, top, x + width - room * 0.6f, top + room * 0.4f, paint)
                }
                "hat", "widehat" -> canvas.drawPath(Path().apply { moveTo(mid - width * 0.35f, top + room * 0.3f); lineTo(mid, top - room * 0.4f); lineTo(mid + width * 0.35f, top + room * 0.3f) }, paint)
                "tilde", "widetilde" -> canvas.drawPath(Path().apply { moveTo(x, top + room * 0.2f); cubicTo(mid - width * 0.2f, top - room * 0.6f, mid + width * 0.2f, top + room * 0.6f, x + width, top - room * 0.2f) }, paint)
                "dot" -> { paint.style = Paint.Style.FILL; canvas.drawCircle(mid, top, thickness * 1.3f, paint) }
                "ddot" -> { paint.style = Paint.Style.FILL; canvas.drawCircle(mid - thickness * 2, top, thickness * 1.3f, paint); canvas.drawCircle(mid + thickness * 2, top, thickness * 1.3f, paint) }
            }
            paint.style = Paint.Style.FILL
        }
    }

    /** `\left( … \right)`: the delimiters as tall as what they hold. */
    private class Fenced(val left: String, val body: Box, val right: String, val size: Float) : Box() {
        private val tall = maxOf(body.ascent + body.descent, size)
        private val glyphSize = tall * 1.05f
        private val l = if (left == ".") null else Glyphs(left, glyphSize, Typeface.SERIF)
        private val r = if (right == ".") null else Glyphs(right, glyphSize, Typeface.SERIF)
        private val center = (body.ascent - body.descent) / 2
        override val width = (l?.width ?: 0f) + body.width + (r?.width ?: 0f)
        override val ascent = maxOf(body.ascent, center + glyphSize * 0.5f)
        override val descent = maxOf(body.descent, glyphSize * 0.5f - center)
        override fun draw(canvas: Canvas, x: Float, y: Float, paint: Paint) {
            // A glyph's middle sits about a third of its size above its baseline.
            val glyphBaseline = y - center + glyphSize * 0.33f
            l?.draw(canvas, x, glyphBaseline, paint)
            body.draw(canvas, x + (l?.width ?: 0f), y, paint)
            r?.draw(canvas, x + (l?.width ?: 0f) + body.width, glyphBaseline, paint)
        }
    }

    // Reading LaTeX

    private val italicSerif = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
    private val serif = Typeface.SERIF
    private val boldSerif = Typeface.create(Typeface.SERIF, Typeface.BOLD)

    private val symbols = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ϵ", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
        "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ", "pi" to "π",
        "varpi" to "ϖ", "rho" to "ρ", "varrho" to "ϱ", "sigma" to "σ", "varsigma" to "ς", "tau" to "τ", "upsilon" to "υ", "phi" to "ϕ",
        "varphi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω", "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ",
        "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        "times" to "×", "cdot" to "·", "div" to "÷", "pm" to "±", "mp" to "∓", "ast" to "∗", "star" to "⋆", "circ" to "∘", "bullet" to "•",
        "leq" to "≤", "le" to "≤", "geq" to "≥", "ge" to "≥", "neq" to "≠", "ne" to "≠", "approx" to "≈", "equiv" to "≡", "sim" to "∼",
        "simeq" to "≃", "cong" to "≅", "propto" to "∝", "ll" to "≪", "gg" to "≫", "in" to "∈", "notin" to "∉", "ni" to "∋",
        "subset" to "⊂", "supset" to "⊃", "subseteq" to "⊆", "supseteq" to "⊇", "cup" to "∪", "cap" to "∩", "setminus" to "∖",
        "emptyset" to "∅", "varnothing" to "∅", "forall" to "∀", "exists" to "∃", "neg" to "¬", "lnot" to "¬", "land" to "∧", "wedge" to "∧",
        "lor" to "∨", "vee" to "∨", "infty" to "∞", "partial" to "∂", "nabla" to "∇", "prime" to "′", "hbar" to "ℏ", "ell" to "ℓ",
        "to" to "→", "rightarrow" to "→", "leftarrow" to "←", "gets" to "←", "leftrightarrow" to "↔", "Rightarrow" to "⇒",
        "Leftarrow" to "⇐", "Leftrightarrow" to "⇔", "implies" to "⇒", "iff" to "⇔", "mapsto" to "↦", "uparrow" to "↑", "downarrow" to "↓",
        "ldots" to "…", "cdots" to "⋯", "dots" to "…", "vdots" to "⋮", "ddots" to "⋱", "angle" to "∠", "perp" to "⊥", "parallel" to "∥",
        "mid" to "∣", "degree" to "°", "langle" to "⟨", "rangle" to "⟩", "lfloor" to "⌊", "rfloor" to "⌋", "lceil" to "⌈", "rceil" to "⌉",
        "lbrace" to "{", "rbrace" to "}", "vert" to "|", "Vert" to "‖", "triangle" to "△", "therefore" to "∴", "because" to "∵",
        "aleph" to "ℵ", "Re" to "ℜ", "Im" to "ℑ", "oplus" to "⊕", "otimes" to "⊗",
    )
    private val bigOperators = mapOf("sum" to "∑", "prod" to "∏", "coprod" to "∐", "int" to "∫", "iint" to "∬", "iiint" to "∭",
        "oint" to "∮", "bigcup" to "⋃", "bigcap" to "⋂", "bigoplus" to "⨁", "bigotimes" to "⨂")
    private val integrals = setOf("int", "iint", "iiint", "oint")
    private val functions = setOf("sin", "cos", "tan", "cot", "sec", "csc", "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh",
        "log", "ln", "lg", "exp", "det", "deg", "arg", "dim", "ker", "hom", "gcd", "lim", "max", "min", "sup", "inf", "liminf", "limsup", "Pr")
    private val limitFunctions = setOf("lim", "max", "min", "sup", "inf", "liminf", "limsup", "Pr", "gcd", "det")
    private val accents = setOf("hat", "widehat", "bar", "overline", "vec", "dot", "ddot", "tilde", "widetilde", "underline")
    private val spaces = mapOf("," to 3f / 18, ":" to 4f / 18, ";" to 5f / 18, "!" to -3f / 18, "quad" to 1f, "qquad" to 2f, " " to 4f / 18)
    private val delimiters = mapOf("(" to "(", ")" to ")", "[" to "[", "]" to "]", "|" to "|", "." to ".", "\\{" to "{", "\\}" to "}",
        "\\langle" to "⟨", "\\rangle" to "⟩", "\\|" to "‖", "\\lfloor" to "⌊", "\\rfloor" to "⌋", "\\lceil" to "⌈", "\\rceil" to "⌉",
        "\\vert" to "|", "\\Vert" to "‖", "\\lbrace" to "{", "\\rbrace" to "}", "/" to "/")

    private class Typesetter(private val latex: String, private val size: Float, private val display: Boolean) {
        private var at = 0

        fun build(): Picture {
            val row = list(size, display, closing = null)
            if (at < latex.length) throw Unreadable("{ }의 짝이 맞지 않아요")
            if (row.width <= 0f) throw Unreadable("그릴 수 없는 수식이에요")
            return Picture(row)
        }

        private fun peek(): Char? = latex.getOrNull(at)

        /** Atoms up to `}` (or [closing], `\right`) or the end. */
        private fun list(size: Float, display: Boolean, closing: Char?): Row {
            val items = mutableListOf<Box>()
            while (at < latex.length) {
                val c = latex[at]
                when {
                    c == '}' -> {
                        if (closing != '}') throw Unreadable("{ }의 짝이 맞지 않아요")
                        return Row(items)
                    }
                    latex.startsWith("\\right", at) && !latex.startsWith("\\rightarrow", at) && !latex.startsWith("\\rightleftharpoons", at) -> {
                        if (closing != 'R') throw Unreadable("\\right 앞에 \\left가 없어요")
                        return Row(items)
                    }
                    c == '^' || c == '_' -> {
                        val base = items.removeLastOrNull() ?: Space(0f)
                        items += scripts(base, size, display)
                    }
                    c.isWhitespace() -> at++
                    else -> items += atom(size, display)
                }
            }
            if (closing == '}') throw Unreadable("{ }의 짝이 맞지 않아요")
            if (closing == 'R') throw Unreadable("\\left에 짝이 되는 \\right가 없어요")
            return Row(items)
        }

        private fun scripts(base: Box, size: Float, display: Boolean): Box {
            var sup: Box? = null
            var sub: Box? = null
            val small = maxOf(size * 0.7f, 7f)
            while (true) {
                skipSpaces()
                val c = peek() ?: break
                if (c != '^' && c != '_') break
                at++
                val script = argument(small, false)
                if (c == '^') sup = script else sub = script
            }
            val limits = display && base is Limited
            return Scripts(if (base is Limited) base.box else base, sup, sub, size, limits)
        }

        private fun skipSpaces() {
            while (peek()?.isWhitespace() == true) at++
        }

        /** One argument: a `{ }` group or a single atom. */
        private fun argument(size: Float, display: Boolean): Box {
            skipSpaces()
            val c = peek() ?: throw Unreadable("{ }가 빠졌어요")
            if (c == '{') {
                at++
                val row = list(size, display, '}')
                at++
                return row
            }
            if (c == '}') throw Unreadable("{ }가 빠졌어요")
            return atom(size, display)
        }

        /** Letters in a `{ }` as they are (`\text{원}`). */
        private fun rawGroup(): String {
            skipSpaces()
            if (peek() != '{') throw Unreadable("{ }가 빠졌어요")
            var depth = 0
            val start = at + 1
            while (at < latex.length) {
                when (latex[at]) {
                    '{' -> depth++
                    '}' -> if (--depth == 0) {
                        at++
                        return latex.substring(start, at - 1)
                    }
                }
                at++
            }
            throw Unreadable("{ }의 짝이 맞지 않아요")
        }

        private fun atom(size: Float, display: Boolean): Box {
            val c = latex[at]
            if (c == '{') {
                at++
                val row = list(size, display, '}')
                at++
                return row
            }
            if (c != '\\') {
                at += Character.charCount(latex.codePointAt(at))
                val letter = latex.substring(at - Character.charCount(latex.codePointBefore(at)), at)
                return glyph(letter, size)
            }
            return command(size, display)
        }

        private fun glyph(letter: String, size: Float): Box {
            val c = letter[0]
            val operator = c in "+-=<>*/!:,;"
            val shown = when (c) {
                '-' -> "−"
                '*' -> "∗"
                '\'' -> "′"
                else -> letter
            }
            val face = if (c.isLetter() && c.code < 0x370) italicSerif else serif
            val box = Glyphs(shown, size, face)
            // Binary operators and relations get room around them, as TeX gives.
            return if (operator && c != ',' && c != '!' && c != '/') Row(listOf(Space(size * 0.2f), box, Space(size * 0.2f))) else box
        }

        private fun command(size: Float, display: Boolean): Box {
            at++
            val start = at
            if (at < latex.length && latex[at].isLetter()) {
                while (at < latex.length && latex[at].isLetter()) at++
            } else if (at < latex.length) {
                at++
            } else {
                throw Unreadable("모르는 명령이 있어요")
            }
            val name = latex.substring(start, at)
            spaces[name]?.let { return Space(size * it) }
            symbols[name]?.let { return Glyphs(it, size, if (name in greekLower) italicSerif else serif) }
            bigOperators[name]?.let {
                val big = if (display) size * 1.45f else size * 1.15f
                val box = Shifted(Glyphs(it, big, serif), -big * 0.18f)
                return if (name in integrals) box else Limited(box)
            }
            if (name in functions) {
                val box = Row(listOf(Glyphs(name, size, serif), Space(size * 0.1f)))
                return if (name in limitFunctions) Limited(box) else box
            }
            if (name in accents) return Accent(argument(size, display), name, size)
            return when (name) {
                "frac", "dfrac", "tfrac", "binom" -> {
                    val inner = if (name == "dfrac" || (display && name != "tfrac")) size else maxOf(size * 0.8f, 7f)
                    val over = argument(inner, false)
                    val under = argument(inner, false)
                    val fraction = Fraction(over, under, size, rule = name != "binom")
                    if (name == "binom") Fenced("(", fraction, ")", size) else fraction
                }
                "sqrt" -> {
                    skipSpaces()
                    var degree: Box? = null
                    if (peek() == '[') {
                        val close = latex.indexOf(']', at)
                        if (close < 0) throw Unreadable("{ }가 빠졌어요")
                        degree = Typesetter(latex.substring(at + 1, close), maxOf(size * 0.55f, 6f), false).list(maxOf(size * 0.55f, 6f), false, null)
                        at = close + 1
                    }
                    Root(argument(size, display), degree, size)
                }
                "text", "textrm", "mathrm", "operatorname", "textnormal", "mbox" -> Glyphs(rawGroup(), size, serif)
                "mathbf", "textbf", "boldsymbol", "bf" -> Glyphs(rawGroup(), size, boldSerif)
                "mathit", "textit" -> Glyphs(rawGroup(), size, italicSerif)
                "mathbb" -> Glyphs(rawGroup().map { blackboard[it] ?: it.toString() }.joinToString(""), size, serif)
                "left" -> {
                    val left = delimiter()
                    val body = list(size, display, 'R')
                    at += "\\right".length
                    Fenced(left, body, delimiter(), size)
                }
                "{", "}", "%", "$", "#", "&", "_", "|" -> Glyphs(if (name == "|") "‖" else name, size, serif)
                "\\" -> Space(size * 0.5f)
                "displaystyle", "textstyle", "limits", "nolimits" -> Space(0f)
                else -> throw Unreadable("\\${name}는 모르는 명령이에요")
            }
        }

        private fun delimiter(): String {
            skipSpaces()
            for ((key, shown) in delimiters) {
                if (latex.startsWith(key, at) && !(key.startsWith("\\") && latex.getOrNull(at + key.length)?.isLetter() == true)) {
                    at += key.length
                    return shown
                }
            }
            throw Unreadable("괄호 명령 뒤에 괄호가 없거나 맞지 않아요")
        }
    }

    /** A big operator or `\lim`: its scripts go over and under it in a display formula. */
    private class Limited(val box: Box) : Box() {
        override val width = box.width
        override val ascent = box.ascent
        override val descent = box.descent
        override fun draw(canvas: Canvas, x: Float, y: Float, paint: Paint) = box.draw(canvas, x, y, paint)
    }

    private val greekLower = setOf("alpha", "beta", "gamma", "delta", "epsilon", "varepsilon", "zeta", "eta", "theta", "vartheta", "iota",
        "kappa", "lambda", "mu", "nu", "xi", "pi", "varpi", "rho", "varrho", "sigma", "varsigma", "tau", "upsilon", "phi", "varphi", "chi", "psi", "omega")
    private val blackboard = mapOf('R' to "ℝ", 'N' to "ℕ", 'Z' to "ℤ", 'Q' to "ℚ", 'C' to "ℂ", 'P' to "ℙ", 'E' to "𝔼")
}
