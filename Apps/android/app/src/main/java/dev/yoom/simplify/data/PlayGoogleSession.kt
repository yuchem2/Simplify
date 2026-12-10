package dev.yoom.simplify.data

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import dev.yoom.simplify.core.google.CalendarSyncError
import dev.yoom.simplify.core.google.GoogleSession
import dev.yoom.simplify.core.sync.DriveSyncError
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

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
 * back or left unchecked) syncing stops for the person to connect again from the screen. Failures come out
 * as Swift's `GoogleOAuth` gives them: no network is [CalendarSyncError.Offline], so the pass tries later.
 * Blocking; never on the main thread.
 */
class PlayGoogleSession(context: Context, private val email: String, private val scope: String) : GoogleSession {
    private val client: AuthorizationClient = Identity.getAuthorizationClient(context.applicationContext)

    @Synchronized
    override fun accessToken(forceRefresh: Boolean): String {
        var result = authorize()
        // Play services hands back its cached token until told to drop it, whichever session asked first.
        if (forceRefresh) {
            result.accessToken?.let { await(client.clearToken(ClearTokenRequest.builder().setToken(it).build())) }
            result = authorize()
        }
        if (result.hasResolution()) throw CalendarSyncError.NeedsReauth
        if (!result.grantedScopes.contains(scope)) {
            throw if (scope == GoogleScopes.CALENDAR) CalendarSyncError.MissingCalendarPermission else DriveSyncError.MissingPermission
        }
        return result.accessToken ?: throw CalendarSyncError.NeedsReauth
    }

    private fun authorize(): AuthorizationResult = await(client.authorize(GoogleScopes.request(scope, Account(email, "com.google"))))

    private fun <T> await(task: Task<T>): T = try {
        Tasks.await(task, 30, TimeUnit.SECONDS)
    } catch (_: TimeoutException) {
        throw CalendarSyncError.Offline
    } catch (e: ExecutionException) {
        val cause = e.cause
        throw when {
            cause is IOException -> CalendarSyncError.Offline
            cause !is ApiException -> CalendarSyncError.InvalidResponse
            cause.statusCode == CommonStatusCodes.NETWORK_ERROR || cause.statusCode == CommonStatusCodes.TIMEOUT -> CalendarSyncError.Offline
            cause.statusCode == CommonStatusCodes.SIGN_IN_REQUIRED || cause.statusCode == CommonStatusCodes.RESOLUTION_REQUIRED -> CalendarSyncError.NeedsReauth
            else -> CalendarSyncError.Http(cause.statusCode)
        }
    }
}
