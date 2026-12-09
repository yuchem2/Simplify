package dev.yoom.simplify.core

import dev.yoom.simplify.core.caldav.CalDAVClient
import dev.yoom.simplify.core.caldav.DAVResponse
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Port of CalDAVTests.swift (XML parts). Skipped, as they need the CalDAV client, provider and sync engine
 * (A2): `discoversHomeAndEventCalendars`, `wrongPasswordNeedsReauth`, `fullThenIncrementalSync`,
 * `rejectedTokenStartsOver`, `revokedPasswordMarksTheAccount`, `unsupportedSeriesIsExpandedByTheServer`,
 * `refusedExpansionShowsTheFirstOccurrence`.
 */
class CalDAVTest {
    private fun multistatus(inner: String) =
        """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav" xmlns:a="http://apple.com/ns/ical/">""" +
            inner + "</d:multistatus>"

    @Test fun multistatusParsing() {
        val body = multistatus(
            """
            <d:response><d:href>/x/</d:href><d:status>HTTP/1.1 507 Insufficient Storage</d:status></d:response>
            <d:response><d:href>/x/a.ics</d:href>
              <d:propstat><d:prop><d:getetag>"1"</d:getetag></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              <d:propstat><d:prop><d:displayname/></d:prop><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat>
            </d:response>
            <d:sync-token>http://example.com/sync/9</d:sync-token>
            """,
        )
        val (responses, token) = DAVResponse.multistatus(body.toByteArray())
        assertEquals(listOf("/x/", "/x/a.ics"), responses.map { it.href })
        assertEquals(507, responses[0].status)
        assertEquals(listOf("getetag"), responses[1].properties.map { it.name })
        assertEquals("http://example.com/sync/9", token)
        assertTrue(CalDAVClient.isSameResource("/x/", URI("https://h/x/")))
        assertEquals("/x/a b.ics", CalDAVClient.normalize("https://h/x/a%20b.ics"))
    }
}
