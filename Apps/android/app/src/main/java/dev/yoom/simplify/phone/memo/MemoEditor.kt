package dev.yoom.simplify.phone.memo

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import dev.yoom.simplify.core.mobile.MemoSession
import dev.yoom.simplify.core.mobile.MemoTyping
import dev.yoom.simplify.core.store.Letters
import dev.yoom.simplify.core.store.MemoAttachments
import dev.yoom.simplify.core.store.MemoLinks
import dev.yoom.simplify.core.store.MemoMath
import dev.yoom.simplify.core.store.TextRange
import dev.yoom.simplify.ui.Ink
import dev.yoom.simplify.ui.TokenColors
import kotlin.math.abs

/**
 * The phone's memo, read and written (Swift's `MemoTextEditor` and `MemoReader`): one [EditText] whose
 * letters carry the memo's formatting ([MemoSpans]) with its look laid over them ([MemoDisplay]).
 * Reading, it takes no keyboard: a tap ticks a chip, opens a link or a file, or starts writing.
 *
 * Composing (Korean): nothing is read into the memo, and the letters are never replaced, while a
 * syllable is being composed (`BaseInputConnection.getComposingSpanStart`); the memo takes the letters
 * once they are committed, and only then are its rules run ([PhoneMemos.editorTyped]).
 */
@Composable
fun MemoEditor(
    memos: PhoneMemos,
    writing: Boolean,
    placeholder: String,
    onFocus: (Boolean) -> Unit,
    onStartWriting: () -> Unit,
    onOpenCard: (MemoAttachments.Ref) -> Unit,
    onOpenLink: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** False in the wide screen's panel, whose own padding stands round the letters (the iPad's `inset: 0`). */
    inset: Boolean = true,
) {
    val colors = Ink.colors
    AndroidView(
        factory = { MemoEditText(it, memos) },
        modifier = modifier,
        update = { view ->
            view.onFocus = onFocus
            view.onStartWriting = onStartWriting
            view.onOpenCard = onOpenCard
            view.onOpenLink = onOpenLink
            view.hint = placeholder
            if (!inset) view.setPadding(0, 0, 0, 0)
            view.use(colors)
            view.setReading(!writing || !memos.canEdit || memos.isUnreadable)
            view.show(memos.editorVersion)
            view.paintFound(if (memos.isFinding) memos.found else emptyList(), if (memos.isFinding) memos.foundPlace?.second else null)
            view.redrawCards(memos.attachmentsRevision)
            view.pick(memos.selectionRequest)
            view.revealAgain(memos.revealRequest)
        },
        onRelease = { it.commitComposing() },
    )
}

@SuppressLint("ViewConstructor")
class MemoEditText(context: Context, private val memos: PhoneMemos) : EditText(context) {
    private val display = MemoDisplay(context)
    private var ready = false

    /** The memo's version last put in; a newer one waits while a syllable is composed. */
    private var shown = -1
    private var rendering = false
    private var changing = false
    private var blocked = false
    private var inserted: TextRange? = null
    private var reading = true
    private var lastCaret: Int? = null
    private var colors: TokenColors? = null

    var onFocus: (Boolean) -> Unit = {}
    var onStartWriting: () -> Unit = {}
    var onOpenCard: (MemoAttachments.Ref) -> Unit = {}
    var onOpenLink: (String) -> Unit = {}

    private val isComposing: Boolean get() = text?.let { BaseInputConnection.getComposingSpanStart(it) >= 0 } == true

    init {
        // TalkBack's double tap arrives as a click, not a touch: on the reading page it starts writing, as a tap does.
        setOnClickListener {
            if (reading) {
                memos.selection = TextRange(memos.text.length, memos.text.length)
                onStartWriting()
            }
        }
        background = null
        includeFontPadding = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, MemoDisplay.MEMO)
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setHorizontallyScrolling(false)
        isVerticalScrollBarEnabled = false
        val side = display.dp(16f).toInt()
        setPadding(side, display.dp(10f).toInt(), side, display.dp(20f).toInt())
        filters = arrayOf(InputFilter { source, start, end, dest, dstart, dend -> key(source.subSequence(start, end).toString(), dest.toString(), dstart, dend) })
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
                if (!rendering) changing = true
            }

            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (!rendering && !blocked && count > 0) inserted = TextRange(start, start + count)
            }

            override fun afterTextChanged(e: Editable) = changed(e)
        })
        memos.commitEditor = { commitComposing() }
        memos.isComposing = { isComposing }
        isFocusable = false
        isFocusableInTouchMode = false
        isCursorVisible = false
        ready = true
    }

    fun use(colors: TokenColors) {
        if (this.colors == colors) return
        this.colors = colors
        display.colors = colors
        setTextColor(colors.ink.toArgb())
        setHintTextColor(colors.inkFaint.toArgb())
        highlightColor = colors.shade.toArgb()
        restyle()
    }

    // Showing the memo

    /** Puts the memo's letters in when they changed outside, never while a syllable is being composed. */
    fun show(version: Int, force: Boolean = false) {
        if ((!force && version == shown) || isComposing) return
        shown = version
        rendering = true
        val selection = memos.selection
        setText(MemoSpans.make(memos.text), BufferType.EDITABLE)
        restyle()
        val length = text.length
        val start = selection.start.coerceIn(0, length)
        setSelection(start, selection.end.coerceIn(start, length))
        rendering = false
        if (!reading) settleTyping()
    }

    // A new editor (another layout, the panel unfolded) takes only requests made after it: the letters already carry the selection.
    private var picked = memos.selectionRequest

    /** The memo asked for its selection to be picked ([PhoneMemos.pick]); not mid-syllable. */
    fun pick(request: Int) {
        if (request == picked || isComposing) return
        picked = request
        val length = text.length
        val start = memos.selection.start.coerceIn(0, length)
        setSelection(start, memos.selection.end.coerceIn(start, length))
        reveal(start)
    }

    private var revealed = memos.revealRequest

    /** The memo asked for the caret, or 찾기's place shown, to be brought into view again ([PhoneMemos.revealRequest]). */
    fun revealAgain(request: Int) {
        if (request == revealed) return
        revealed = request
        val place = painted.second?.takeIf { memos.isFinding }?.start ?: selectionStart
        if (place >= 0) reveal(place)
    }

    /**
     * Brings letter [offset] into view: scrolled to in the box when it scrolls itself (the phone), and asked of what
     * scrolls round it (the wide panel, where the box is as tall as its letters). The view's own [bringPointIntoView]
     * asks only while it has the focus, which 찾기's field holds.
     */
    private fun reveal(offset: Int) {
        bringPointIntoView(offset)
        post {
            val layout = layout ?: return@post
            val line = layout.getLineForOffset(offset.coerceIn(0, text.length))
            val x = layout.getPrimaryHorizontal(offset.coerceIn(0, text.length)).toInt() + totalPaddingLeft
            requestRectangleOnScreen(android.graphics.Rect(x - 2, layout.getLineTop(line) + totalPaddingTop, x + 2, layout.getLineBottom(line) + totalPaddingTop))
        }
    }

    private var painted: Pair<List<TextRange>, TextRange?> = emptyList<TextRange>() to null

    /** 찾기's places drawn over the letters (a grey ground, the shown one underlined), the letters left alone. */
    fun paintFound(places: List<TextRange>, current: TextRange?) {
        if (painted == places to current || isComposing) return
        val moved = current != painted.second
        painted = places to current
        restyle()
        if (moved && current != null && current.end <= text.length) reveal(current.start)
    }

    private var cardsDrawn = 0

    fun redrawCards(revision: Int) {
        if (revision == cardsDrawn || isComposing) return
        cardsDrawn = revision
        restyle()
    }

    private fun restyle() {
        val editable = text ?: return
        if (!ready) return
        val width = (if (width > 0) width else resources.displayMetrics.widthPixels) - totalPaddingLeft - totalPaddingRight
        val caret = if (!reading && hasFocus() && selectionStart == selectionEnd) selectionStart else null
        display.restyle(editable, MemoDisplay.State(width.toFloat(), caret, painted.first, painted.second) { memos.status(it) to memos.state(it) })
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw) post { restyle() }
    }

    // Reading and writing

    fun setReading(reading: Boolean) {
        if (this.reading == reading) return
        this.reading = reading
        isFocusable = !reading
        isFocusableInTouchMode = !reading
        isCursorVisible = !reading
        if (reading) {
            commitComposing()
            clearFocus()
            // The spell checker's marks belong to writing; reading shows the memo as drawn.
            text?.let { e -> e.getSpans(0, e.length, android.text.style.SuggestionSpan::class.java).forEach(e::removeSpan) }
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)
        } else {
            requestFocus()
            val length = text.length
            val start = memos.selection.start.coerceIn(0, length)
            setSelection(start, memos.selection.end.coerceIn(start, length))
            post { (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(this, 0) }
        }
        restyle()
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        if (!reading) onFocus(focused)
    }

    // Typing

    private fun changed(e: Editable) {
        if (rendering) return
        changing = false
        if (blocked) {
            blocked = false
            inserted = null
            return
        }
        // New letters take what typing gives them (MemoTyping), not the span they landed in.
        inserted?.let { MemoSpans.mark(e, it, memos.typingAttrs) }
        inserted = null
        restyle()
        // Typing brings the caret back after the letters were scrolled away, mid-syllable too (Samsung's keyboard composes every letter).
        if (hasFocus()) reveal(selectionEnd)
        if (isComposing) return
        send()
        settleTyping()
    }

    /** The committed letters to the memo, as an edit of the version shown; the memo's answer shown once the key is done. */
    private fun send() {
        memos.editorTyped(MemoSpans.read(text), selectionRange(), shown)
        post {
            if (!isComposing && memos.editorVersion != shown) show(memos.editorVersion, force = true)
        }
    }

    private fun selectionRange() = TextRange(minOf(selectionStart, selectionEnd).coerceAtLeast(0), maxOf(selectionStart, selectionEnd).coerceAtLeast(0))

    /** A syllable still being composed is committed and given to the memo now, before the app changes what is open. */
    fun commitComposing() {
        if (!isComposing) return
        BaseInputConnection.removeComposingSpans(text)
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).restartInput(this)
        send()
    }

    /** Composing ended (or the input method finished a batch): the letters go to the memo, and a version that waited shows. */
    private fun settle() {
        if (rendering || isComposing || !ready) return
        if (MemoSpans.read(text) != memos.text) send()
        settleTyping()
        if (memos.editorVersion != shown) show(memos.editorVersion, force = true)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val connection = super.onCreateInputConnection(outAttrs) ?: return null
        outAttrs.imeOptions = outAttrs.imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        return object : InputConnectionWrapper(connection, true) {
            override fun finishComposingText(): Boolean = super.finishComposingText().also { post { settle() } }
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = super.commitText(text, newCursorPosition).also { post { settle() } }
            override fun endBatchEdit(): Boolean = super.endBatchEdit().also { post { settle() } }
        }
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (!ready || rendering || changing || isComposing || reading) return
        settleTyping()
    }

    private var styledCaret: Pair<Int?, Int?> = null to null

    /** The caret settled: out of a drawn formula, told to the memo, the next letters' look set, the caret's cell or rule drawn. */
    private fun settleTyping() {
        if (snapOutOfFormula()) return
        val range = selectionRange()
        lastCaret = if (range.isEmpty) range.start else null
        memos.caretMoved(range)
        val letters = MemoSpans.read(text)
        memos.typingAttrs = MemoTyping.values(letters, range.start)
        // The caret's table cell is boxed and a rule under it shows its letters: drawn again when that changes.
        val string = letters.string
        val line = if (range.start <= string.length) Letters.lineRange(string, range.start).start else null
        val cell = if (range.isEmpty) range.start else null
        val now = line to (if (display.rows.any { it.start == line }) cell else null)
        if (now != styledCaret) {
            styledCaret = now
            restyle()
        }
        if (memos.editorVersion != shown) post { if (!isComposing && memos.editorVersion != shown) show(memos.editorVersion, force = true) }
    }

    /** A caret inside a drawn formula's hidden letters goes to its nearer edge (or on, the way it was going). */
    private fun snapOutOfFormula(): Boolean {
        if (selectionStart != selectionEnd) return false
        val caret = selectionStart
        for (hit in display.hits) {
            val formula = hit.formula ?: continue
            val letters = formula.letters
            if (caret <= letters.start || caret >= letters.end) continue
            val previous = lastCaret
            val toEnd = when {
                previous != null && previous <= letters.start -> true
                previous != null && previous >= letters.end -> false
                else -> letters.end - caret <= caret - letters.start
            }
            setSelection(if (toEnd) letters.end else letters.start)
            return true
        }
        return false
    }

    /**
     * Return, Tab and Delete in or under a table and in lists do what they do on the Mac
     * ([PhoneMemos.press]); never while a syllable is being composed. Returns what replaces the key's
     * letters: null to let it through.
     */
    private fun key(typed: String, dest: String, dstart: Int, dend: Int): CharSequence? {
        if (!ready || rendering || reading || isComposing) return null
        val caret = selectionRange()
        val key = when {
            typed == "\n" -> MemoSession.Key.RETURN
            typed == "\t" && dstart == dend -> MemoSession.Key.TAB
            typed.isEmpty() && caret.isEmpty && dend == caret.start && dend > dstart && dstart == Letters.previous(dest, dend) -> MemoSession.Key.DELETE_BACKWARD
            else -> return null
        }
        return if (press(key)) {
            // Only a replacement that changes the letters reports a change to swallow; otherwise the flag
            // would drop the IME's next letters in the same batch.
            if (typed.isNotEmpty() && dstart != dend) {
                blocked = true
                post { blocked = false }
            }
            if (typed.isEmpty()) text.subSequence(dstart, dend) else ""
        } else null
    }

    private fun press(key: MemoSession.Key): Boolean {
        if (MemoSpans.read(text) != memos.text) memos.editorTyped(MemoSpans.read(text), selectionRange(), shown)
        memos.selection = selectionRange()
        if (!memos.press(key)) return false
        post { show(memos.editorVersion, force = true) }
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_TAB && !reading && !isComposing) {
            if (press(if (event.isShiftPressed) MemoSession.Key.BACK_TAB else MemoSession.Key.TAB)) return true
            if (event.isShiftPressed) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // The clipboard: a table pasted as a table, as on the Mac

    override fun onTextContextMenuItem(id: Int): Boolean {
        if (id == android.R.id.paste && !reading) {
            val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
            if (item != null) {
                commitComposing()
                memos.selection = selectionRange()
                if (memos.pasteTable(item.htmlText, item.text?.toString())) return true
            }
        }
        if (id == android.R.id.paste) return super.onTextContextMenuItem(android.R.id.pasteAsPlainText)
        return super.onTextContextMenuItem(id)
    }

    // Taps

    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downAt = event.eventTime
            }
            MotionEvent.ACTION_UP -> {
                val slop = ViewConfiguration.get(context).scaledTouchSlop
                val tap = abs(event.x - downX) < slop && abs(event.y - downY) < slop && event.eventTime - downAt < ViewConfiguration.getLongPressTimeout()
                if (tap && tapped(event.x, event.y)) return true
            }
        }
        return super.onTouchEvent(event) || reading
    }

    /** A tap: reading, a chip's box ticks, a link or a file opens, anywhere else writing starts; writing, a formula or a card asks about itself. True when it is used up. */
    private fun tapped(x: Float, y: Float): Boolean {
        val layout = layout ?: return false
        val lx = x - totalPaddingLeft + scrollX
        val ly = (y - totalPaddingTop + scrollY).toInt()
        val line = layout.getLineForVertical(ly)
        val inLine = ly in layout.getLineTop(line)..layout.getLineBottom(line)
        val offset = layout.getOffsetForHorizontal(line, lx)
        val hit = if (!inLine) null else display.hits.firstOrNull { hit ->
            if (layout.getLineForOffset(hit.range.start) != line) return@firstOrNull false
            val from = layout.getPrimaryHorizontal(hit.range.start)
            val to = if (layout.getLineForOffset(hit.range.end) == line && hit.range.end > hit.range.start) layout.getPrimaryHorizontal(hit.range.end) else layout.getLineRight(line)
            lx in (minOf(from, to) - 6)..(maxOf(from, to) + 6)
        }
        if (!reading) {
            hit?.formula?.let { memos.editFormula(it); return false }
            hit?.card?.let { memos.pickedCard = PhoneMemos.PickedCard(it, hit.range.start); return false }
            return false
        }
        hit?.chip?.let { (id, done) -> memos.toggleChip(id, done); return true }
        hit?.card?.let { onOpenCard(it); return true }
        if (inLine) {
            val link = MemoLinks.link(memos.text, offset)?.takeIf { layout.getPrimaryHorizontal(it.range.end) >= lx || layout.getLineForOffset(it.range.end) != line }
            link?.let { onOpenLink(it.address); return true }
        }
        // From reading, the caret goes after the last letter, not to the top.
        memos.selection = TextRange(memos.text.length, memos.text.length)
        onStartWriting()
        return true
    }

    // The table grid, drawn over the rows (the Mac's `TableFragment`)

    private val grid = Paint()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val layout = layout ?: return
        val rows = display.rows
        if (rows.isEmpty()) return
        grid.color = (colors?.ink ?: return).toArgb()
        val line = display.dp(1f)
        canvas.save()
        canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
        for (row in rows) {
            if (row.start > text.length) continue
            val number = layout.getLineForOffset(row.start)
            val top = layout.getLineTop(number).toFloat()
            val bottom = layout.getLineBottom(number).toFloat()
            val width = row.edges.last()
            for ((index, edge) in row.edges.withIndex()) {
                val x = edge - if (index == row.edges.size - 1) line else 0f
                canvas.drawRect(x, top, x + line, bottom, grid)
            }
            if (row.isFirst) canvas.drawRect(0f, top, width, top + line, grid)
            canvas.drawRect(0f, bottom - line, width, bottom, grid)
            val column = row.caretColumn
            if (column != null && column + 1 < row.edges.size && !reading) {
                grid.style = Paint.Style.STROKE
                grid.strokeWidth = display.dp(2f)
                val inset = display.dp(1f)
                canvas.drawRect(row.edges[column] + inset, top + inset, row.edges[column + 1] - inset, bottom - inset, grid)
                grid.style = Paint.Style.FILL
            }
        }
        canvas.restore()
    }
}
