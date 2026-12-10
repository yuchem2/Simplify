package dev.yoom.simplify.core.google

import dev.yoom.simplify.core.caldav.CalDAVCredentials

/**
 * Hands out a valid access token for one Google account (Swift's `GoogleSession`). In the app it
 * is Play services' `AuthorizationClient`, which keeps and refreshes the tokens itself; a fake in
 * tests. [forceRefresh] after a 401 drops the cached token first. Throws
 * [CalendarSyncError.NeedsReauth] when the account has to be connected again. Blocking.
 */
fun interface GoogleSession {
    fun accessToken(forceRefresh: Boolean): String
}

/**
 * Where each CalDAV account's app-specific password lives (Swift's `CalDAVCredentialStore`): Android Keystore
 * in the app, a map in tests. Blocking.
 */
interface CalDAVCredentialStore {
    /** Null when there is no saved password; throws when the store cannot be read just now (locked). */
    fun load(accountID: String): CalDAVCredentials?
    fun save(credentials: CalDAVCredentials, accountID: String)
    fun delete(accountID: String)
}
