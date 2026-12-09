package dev.yoom.simplify.core.caldav

import java.io.ByteArrayOutputStream
import java.net.URI

/** The parts of CalDAV (RFC 4791, sync from RFC 6578) the app reads and writes. Only the pure helpers so far; the requests come with A2. */
object CalDAVClient {
    /** The collection's own entry in a sync report, written as a path or a full URL. */
    fun isSameResource(href: String, url: URI): Boolean = normalize(href).trim('/') == url.path.orEmpty().trim('/')

    /**
     * One spelling per resource (`/1/calendars/home/A%20B.ics` and a full URL both become
     * `/1/calendars/home/A B.ics`), so hrefs from different reports match.
     */
    fun normalize(href: String): String = runCatching { URI(href).path }.getOrNull() ?: percentDecoded(href) ?: href

    /** `%20` → space, read as UTF-8; null for a broken escape. Unlike `URLDecoder`, `+` stays. */
    private fun percentDecoded(text: String): String? {
        val bytes = ByteArrayOutputStream()
        var i = 0
        while (i < text.length) {
            if (text[i] == '%') {
                val byte = text.substring(i + 1, minOf(i + 3, text.length)).takeIf { it.length == 2 }?.toIntOrNull(16) ?: return null
                bytes.write(byte)
                i += 3
            } else {
                val next = text.indexOf('%', i).let { if (it < 0) text.length else it }
                bytes.write(text.substring(i, next).toByteArray())
                i = next
            }
        }
        return bytes.toString(Charsets.UTF_8)
    }
}
