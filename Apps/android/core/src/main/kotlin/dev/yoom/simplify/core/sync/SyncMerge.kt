package dev.yoom.simplify.core.sync

import dev.yoom.simplify.core.calendar.DISTANT_PAST
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.Letters
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.TextRange
import dev.yoom.simplify.core.store.swiftString
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

/**
 * Joins this device's records with another device's (docs/SYNC_FORMAT.md §6). Pure: no store, no files.
 *
 * Every record keeps the version changed last, and a tombstone as new or newer removes it; on equal
 * times the device whose id sorts later wins, so both devices reach the same result. Memo texts go by
 * their history instead: a text that grew out of the other replaces it whatever the clocks say; texts
 * written apart are both kept, the earlier under a dividing line.
 */
object SyncMerge {
    /** The line between a memo and the other device's text added under it. */
    const val DIVIDER = "─── 다른 기기에서 쓴 글 ───"
    /** How many earlier versions a memo remembers. */
    const val HISTORY_LIMIT = 64

    /**
     * [remote] (from [remoteDevice]) joined into [local]. [taken] holds, by memo key, the digest of that
     * device's text as last taken in here: unchanged since, it brings nothing new however far behind it is.
     */
    fun merge(
        local: SyncSnapshot, localDevice: String, remote: SyncSnapshot, remoteDevice: String,
        taken: Map<String, String> = emptyMap(), now: Instant = Instant.now(),
    ): SyncSnapshot {
        val remoteWinsTies = codePointCompare(remoteDevice, localDevice) > 0
        val remoteIsNewer = { theirs: Instant, mine: Instant -> theirs > mine || (theirs == mine && remoteWinsTies) }

        // Tombstones: every one from both sides, the latest per record.
        val deletions = mutableMapOf<String, SyncDeletion>()
        for (deletion in local.deletions + remote.deletions) {
            if ((deletions[deletion.id]?.deletedAt ?: DISTANT_PAST) < deletion.deletedAt) deletions[deletion.id] = deletion
        }
        fun isBuried(kind: SyncKind, key: String, changedAt: Instant): Boolean {
            val deletion = deletions["${kind.raw}|$key"] ?: return false
            return deletion.deletedAt >= changedAt
        }
        // A format 1 tombstone names the period; it buries only the period's memo without a name.
        fun isBuried(note: SyncNote): Boolean = isBuried(SyncKind.NOTE, note.key, note.updatedAt) ||
            (note.title.isEmpty() && isBuried(SyncKind.NOTE, note.periodSlot, note.updatedAt))

        // Each side meets the tombstones first, so a text deleted since is not joined to a new one.
        fun byKey(notes: List<SyncNote>): Map<String, SyncNote> = notes.filter { !isBuried(it) }
            .groupBy { it.key }.mapValues { (_, copies) -> copies.reduce(::newest) }
        val localNotes = byKey(local.notes)
        val remoteNotes = byKey(remote.notes)
        val notes = mutableListOf<SyncNote>()
        for (key in localNotes.keys + remoteNotes.keys) {
            val mine = localNotes[key]
            val theirs = remoteNotes[key]
            if (mine == null || theirs == null) {
                notes += mine ?: theirs!!
                continue
            }
            // `taken` from before format 2 names the memo by its period.
            val lastTaken = taken[key] ?: taken[theirs.periodSlot]
            var note = if (lastTaken == digest(theirs.body)) {
                mine.copy(history = remembered(theirs.history + mine.history))
            } else {
                mergeNote(mine, theirs, remoteIsNewer, now)
            }
            // The name and place go by time on their own; a side with no place keeps the other's.
            val (named, other) = if (remoteIsNewer(theirs.updatedAt, mine.updatedAt)) theirs to mine else mine to theirs
            note = note.copy(
                title = named.title,
                order = named.order ?: other.order,
                updatedAt = maxOf(note.updatedAt, named.updatedAt),
                createdAt = minOf(mine.createdAt, theirs.createdAt),
            )
            notes += note
        }

        // ToDos and links: the later version of each, whole.
        val todos = lastWriterWins(local.todos, remote.todos, SyncTodo::id, SyncTodo::updatedAt, remoteIsNewer)
            .filter { !isBuried(SyncKind.TODO, it.id.swiftString, it.updatedAt) }
        // A link made elsewhere to a ToDo deleted here goes with the ToDo.
        val kept = todos.map { it.id }.toSet()
        val links = lastWriterWins(local.links, remote.links, SyncLink::id, SyncLink::updatedAt, remoteIsNewer)
            .filter { !isBuried(SyncKind.LINK, it.id.swiftString, it.updatedAt) }
            .filter { it.todoID in kept || deletions["${SyncKind.TODO.raw}|${it.todoID.swiftString}"] == null }

        // Settings: each one on its own.
        val settings = local.settings.toMutableMap()
        for ((key, theirs) in remote.settings) {
            val mine = settings[key]
            if (mine == null || (mine != theirs && remoteIsNewer(theirs.changedAt, mine.changedAt))) settings[key] = theirs
        }

        return SyncSnapshot(notes, todos, links, deletions.values.toList(), settings).sorted
    }

    /** A short fingerprint of a memo's stored text: SHA-256's first 16 bytes in lower-case hex. */
    fun digest(body: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(body).take(16).joinToString("") { "%02x".format(it) }

    /** One memo both devices have. */
    internal fun mergeNote(mine: SyncNote, theirs: SyncNote, remoteIsNewer: (Instant, Instant) -> Boolean, now: Instant): SyncNote {
        val mineDigest = digest(mine.body)
        val theirsDigest = digest(theirs.body)
        val history = remembered(mine.history + theirs.history + listOf(mineDigest, theirsDigest))
        val note = when {
            mineDigest == theirsDigest -> mine.copy(updatedAt = maxOf(mine.updatedAt, theirs.updatedAt))
            // Each passed through the other's text (one was put back the way it was): the later.
            theirsDigest in mine.history && mineDigest in theirs.history ->
                if (remoteIsNewer(theirs.updatedAt, mine.updatedAt)) theirs else mine
            // Theirs is a text this one grew out of: a device that has not caught up yet.
            theirsDigest in mine.history -> mine
            mineDigest in theirs.history -> theirs
            else -> {
                // Written apart: the later text stays, the earlier goes under the line.
                val (winner, loser) = if (remoteIsNewer(theirs.updatedAt, mine.updatedAt)) theirs to mine else mine to theirs
                val body = joined(winner.body, loser.body)
                if (body != null && !body.contentEquals(winner.body)) {
                    winner.copy(body = body, updatedAt = SyncStamp.after(maxOf(mine.updatedAt, theirs.updatedAt), now))
                } else {
                    winner
                }
            }
        }
        return note.copy(history = history)
    }

    /** [digests] without repeats, keeping the last [HISTORY_LIMIT] in list order (a repeat keeps its last place). */
    fun remembered(digests: List<String>): List<String> {
        val seen = mutableSetOf<String>()
        return digests.asReversed().filter { seen.add(it) }.take(HISTORY_LIMIT).asReversed()
    }

    /**
     * [winner]'s text with [loser]'s added after the dividing line, formatting and chips kept. Nothing is
     * added when each part of [loser] between dividing lines is already a whole part of [winner]; null
     * when either text cannot be read.
     */
    fun joined(winner: ByteArray, loser: ByteArray): ByteArray? {
        val top = MemoText.decodeIfReadable(winner) ?: return null
        val bottom = MemoText.decodeIfReadable(loser) ?: return null
        fun parts(text: AttributedText): Set<String> =
            text.string.split(DIVIDER).map(::trimmed).filter { it.isNotEmpty() }
                .map { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFC) }.toSet()
        if (parts(top).containsAll(parts(bottom))) return winner
        val text = top.copy()
        while (text.length > 0) {
            val last = Letters.previous(text.string, text.length)
            if (!Letters.isNewline(text.string.substring(last))) break
            text.remove(TextRange(last, text.length))
        }
        text.append(AttributedText("\n\n$DIVIDER\n"))
        text.append(bottom)
        return MemoText.encode(text)
    }

    /** Swift's `trimmingCharacters(in: .whitespacesAndNewlines)`, by code point. */
    private fun trimmed(s: String): String {
        var start = 0
        var end = s.length
        while (start < end && Letters.isWhitespace(s.codePointAt(start))) start += Character.charCount(s.codePointAt(start))
        while (end > start && Letters.isWhitespace(s.codePointBefore(end))) end -= Character.charCount(s.codePointBefore(end))
        return s.substring(start, end)
    }

    private fun newest(a: SyncNote, b: SyncNote): SyncNote = if (a.updatedAt >= b.updatedAt) a else b

    private fun <T> lastWriterWins(
        mine: List<T>, theirs: List<T>, id: (T) -> UUID, changedAt: (T) -> Instant, remoteIsNewer: (Instant, Instant) -> Boolean,
    ): List<T> {
        val result = mutableMapOf<UUID, T>()
        for (record in mine) {
            val existing = result[id(record)]
            result[id(record)] = if (existing == null || changedAt(existing) >= changedAt(record)) existing ?: record else record
        }
        for (record in theirs) {
            val existing = result[id(record)]
            if (existing != null && !remoteIsNewer(changedAt(record), changedAt(existing))) continue
            result[id(record)] = record
        }
        return result.values.toList()
    }
}
