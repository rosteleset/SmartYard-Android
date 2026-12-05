package com.sesameware.data.repository.media

import com.sesameware.data.player.log.PlayerLogger
import com.sesameware.domain.model.response.CCTVMediaFailure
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

internal fun mediaHttpFailure(stage: String, code: Int) =
    CCTVMediaFailure(code in listOf(400, 401, 403, 404, 405, 422), stage, code)
