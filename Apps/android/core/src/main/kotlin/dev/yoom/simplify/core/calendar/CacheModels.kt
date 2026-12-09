package dev.yoom.simplify.core.calendar

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Plain stand-ins for the Swift cache's account and calendar rows (SwiftData there), with the fields
// the shared logic reads. The Android cache (A2) decides how they are stored.

@Serializable
enum class CalendarProviderKind {
    @SerialName("google") GOOGLE,
    @SerialName("icloud") ICLOUD,
    /** The device's own reminders (EventKit on Apple); one account per device. */
    @SerialName("reminders") REMINDERS,
}

/** [id] is `google:<sub>`, `icloud:<principal path>` or `reminders:local`, stable across email changes. */
data class CalendarAccount(val id: String, val provider: CalendarProviderKind, val email: String)

/** One calendar of an account ("업무", "대한민국의 휴일"). */
data class CalendarSource(val accountID: String, val remoteID: String, val name: String, val order: Int = 0) {
    /** `<account id>|<provider calendar id>`. */
    val id: String get() = "$accountID|$remoteID"
}
