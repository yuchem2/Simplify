package dev.yoom.simplify.phone.todo

import android.util.Log
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.TodoEntry
import dev.yoom.simplify.core.store.TodoImport
import dev.yoom.simplify.core.store.TodoItem
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.phone.PhoneApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * 할 일 over the diary store (Swift's `TodoBook`): the rows of a period, adding, ticking, renaming, colouring,
 * passing, removing and 가져오기. Store work runs one at a time off the main thread; after each change the
 * pages read again ([dev.yoom.simplify.phone.PhoneModel.diaryChanged]) and the sync is told.
 */
class TodoBook(private val app: PhoneApp) {
    private val store get() = app.services.diary
    // One at a time, so two quick adds do not both take the same end-of-list order.
    private val io = Dispatchers.IO.limitedParallelism(1)

    /** Each period's rows; a failed read shows none. */
    suspend fun entries(periods: List<Period>): Map<PeriodScope, List<TodoEntry>> = withContext(io) {
        periods.associate { it.scope to (runCatching { Todos.entries(it, store) }.getOrNull() ?: emptyList()) }
    }

    /** 가져오기's candidates for [period]: unfinished ToDos not shown there, and memos' ToDo lines. */
    suspend fun candidates(period: Period): Pair<List<TodoItem>, List<Memos.FoundLine>> {
        // Lines typed a moment ago count.
        app.memos.flush()
        return withContext(io) {
            runCatching { Todos.open(period, store) to Memos.todoLines(period.calendar, store) }
                .getOrElse { Log.e(TAG, "ToDo candidates failed", it); emptyList<TodoItem>() to emptyList() }
        }
    }

    fun add(title: String, period: Period) = change { Todos.add(title, period, store = store) }

    fun setDone(id: UUID, isDone: Boolean) = change { Todos.setDone(id, isDone, store) }

    /** A blank name leaves the ToDo as it was. */
    fun rename(id: UUID, title: String) = change { Todos.rename(id, title, store) }

    fun setLabel(id: UUID, label: Palette?) = change { Todos.setLabel(id, label, store) }

    /** 지우기, or for a linked row 이 칸에서 빼기. */
    fun remove(entry: TodoEntry) = change { Todos.remove(entry, store) }

    fun pass(entry: TodoEntry, target: Period) = change { Todos.pass(entry, target, store) }

    /** A row dragged to [index] of [period]'s list (the wide screen's panel). */
    fun move(entry: TodoEntry, index: Int, period: Period) = change { Todos.move(entry, index, period, store) }

    /** 잇기: [todos] show in [period] too; each memo [lines] becomes a new ToDo there and a chip in its memo. */
    fun bring(todos: List<UUID>, lines: List<Memos.FoundLine>, period: Period) = change(touchesMemos = lines.isNotEmpty()) {
        todos.forEach { Todos.link(it, period, store) }
        TodoImport.bring(lines, period, store)
    }

    private fun change(touchesMemos: Boolean = false, body: () -> Unit) {
        app.scope.launch {
            withContext(io) { runCatching(body).onFailure { Log.e(TAG, "ToDo change failed", it) } }
            app.model.diaryChanged()
            app.sync.localChanged()
            if (touchesMemos) app.memos.readAfresh()
        }
    }

    private companion object {
        const val TAG = "TodoBook"
    }
}
