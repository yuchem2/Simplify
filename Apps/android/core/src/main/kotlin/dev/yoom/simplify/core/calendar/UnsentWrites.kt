package dev.yoom.simplify.core.calendar

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// The words of the sync status and of the list of changes that have not reached their calendar yet
// (Apps/Shared/UnsentWrites.swift without its views).

val PendingWrite.isFailed: Boolean get() = status is PendingWrite.Status.Failed

object UnsentWrites {
    /** How long a saved change may wait unseen: one that goes out at once never shows. */
    val GRACE: Duration = Duration.ofSeconds(3)

    /**
     * Whether unsent changes are worth a word in the header (Swift's `showsUnsentWrites`): while offline, once
     * refused, or after they have waited [GRACE]. Every Android account needs the network.
     */
    fun isShown(writes: List<PendingWrite>, isOffline: Boolean, now: Instant = Instant.now()): Boolean =
        writes.any { isOffline || it.isFailed || Duration.between(it.createdAt, now) >= GRACE }

    /** The toast for changes refused since the queue was last read: `'운동' 일정을 캘린더에 보내지 못했어요.`; null for none. */
    fun failureMessage(fresh: List<PendingWrite>): String? {
        val first = fresh.firstOrNull() ?: return null
        if (fresh.size > 1) return "일정 ${fresh.size}건을 캘린더에 보내지 못했어요."
        val title = first.draft?.title ?: first.event?.title ?: ""
        return "${if (title.isEmpty()) "제목 없는" else "'$title'"} 일정을 캘린더에 보내지 못했어요."
    }

    /** `보내지 못한 일정 1건` when any was refused, otherwise `보내기 대기 2건`. */
    fun label(writes: List<PendingWrite>): String {
        val failed = writes.count { it.isFailed }
        return if (failed > 0) "보내지 못한 일정 ${failed}건" else "보내기 대기 ${writes.size}건"
    }

    /** The event's title as a row shows it. */
    fun title(write: PendingWrite): String = (write.draft?.title ?: write.event?.title ?: "").ifEmpty { "(제목 없음)" }

    /** `고침 · 운동 · 연결되면 보내요`, or why the calendar refused it. */
    fun detail(write: PendingWrite, calendarName: String?, isOffline: Boolean): String {
        val action = when (write.kind) {
            is PendingWrite.Kind.Create -> "새 일정"
            is PendingWrite.Kind.Update -> "고침"
            is PendingWrite.Kind.Delete -> "지움"
        }
        val state = when (val status = write.status) {
            is PendingWrite.Status.Failed -> "보내지 못했어요: ${status.error.message}"
            PendingWrite.Status.Waiting -> if (isOffline) "연결되면 보내요" else "곧 보내요"
            is PendingWrite.Status.Sent -> "보냈어요"
        }
        return listOfNotNull(action, calendarName, state).joinToString(" · ")
    }

    /** `방금 맞춤` within a minute, otherwise `오후 3:42에 맞춤`. */
    fun syncedText(date: Instant?, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
        if (date == null) return "아직 맞추지 않음"
        if (Duration.between(date, now) < Duration.ofMinutes(1)) return "방금 맞춤"
        return DateTimeFormatter.ofPattern("a h:mm", Locale.KOREAN).format(date.atZone(zone)) + "에 맞춤"
    }
}
