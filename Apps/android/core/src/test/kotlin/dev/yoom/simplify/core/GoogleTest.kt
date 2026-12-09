package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.SwiftJson
import dev.yoom.simplify.core.google.GoogleCalendarEntry
import dev.yoom.simplify.core.google.GoogleEvent
import dev.yoom.simplify.core.google.snapshot
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.recurrence.Recurrence
import kotlinx.serialization.builtins.ListSerializer
import java.time.Duration
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of GoogleTests.swift (mapping parts). Skipped, as they need OAuth, the token store or HTTP (A2):
 * `redirectUsesTheReversedClientID`, `pkceChallengeIsTheVerifierHash`, `identityComesFromTheIDToken`,
 * `revokedRefreshTokenAsksToSignInAgain`, `signInWithoutCalendarPermissionIsRefused`,
 * `driveSignInAsksForTheAppFolderOnTopOfTheCalendar`, `driveTokensNeedOnlyTheAppFolder`,
 * `expiredAccessTokenIsRefreshed`, `eventPagesAndSyncToken`, `goneSyncTokenIsReported`,
 * `forbiddenReasonsAreTold`, `tokenIsRefreshedOnlyOnce`.
 */
class GoogleTest {
    private val cal = SimplifyCalendar(1, ZoneId.of("Asia/Seoul"))

    private fun decode(json: String) = SwiftJson.decodeFromString(GoogleEvent.serializer(), json)

    @Test fun timedSeriesWithExceptions() {
        val event = decode(
            """
            {"id":"standup","summary":"주간 스탠드업","start":{"dateTime":"2026-10-05T09:30:00+09:00","timeZone":"Asia/Seoul"},
             "end":{"dateTime":"2026-10-05T10:00:00+09:00","timeZone":"Asia/Seoul"},
             "recurrence":["EXDATE;TZID=Asia/Seoul:20261012T093000","RRULE:FREQ=WEEKLY;BYDAY=MO"]}
            """,
        ).snapshot("g:me:primary", cal, null)
        assertEquals("g:me:primary:standup", event.id)
        assertEquals(Recurrence.Frequency.WEEKLY, event.recurrence?.frequency)
        assertEquals(listOf(cal.instant(2026, 10, 12, 9, 30)), event.exceptionDates)
        assertEquals(Duration.ofSeconds(1800), Duration.between(event.start, event.end))
    }

    @Test fun allDayAndChangedOccurrence() {
        val allDay = decode("""{"id":"w","summary":"제주 워크숍","start":{"date":"2026-10-29"},"end":{"date":"2026-10-31"}}""")
            .snapshot("s", cal, "Asia/Seoul")
        assertTrue(allDay.isAllDay)
        assertEquals("2026-10-29", allDay.startDay)
        assertEquals("2026-10-31", allDay.endDay)

        val moved = decode(
            """
            {"id":"standup_20261019T003000Z","status":"confirmed","recurringEventId":"standup",
             "originalStartTime":{"dateTime":"2026-10-19T09:30:00+09:00"},
             "start":{"dateTime":"2026-10-20T10:00:00+09:00"},"end":{"dateTime":"2026-10-20T10:30:00+09:00"}}
            """,
        ).snapshot("s", cal, "Asia/Seoul")
        assertEquals("standup", moved.recurringEventID)
        assertEquals(cal.instant(2026, 10, 19, 9, 30), moved.originalStart)
        assertEquals("(제목 없음)", moved.title)
    }

    @Test fun unsupportedRuleIsMarked() {
        val event = decode(
            """
            {"id":"x","summary":"x","start":{"dateTime":"2026-10-01T09:00:00Z"},"end":{"dateTime":"2026-10-01T10:00:00Z"},
             "recurrence":["RRULE:FREQ=YEARLY;BYWEEKNO=20"]}
            """,
        ).snapshot("s", cal, null)
        assertTrue(event.recurrenceUnsupported)
        assertNull(event.recurrence)
    }

    @Test fun cancelledEventsAreMarked() {
        assertTrue(decode("""{"id":"gone","status":"cancelled"}""").snapshot("s", cal, null).isCancelled)
    }

    @Test fun calendarEntryFlags() {
        val entries = SwiftJson.decodeFromString(
            ListSerializer(GoogleCalendarEntry.serializer()),
            """
            [{"id":"ko.south_korea#holiday@group.v.calendar.google.com","summary":"대한민국의 휴일","accessRole":"reader"},
             {"id":"me@example.com","summary":"me@example.com","summaryOverride":"업무","accessRole":"owner"}]
            """,
        )
        assertTrue(entries[0].isHoliday && entries[0].isReadOnly)
        assertFalse(entries[1].isHoliday || entries[1].isReadOnly)
        assertEquals("업무", entries[1].displayName)
    }
}
