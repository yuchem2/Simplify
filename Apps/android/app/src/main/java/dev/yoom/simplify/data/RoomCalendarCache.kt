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
import dev.yoom.simplify.core.calendar.CalendarAccount
import dev.yoom.simplify.core.calendar.CalendarCacheStore
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.CalendarSource
import dev.yoom.simplify.core.calendar.EventSnapshot
import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.design.Palette
import java.time.Instant

@Entity(tableName = "account")
internal class AccountRow(
    @PrimaryKey val id: String, val provider: String, val email: String, val status: String,
    val lastSyncedAt: Long?, val createdAt: Long,
) {
    fun account() = CalendarAccount(id, CalendarProviderKind.valueOf(provider), email, CalendarAccount.Status.valueOf(status),
        lastSyncedAt?.let(Instant::ofEpochMilli), Instant.ofEpochMilli(createdAt))
    companion object {
        fun of(a: CalendarAccount) = AccountRow(a.id, a.provider.name, a.email, a.status.name, a.lastSyncedAt?.toEpochMilli(), a.createdAt.toEpochMilli())
    }
}

@Entity(tableName = "source", indices = [Index("accountID")])
internal class SourceRow(
    @PrimaryKey val id: String, val accountID: String, val remoteID: String, val name: String, val order: Int,
    val colorHex: String?, val palette: String, val isVisible: Boolean, val isReadOnly: Boolean, val isHoliday: Boolean,
    val timeZone: String?, val syncToken: String?,
) {
    fun source() = CalendarSource(accountID, remoteID, name, order, colorHex, Palette.of(palette) ?: Palette.BLUE,
        isVisible, isReadOnly, isHoliday, timeZone, syncToken, id)
    companion object {
        fun of(s: CalendarSource) = SourceRow(s.id, s.accountID, s.remoteID, s.name, s.order, s.colorHex, s.palette.raw,
            s.isVisible, s.isReadOnly, s.isHoliday, s.timeZone, s.syncToken)
    }
}

// The snapshot is kept whole as JSON; only what the store looks events up by gets a column.
@Entity(tableName = "event", indices = [Index("sourceID"), Index("sourceID", "resourceHref"), Index("sourceID", "remoteID"), Index("sourceID", "recurringEventID")])
internal class EventRow(
    @PrimaryKey val id: String, val sourceID: String, val remoteID: String, val recurringEventID: String?,
    val resourceHref: String?, val json: String,
) {
    fun event(): EventSnapshot = SwiftJson.decodeFromString(EventSnapshot.serializer(), json)
    companion object {
        fun of(e: EventSnapshot) = EventRow(e.id, e.sourceID, e.remoteID, e.recurringEventID, e.resourceHref,
            SwiftJson.encodeToString(EventSnapshot.serializer(), e))
    }
}

@Dao
internal interface CalendarDao {
    @Query("SELECT * FROM account ORDER BY rowid") fun accounts(): List<AccountRow>
    @Query("SELECT * FROM account WHERE id = :id") fun account(id: String): AccountRow?
    @Upsert fun put(row: AccountRow)
    @Query("DELETE FROM account WHERE id = :id") fun deleteAccount(id: String)

    @Query("SELECT * FROM source ORDER BY `order`, rowid") fun sources(): List<SourceRow>
    @Query("SELECT * FROM source WHERE accountID = :accountID ORDER BY `order`, rowid") fun sources(accountID: String): List<SourceRow>
    @Query("SELECT * FROM source WHERE id = :id") fun source(id: String): SourceRow?
    @Upsert fun put(row: SourceRow)
    @Query("DELETE FROM source WHERE id = :id") fun deleteSource(id: String)

    @Query("SELECT * FROM event WHERE id = :id") fun event(id: String): EventRow?
    @Query("SELECT * FROM event WHERE sourceID IN (:sourceIDs)") fun events(sourceIDs: Collection<String>): List<EventRow>
    @Query("SELECT * FROM event WHERE sourceID = :sourceID AND resourceHref = :href") fun events(sourceID: String, href: String): List<EventRow>
    @Upsert fun put(row: EventRow)
    @Query("DELETE FROM event WHERE id = :id") fun deleteEvent(id: String)
    @Query("DELETE FROM event WHERE sourceID = :sourceID") fun deleteEvents(sourceID: String)
    @Query("DELETE FROM event WHERE sourceID = :sourceID AND recurringEventID = :seriesID") fun deleteOccurrences(sourceID: String, seriesID: String)
    @Query("DELETE FROM event WHERE sourceID = :sourceID AND (remoteID = :remoteID OR recurringEventID = :remoteID)") fun deleteSeries(sourceID: String, remoteID: String)
}

@Database(entities = [AccountRow::class, SourceRow::class, EventRow::class], version = 1, exportSchema = false)
internal abstract class CalendarDatabase : RoomDatabase() {
    abstract fun dao(): CalendarDao
}

/**
 * [CalendarCacheStore] in `calendar.db`. A schema change drops it for now (no release yet): the accounts and
 * their calendars' choices go with the events, so the person connects again. Write a migration before a release.
 */
class RoomCalendarCache private constructor(private val db: CalendarDatabase) : CalendarCacheStore {
    private val dao = db.dao()

    override fun accounts() = dao.accounts().map { it.account() }
    override fun account(id: String) = dao.account(id)?.account()
    override fun putAccount(account: CalendarAccount) = dao.put(AccountRow.of(account))
    override fun deleteAccount(id: String) = dao.deleteAccount(id)

    override fun sources() = dao.sources().map { it.source() }
    override fun sources(accountID: String) = dao.sources(accountID).map { it.source() }
    override fun source(id: String) = dao.source(id)?.source()
    override fun putSource(source: CalendarSource) = dao.put(SourceRow.of(source))
    override fun deleteSource(id: String) = dao.deleteSource(id)

    override fun event(id: String) = dao.event(id)?.event()
    // Older SQLite took at most 999 values in one `IN`; batches keep well under any limit.
    override fun events(sourceIDs: Collection<String>) = sourceIDs.chunked(500).flatMap { dao.events(it) }.map { it.event() }
    override fun events(sourceID: String, resourceHref: String) = dao.events(sourceID, resourceHref).map { it.event() }
    override fun putEvent(event: EventSnapshot) = dao.put(EventRow.of(event))
    override fun deleteEvent(id: String) = dao.deleteEvent(id)
    override fun deleteEvents(sourceID: String) = dao.deleteEvents(sourceID)
    override fun deleteOccurrences(sourceID: String, seriesID: String) = dao.deleteOccurrences(sourceID, seriesID)
    override fun deleteSeries(sourceID: String, remoteID: String) = dao.deleteSeries(sourceID, remoteID)

    override fun <T> transaction(block: () -> T): T = db.runInTransaction<T>(block)

    companion object {
        fun open(context: Context, name: String = "calendar.db") =
            RoomCalendarCache(Room.databaseBuilder(context, CalendarDatabase::class.java, name).fallbackToDestructiveMigration(true).build())

        /** Nothing written to disk (the screenshot sample). */
        fun inMemory(context: Context) = RoomCalendarCache(Room.inMemoryDatabaseBuilder(context, CalendarDatabase::class.java).allowMainThreadQueries().build())
    }
}
