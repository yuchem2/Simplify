package dev.yoom.simplify.core.caldav

import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.google.HTTPTransport
import dev.yoom.simplify.core.google.HttpRequest
import dev.yoom.simplify.core.google.HttpResponse
import dev.yoom.simplify.core.period.DateInterval
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.Base64

/** An Apple ID and app-specific password, plus where discovery found the account's calendars. JSON matches Swift's. */
@Serializable
data class CalDAVCredentials(
    val username: String,
    val password: String,
    /** The calendar home (`https://p12-caldav.icloud.com/123456/calendars/`), once discovered. */
    val home: String? = null,
)

/** One calendar collection under the home. */
data class DAVCalendar(
    val url: URI,
    val name: String,
    val color: String?,
    val order: Int?,
    val isReadOnly: Boolean,
    val timeZone: String?,
)

/** The parts of CalDAV (RFC 4791, sync from RFC 6578) the app reads and writes. Blocking: callers run it off the main thread. */
class CalDAVClient(private val http: HTTPTransport, private val credentials: CalDAVCredentials) {

    data class Discovery(val principal: String, val home: URI)

    /** Finds the signed-in principal and its calendar home. A wrong password fails here with `NeedsReauth`. */
    fun discover(server: URI = ICLOUD): Discovery {
        val root = send("PROPFIND", server, "0", """<d:propfind xmlns:d="DAV:"><d:prop><d:current-user-principal/></d:prop></d:propfind>""")
        val href = DAVResponse.multistatus(root).first.firstOrNull()
            ?.property(DAVNode.DAV, "current-user-principal")?.child(DAVNode.DAV, "href")?.trimmedText
        val principal = href?.let { resolve(server, it) } ?: throw CalendarSyncError.InvalidResponse

        val homeBody = send(
            "PROPFIND", principal, "0",
            """<d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav"><d:prop><c:calendar-home-set/></d:prop></d:propfind>""",
        )
        val homeHref = DAVResponse.multistatus(homeBody).first.firstOrNull()
            ?.property(DAVNode.CALDAV, "calendar-home-set")?.child(DAVNode.DAV, "href")?.trimmedText
        val home = homeHref?.let { resolve(principal, it) } ?: throw CalendarSyncError.InvalidResponse
        return Discovery(principal.path, home)
    }

    /** The event calendars under [home]. Reminders lists (VTODO-only collections), the scheduling inbox and outbox are left out. */
    fun calendars(home: URI): List<DAVCalendar> {
        val data = send(
            "PROPFIND", home, "1",
            """
            <d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav" xmlns:a="http://apple.com/ns/ical/">
            <d:prop><d:resourcetype/><d:displayname/><a:calendar-color/><a:calendar-order/>
            <c:supported-calendar-component-set/><d:current-user-privilege-set/><c:calendar-timezone/></d:prop>
            </d:propfind>
            """.trimIndent(),
        )
        return DAVResponse.multistatus(data).first.mapNotNull { response ->
            if (response.property(DAVNode.DAV, "resourcetype")?.child(DAVNode.CALDAV, "calendar") == null) return@mapNotNull null
            val url = resolve(home, response.href) ?: return@mapNotNull null
            response.property(DAVNode.CALDAV, "supported-calendar-component-set")?.let { components ->
                val names = components.children(DAVNode.CALDAV, "comp").mapNotNull { it.attributes["name"]?.uppercase() }
                if ("VEVENT" !in names) return@mapNotNull null
            }
            val privileges = response.property(DAVNode.DAV, "current-user-privilege-set")
                ?.children(DAVNode.DAV, "privilege")?.flatMap { privilege -> privilege.children.map { it.name } }
            val name = response.property(DAVNode.DAV, "displayname")?.trimmedText.orEmpty()
            DAVCalendar(
                url,
                name.ifEmpty { url.path.orEmpty().trimEnd('/').substringAfterLast('/') },
                response.property(DAVNode.APPLE, "calendar-color")?.trimmedText,
                response.property(DAVNode.APPLE, "calendar-order")?.trimmedText?.toIntOrNull(),
                privileges?.let { it.intersect(setOf("write", "write-content", "all")).isEmpty() } ?: false,
                response.property(DAVNode.CALDAV, "calendar-timezone")?.let { zoneID(it.text) },
            )
        }
    }

    data class Delta(val changed: List<String>, val deleted: List<String>, val token: String?)

    /**
     * The members that changed or went away since [token] (all members when null), and the next token. A token
     * the server no longer accepts throws `SyncTokenExpired`.
     */
    fun syncCollection(collection: URI, token: String?): Delta {
        val changed = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        var next = token
        // A server may cut a long answer short (507 on the collection itself); ask again from there.
        repeat(50) {
            val data = send(
                "REPORT", collection, null,
                """<d:sync-collection xmlns:d="DAV:"><d:sync-token>${(next ?: "").xmlEscaped}</d:sync-token>""" +
                    """<d:sync-level>1</d:sync-level><d:prop><d:getetag/></d:prop></d:sync-collection>""",
            )
            val (responses, answered) = DAVResponse.multistatus(data)
            var truncated = false
            for (response in responses) {
                if (isSameResource(response.href, collection)) {
                    truncated = response.status == 507
                } else if (response.status == 404) {
                    deleted += response.href
                } else if (!response.href.endsWith("/")) {
                    changed += response.href
                }
            }
            next = answered
            if (!truncated) return Delta(changed, deleted, next)
        }
        return Delta(changed, deleted, next)
    }

    /**
     * The iCalendar text of each resource, by href as the server wrote it. With [expand], the server writes each
     * occurrence in that window out as its own VEVENT.
     */
    fun multiget(collection: URI, hrefs: List<String>, expand: DateInterval? = null): List<Pair<String, String>> {
        val results = mutableListOf<Pair<String, String>>()
        val data = expand?.let {
            """<c:calendar-data><c:expand start="${ICalendarWriter.utcStamp(it.start)}" end="${ICalendarWriter.utcStamp(it.end)}"/></c:calendar-data>"""
        } ?: "<c:calendar-data/>"
        for (batch in hrefs.chunked(100)) {
            val body = send(
                "REPORT", collection, "1",
                """<c:calendar-multiget xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">""" +
                    "<d:prop><d:getetag/>$data</d:prop>" +
                    batch.joinToString("") { "<d:href>${it.xmlEscaped}</d:href>" } + "</c:calendar-multiget>",
            )
            for (response in DAVResponse.multistatus(body).first) {
                val ics = response.property(DAVNode.CALDAV, "calendar-data")?.text
                if (!ics.isNullOrEmpty()) results += response.href to ics
            }
        }
        return results
    }

    data class Resource(val ics: String, val etag: String?)

    /** One resource's iCalendar text and ETag. A resource gone since it was read is a conflict. */
    fun resource(url: URI): Resource {
        val response = request("GET", url)
        return when (response.status) {
            200 -> Resource(response.body.toString(Charsets.UTF_8), response.header("ETag"))
            404, 410 -> throw CalendarSyncError.Conflict
            else -> throw writeFailure(response.status)
        }
    }

    /**
     * Writes a resource: a new one ([isNew]), or over the version with [etag]. Either way a resource made or
     * changed by someone else in between is a conflict. A server that gave no ETag gets the write without a precondition.
     */
    fun put(url: URI, ics: String, etag: String?, isNew: Boolean = false) {
        val headers = mutableMapOf("Content-Type" to "text/calendar; charset=utf-8")
        if (isNew) headers["If-None-Match"] = "*" else if (etag != null) headers["If-Match"] = etag
        val response = request("PUT", url, headers, ics.toByteArray())
        if (response.status !in setOf(200, 201, 204)) throw writeFailure(response.status)
    }

    /** Deletes a resource; one already gone counts as deleted. */
    fun delete(url: URI, etag: String?) {
        val response = request("DELETE", url, etag?.let { mapOf("If-Match" to it) } ?: emptyMap())
        if (response.status !in setOf(200, 204, 404, 410)) throw writeFailure(response.status)
    }

    // Requests

    private fun send(method: String, url: URI, depth: String?, body: String): ByteArray {
        val headers = mutableMapOf("Content-Type" to "application/xml; charset=utf-8")
        if (depth != null) headers["Depth"] = depth
        val response = request(method, url, headers, ("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" + body).toByteArray())
        return when {
            response.status == 207 || response.status == 200 -> response.body
            response.status in setOf(400, 403, 409) && response.body.toString(Charsets.UTF_8).contains("valid-sync-token") ->
                throw CalendarSyncError.SyncTokenExpired
            else -> throw CalendarSyncError.Http(response.status)
        }
    }

    /** Sends one request, waiting out busy servers; any other answer comes back for the caller. */
    private fun request(method: String, url: URI, headers: Map<String, String> = emptyMap(), body: ByteArray? = null): HttpResponse {
        val login = Base64.getEncoder().encodeToString("${credentials.username}:${credentials.password}".toByteArray())
        val request = HttpRequest(method, url.toString(), headers + ("Authorization" to "Basic $login"), body)
        for (attempt in 0 until 4) {
            val response = try {
                http.send(request)
            } catch (_: IOException) {
                throw CalendarSyncError.Offline
            }
            when {
                response.status == 401 -> throw CalendarSyncError.NeedsReauth
                // Busy or a hiccup: wait 1, 2, 4 seconds, then give up.
                response.status == 429 || response.status in 500..599 -> {
                    if (attempt >= 3) throw CalendarSyncError.Http(response.status)
                    Thread.sleep(1000L shl attempt) // callers wrap this in runInterruptible, so leaving stops the wait
                }
                else -> return response
            }
        }
        throw CalendarSyncError.Http(503)
    }

    companion object {
        val ICLOUD: URI = URI("https://caldav.icloud.com/")

        /** `/123/calendars/work/A B.ics` on the collection's server. */
        fun url(ofResource: String, collection: URI): URI? =
            runCatching { URI(collection.scheme, collection.authority, ofResource, null, null) }.getOrNull()

        /** [collection] with [name] as its last path segment, as `URL.appending(path:)`. */
        fun appending(collection: URI, name: String): URI =
            URI(collection.scheme, collection.authority, collection.path.orEmpty().trimEnd('/') + "/" + name, null, null)

        /** `URL(string:relativeTo:)`, absolute; null for an href that is no URL. */
        private fun resolve(base: URI, href: String): URI? = runCatching { base.resolve(href) }.getOrNull()

        private fun writeFailure(status: Int): CalendarSyncError = when (status) {
            412 -> CalendarSyncError.Conflict
            403 -> CalendarSyncError.ReadOnly
            else -> CalendarSyncError.Http(status)
        }

        /** The collection's own entry in a sync report, written as a path or a full URL. */
        fun isSameResource(href: String, url: URI): Boolean = normalize(href).trim('/') == url.path.orEmpty().trim('/')

        /**
         * One spelling per resource (`/1/calendars/home/A%20B.ics` and a full URL both become
         * `/1/calendars/home/A B.ics`), so hrefs from different reports match.
         */
        fun normalize(href: String): String = runCatching { URI(href).path }.getOrNull() ?: percentDecoded(href) ?: href

        /** The TZID of a `calendar-timezone` VTIMEZONE. */
        fun zoneID(vTimeZone: String): String? = ICalendar.parse(vTimeZone)
            .flatMap { if (it.name == "VCALENDAR") it.children else listOf(it) }
            .firstOrNull { it.name == "VTIMEZONE" }?.first("TZID")?.let { ICalendar.timeZoneID(it.value) }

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
}
