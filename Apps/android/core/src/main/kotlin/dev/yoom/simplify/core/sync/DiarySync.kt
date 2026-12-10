package dev.yoom.simplify.core.sync

import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.calendar.swiftDate
import dev.yoom.simplify.core.calendar.swiftSeconds
import dev.yoom.simplify.core.store.DiaryStore
import dev.yoom.simplify.core.store.swiftString
import dev.yoom.simplify.core.widget.Defaults
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.UUID

/**
 * Keeps the diary store and the shared settings in step with other devices through a [SyncStore] they all
 * see (docs/SYNC_FORMAT.md §1, §6). Each device writes its own folder, `<its id>/` with one file per
 * [SyncPart], and only reads the others'. A pass reads them, joins them into the store ([SyncMerge]) and
 * writes this device's files again, each only when it changed, so the next device to look finds everything
 * this one knows. A device still on format 2 keeps one file, `<its id>.json`.
 *
 * Swift runs a pass on the main actor, so no edit lands between reading the store and writing the merge back.
 * Here passes run off the main thread, one at a time ([passes]), and the read-merge-write is one
 * [DiaryStore.transaction], which holds back the screen's own writes until it is done. [prepare] and [took]
 * run on the pass's thread: the app moves to the main thread itself, and neither may call [sync] or [push]
 * (the lock is not reentrant).
 */
class DiarySync(val store: SyncStore, private val diary: DiaryStore, private val defaults: Defaults) {
    val deviceID: String = deviceID(defaults)
    /** The bytes last written per part, so an unchanged file is not written again. */
    private var lastWritten: Map<SyncPart, ByteArray> = emptyMap()
    /** The other devices' files as last taken in (path → modified), so an unchanged store is not read again. */
    private var lastSeen: Map<String, Instant>? = null
    /** Set when the app moves to another store or stops ([retire]). */
    @Volatile private var isRetired = false
    private val passes = Mutex()

    /**
     * The app moved to another store, or stopped syncing: a pass of this engine still on its way takes
     * nothing more in and leaves this device's sync state ([defaults]) to the next engine.
     */
    fun retire() {
        isRetired = true
    }

    /** The store's records with each memo's history attached. */
    private fun local(): SyncSnapshot = withHistory(SyncRecords.read(diary, defaults), history(defaults))

    /**
     * Reads the other devices' files, takes in what they changed, and writes this device's files.
     * [prepare] runs just before the store is read (to save letters still being typed); returning false
     * (or the engine retired meanwhile) puts the pass off, taking in and writing nothing, and the result is
     * null. [took] runs right after the store changed, so the screen shows the new records before another
     * edit is made over the old ones. Without [force], a store whose other files are as they were last time
     * is not read again (nor [prepare] run).
     */
    suspend fun sync(now: Instant = Instant.now(), force: Boolean = false, prepare: () -> Boolean = { true },
                     took: (SyncRecords.Applied) -> Unit = {}): SyncRecords.Applied? = passes.withLock {
        val found = readOthers(store, deviceID, if (force) null else lastSeen)
        var applied = SyncRecords.Applied()
        if (found != null) {
            if (!prepare() || isRetired) return@withLock null
            val merged = diary.transaction {
                val local = local()
                val merged = takeIn(local, deviceID, found.files, taken(defaults), now)
                // Histories alone are not worth a pass over the store.
                if (merged.snapshot.withoutHistory != local.withoutHistory) applied = SyncRecords.apply(merged.snapshot, diary, defaults)
                merged
            }
            // Left meanwhile: this store's histories must not land on the next one's (`forget` already ran).
            if (isRetired) return@withLock null
            // After the store commits: a crash in between only leaves a history shorter than it could be.
            setHistory(defaults, historyOf(merged.snapshot))
            setTaken(defaults, merged.taken)
            lastSeen = found.fingerprint
            if (!applied.isEmpty) took(applied)
        }
        pushNow()
        if (!isRetired) setLastSyncedAt(defaults, now)
        applied
    }

    /** Writes this device's files that changed since the last write. */
    suspend fun push() = passes.withLock { pushNow() }

    private suspend fun pushNow() {
        if (isRetired) return
        val out = filesToWrite(local(), deviceID, lastWritten) ?: return
        write(out.parts, deviceID, store)
        if (isRetired) return
        lastWritten = lastWritten + out.parts
        setHistory(defaults, historyAfterWrite(history(defaults), out.history))
    }

    /** This device's own file was written by a newer version; it is left as it is. */
    class NewerFormat : Exception("written by a newer version of Simplify")

    data class Merged(val snapshot: SyncSnapshot, val taken: Map<String, Map<String, String>>)

    data class ToWrite(val parts: Map<SyncPart, ByteArray>, val history: Map<String, List<String>>)

    class Found(val files: List<SyncFile>, val fingerprint: Map<String, Instant>)

    companion object {
        const val FOLDER_NAME = "Simplify Sync"
        const val DEVICE_ID_KEY = "syncDeviceID"
        /** By memo id (by period before format 2), the history of this device's text. JSON. */
        const val HISTORY_KEY = "syncMemoHistory"
        /** By other device id, then memo id: the digest of that device's text as last taken in. JSON. */
        const val TAKEN_KEY = "syncMemoTaken"
        /** Seconds since 2001, as a [Double]. */
        const val LAST_SYNCED_KEY = "syncLastSyncedAt"

        /** This device's id, made the first time it is asked for and kept in [defaults]. */
        fun deviceID(defaults: Defaults): String {
            (defaults[DEVICE_ID_KEY] as? String)?.let { return it }
            val id = UUID.randomUUID().swiftString
            defaults[DEVICE_ID_KEY] = id
            return id
        }

        fun lastSyncedAt(defaults: Defaults): Instant? = (defaults[LAST_SYNCED_KEY] as? Double)?.let(::swiftDate)

        fun setLastSyncedAt(defaults: Defaults, at: Instant) {
            defaults[LAST_SYNCED_KEY] = at.swiftSeconds
        }

        /** Forgets the memos' histories when this device leaves a store: joining one again counts as meeting for the first time. */
        fun forget(defaults: Defaults) {
            defaults[HISTORY_KEY] = null
            defaults[TAKEN_KEY] = null
            defaults[LAST_SYNCED_KEY] = null
        }

        private val historySerializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))
        private val takenSerializer = MapSerializer(String.serializer(), MapSerializer(String.serializer(), String.serializer()))

        fun history(defaults: Defaults): Map<String, List<String>> =
            (defaults[HISTORY_KEY] as? String)?.let { runCatching { SwiftJson.decodeFromString(historySerializer, it) }.getOrNull() } ?: emptyMap()

        fun setHistory(defaults: Defaults, history: Map<String, List<String>>) {
            defaults[HISTORY_KEY] = SwiftJson.encodeToString(historySerializer, history)
        }

        fun taken(defaults: Defaults): Map<String, Map<String, String>> =
            (defaults[TAKEN_KEY] as? String)?.let { runCatching { SwiftJson.decodeFromString(takenSerializer, it) }.getOrNull() } ?: emptyMap()

        fun setTaken(defaults: Defaults, taken: Map<String, Map<String, String>>) {
            defaults[TAKEN_KEY] = SwiftJson.encodeToString(takenSerializer, taken)
        }

        /** The store's records with each memo's history attached; histories from before format 2 are under the period. */
        fun withHistory(snapshot: SyncSnapshot, history: Map<String, List<String>>): SyncSnapshot =
            snapshot.copy(notes = snapshot.notes.map { it.copy(history = history[it.key] ?: history[it.periodSlot] ?: emptyList()) })

        /** The other devices' [files] joined into [local] one by one, in device id order, and what was taken from each. */
        fun takeIn(local: SyncSnapshot, deviceID: String, files: List<SyncFile>, taken: Map<String, Map<String, String>>,
                   now: Instant = Instant.now()): Merged {
            var merged = local
            val after = taken.toMutableMap()
            for (file in files.sortedWith { a, b -> codePointCompare(a.device, b.device) }) {
                merged = SyncMerge.merge(merged, deviceID, file.data, file.device, after[file.device] ?: emptyMap(), now)
                after[file.device] = file.data.notes.groupBy { it.key }.mapValues { SyncMerge.digest(it.value.first().body) }
            }
            return Merged(merged, after)
        }

        /** Each memo's history by key, as kept under [HISTORY_KEY]. */
        fun historyOf(snapshot: SyncSnapshot): Map<String, List<String>> =
            snapshot.notes.groupBy { it.key }.mapValues { it.value.first().history }

        /**
         * This device's files as they would be written now from [snapshot] (its histories attached), only
         * those that differ from [lastWritten]; null when none does. Each memo's text joins its history as it goes out.
         */
        fun filesToWrite(snapshot: SyncSnapshot, deviceID: String, lastWritten: Map<SyncPart, ByteArray>): ToWrite? {
            val out = snapshot.copy(notes = snapshot.notes.map { it.copy(history = SyncMerge.remembered(it.history + SyncMerge.digest(it.body))) })
            val parts = SyncPart.entries.associateWith { SyncFile(deviceID, it.slice(out)).encoded() }
                .filter { (part, data) -> lastWritten[part]?.contentEquals(data) != true }
            if (parts.isEmpty()) return null
            return ToWrite(parts, historyOf(out))
        }

        /** What was written joins what is stored (a merge may have added to it meanwhile); memos not in the file lose theirs. */
        fun historyAfterWrite(stored: Map<String, List<String>>, written: Map<String, List<String>>): Map<String, List<String>> =
            written.mapValues { (key, digests) -> SyncMerge.remembered((stored[key] ?: emptyList()) + digests) }

        /** The other devices' files in [store], each device's parts joined into one, or null when it holds the same files as [lastSeen]. */
        suspend fun readOthers(store: SyncStore, except: String, lastSeen: Map<String, Instant>?): Found? {
            val (fingerprint, readable) = toRead(store.list(except))
            if (lastSeen != null && lastSeen == fingerprint) return null
            val contents = mutableMapOf<String, ByteArray?>()
            for (path in readable.values.flatten()) contents[path] = store.read(path)
            return Found(joined(readable, contents), fingerprint)
        }

        /**
         * What to read of a listing, by device, and its fingerprint (each file there by path, with when it
         * changed). A device with a part still on its way, or missing, waits for the next pass whole.
         */
        fun toRead(listing: SyncListing): Pair<Map<String, Instant>, Map<String, List<String>>> {
            val fingerprint = mutableMapOf<String, Instant>()
            val readable = mutableMapOf<String, List<String>>()
            for ((device, presence) in listing.oldFiles) {
                if (presence !is SyncPresence.Here) continue
                fingerprint["$device.json"] = presence.modified
                readable[device] = listOf("$device.json")
            }
            for ((device, parts) in listing.folders) {
                val paths = mutableListOf<String>()
                for (part in SyncPart.entries) {
                    val presence = parts[part] as? SyncPresence.Here ?: continue
                    val path = "$device/${part.fileName}"
                    fingerprint[path] = presence.modified
                    paths += path
                }
                if (paths.size == SyncPart.entries.size) readable[device] = paths
            }
            return fingerprint to readable
        }

        /**
         * Each device's files read, joined into one; a device with one that cannot be read, or that another
         * device wrote (a copy under another name), is left out whole.
         */
        fun joined(readable: Map<String, List<String>>, contents: Map<String, ByteArray?>): List<SyncFile> =
            readable.mapNotNull { (device, paths) ->
                val parts = paths.map { path ->
                    val file = (contents[path]?.let(SyncFile::decode) as? SyncFile.Contents.File)?.file
                    if (file == null || file.device != device) return@mapNotNull null
                    file.data
                }
                SyncFile(device, SyncSnapshot.joining(parts))
            }

        /** Writes this device's changed parts in `notes`, `settings`, `todos` order, then removes its format 2 file (failing that is no failure). */
        suspend fun write(parts: Map<SyncPart, ByteArray>, device: String, store: SyncStore) {
            for ((part, data) in parts.entries.sortedBy { it.key.raw }) store.write(data, "$device/${part.fileName}")
            try {
                store.remove("$device.json")
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }
}
