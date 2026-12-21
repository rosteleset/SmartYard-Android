package com.sesameware.data.repository.media

import com.sesameware.data.player.log.PlayerLogger
import com.sesameware.domain.model.response.CCTVMediaFailure
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** No app interceptors, credentials logging, cache, allocation replay, or redirects. */
internal val mediaHttpClient = OkHttpClient.Builder()
    .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
    .connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
    .callTimeout(20, TimeUnit.SECONDS).build()

internal suspend fun <T> OkHttpClient.readMedia(request: Request, read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    // Throwable messages (including nested ones) may contain credentials/URLs.
                    // Keep the original for diagnosis, but log only exception types here.
                    PlayerLogger.w(
                        "[MEDIA-HTTP] stage=transport, type=${e.javaClass.simpleName}, " +
                                "causeType=${e.cause?.javaClass?.simpleName}"
                    )
                    continuation.resumeWithException(CCTVMediaFailure(false, "transport").apply { initCause(e) })
                }
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    PlayerLogger.d("[MEDIA-HTTP] HTTP=${response.code}")
                    val result = response.use(read)
                    if (continuation.isActive) continuation.resume(result)
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(e as? CCTVMediaFailure ?: CCTVMediaFailure(false, "body"))
                }
            }
        })
    }

/** Follow only preview GET redirects; allocation requests and HLS probes stay non-redirecting. */
internal suspend fun OkHttpClient.readPreviewMedia(
    request: Request,
    identity: String,
    read: (Response) -> ByteArray
): ByteArray {
    require(request.method == "GET")
    var current = request
    val visited = mutableSetOf(current.url)
    var hops = 0
    while (true) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val result = readMedia(current) { response ->
            if (response.code !in listOf(301, 302, 303, 307, 308)) {
                PreviewReadResult.Content(read(response))
            } else {
                val next = response.header("Location")?.let { response.request.url.resolve(it) }
                val rejection = when {
                    next == null -> "missing_or_invalid_location"
                    next.scheme != "http" && next.scheme != "https" -> "unsupported_scheme"
                    next.username.isNotEmpty() || next.password.isNotEmpty() -> "userinfo"
                    response.request.url.isHttps && !next.isHttps -> "https_downgrade"
                    hops >= 5 -> "hop_limit"
                    next in visited -> "loop"
                    else -> null
                }
                if (rejection != null) {
                    PlayerLogger.w("[CCTV-PREVIEW] redirect rejected $identity http=${response.code} hop=$hops reason=$rejection")
                    throw mediaHttpFailure("image", response.code)
                }
                val destination = requireNotNull(next)
                PlayerLogger.d(
                    "[CCTV-PREVIEW] redirect $identity http=${response.code} hop=${hops + 1} " +
                        "sameHost=${response.request.url.host == destination.host} https=${destination.isHttps}"
                )
                PreviewReadResult.Redirect(destination)
            }
        }
        when (result) {
            is PreviewReadResult.Content -> return result.bytes
            is PreviewReadResult.Redirect -> {
                hops++
                visited.add(result.url)
                // Use only the URL supplied by Location. Never copy credentials, headers or query
                // parameters from the previous request to another media host.
                current = Request.Builder().url(result.url).get().build()
            }
        }
    }
}

private sealed class PreviewReadResult {
    data class Content(val bytes: ByteArray) : PreviewReadResult()
    data class Redirect(val url: HttpUrl) : PreviewReadResult()
}

internal fun mediaHttpFailure(stage: String, code: Int) =
    CCTVMediaFailure(code in listOf(400, 401, 403, 404, 405, 422), stage, code)
