package dev.yoom.simplify.core.sync

import dev.yoom.simplify.core.store.AttachmentStore
import dev.yoom.simplify.core.store.MemoAttachments
import java.io.File
import java.time.Instant

/**
 * Where the devices' sync files live: a folder, or Google Drive's hidden app folder. Both hold the
 * layout `Simplify Sync/…` (docs/SYNC_FORMAT.md §1), named here by paths inside it: `<device>/notes.json`,
 * `<device>.json`. The store only moves files; what is in them stays with [DiarySync] and [AttachmentSync].
 * One pass at a time is assumed.
 */
interface SyncStore {
    /** The other devices' files: everything but [except]'s, and a format 2 file only for a device with no folder of parts. */
    suspend fun list(except: String): SyncListing

    /** A file's bytes; null when it cannot be read (gone since the list, say). */
    suspend fun read(path: String): ByteArray?

    /** Replaces one of this device's files. One there in a format this version does not know is left alone: [DiarySync.NewerFormat]. */
    suspend fun write(data: ByteArray, path: String)

    suspend fun remove(path: String)

    /** `Attachments/` as [AttachmentStore.list] reads a folder. */
    suspend fun attachments(): AttachmentStore.Listing

    suspend fun upload(ref: MemoAttachments.Ref, from: File)

    /** Copies the attachment to [to]; false when it is not here to copy yet. */
    suspend fun download(ref: MemoAttachments.Ref, to: File): Boolean

    /** Removes the attachment's file, not its mark. */
    suspend fun removeAttachment(id: String)

    suspend fun mark(id: String)

    suspend fun unmark(id: String)
}

sealed interface SyncPresence {
    data class Here(val modified: Instant) : SyncPresence
    /** Still being brought down: the next pass reads it. */
    data object Coming : SyncPresence
}

/** The other devices' files in a store, before any is read. */
data class SyncListing(
    /** Format 3 devices by id, with the parts there or coming; a part missing is left out. */
    val folders: Map<String, Map<SyncPart, SyncPresence>> = emptyMap(),
    /** Format 2 devices with no folder, by id: their `<id>.json`. */
    val oldFiles: Map<String, SyncPresence> = emptyMap(),
)
