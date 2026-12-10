package dev.yoom.simplify.core

import dev.yoom.simplify.core.google.GoogleCalendarAPI
import dev.yoom.simplify.core.google.GoogleProvider
import dev.yoom.simplify.core.google.GoogleSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue

class RetryCancelTest {
    /** Leaving the screen cancels the pass; a server that keeps answering 503 must not hold it for 1 + 2 + 4 seconds. */
    @Test fun cancellingStopsTheRetryWait() = runBlocking {
        val http = fakeHTTP { 503 to "" }
        val provider = GoogleProvider(GoogleCalendarAPI(http, GoogleSession { "token" }))
        val job = launch(Dispatchers.IO) { provider.calendars() }
        delay(300)
        val started = System.nanoTime()
        job.cancelAndJoin()
        assertTrue((System.nanoTime() - started) / 1_000_000 < 500, "cancel waited out the retry")
        assertTrue(http.requests.size < 4)
    }
}
