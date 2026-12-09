package dev.yoom.simplify.core.sync

import dev.yoom.simplify.core.store.AttachmentStore
import dev.yoom.simplify.core.store.MemoAttachments
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**
 * Keeps attached files in step between devices through the same [SyncStore] as the memos
 * (docs/SYNC_FORMAT.md §7): each device copies its files to `Attachments/<id>/<name>` and brings down
 * the ones its memos use and it lacks. One cleared away leaves `<id>.deleted`, so the others clear theirs.
 * The memos are the truth: an attachment a memo here uses is kept (and its marks taken back).
 */
object AttachmentSync {
    /** What one pass does. Pure. */
    data class Plan(
        /** Copied into the sync store. */
        val upload: Set<String> = emptySet(),
        /** Copied from the sync store. */
        val download: Set<String> = emptySet(),
        /** Removed here, and from the sync store. */
        val removeLocal: Set<String> = emptySet(),
        val removeRemote: Set<String> = emptySet(),
        /** `<id>.deleted` written here or there. */
        val markLocal: Set<String> = emptySet(),
        val markRemote: Set<String> = emptySet(),
        /** `<id>.deleted` taken back: the attachment is in use again. */
        val unmarkLocal: Set<String> = emptySet(),
        val unmarkRemote: Set<String> = emptySet(),
    )

    /** [referenced]: ids the memos here use. [local] / [remote]: ids whose file is here / in the store. The marks likewise. */
    fun plan(referenced: Set<String>, local: Set<String>, localMarks: Set<String>, remote: Set<String>, remoteMarks: Set<String>): Plan {
        val upload = mutableSetOf<String>()
        val download = mutableSetOf<String>()
        val unmarkLocal = mutableSetOf<String>()
        val unmarkRemote = mutableSetOf<String>()
        for (id in referenced) {
            if (id in localMarks) unmarkLocal += id
            if (id in remoteMarks) unmarkRemote += id
            if (id in local && id !in remote) upload += id
            if (id !in local && id in remote) download += id
        }
        val unused = (localMarks + remoteMarks) - referenced
        return Plan(
            upload, download,
            removeLocal = unused.filter { it in local }.toSet(),
            removeRemote = unused.filter { it in remote }.toSet(),
            markLocal = unused - localMarks,
            markRemote = unused - remoteMarks,
            unmarkLocal = unmarkLocal, unmarkRemote = unmarkRemote,
        )
    }

    /** How attachments stand after a pass. */
    data class Report(
        /** Used here, not here yet, and in the sync store: on its way. */
        val waiting: Set<String> = emptySet(),
        /** Brought down or cleared away by this pass, so their cards are drawn again. */
        val changed: Set<String> = emptySet(),
    )

    /**
     * One pass between [store] here and `Attachments/` in [remote]. [referenced] holds the memos'
     * attachments by id. [uploadsOnly] copies this device's files up and nothing else, for the pass
     * before the other devices' memos are read. A file that cannot be copied is left for the next pass.
     */
    suspend fun pass(store: AttachmentStore, remote: SyncStore, referenced: Map<String, MemoAttachments.Ref>,
                     uploadsOnly: Boolean = false): Report {
        val plan = plan(store, remote.attachments(), referenced, uploadsOnly)
        val waiting = mutableSetOf<String>()
        val changed = mutableSetOf<String>()
        for (id in plan.upload) {
            val ref = referenced[id] ?: continue
            attempt { remote.upload(ref, store.file(ref)) }
        }
        for (id in plan.download) {
            val ref = referenced[id] ?: continue
            when (attempt { remote.download(ref, store.file(ref)) }) {
                true -> changed += id
                false -> waiting += id
                null -> {}
            }
        }
        for (id in plan.removeLocal) {
            File(store.root, id).deleteRecursively()
            changed += id
        }
        for (id in plan.removeRemote) attempt { remote.removeAttachment(id) }
        plan.markLocal.forEach(store::mark)
        for (id in plan.markRemote) attempt { remote.mark(id) }
        plan.unmarkLocal.forEach(store::unmark)
        for (id in plan.unmarkRemote) attempt { remote.unmark(id) }
        return Report(waiting, changed)
    }

    /** The plan for this device's files and what [there] holds; with [uploadsOnly], only its uploads. */
    fun plan(store: AttachmentStore, there: AttachmentStore.Listing, referenced: Map<String, MemoAttachments.Ref>, uploadsOnly: Boolean): Plan {
        val here = AttachmentStore.list(store.root)
        val plan = plan(referenced.keys, here.downloaded, here.marks, there.ids, there.marks)
        return if (uploadsOnly) Plan(upload = plan.upload) else plan
    }

    /** Swift's `try?`: a failure is left for the next pass, but cancelling still cancels. */
    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
