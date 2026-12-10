package dev.yoom.simplify.data

import dev.yoom.simplify.core.google.HTTPTransport
import dev.yoom.simplify.core.google.HttpRequest
import dev.yoom.simplify.core.google.HttpResponse
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** [HTTPTransport] over OkHttp, which, unlike `HttpURLConnection`, sends CalDAV's `PROPFIND` and `REPORT`. */
class OkHttpTransport(
    // As Swift's 30-second request timeout.
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build(),
) : HTTPTransport {
    override fun send(request: HttpRequest): HttpResponse {
        val body = request.body?.toRequestBody()
            ?: if (request.method in BODY_REQUIRED) ByteArray(0).toRequestBody() else null
        val call = Request.Builder().url(request.url).headers(request.headers.toHeaders()).method(request.method, body).build()
        client.newCall(call).execute().use { response ->
            return HttpResponse(response.code, response.body.bytes(), response.headers.associate { (k, v) -> k.lowercase() to v })
        }
    }

    private companion object {
        val BODY_REQUIRED = setOf("POST", "PUT", "PATCH", "PROPPATCH", "REPORT")
    }
}
