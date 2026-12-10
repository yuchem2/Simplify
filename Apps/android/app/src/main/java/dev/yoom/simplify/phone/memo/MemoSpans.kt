package dev.yoom.simplify.phone.memo

import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.TextRange

/**
 * A memo's formatting carried in the editor's letters (Swift's `MemoNSText`): one [MemoSpan] per run,
 * holding the memo attributes themselves. The display (fonts, colours, drawn tables) is laid over it
 * by [MemoDisplay] in spans of its own, so reading back takes the memo spans alone and what is stored
 * is exactly `MemoText`'s.
 */
class MemoSpan(val attrs: MemoAttrs)

object MemoSpans {
    private const val FLAGS = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE

    /** The memo's letters with one [MemoSpan] per run. */
    fun make(text: AttributedText): SpannableStringBuilder {
        val result = SpannableStringBuilder(text.string)
        for (run in text.runs) if (run.attributes != MemoAttrs.NONE) result.setSpan(MemoSpan(run.attributes), run.range.start, run.range.end, FLAGS)
        return result
    }

    /** The memo's letters and formatting read back; letters no memo span covers are plain. */
    fun read(text: Spanned): AttributedText {
        val length = text.length
        val each = arrayOfNulls<MemoAttrs>(length)
        for (span in text.getSpans(0, length, MemoSpan::class.java)) {
            val start = text.getSpanStart(span).coerceAtLeast(0)
            val end = text.getSpanEnd(span).coerceAtMost(length)
            for (i in start until end) each[i] = span.attrs
        }
        val result = AttributedText()
        var start = 0
        while (start < length) {
            var end = start + 1
            while (end < length && each[end] == each[start]) end++
            result.append(AttributedText(text.subSequence(start, end).toString(), each[start] ?: MemoAttrs.NONE))
            start = end
        }
        return result
    }

    /** [range]'s letters take [attrs] (new letters take what typing gives them), the spans around it split. */
    fun mark(text: Spannable, range: TextRange, attrs: MemoAttrs) {
        if (range.isEmpty) return
        for (span in text.getSpans(range.start, range.end, MemoSpan::class.java)) {
            val start = text.getSpanStart(span)
            val end = text.getSpanEnd(span)
            if (end <= range.start || start >= range.end) continue
            text.removeSpan(span)
            if (start < range.start) text.setSpan(MemoSpan(span.attrs), start, range.start, FLAGS)
            if (end > range.end) text.setSpan(MemoSpan(span.attrs), range.end, end, FLAGS)
        }
        if (attrs != MemoAttrs.NONE) text.setSpan(MemoSpan(attrs), range.start, range.end, FLAGS)
    }
}
