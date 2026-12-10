package dev.yoom.simplify.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import dev.yoom.simplify.core.store.DiaryNote
import dev.yoom.simplify.core.store.DiaryStore
import dev.yoom.simplify.core.store.SyncTombstone
import dev.yoom.simplify.core.store.TodoItem
import dev.yoom.simplify.core.store.TodoLink
import java.time.Instant
import java.util.UUID

// Times are kept as `Instant` text, exact to the nanosecond at any date, so a time read from another device's
// file comes back exactly and is written out again byte for byte. Ids are Swift's uppercase strings.
private fun Instant.nanos(): String = toString()
private fun instant(text: String): Instant = Instant.parse(text)
private fun UUID.key(): String = toString().uppercase()
private fun uuid(key: String): UUID = UUID.fromString(key)

@Entity(tableName = "note", indices = [Index("periodKey")])
internal class NoteRow(
    @PrimaryKey val id: String, val scopeRaw: String, val periodKey: String, val body: ByteArray?,
    val updatedAt: String, val title: String, val createdAt: String, val order: Double?,
) {
    fun note() = DiaryNote(uuid(id), scopeRaw, periodKey, body, instant(updatedAt), title, instant(createdAt), order)
    companion object {
        fun of(n: DiaryNote) = NoteRow(n.id.key(), n.scopeRaw, n.periodKey, n.body, n.updatedAt.nanos(), n.title, n.createdAt.nanos(), n.order)
    }
}

@Entity(tableName = "todo", indices = [Index("periodKey")])
internal class TodoRow(
    @PrimaryKey val id: String, val title: String, val isDone: Boolean, val scopeRaw: String, val periodKey: String,
    val order: Double, val colorLabel: String?, val sourceNoteID: String?, val createdAt: String, val updatedAt: String,
) {
    fun todo() = TodoItem(uuid(id), title, isDone, scopeRaw, periodKey, order, colorLabel, sourceNoteID?.let(::uuid), instant(createdAt), instant(updatedAt))
    companion object {
        fun of(t: TodoItem) = TodoRow(t.id.key(), t.title, t.isDone, t.scopeRaw, t.periodKey, t.order, t.colorLabel,
            t.sourceNoteID?.key(), t.createdAt.nanos(), t.updatedAt.nanos())
    }
}

@Entity(tableName = "link", indices = [Index("periodKey")])
internal class LinkRow(
    @PrimaryKey val id: String, val todoID: String, val scopeRaw: String, val periodKey: String,
    val order: Double, val createdAt: String, val updatedAt: String,
) {
    fun link() = TodoLink(uuid(id), uuid(todoID), scopeRaw, periodKey, order, instant(createdAt), instant(updatedAt))
    companion object {
        fun of(l: TodoLink) = LinkRow(l.id.key(), l.todoID.key(), l.scopeRaw, l.periodKey, l.order, l.createdAt.nanos(), l.updatedAt.nanos())
    }
}

@Entity(tableName = "tombstone", primaryKeys = ["kindRaw", "key"])
internal class TombstoneRow(val kindRaw: String, val key: String, val deletedAt: String) {
    fun tombstone() = SyncTombstone(kindRaw, key, instant(deletedAt))
    companion object {
        fun of(t: SyncTombstone) = TombstoneRow(t.kindRaw, t.key, t.deletedAt.nanos())
    }
}

// `@Upsert` updates a row in place, so it keeps its rowid and the order rows were first put (as MemoryDiaryStore).
@Dao
internal interface DiaryDao {
    @Query("SELECT * FROM note WHERE :periodKey IS NULL OR periodKey = :periodKey ORDER BY rowid") fun notes(periodKey: String?): List<NoteRow>
    @Query("SELECT * FROM note WHERE id = :id") fun note(id: String): NoteRow?
    @Upsert fun put(row: NoteRow)
    @Query("DELETE FROM note WHERE id = :id") fun deleteNote(id: String)

    @Query("SELECT * FROM todo WHERE :periodKey IS NULL OR periodKey = :periodKey ORDER BY rowid") fun todos(periodKey: String?): List<TodoRow>
    @Query("SELECT * FROM todo WHERE id = :id") fun todo(id: String): TodoRow?
    @Upsert fun put(row: TodoRow)
    @Query("DELETE FROM todo WHERE id = :id") fun deleteTodo(id: String)

    @Query("SELECT * FROM link WHERE :periodKey IS NULL OR periodKey = :periodKey ORDER BY rowid") fun links(periodKey: String?): List<LinkRow>
    @Query("SELECT * FROM link WHERE id = :id") fun link(id: String): LinkRow?
    @Upsert fun put(row: LinkRow)
    @Query("DELETE FROM link WHERE id = :id") fun deleteLink(id: String)

    @Query("SELECT * FROM tombstone ORDER BY rowid") fun tombstones(): List<TombstoneRow>
    @Upsert fun put(row: TombstoneRow)
}

@Database(entities = [NoteRow::class, TodoRow::class, LinkRow::class, TombstoneRow::class], version = 1, exportSchema = false)
internal abstract class DiaryDatabase : RoomDatabase() {
    abstract fun dao(): DiaryDao
}

/** [DiaryStore] in the app's Room database `diary.db`. */
class RoomDiaryStore private constructor(private val db: DiaryDatabase) : DiaryStore {
    private val dao = db.dao()

    override fun notes(periodKey: String?) = dao.notes(periodKey).map { it.note() }
    override fun note(id: UUID) = dao.note(id.key())?.note()
    override fun put(note: DiaryNote) = dao.put(NoteRow.of(note))
    override fun deleteNote(id: UUID) = dao.deleteNote(id.key())

    override fun todos(periodKey: String?) = dao.todos(periodKey).map { it.todo() }
    override fun todo(id: UUID) = dao.todo(id.key())?.todo()
    override fun put(todo: TodoItem) = dao.put(TodoRow.of(todo))
    override fun deleteTodo(id: UUID) = dao.deleteTodo(id.key())

    override fun links(periodKey: String?) = dao.links(periodKey).map { it.link() }
    override fun link(id: UUID) = dao.link(id.key())?.link()
    override fun put(link: TodoLink) = dao.put(LinkRow.of(link))
    override fun deleteLink(id: UUID) = dao.deleteLink(id.key())

    override fun tombstones() = dao.tombstones().map { it.tombstone() }
    override fun put(tombstone: SyncTombstone) = dao.put(TombstoneRow.of(tombstone))

    override fun <T> transaction(block: () -> T): T = db.runInTransaction<T>(block)

    companion object {
        fun open(context: Context, name: String = "diary.db") =
            RoomDiaryStore(Room.databaseBuilder(context, DiaryDatabase::class.java, name).build())

        /** Nothing written to disk (the screenshot sample). */
        fun inMemory(context: Context) = RoomDiaryStore(Room.inMemoryDatabaseBuilder(context, DiaryDatabase::class.java).allowMainThreadQueries().build())
    }
}
