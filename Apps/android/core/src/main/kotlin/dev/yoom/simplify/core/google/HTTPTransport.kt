package dev.yoom.simplify.core.google

import dev.yoom.simplify.core.calendar.SwiftEnumSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One HTTP request, as Swift's `URLRequest` carries it. */
class HttpRequest(val method: String, val url: String, val headers: Map<String, String> = emptyMap(), val body: ByteArray? = null)

/** [headers] keys are lowercase, as `HTTPURLResponse.value(forHTTPHeaderField:)` ignores case. */
class HttpResponse(val status: Int, val body: ByteArray, val headers: Map<String, String> = emptyMap()) {
    fun header(name: String): String? = headers[name.lowercase()]
}

/**
 * Sends one HTTP request: OkHttp in the app, a fake in tests. Blocking, so callers run it off the
 * main thread; throws [java.io.IOException] when there is no answer at all (Swift's `URLError`).
 */
fun interface HTTPTransport {
    fun send(request: HttpRequest): HttpResponse
}

/** Why syncing a calendar account stopped. JSON matches Swift's synthesized `Codable`. */
@Serializable(with = CalendarSyncError.Serializer::class)
sealed class CalendarSyncError : Exception() {
    /** The refresh token was revoked or expired; the person has to sign in again. */
    data object NeedsReauth : CalendarSyncError()
    /** The provider no longer accepts the saved sync token; fetch everything again. */
    data object SyncTokenExpired : CalendarSyncError()
    /** Signed in, but the calendar permission was left unchecked on Google's consent screen. */
    data object MissingCalendarPermission : CalendarSyncError()
    /** The Google Calendar API is not enabled for the app's Cloud project. */
    data object ApiDisabled : CalendarSyncError()
    /** Access to the device's reminders was turned off. */
    data object RemindersAccessDenied : CalendarSyncError()
    /** Access to the device's calendars was turned off. */
    data object CalendarAccessDenied : CalendarSyncError()
    data object Offline : CalendarSyncError()
    /** [reason] is the provider's machine-readable error reason, when it sent one. */
    data class Http(val status: Int, val reason: String? = null) : CalendarSyncError()
    data object InvalidResponse : CalendarSyncError()
    /** The event was changed or deleted elsewhere since it was read (HTTP 412, or gone). */
    data object Conflict : CalendarSyncError()
    /** The calendar does not take changes (a reminders list, a calendar shared read-only). */
    data object ReadOnly : CalendarSyncError()

    /** What to tell the person, in the app's voice. */
    override val message: String
        get() = when (this) {
            NeedsReauth -> "로그인이 만료됐어요. 다시 연결해 주세요."
            MissingCalendarPermission -> "캘린더 권한이 허용되지 않았어요. 다시 연결하면서 캘린더 항목에 체크해 주세요."
            ApiDisabled -> "Google Cloud 프로젝트에서 Google Calendar API가 꺼져 있어요."
            RemindersAccessDenied -> "미리알림 접근이 꺼져 있어요. 설정에서 Simplify의 미리알림 접근을 켜 주세요."
            CalendarAccessDenied -> "캘린더 접근이 꺼져 있어요. 설정에서 Simplify의 캘린더 접근을 켜 주세요."
            Offline -> "인터넷에 연결되어 있지 않아요."
            SyncTokenExpired -> "일정을 처음부터 다시 받는 중이에요."
            is Http -> "서버가 요청을 거절했어요 ($status${reason?.let { " · $it" } ?: ""})."
            InvalidResponse -> "서버 응답을 읽지 못했어요."
            Conflict -> "다른 곳에서 먼저 바뀐 일정이에요. 새로 받은 뒤 다시 고쳐 주세요."
            ReadOnly -> "읽기 전용 캘린더라 고칠 수 없어요."
        }

    /** Only connecting the account again fixes it; the account is marked and syncing it stops. */
    val needsReconnect: Boolean
        get() = this == NeedsReauth || this == MissingCalendarPermission || this == RemindersAccessDenied || this == CalendarAccessDenied

    object Serializer : SwiftEnumSerializer<CalendarSyncError>("CalendarSyncError") {
        private val plain = listOf(
            "needsReauth" to NeedsReauth, "syncTokenExpired" to SyncTokenExpired,
            "missingCalendarPermission" to MissingCalendarPermission, "apiDisabled" to ApiDisabled,
            "remindersAccessDenied" to RemindersAccessDenied, "calendarAccessDenied" to CalendarAccessDenied,
            "offline" to Offline, "invalidResponse" to InvalidResponse, "conflict" to Conflict, "readOnly" to ReadOnly,
        )

        override fun encode(value: CalendarSyncError) = when (value) {
            is Http -> "http" to buildMap { put("status", JsonPrimitive(value.status)); value.reason?.let { put("reason", JsonPrimitive(it)) } }
            else -> plain.first { it.second == value }.first to emptyMap()
        }

        override fun decode(case: String, body: JsonObject): CalendarSyncError = when (case) {
            "http" -> Http(body.getValue("status").jsonPrimitive.int, body["reason"]?.jsonPrimitive?.contentOrNull)
            else -> plain.firstOrNull { it.first == case }?.second ?: throw SerializationException("unknown case $case")
        }
    }
}
