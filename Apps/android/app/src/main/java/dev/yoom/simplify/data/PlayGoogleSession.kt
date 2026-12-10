package dev.yoom.simplify.data

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.google.GoogleSession

/** The Google scopes Simplify asks for, as `GoogleAuth.Purpose` on Apple's side. */
object GoogleScopes {
    const val CALENDAR = "https://www.googleapis.com/auth/calendar"
    const val DRIVE = dev.yoom.simplify.core.sync.DriveSyncStore.SCOPE

    fun request(scope: String, account: Account? = null): AuthorizationRequest =
        AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope("openid"), Scope("email"), Scope(scope)))
            .apply { account?.let(::setAccount) }
            .build()
}

/**
 * [GoogleSession] through Play services: `authorize` hands back a fresh token for a scope the person
 * already allowed, without showing anything. When it would need to ask again (the permission was taken
 * back or left unchecked) syncing stops with [CalendarSyncError.NeedsReauth] and the person connects
 * again from the screen. Blocking; never on the main thread.
 */
class PlayGoogleSession(context: Context, private val email: String, private val scope: String) : GoogleSession {
    private val client: AuthorizationClient = Identity.getAuthorizationClient(context.applicationContext)
    private var last: String? = null

    @Synchronized
    override fun accessToken(forceRefresh: Boolean): String {
        if (forceRefresh) last?.let { Tasks.await(client.clearToken(ClearTokenRequest.builder().setToken(it).build())) }
        val result: AuthorizationResult = Tasks.await(client.authorize(GoogleScopes.request(scope, Account(email, "com.google"))))
        if (result.hasResolution() || !result.grantedScopes.contains(scope)) throw CalendarSyncError.NeedsReauth
        return result.accessToken?.also { last = it } ?: throw CalendarSyncError.NeedsReauth
    }
}
