package dev.yoom.simplify.core.widget

import dev.yoom.simplify.core.calendar.DayKey
import dev.yoom.simplify.core.period.SimplifyCalendar
import java.net.URI
import java.time.Instant

/** `simplify://day/2026-11-02`: opens the app on that day. Widgets link to it. */
object DayLink {
    const val SCHEME = "simplify"

    fun url(day: Instant, calendar: SimplifyCalendar): String = "$SCHEME://day/${DayKey.key(day, calendar)}"

    /** The start of the linked day, or null for any other link. */
    fun day(url: String, calendar: SimplifyCalendar): Instant? {
        val uri = parse(url) ?: return null
        if (uri.scheme != SCHEME || uri.host != "day") return null
        return dayOf(uri, calendar)
    }

    internal fun parse(url: String): URI? = runCatching { URI(url) }.getOrNull()

    /** The path's day; `DayKey.date` would read 2026-02-31 as nothing or another day, so only a key that comes back unchanged counts. */
    internal fun dayOf(uri: URI, calendar: SimplifyCalendar): Instant? {
        val key = (uri.rawPath ?: return null).trim('/')
        val day = DayKey.date(key, calendar) ?: return null
        return day.takeIf { DayKey.key(it, calendar) == key }
    }
}
