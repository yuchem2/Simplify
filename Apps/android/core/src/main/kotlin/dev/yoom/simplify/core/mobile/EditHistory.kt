package dev.yoom.simplify.core.mobile

/**
 * 되돌리기 · 다시 하기 for the phone's memo editor: the states before each change. Typing joins one step
 * until a pause of [pauseMillis] or the end of a word; every other change is a step of its own.
 */
class EditHistory<T>(private val limit: Int = 100, private val pauseMillis: Long = 1000) {
    private val undos = ArrayDeque<T>()
    private val redos = ArrayDeque<T>()

    /** When the open typing step last grew; null once it is closed. */
    private var typedAt: Long? = null

    val canUndo: Boolean get() = undos.isNotEmpty()
    val canRedo: Boolean get() = redos.isNotEmpty()

    /** A change made from [before]. Typing within the pause joins the open step; [endsWord] (a space typed) closes it after this one. */
    fun record(before: T, typing: Boolean = false, now: Long = 0, endsWord: Boolean = false) {
        redos.clear()
        val joins = typing && typedAt?.let { now - it < pauseMillis } == true
        if (!joins) {
            undos.addLast(before)
            if (undos.size > limit) undos.removeFirst()
        }
        typedAt = if (typing && !endsWord) now else null
    }

    /** The state to go back to from [current], or null with nothing to undo. */
    fun undo(current: T): T? {
        val state = undos.removeLastOrNull() ?: return null
        redos.addLast(current)
        typedAt = null
        return state
    }

    fun redo(current: T): T? {
        val state = redos.removeLastOrNull() ?: return null
        undos.addLast(current)
        typedAt = null
        return state
    }

    fun clear() {
        undos.clear()
        redos.clear()
        typedAt = null
    }
}
