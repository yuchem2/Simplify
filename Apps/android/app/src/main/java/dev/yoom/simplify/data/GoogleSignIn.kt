package dev.yoom.simplify.data

import android.accounts.Account
import android.app.Activity
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import dev.yoom.simplify.core.google.HTTPTransport
import dev.yoom.simplify.core.google.HttpRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.TimeUnit

/**
 * Google sign-in through Play services for a screen (Swift's `webAuthenticationSession` step): [authorize] asks
 * for a scope, showing Google's consent only when the person has not allowed it yet. Made by
 * [rememberGoogleAuthorizer], which owns the activity-result launcher the consent needs.
 */
class GoogleAuthorizer(private val context: Context) {
    internal var launch: (IntentSenderRequest) -> Unit = {}
    private var waiting: CompletableDeferred<AuthorizationResult?>? = null

    /** The result once allowed, or null when the person closed Google's screen. Throws what Play services threw. */
    suspend fun authorize(scope: String, email: String?): AuthorizationResult? {
        val client = Identity.getAuthorizationClient(context)
        val request = GoogleScopes.request(scope, email?.let { Account(it, "com.google") })
        val result = withContext(Dispatchers.IO) { Tasks.await(client.authorize(request), 60, TimeUnit.SECONDS) }
        val intent = result.pendingIntent
        if (!result.hasResolution() || intent == null) return result
        val answer = CompletableDeferred<AuthorizationResult?>()
        waiting?.complete(null)
        waiting = answer
        launch(IntentSenderRequest.Builder(intent.intentSender).build())
        return answer.await()
    }

    internal fun finished(resultCode: Int, data: android.content.Intent?) {
        val result = if (resultCode == Activity.RESULT_OK) {
            runCatching { Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data) }.getOrNull()
        } else null
        waiting?.complete(result)
        waiting = null
    }

    /** The screen went away mid sign-in: the one waiting hears it was closed. */
    internal fun abandon() {
        waiting?.complete(null)
        waiting = null
    }

    companion object {
        /** The signed-in account's `sub` and email, from the OpenID userinfo endpoint; null when it cannot be read. Blocking. */
        fun userInfo(http: HTTPTransport, token: String): Pair<String, String>? = runCatching {
            val response = http.send(HttpRequest("GET", "https://openidconnect.googleapis.com/v1/userinfo", mapOf("Authorization" to "Bearer $token")))
            if (response.status != 200) return null
            val o = Json.parseToJsonElement(response.body.toString(Charsets.UTF_8)).jsonObject
            o.getValue("sub").jsonPrimitive.content to o.getValue("email").jsonPrimitive.content
        }.getOrNull()

        /**
         * Takes the app's access to [email]'s Google account away (Swift's `GoogleOAuth.revoke`), for 연결 끊기 of
         * a calendar account Drive does not use. Best effort; blocking.
         */
        fun revoke(context: Context, email: String) {
            runCatching {
                val request = RevokeAccessRequest.builder().setAccount(Account(email, "com.google"))
                    .setScopes(listOf(Scope(GoogleScopes.CALENDAR))).build()
                Tasks.await(Identity.getAuthorizationClient(context).revokeAccess(request), 30, TimeUnit.SECONDS)
            }
        }
    }
}

@Composable
fun rememberGoogleAuthorizer(): GoogleAuthorizer {
    val context = LocalContext.current
    val authorizer = remember { GoogleAuthorizer(context.applicationContext) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        authorizer.finished(it.resultCode, it.data)
    }
    authorizer.launch = { launcher.launch(it) }
    DisposableEffect(authorizer) { onDispose { authorizer.abandon() } }
    return authorizer
}
