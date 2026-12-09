package dev.yoom.simplify.core.mobile

import dev.yoom.simplify.core.calendar.DayKey
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.parseUuid
import dev.yoom.simplify.core.store.swiftString
import dev.yoom.simplify.core.widget.DayLink
import java.net.URLDecoder
import java.time.Instant
import java.util.UUID

/**
 * The phone apps' links (docs/MOBILE_SCREENS.md): a tab and a day, plus the period scope and the memo
 * for 메모 and 할 일. `simplify://memo/2026-12-07?scope=week&note=<UUID>`. The Mac's
 * `simplify://day/2026-12-07` ([DayLink]) opens the calendar tab. A missing or unknown scope reads as
 * `day`, an unreadable note as none.
 */
object AppLink {
    enum class Tab(val raw: String) { CALENDAR("calendar"), MEMO("memo"), TODO("todo") }

    data class Target(
        val tab: Tab,
        /** The start of the linked day. */
        val day: Instant,
        val scope: PeriodScope = PeriodScope.DAY,
        val note: UUID? = null,
    )

    fun url(tab: Tab, day: Instant, scope: PeriodScope = PeriodScope.DAY, note: UUID? = null, calendar: SimplifyCalendar): String {
        val query = listOfNotNull(
            if (scope != PeriodScope.DAY) "scope=${scope.raw}" else null,
            note?.let { "note=${it.swiftString}" },
        )
        val base = "${DayLink.SCHEME}://${tab.raw}/${DayKey.key(day, calendar)}"
        return if (query.isEmpty()) base else base + "?" + query.joinToString("&")
    }

    fun target(url: String, calendar: SimplifyCalendar): Target? {
        val uri = DayLink.parse(url) ?: return null
        if (uri.scheme != DayLink.SCHEME) return null
        val tab = if (uri.host == "day") Tab.CALENDAR else Tab.entries.firstOrNull { it.raw == uri.host } ?: return null
        val day = DayLink.dayOf(uri, calendar) ?: return null
        val query = uri.rawQuery?.split("&").orEmpty().map { item ->
            val (name, value) = item.split("=", limit = 2).let { it[0] to it.getOrNull(1) }
            decode(name) to value?.let(::decode)
        }
        fun item(name: String) = query.firstOrNull { it.first == name }?.second
        val scope = item("scope")?.let(PeriodScope::of) ?: PeriodScope.DAY
        val note = item("note")?.let(::parseUuid)
        return Target(tab, day, scope, note)
    }

    // Swift's queryItems keep `+`; URLDecoder would make it a space.
    private fun decode(text: String): String = runCatching { URLDecoder.decode(text.replace("+", "%2B"), Charsets.UTF_8) }.getOrDefault(text)
}

/** The phone's picked day, which 달력, 메모 and 할 일 share: ‹ › move it by the period on screen. */
object DayFollow {
    /** One ‹ or ›: a day, a week, or a month keeping the day number (clamped to the shorter month, 31 Jan → 28 Feb). */
    fun step(day: Instant, scope: PeriodScope, by: Int, calendar: SimplifyCalendar): Instant {
        val start = calendar.date(day)
        val moved = when (scope) {
            PeriodScope.DAY -> start.plusDays(by.toLong())
            PeriodScope.WEEK -> start.plusDays(7L * by)
            PeriodScope.MONTH -> start.plusMonths(by.toLong())
        }
        return calendar.startOfDay(moved)
    }

    /** The header between ‹ and ›: `12월 7일` `월`, `12월 1주차` `12.6 – 12.12`, `12월` `2026`. */
    fun title(day: Instant, scope: PeriodScope, calendar: SimplifyCalendar): Pair<String, String> = when (scope) {
        PeriodScope.DAY -> calendar.date(day).let {
            "${it.monthValue}월 ${it.dayOfMonth}일" to SimplifyCalendar.weekdayName(SimplifyCalendar.weekday(it))
        }
        PeriodScope.WEEK -> {
            val period = Period(day, PeriodScope.WEEK, calendar)
            "${period.firstDay.monthValue}월 ${period.weekOfMonth}주차" to period.rangeText
        }
        PeriodScope.MONTH -> calendar.date(day).let { "${it.monthValue}월" to "${it.year}" }
    }
}
