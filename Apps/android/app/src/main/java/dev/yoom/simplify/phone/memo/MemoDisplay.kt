package dev.yoom.simplify.phone.memo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.style.AlignmentSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineBackgroundSpan
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.text.style.UpdateLayout
import android.util.TypedValue
import androidx.compose.ui.graphics.toArgb
import dev.yoom.simplify.R
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.Letters
import dev.yoom.simplify.core.store.MemoAlign
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoLists
import dev.yoom.simplify.core.store.MemoMath
import dev.yoom.simplify.core.store.MemoParagraph
import dev.yoom.simplify.core.store.MemoScript
import dev.yoom.simplify.core.store.MemoTableLayout
import dev.yoom.simplify.core.store.MemoTables
import dev.yoom.simplify.core.store.MemoTimeline
import dev.yoom.simplify.core.store.TextRange
import dev.yoom.simplify.ui.TextStyleToken
import dev.yoom.simplify.ui.TokenColors
import dev.yoom.simplify.ui.ink
import dev.yoom.simplify.ui.tint
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max

/**
 * A span the display lays over the memo's letters; taken off and laid again on every [MemoDisplay.restyle].
 * [UpdateLayout], so the editor's layout flows again when one comes or goes (it only does for those).
 */
interface DisplaySpan : UpdateLayout

/**
 * How a memo's formatting looks in the editor (Swift's `MemoDisplay` and the editor's paragraph
 * styler): the `MemoStyle` rules as Android text spans over the [MemoSpan]s, and tables, rules,
 * quotes, formulas, attachment cards and chip boxes drawn as the Mac draws them. Only drawing: the
 * letters stay as stored.
 */
class MemoDisplay(
    private val context: Context,
    /** Reading (iOS `MemoReader`): a timeline line shows only its clock, small, in a column of its own. */
    var reader: Boolean = false,
) {
    var colors: TokenColors = dev.yoom.simplify.ui.LightTokens

    private val metrics get() = context.resources.displayMetrics
    fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, metrics)
    fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, metrics)

    private val gowunBold: Typeface by lazy { context.resources.getFont(R.font.gowun_batang_bold) }

    /** What the editor tells the display about the caret and 찾기. */
    data class State(
        val width: Float,
        val caret: Int?,
        val found: List<TextRange> = emptyList(),
        val current: TextRange? = null,
        /** A file's state line and whether it is waiting or missing, for its card. */
        val card: (MemoAttachments.Ref) -> Pair<String, PhoneMemos.AttachmentState>,
    )

    /** A table row as drawn, for the grid the editor paints over it. */
    data class Row(val start: Int, val edges: List<Float>, val isFirst: Boolean, val caretColumn: Int?)

    /** The tables drawn at the last [restyle]. */
    var rows: List<Row> = emptyList()
        private set

    /** Where each formula, card, chip box and link is, for taps. */
    data class Hit(val range: TextRange, val formula: MemoMath.StoredFormula? = null, val card: MemoAttachments.Ref? = null,
                   val chip: Pair<UUID, Boolean>? = null)

    var hits: List<Hit> = emptyList()
        private set

    // Letters

    fun typeface(a: MemoAttrs): Typeface {
        val italic = a.italic || a.math
        return when {
            a.todoBox -> Typeface.DEFAULT
            a.inlineCode && !a.code -> Typeface.create(Typeface.MONOSPACE, if (a.bold || a.paragraph != null) 600 else 400, a.italic)
            a.paragraph != null && !a.code -> when (a.paragraph) {
                MemoParagraph.TITLE, MemoParagraph.HEADING -> if (italic) Typeface.create(gowunBold, 700, true) else gowunBold
                else -> Typeface.create(Typeface.DEFAULT, if (a.bold) 700 else 600, italic)
            }
            a.code -> Typeface.create(Typeface.MONOSPACE, if (a.bold) 700 else 400, a.italic)
            a.math -> Typeface.create(Typeface.SERIF, if (a.bold) 700 else 400, true)
            else -> Typeface.create(Typeface.DEFAULT, if (a.bold) 700 else 400, italic)
        }
    }

    fun size(a: MemoAttrs): Float {
        fun paragraphSize(otherwise: Float) = when (a.paragraph) {
            MemoParagraph.TITLE -> TextStyleToken.title.size
            MemoParagraph.HEADING -> TextStyleToken.heading.size
            else -> otherwise
        }
        val points = when {
            a.todoBox -> paragraphSize(MEMO)
            a.inlineCode && !a.code -> paragraphSize(13f)
            a.paragraph != null && !a.code -> paragraphSize(MEMO)
            else -> {
                val base = if (a.code) 13f else if (a.math) 16f else MEMO
                if (a.script != null) Math.round(base * 0.7f).toFloat() else base
            }
        }
        return sp(points)
    }

    fun lineHeight(paragraph: MemoParagraph?) = sp(
        when (paragraph) {
            MemoParagraph.TITLE -> TextStyleToken.title.lineHeight
            MemoParagraph.HEADING -> TextStyleToken.heading.lineHeight
            else -> TextStyleToken.memo.lineHeight
        },
    )

    fun ink(a: MemoAttrs, soft: Boolean = false): Int = when {
        a.todo?.isDone == true -> colors.inkSoft
        a.ink != null -> colors.ink(a.ink!!)
        a.strike || soft -> colors.inkSoft
        else -> colors.ink
    }.toArgb()

    fun ground(a: MemoAttrs): Int? = when {
        a.code || a.inlineCode -> colors.shadeSoft
        a.highlight != null -> colors.tint(a.highlight!!)
        a.todo != null -> colors.chip
        else -> null
    }?.toArgb()

    /** A paint set up as [a]'s letters, for measuring. */
    fun paint(a: MemoAttrs, bold: Boolean = false): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).also {
        it.typeface = typeface(if (bold) a.copy(bold = true) else a)
        it.textSize = size(a)
    }

    /** The letters' look: face, size, colour, ground, lines, raised or lowered. */
    inner class Look(private val a: MemoAttrs, private val soft: Boolean, private val bold: Boolean) : MetricAffectingSpan(), DisplaySpan {
        private val face = typeface(if (bold) a.copy(bold = true) else a)
        private val size = size(a)
        private val shift = when (a.script) {
            MemoScript.RAISED -> -dp(5f)
            MemoScript.LOWERED -> dp(3f)
            null -> 0f
        }.toInt()

        override fun updateMeasureState(tp: TextPaint) {
            tp.typeface = face
            tp.textSize = size
            tp.baselineShift += shift
        }

        override fun updateDrawState(tp: TextPaint) {
            updateMeasureState(tp)
            tp.color = ink(a, soft)
            ground(a)?.let { tp.bgColor = it }
            tp.isUnderlineText = a.underline || a.link != null
            tp.isStrikeThruText = (a.todo?.isDone == true || a.strike) && !a.todoBox
        }
    }

    /** Every line of the paragraph [height] tall, its letters in the middle. */
    private class Height(private val height: Int) : LineHeightSpan, DisplaySpan {
        override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
            val font = fm.descent - fm.ascent
            if (font <= 0) return
            val extra = height - font
            if (extra < 0 && fm.descent - fm.ascent > height) {
                // Taller things on the line (a formula, a card) keep their room.
                return
            }
            fm.ascent -= extra - extra / 2
            fm.descent += extra / 2
            fm.top = fm.ascent
            fm.bottom = fm.descent
        }
    }

    private class Margin(private val first: Int, private val rest: Int) : LeadingMarginSpan.LeadingMarginSpan2, DisplaySpan {
        override fun getLeadingMargin(first: Boolean) = if (first) this.first else rest
        override fun getLeadingMarginLineCount() = 1
        override fun drawLeadingMargin(c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int, text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout?) {}
    }

    /** A quote's ink line down its side. */
    private class QuoteLine(private val color: Int, private val width: Float) : LineBackgroundSpan, DisplaySpan {
        override fun drawBackground(c: Canvas, p: Paint, left: Int, right: Int, top: Int, baseline: Int, bottom: Int, text: CharSequence, start: Int, end: Int, lineNumber: Int) {
            val old = p.color
            p.color = color
            c.drawRect(left.toFloat(), top.toFloat(), left + width, bottom.toFloat(), p)
            p.color = old
        }
    }

    /** Letters drawn as something else, [width] wide. */
    private abstract class Drawn(private val width: Float) : ReplacementSpan(), DisplaySpan {
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int = ceil(width).toInt()
    }

    /** Letters that take [width] and show nothing, or [shown] in their place. */
    private class Gap(width: Float, private val shown: String? = null, private val color: Int = 0) : Drawn(width) {
        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            if (shown == null) return
            val old = paint.color
            paint.color = color
            canvas.drawText(shown, x, y.toFloat(), paint)
            paint.color = old
        }
    }

    /** A timeline line's clock in its own paint, [width] wide (the reader's stamp column). */
    private class Stamp(private val clock: String, width: Float, private val clockPaint: TextPaint) : Drawn(width) {
        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            canvas.drawText(clock, x, y.toFloat(), clockPaint)
        }
    }

    // Laying the display over the letters

    /** Takes the display off [text] and lays it again from its memo spans. */
    fun restyle(text: Editable, state: State) {
        for (span in text.getSpans(0, text.length, DisplaySpan::class.java)) text.removeSpan(span)
        for (span in text.getSpans(0, text.length, MemoSpan::class.java)) if (text.getSpanStart(span) == text.getSpanEnd(span)) text.removeSpan(span)
        val letters = MemoSpans.read(text)
        val string = letters.string
        val rows = mutableListOf<Row>()
        val hits = mutableListOf<Hit>()
        val tables = mutableMapOf<String, Pair<MemoTableLayout.Table, List<Float>>>()
        fun put(span: Any, start: Int, end: Int) {
            if (end > start) text.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val hasRange = string.split("\n").any { MemoTimeline.stampLength(it) == 17 }
        var start = 0
        while (start <= string.length) {
            var end = string.indexOf('\n', start)
            if (end < 0) end = string.length
            val whole = if (end < string.length) end + 1 else end
            paragraph(letters, TextRange(start, end), whole, state, hasRange, tables, rows, hits, ::put)
            if (end >= string.length) break
            start = end + 1
        }
        for ((index, place) in state.found.withIndex()) {
            if (place.end > text.length) continue
            put(Found(colors.shade.toArgb(), place == state.current, dp(2f)), place.start, place.end)
            if (index > 2000) break
        }
        this.rows = rows
        this.hits = hits
    }

    private class Found(private val ground: Int, private val current: Boolean, private val thickness: Float) : android.text.style.CharacterStyle(), DisplaySpan {
        override fun updateDrawState(tp: TextPaint) {
            tp.bgColor = ground
            if (current) {
                tp.isUnderlineText = true
                tp.underlineThickness = thickness
            }
        }
    }

    private fun paragraph(
        letters: AttributedText, line: TextRange, whole: Int, state: State, hasRange: Boolean,
        tables: MutableMap<String, Pair<MemoTableLayout.Table, List<Float>>>, rows: MutableList<Row>, hits: MutableList<Hit>,
        put: (Any, Int, Int) -> Unit,
    ) {
        val string = letters.string
        val words = string.substring(line.start, line.end)
        val first = if (line.start < letters.length) letters.attributesAt(line.start) else MemoAttrs.NONE
        var height = lineHeight(if (first.code) null else first.paragraph)
        val caretHere = state.caret != null && state.caret in line.start..line.end

        // A table row: cells on the column edges, cut with `…` where they do not fit; the grid is drawn over it.
        val table = if (line.isEmpty) null else MemoTableLayout.table(letters, line.start)
        if (table != null) {
            val edges = tables.getOrPut(table.id) { table to edges(table, letters, state.width) }.second
            val index = table.rows.indexOf(line)
            if (index >= 0) {
                tableRow(letters, line, index, edges, state, put)
                rows += Row(line.start, edges, index == 0, caretColumn(letters, line, table, state))
                put(Height(height.toInt()), line.start, whole)
                return
            }
        }

        var soft = false
        val marker = if (first.code) null else MemoLists.marker(words, if (MemoTimeline.isChild(line, string)) 1 else 0)
        if (!first.code) {
            when {
                MemoTimeline.isRule(words) && !caretHere -> put(Rule(colors.ink.toArgb(), state.width, dp(1f)), line.start, line.end)
                MemoTimeline.stampLength(words) != null -> stamp(letters, line, MemoTimeline.stampLength(words)!!, hasRange, put)
                else -> soft = block(letters, line, whole, marker, hasRange, put)
            }
        }

        // The letters' look, run by run; a stamp's figures stay soft (iOS `stampParagraph`), so the look under them is.
        val stampEnd = if (first.code) null else MemoTimeline.stampLength(words)?.let { Letters.offset(words, it) + line.start }
        for (run in letters.runs(line)) {
            val stamped = stampEnd != null && run.range.start < stampEnd
            if (stamped && run.range.end > stampEnd!!) {
                put(Look(run.attributes, true, false), run.range.start, stampEnd)
                put(Look(run.attributes, soft && run.attributes.ink == null, false), stampEnd, run.range.end)
            } else {
                put(Look(run.attributes, (stamped || soft) && run.attributes.ink == null, false), run.range.start, run.range.end)
            }
        }
        if (whole > line.end) put(Look(letters.attributesAt(line.end), false, false), line.end, whole)

        // Formulas drawn in place of their letters; one that cannot be read stays as its letters.
        for (formula in MemoMath.formulas(letters, TextRange(line.start, whole))) {
            val latex = string.substring(formula.latex.start, formula.latex.end)
            if (latex.isBlank()) continue
            val color = (letters.attributesAt(formula.latex.start).ink?.let { colors.ink(it) } ?: colors.ink).toArgb()
            val picture = FormulaPicture.shape(latex, sp(if (formula.isDisplay) 19f else 16f), formula.isDisplay).getOrNull() ?: continue
            put(FormulaSpan(picture, color), formula.letters.start, formula.letters.end)
            hits += Hit(formula.letters, formula = formula)
            height = max(height, picture.height + dp(4f))
            if (formula.isDisplay) put(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER).asDisplay(), line.start, whole)
        }

        // Attached files as cards.
        for ((value, range) in letters.runs(line) { it.attachment }) {
            val ref = value?.let(MemoAttachments.Ref::of) ?: continue
            var at = range.start
            while (at < range.end) {
                val next = Letters.next(string, at)
                if (string.substring(at, next) == MemoAttachments.PLACEHOLDER) {
                    val (status, fileState) = state.card(ref)
                    put(CardSpan(ref, status, fileState, state.width), at, next)
                    hits += Hit(TextRange(at, next), card = ref)
                    height = max(height, dp(44f) + dp(8f))
                }
                at = next
            }
        }

        // A chip's box as the ToDo tab's box.
        for (run in letters.runs(line)) {
            val todo = run.attributes.todo ?: continue
            if (!run.attributes.todoBox) continue
            put(BoxSpan(todo.isDone, sp(MEMO), dp(1.5f)), run.range.start, run.range.end)
            hits += Hit(run.range, chip = todo.id to todo.isDone)
        }

        when (first.align) {
            MemoAlign.CENTER -> put(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER).asDisplay(), line.start, whole)
            MemoAlign.RIGHT -> put(AlignmentSpan.Standard(Layout.Alignment.ALIGN_OPPOSITE).asDisplay(), line.start, whole)
            null -> {}
        }
        put(Height(ceil(height).toInt()), line.start, whole)
    }

    private class Aligned(private val alignment: Layout.Alignment) : AlignmentSpan, DisplaySpan {
        override fun getAlignment() = alignment
    }

    private fun AlignmentSpan.Standard.asDisplay(): Any = Aligned(alignment)

    /** A timeline line: the time in figures and soft ink, the words from a column after it. */
    private fun stamp(letters: AttributedText, line: TextRange, length: Int, hasRange: Boolean, put: (Any, Int, Int) -> Unit) {
        val string = letters.string
        val stampEnd = Letters.offset(string.substring(line.start, line.end), length) + line.start
        if (reader) {
            // iOS `MemoReader`: the clock alone (no 12.07), 12 sp figures in its own 44 (78 with a range) column.
            val clock = Letters.offset(string.substring(line.start, line.end), 6) + line.start
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).also { it.textSize = sp(12f); it.fontFeatureSettings = "tnum"; it.color = colors.inkSoft.toArgb() }
            val column = stampColumn(hasRange)
            // Two spans, split where the letters' look changes, or the clock would be drawn once per look run.
            put(Stamp(string.substring(clock, stampEnd), column, paint), line.start, stampEnd)
            if (stampEnd < line.end) {
                put(Gap(0f), stampEnd, stampEnd + 1)
                put(Margin(0, column.toInt()), line.start, line.end)
            }
            return
        }
        val figures = paint(letters.attributesAt(line.start)).also { it.fontFeatureSettings = "tnum" }
        put(Figures(colors.inkSoft.toArgb()), line.start, stampEnd)
        if (stampEnd < line.end) {
            val column = stampColumn(hasRange)
            val width = figures.measureText(string, line.start, stampEnd)
            put(Gap(max(dp(4f), column - width)), stampEnd, stampEnd + 1)
            put(Margin(0, column.toInt()), line.start, line.end)
        }
    }

    private fun stampColumn(hasRange: Boolean): Float {
        if (reader) return dp(if (hasRange) 78f else 44f)
        val figures = paint(MemoAttrs.NONE).also { it.fontFeatureSettings = "tnum" }
        return figures.measureText(if (hasRange) "00.00 00:00-00:00 " else "00.00 00:00 ")
    }

    private class Figures(private val color: Int) : MetricAffectingSpan(), DisplaySpan {
        override fun updateMeasureState(tp: TextPaint) {
            tp.fontFeatureSettings = "tnum"
        }

        override fun updateDrawState(tp: TextPaint) {
            updateMeasureState(tp)
            tp.color = color
        }
    }

    /** A list item, a quote, or a timeline line's child as drawn. Returns whether its words are a quote's (soft ink). */
    private fun block(letters: AttributedText, line: TextRange, whole: Int, marker: MemoLists.Marker?, hasRange: Boolean, put: (Any, Int, Int) -> Unit): Boolean {
        val string = letters.string
        val isChild = MemoTimeline.isChild(line, string)
        if (marker == null && !isChild) return false
        val level = dp(MemoLists.LEVEL_INDENT.toFloat())
        val listInset = dp(12f)
        val body = paint(MemoAttrs.NONE)
        var quoteIndent = 0f
        if (marker != null && marker.isQuoted && line.length >= 2) {
            quoteIndent = dp(1.75f) + dp(12f)
            val inset = if (marker.quoted && marker.kind != MemoLists.Kind.QUOTE) listInset else 0f
            put(Gap(quoteIndent + inset), line.start, line.start + 2)
            put(QuoteLine(colors.ink.toArgb(), dp(1.75f)), line.start, whole)
        }
        val childIndent = if (isChild) stampColumn(hasRange) else 0f
        if (isChild && marker == null) {
            val tabs = string.substring(line.start, line.end).takeWhile { it == '\t' }.length
            for (i in 0 until tabs) put(Gap(if (i == 0) childIndent else level), line.start + i, line.start + i + 1)
            put(Margin(0, (childIndent + (tabs - 1).coerceAtLeast(0) * level).toInt()), line.start, whole)
        }
        if (marker != null && marker.kind != MemoLists.Kind.QUOTE) {
            val labelStart = line.start + marker.labelOffset
            val tabsStart = line.start + if (marker.quoted) 2 else 0
            // A tab a level (the first from the timeline's column in a child).
            for (i in 0 until marker.level) {
                val width = if (i < marker.offset) childIndent else level
                put(Gap(if (i == 0 && !marker.quoted) width + listInset else width), tabsStart + i, tabsStart + i + 1)
            }
            val labelEnd = labelStart + marker.label.length
            if (labelEnd < line.end) {
                val drawn = MemoLists.shownLabel(marker)
                val size = size(letters.attributesAt(labelStart))
                val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).also {
                    // Android's ● is drawn at about half of SF's: 0.9 of the letters gives iOS's dot (half of them in SF).
                    it.textSize = if (marker.kind == MemoLists.Kind.BULLET) Math.round(size * 0.9f).toFloat() else size
                    if (marker.kind == MemoLists.Kind.NUMBER) it.fontFeatureSettings = "tnum"
                }
                val labelWidth = labelPaint.measureText(drawn)
                val color = (if (marker.quoted) colors.inkSoft else colors.ink).toArgb()
                put(LabelSpan(drawn, labelPaint, color, labelWidth, 0f), labelStart, labelEnd)
                val column = if (marker.kind == MemoLists.Kind.NUMBER) dp(26f) else level
                val space = body.measureText(" ")
                put(Gap(max(space, column - labelWidth)), labelEnd, labelEnd + 1)
                val first = if (marker.level == 0 && !marker.quoted) listInset else 0f
                val head = quoteIndent + childIndent + listInset + marker.labelLevel * level + max(column, labelWidth + space)
                put(Margin(first.toInt(), head.toInt()), line.start, whole)
            }
        } else if (marker != null) {
            put(Margin(0, quoteIndent.toInt()), line.start, whole)
        }
        return marker?.isQuoted == true
    }

    /** A list's label as drawn (`●`, `–`, `1.`), [shift] up from the baseline. */
    private class LabelSpan(private val shown: String, private val labelPaint: TextPaint, private val color: Int, width: Float, private val shift: Float) : Drawn(width) {
        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            labelPaint.color = color
            canvas.drawText(shown, x, y + shift, labelPaint)
        }
    }

    /** A rule line: a 1 dp ink line across the memo, in the middle of its line. */
    private class Rule(private val color: Int, private val width: Float, private val thickness: Float) : Drawn(width) {
        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val old = paint.color
            paint.color = color
            val middle = ((top + bottom) / 2).toFloat()
            canvas.drawRect(x, middle, x + width - 1, middle + thickness, paint)
            paint.color = old
        }
    }

    private class FormulaSpan(private val picture: FormulaPicture.Picture, private val color: Int) : Drawn(picture.width) {
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            fm?.let {
                it.ascent = minOf(it.ascent, -ceil(picture.ascent).toInt())
                it.descent = maxOf(it.descent, ceil(picture.descent).toInt())
                it.top = minOf(it.top, it.ascent)
                it.bottom = maxOf(it.bottom, it.descent)
            }
            return ceil(picture.width).toInt()
        }

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) =
            picture.draw(canvas, x, y.toFloat(), color)
    }

    /** A chip's box: the ToDo tab's square, ticked when done. */
    private inner class BoxSpan(private val done: Boolean, private val side: Float, private val line: Float) : Drawn(side) {
        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val box = side * 0.9f
            val left = x + (side - box) / 2
            val boxTop = y - box * 0.85f
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = (if (done) colors.ink else colors.paper).toArgb()
            canvas.drawRect(left, boxTop, left + box, boxTop + box, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = line
            p.color = colors.ink.toArgb()
            canvas.drawRect(left + line / 2, boxTop + line / 2, left + box - line / 2, boxTop + box - line / 2, p)
            if (done) {
                p.color = colors.onInk.toArgb()
                p.strokeWidth = line * 1.2f
                val path = android.graphics.Path().apply {
                    moveTo(left + box * 0.27f, boxTop + box * 0.52f)
                    lineTo(left + box * 0.43f, boxTop + box * 0.68f)
                    lineTo(left + box * 0.74f, boxTop + box * 0.34f)
                }
                canvas.drawPath(path, p)
            }
        }
    }

    /** An attached file's letter drawn as the reader's card: its kind and name in a hairline box, dashed while on its way. */
    private inner class CardSpan(private val ref: MemoAttachments.Ref, private val status: String, private val state: PhoneMemos.AttachmentState,
                                 private val width: Float) : Drawn(width) {
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            fm?.let {
                it.ascent = -dp(44f).toInt() + dp(6f).toInt()
                it.descent = dp(6f).toInt()
                it.top = it.ascent
                it.bottom = it.descent
            }
            return width.toInt() - 1
        }

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val waiting = state == PhoneMemos.AttachmentState.Waiting
            val missing = state == PhoneMemos.AttachmentState.Missing
            val cardTop = y - dp(44f) + dp(6f)
            val right = x + width - dp(2f)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.style = Paint.Style.STROKE
            p.strokeWidth = dp(1f)
            p.color = colors.shade.toArgb()
            if (waiting) p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(dp(4f), dp(3f)), 0f)
            canvas.drawRect(x + p.strokeWidth / 2, cardTop + p.strokeWidth / 2, right, cardTop + dp(44f), p)
            p.pathEffect = null
            val badgeLeft = x + dp(10f)
            val badgeTop = cardTop + dp(5f)
            p.style = Paint.Style.FILL
            p.color = colors.raised.toArgb()
            canvas.drawRect(badgeLeft, badgeTop, badgeLeft + dp(28f), badgeTop + dp(34f), p)
            p.style = Paint.Style.STROKE
            p.color = colors.shade.toArgb()
            canvas.drawRect(badgeLeft, badgeTop, badgeLeft + dp(28f), badgeTop + dp(34f), p)
            val small = TextPaint(Paint.ANTI_ALIAS_FLAG).also { it.textSize = sp(11f); it.color = colors.inkSoft.toArgb() }
            val kind = if (missing) "?" else ref.fileExtension.uppercase().take(4)
            canvas.drawText(kind, badgeLeft + (dp(28f) - small.measureText(kind)) / 2, badgeTop + dp(17f) + sp(4f), small)
            val room = right - x - dp(56f)
            val name = TextPaint(Paint.ANTI_ALIAS_FLAG).also { it.textSize = sp(13f); it.color = (if (waiting) colors.inkSoft else colors.ink).toArgb() }
            canvas.drawText(android.text.TextUtils.ellipsize(ref.name, name, room, android.text.TextUtils.TruncateAt.END).toString(), x + dp(48f), cardTop + dp(20f), name)
            small.fontFeatureSettings = "tnum"
            canvas.drawText(android.text.TextUtils.ellipsize(status, small, room, android.text.TextUtils.TruncateAt.END).toString(), x + dp(48f), cardTop + dp(36f), small)
        }
    }

    // Tables

    private fun edges(table: MemoTableLayout.Table, letters: AttributedText, width: Float): List<Float> =
        // The layout counts in dp, as the Mac's in points.
        MemoTableLayout.edges(table.rows, letters.string, (width / metrics.density).toDouble()) { index, cell -> measure(letters, cell, index == 0).toDouble() }
            .map { it.toFloat() * metrics.density }

    /** A cell's letters' width in their own look (the first row's in bold), in dp as the layout counts. */
    private fun measure(letters: AttributedText, range: TextRange, bold: Boolean): Float =
        width(letters, range.start, range.end, bold) / metrics.density

    private fun width(letters: AttributedText, from: Int, to: Int, bold: Boolean): Float {
        var total = 0f
        for (run in letters.runs(TextRange(from, to))) total += paint(run.attributes, bold).measureText(letters.string, run.range.start, run.range.end)
        return total
    }

    private fun caretColumn(letters: AttributedText, line: TextRange, table: MemoTableLayout.Table, state: State): Int? {
        val caret = state.caret ?: return null
        if (caret !in line.start..line.end) return null
        return MemoTables.cell(caret, table.rows, letters.string)?.column
    }

    /** Cells on the column edges: a number against its cell's right edge, a cell too long cut with `…` (around the caret in its cell). */
    private fun tableRow(letters: AttributedText, row: TextRange, index: Int, edges: List<Float>, state: State, put: (Any, Int, Int) -> Unit) {
        val string = letters.string
        val padding = dp(MemoTableLayout.CELL_PADDING.toFloat())
        val bold = index == 0
        for (run in letters.runs(row)) put(Look(run.attributes, false, bold), run.range.start, run.range.end)
        val ellipsisPaint = paint(MemoAttrs.NONE, bold)
        val ellipsis = ceil(ellipsisPaint.measureText(MemoTableLayout.ELLIPSIS))
        val cells = MemoTables.cellRanges(row, string)
        // The row's letters start one padding in; `x` counts from there.
        put(Margin(padding.toInt(), padding.toInt()), row.start, row.end)
        var x = 0f
        for ((column, cell) in cells.withIndex()) {
            val left = edges.getOrElse(column) { edges.last() }
            val right = edges.getOrElse(column + 1) { left }
            val room = max(0f, right - left - 2 * padding)
            val caret = state.caret?.takeIf { it in cell.start..cell.end }
            val places = mutableListOf(cell.start)
            while (places.last() < cell.end) places += Letters.next(string, places.last())
            val cut = MemoTableLayout.cut(places, room.toDouble(), ellipsis.toDouble(), caret) { a, b -> width(letters, a, b, bold).toDouble() }
            val shownStart = cut?.start ?: cell.start
            val shownEnd = cut?.end ?: cell.end
            var shown = width(letters, shownStart, shownEnd, bold)
            val number = cut == null && column > 0 && column + 1 < edges.size && MemoTables.isNumber(string.substring(cell.start, cell.end))
            // The tab before this cell reaches its left edge (or, for a number, so it ends at the right one).
            if (column > 0) {
                val target = if (number) right - 2 * padding - shown else left
                put(Gap(max(0f, target - x)), cell.start - 1, cell.start)
                x = target
            }
            val inkSoft = colors.inkSoft.toArgb()
            if (shownStart > cell.start) {
                put(Gap(ellipsis, MemoTableLayout.ELLIPSIS, inkSoft), cell.start, shownStart)
                shown += ellipsis
            }
            if (shownEnd < cell.end) {
                put(Gap(ellipsis, MemoTableLayout.ELLIPSIS, inkSoft), shownEnd, cell.end)
                shown += ellipsis
            }
            x += shown
        }
    }

    companion object {
        const val MEMO = 15f
    }
}
