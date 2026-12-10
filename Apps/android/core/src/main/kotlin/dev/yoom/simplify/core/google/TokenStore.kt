package dev.yoom.simplify.core.google

/**
 * Hands out a valid access token for one Google account (Swift's `GoogleSession`). In the app it
 * is Play services' `AuthorizationClient`, which keeps and refreshes the tokens itself; a fake in
 * tests. [forceRefresh] after a 401 drops the cached token first. Throws
 * [CalendarSyncError.NeedsReauth] when the account has to be connected again. Blocking.
 */
fun interface GoogleSession {
    fun accessToken(forceRefresh: Boolean): String
}
