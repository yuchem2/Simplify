package dev.yoom.simplify.core.store

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * The attached files on this device: `<root>/<id>/<original name>`. Beside them, `<id>.deleted`
 * marks one cleared away (so other devices clear theirs) and `.pending.json` the unused ones still
 * waiting ([MemoAttachments.sweep]). Swift's file coordination and iCloud download states have no
 * counterpart on Android's own storage and are left out.
 */
class AttachmentStore(val root: File) {
    enum class Failure { TOO_LARGE, UNREADABLE }

    class AttachmentException(val failure: Failure) : Exception(failure.name)

    fun file(ref: MemoAttachments.Ref): File = File(File(root, ref.id), ref.name)

    fun exists(ref: MemoAttachments.Ref): Boolean = file(ref).exists()

    /** The file's size in bytes, or null when it is not here. */
    fun size(ref: MemoAttachments.Ref): Long? = file(ref).takeIf { it.isFile }?.length()

    /** A copy of the file at [source] under a new id. Over the size limit it is refused. */
    fun add(source: File): MemoAttachments.Ref {
        if (!source.isFile) throw AttachmentException(Failure.UNREADABLE)
        if (source.length() > MemoAttachments.LIMIT) throw AttachmentException(Failure.TOO_LARGE)
        val ref = MemoAttachments.Ref(UUID.randomUUID().swiftString, safeName(source.name))
        file(ref).parentFile.mkdirs()
        source.copyTo(file(ref))
        return ref
    }

    /** [data] as a new file named [name], for a pasted picture. */
    fun add(data: ByteArray, name: String): MemoAttachments.Ref {
        if (data.size > MemoAttachments.LIMIT) throw AttachmentException(Failure.TOO_LARGE)
        val ref = MemoAttachments.Ref(UUID.randomUUID().swiftString, safeName(name))
        file(ref).parentFile.mkdirs()
        writeAtomically(file(ref), data)
        return ref
    }

    /** Every attachment folder here. */
    fun ids(): Set<String> = list(root).ids

    fun marks(): Set<String> = list(root).marks

    /** Removes the attachment's folder and leaves the mark that tells other devices. */
    fun clear(id: String) {
        File(root, id).deleteRecursively()
        mark(id)
    }

    fun mark(id: String) {
        root.mkdirs()
        File(root, id + DELETED_SUFFIX).writeBytes(ByteArray(0))
    }

    fun unmark(id: String) {
        File(root, id + DELETED_SUFFIX).delete()
    }

    /**
     * Attachments no memo uses are removed once their wait is over. [referenced] null (a memo could
     * not be read) removes nothing. Returns the ids removed.
     */
    fun sweep(referenced: Set<String>?, launch: String, now: Instant = Instant.now()): Set<String> {
        if (referenced == null) return emptySet()
        val stored = ids()
        val pendingFile = File(root, PENDING_NAME)
        val pending = runCatching { readPending(pendingFile.readText()) }.getOrDefault(emptyMap())
        val result = MemoAttachments.sweep(stored, referenced, pending, launch, now)
        result.remove.forEach(::clear)
        // One in use again (undo brought it back) is no longer cleared away elsewhere either.
        for (id in marks()) if (id in referenced && id in stored) unmark(id)
        if (result.pending != pending) {
            if (result.pending.isEmpty()) {
                pendingFile.delete()
            } else {
                root.mkdirs()
                writeAtomically(pendingFile, writePending(result.pending).toByteArray())
            }
        }
        return result.remove
    }

    /** What a folder laid out like this one holds: attachment folders with a file in them, and the `<id>.deleted` marks. */
    data class Listing(val ids: Set<String>, val downloaded: Set<String>, val marks: Set<String>)

    companion object {
        const val FOLDER_NAME = "Attachments"
        const val DELETED_SUFFIX = ".deleted"
        const val PENDING_NAME = ".pending.json"

        /** A name that stays one file: no slashes, not hidden, not empty. */
        fun safeName(name: String): String {
            val safe = name.replace("/", "-").replace(":", "-").trimStart('.')
            return safe.ifEmpty { "첨부" }
        }

        /** Folders named by UUID with a file in them (a `.`-file does not count, but an iCloud `.<name>.icloud` placeholder does), and the marks. */
        fun list(folder: File): Listing {
            val names = folder.list() ?: return Listing(emptySet(), emptySet(), emptySet())
            val ids = mutableSetOf<String>()
            val downloaded = mutableSetOf<String>()
            val marks = mutableSetOf<String>()
            for (name in names) {
                if (name.endsWith(DELETED_SUFFIX)) {
                    val id = name.dropLast(DELETED_SUFFIX.length)
                    if (parseUuid(id) != null) marks += id
                    continue
                }
                if (parseUuid(name) == null) continue
                for (fileName in File(folder, name).list() ?: emptyArray()) {
                    // An older iCloud Drive leaves `.<name>.icloud` for a file not brought down.
                    if (fileName.startsWith(".") && fileName.endsWith(".icloud")) {
                        ids += name
                        continue
                    }
                    if (fileName.startsWith(".")) continue
                    ids += name
                    downloaded += name
                }
            }
            return Listing(ids, downloaded, marks)
        }

        // Swift's JSONEncoder dates: seconds since 2001-01-01 UTC.
        private const val REFERENCE = 978_307_200L

        private fun seconds(instant: Instant): Double = (instant.epochSecond - REFERENCE) + instant.nano / 1e9

        private fun instant(seconds: Double): Instant {
            val whole = Math.floor(seconds).toLong()
            return Instant.ofEpochSecond(whole + REFERENCE, Math.round((seconds - whole) * 1e9))
        }

        /** `.pending.json` as Swift writes it: `{"<id>":{"launch":"…","since":<seconds since 2001>}}`. Local to this device. */
        internal fun writePending(pending: Map<String, MemoAttachments.Pending>): String =
            JsonObject(pending.mapValues { (_, p) -> buildJsonObject { put("launch", p.launch); put("since", seconds(p.since)) } }).toString()

        internal fun readPending(text: String): Map<String, MemoAttachments.Pending> =
            Json.parseToJsonElement(text).jsonObject.mapValues { (_, value) ->
                val o = value.jsonObject
                MemoAttachments.Pending(instant(o.getValue("since").jsonPrimitive.double), (o.getValue("launch") as JsonPrimitive).content)
            }

        private fun writeAtomically(target: File, data: ByteArray) {
            val temp = File(target.parentFile, ".${target.name}.tmp")
            temp.writeBytes(data)
            if (!temp.renameTo(target)) {
                target.delete()
                temp.renameTo(target)
            }
        }
    }
}
