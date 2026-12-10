package dev.yoom.simplify.core.store

import dev.yoom.simplify.core.period.Period
import java.util.UUID

/** 가져오기 (Swift's `TodoBook.bring`): memo lines into ToDos. */
object TodoImport {
    /**
     * Each memo line becomes a new ToDo in [period] and a chip where the line was. Lines of one memo are
     * changed in one save, bottom first, so line numbers stay put. Returns the memos changed.
     */
    fun bring(lines: List<Memos.FoundLine>, period: Period, store: DiaryStore): Set<UUID> {
        val changed = mutableSetOf<UUID>()
        for ((noteID, group) in lines.groupBy { it.note }) store.transaction {
            // An unreadable memo makes no ToDos: they would sit beside the lines they were meant to replace.
            val text = store.note(noteID)?.let { MemoText.decodeIfReadable(it.body) } ?: return@transaction
            val made = group.mapNotNull { found -> Todos.add(found.line.title, period, noteID, store)?.let { found.line.line to it } }
            for ((line, item) in made.sortedByDescending { it.first }) {
                MemoTodoLines.replaceLine(line, text, MemoChips.chip(item.id, item.title, isDone = false))
            }
            if (made.isNotEmpty() && Memos.save(text, noteID, store)) changed += noteID
        }
        return changed
    }
}
