package com.plughub.core.net

import com.plughub.core.driver.PlugException
import com.plughub.core.util.LogDir
import com.plughub.core.util.ProtocolLog
import com.plughub.core.util.Redactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials as OkCredentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

val LenientJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    explicitNulls = false
    coerceInputValues = true
}

/** Shared OkHttp client tuned for LAN devices: short timeouts, no connection reuse surprises. */
object LanHttp {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(3000, TimeUnit.MILLISECONDS)
            .writeTimeout(3000, TimeUnit.MILLISECONDS)
            .callTimeout(6000, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .build()
    }

    /** A client for quick probing during discovery. */
    val probeClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(800, TimeUnit.MILLISECONDS)
            .readTimeout(1500, TimeUnit.MILLISECONDS)
            .callTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
    }

    fun withBasicAuth(user: String?, password: String?): OkHttpClient =
        if (user.isNullOrEmpty() && password.isNullOrEmpty()) client
        else client.newBuilder().addInterceptor { chain ->
            chain.proceed(
                chain.request().newBuilder()
                    .header("Authorization", OkCredentials.basic(user ?: "", password ?: ""))
                    .build(),
            )
        }.build()

    fun withDigestAuth(user: String, password: String): OkHttpClient =
        client.newBuilder().authenticator(DigestAuthenticator(user, password)).build()
}

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            cont.resume(response)
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}

/** Result of an HTTP exchange with the body already read. */
data class HttpResult(val code: Int, val body: String, val headers: Map<String, String>) {
    val ok get() = code in 200..299
}

/**
 * Executes [request] off the main thread, logs it (redacted), reads the body and
 * closes the response. Maps 401/403 to [PlugException.AuthFailed].
 */
suspend fun OkHttpClient.exec(
    request: Request,
    log: ProtocolLog,
    deviceId: String?,
    secrets: Collection<String> = emptyList(),
    throwOnAuth: Boolean = true,
): HttpResult = withContext(Dispatchers.IO) {
    val reqBody = request.body?.let { b ->
        val buf = okio.Buffer(); b.writeTo(buf); buf.readUtf8()
    }
    log.log(deviceId, LogDir.OUT, Redactor.redact("${request.method} ${request.url}" + (reqBody?.let { " $it" } ?: ""), secrets))
    val result = newCall(request).await().use { resp ->
        HttpResult(resp.code, resp.body.string(), resp.headers.toMap())
    }
    log.log(deviceId, LogDir.IN, Redactor.redact("HTTP ${result.code} ${result.body.take(2000)}", secrets))
    if (throwOnAuth && (result.code == 401 || result.code == 403)) {
        throw PlugException.AuthFailed("HTTP ${result.code}")
    }
    result
}

fun String.parseJsonOrNull(): JsonElement? = runCatching { LenientJson.parseToJsonElement(this) }.getOrNull()
