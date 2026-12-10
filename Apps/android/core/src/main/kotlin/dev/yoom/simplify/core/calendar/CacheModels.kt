package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.design.Palette
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant

// The calendar cache: a local copy of what the providers hold. It never syncs (the providers are the source of
// truth). Plain rows behind [CalendarCacheStore]; the app keeps them in Room, tests in memory.

@Serializable
enum class CalendarProviderKind {
    @SerialName("google") GOOGLE,
    @SerialName("icloud") ICLOUD,
    /** The device's own reminders (EventKit on Apple); one account per device. */
    @SerialName("reminders") REMINDERS,
}

data class CalendarAccount(
    /** `google:<sub>`, `icloud:<principal path>` or `reminders:local`, stable across email changes. */
    val id: String,
    val provider: CalendarProviderKind,
    val email: String,
    val status: Status = Status.OK,
    val lastSyncedAt: Instant? = null,
    val createdAt: Instant = Instant.now(),
) {
    enum class Status { OK, NEEDS_REAUTH }
}

/** One calendar of an account ("업무", "대한민국의 휴일"). */
data class CalendarSource(
    val accountID: String,
    val remoteID: String,
    val name: String,
    val order: Int = 0,
    val colorHex: String? = null,
    val palette: Palette = Palette.BLUE,
    val isVisible: Boolean = true,
    val isReadOnly: Boolean = false,
    val isHoliday: Boolean = false,
    val timeZone: String? = null,
    /** Where the next incremental fetch starts; null means fetch everything. */
    val syncToken: String? = null,
    /** `<account id>|<provider calendar id>`. */
    val id: String = "$accountID|$remoteID",
)

/**
 * Where the cache lives (SwiftData's container in Swift). Events are stored as [EventSnapshot]s by
 * [EventSnapshot.id]. Each call is atomic on its own; [transaction] groups several, as one SwiftData save does.
 */
interface CalendarCacheStore {
    fun accounts(): List<CalendarAccount>
    fun account(id: String): CalendarAccount?
    /** Inserts or replaces by id. */
    fun putAccount(account: CalendarAccount)
    fun deleteAccount(id: String)

    /** Every calendar, by [CalendarSource.order]. */
    fun sources(): List<CalendarSource>
    /** One account's calendars, by [CalendarSource.order]. */
    fun sources(accountID: String): List<CalendarSource>
    fun source(id: String): CalendarSource?
    /** Inserts or replaces by id. */
    fun putSource(source: CalendarSource)
    fun deleteSource(id: String)

    fun event(id: String): EventSnapshot?
    /** The events of these calendars. */
    fun events(sourceIDs: Collection<String>): List<EventSnapshot>
    /** One CalDAV resource's events. */
    fun events(sourceID: String, resourceHref: String): List<EventSnapshot>
    /** Inserts or replaces by id. */
    fun putEvent(event: EventSnapshot)
    fun deleteEvent(id: String)
    /** Every event of a calendar. */
    fun deleteEvents(sourceID: String)
    /** A series' changed occurrences: `recurringEventID == seriesID`. */
    fun deleteOccurrences(sourceID: String, seriesID: String)
    /** An event or series with its changed occurrences: `remoteID == remoteID || recurringEventID == remoteID`. */
    fun deleteSeries(sourceID: String, remoteID: String)

    /** Runs [block] so that its writes land together or not at all. */
    fun <T> transaction(block: () -> T): T
}
