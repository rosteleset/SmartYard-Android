package com.sesameware.data.repository

import com.squareup.moshi.Moshi
import com.sesameware.data.repository.media.readPreviewMedia
import com.sesameware.data.DataModule
import com.sesameware.data.executeSuspend
import com.sesameware.data.player.log.PlayerLogger
import com.sesameware.domain.interfaces.HlsManifestAvailability
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import com.sesameware.data.remote.TeledomApi
import com.sesameware.domain.interfaces.CCTVRepository
import com.sesameware.domain.model.request.CCTVAllRequest
import com.sesameware.domain.model.request.CCTVRecDownloadRequest
import com.sesameware.domain.model.request.CCTVRecPrepareRequest
import com.sesameware.domain.model.request.CCTVYoutubeRequest
import com.sesameware.domain.model.request.CCTVRangesRequest
import com.sesameware.domain.model.request.CCTVParkingRequest
import com.sesameware.domain.model.response.ApiResult
import com.sesameware.domain.model.response.CCTVData
import com.sesameware.domain.model.response.CCTVDataNode
import com.sesameware.domain.model.response.CCTVGetResponse
import com.sesameware.domain.model.response.CCTVTreeResponse
import com.sesameware.domain.model.response.CCTVRecDownloadResponse
import com.sesameware.domain.model.response.CCTVRecPrepareResponse
import com.sesameware.domain.model.response.RangeObject
import com.sesameware.domain.model.response.CCTVYoutubeResponse
import com.sesameware.domain.model.response.CCTVRangesResponse
import com.sesameware.domain.model.response.CCTVParkingResponse
import com.sesameware.domain.model.response.CCTVReadySources
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/**
 * @author Nail Shakurov
 * Created on 01/04/2020.
 */
class CCTVRepositoryImpl(
    private val teledomApi: TeledomApi,
    override val moshi: Moshi
) : CCTVRepository, BaseRepository(moshi) {
    override suspend fun checkHlsManifest(url: String): HlsManifestAvailability = withContext(Dispatchers.IO) {
        fun retryAfterMillis(value: String?): Long? {
            val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (text.all { it in '0'..'9' }) {
                val seconds = text.toLongOrNull() ?: return null
                return if (seconds <= Long.MAX_VALUE / 1000L) seconds * 1000L else null
            }
            // java.text works on all supported Android versions, without java.time desugaring.
            val patterns = listOf(
                "EEE, dd MMM yyyy HH:mm:ss 'GMT'",
                "EEEE, dd-MMM-yy HH:mm:ss 'GMT'",
                "EEE MMM d HH:mm:ss yyyy"
            )
            for (pattern in patterns) {
                val parser = java.text.SimpleDateFormat(pattern, java.util.Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("GMT")
                    isLenient = false
                }
                val position = java.text.ParsePosition(0)
                val timestamp = try {
                    parser.parse(text, position)?.time
                } catch (_: Exception) {
                    null
                } ?: continue
                if (position.index != text.length) continue
                val now = System.currentTimeMillis()
                return when {
                    timestamp <= now -> 0L
                    now < 0L && timestamp > Long.MAX_VALUE + now -> Long.MAX_VALUE
                    else -> timestamp - now
                }
            }
            return null
        }

        currentCoroutineContext().ensureActive()
        // Validate before constructing Request: relative URLs must not escape the probe.
        val httpUrl = url.toHttpUrlOrNull()
        if (httpUrl == null) {
            currentCoroutineContext().ensureActive()
            PlayerLogger.w("[CHK-HLS] result=UNAVAILABLE type=INVALID_URL")
            return@withContext HlsManifestAvailability.UNAVAILABLE
        }

        val call = com.sesameware.data.repository.media.mediaHttpClient.newCall(Request.Builder().url(httpUrl).get().build())
        // executeSuspend cancels while awaiting headers; also cancel blocking body reads on stop/detach.
        val cancellationJob = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.executeSuspend().use { response ->
                val retryAfter = if (response.code == 429 || response.code == 503) {
                    retryAfterMillis(response.header("Retry-After"))
                } else null
                val result = when {
                    retryAfter != null -> HlsManifestAvailability.RETRY_AFTER(retryAfter)
                    response.code in intArrayOf(500, 502, 503, 504) -> HlsManifestAvailability.EXPONENTIAL_BACKOFF
                    response.code == 408 || response.code == 429 || response.code in 520..527 ->
                        HlsManifestAvailability.RETRYABLE
                    !response.isSuccessful -> HlsManifestAvailability.UNAVAILABLE
                    else -> {
                        // Only inspect a bounded prefix, never fetch segments or prepare another player.
                        val header = response.peekBody(64).string().removePrefix("\uFEFF")
                            .lineSequence().firstOrNull()?.trim()
                        if (header == "#EXTM3U") HlsManifestAvailability.AVAILABLE
                        else HlsManifestAvailability.UNAVAILABLE
                    }
                }
                currentCoroutineContext().ensureActive()
                PlayerLogger.d("[CHK-HLS] result=${result.javaClass.simpleName} status=${response.code}")
                result
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val result = when {
                e.isSslException() -> HlsManifestAvailability.SSL_ERROR
                e.isUnknownHostException() || e is IOException -> HlsManifestAvailability.RETRYABLE
                else -> HlsManifestAvailability.UNAVAILABLE
            }
            currentCoroutineContext().ensureActive()
            PlayerLogger.w("[CHK-HLS] result=${result.javaClass.simpleName} type=${e.javaClass.simpleName}")
            result
        } finally {
            cancellationJob.cancel()
        }
    }

    // Ensure a fresh list fetch gets a fresh key even if two responses arrive in one millisecond.
    private var lastPreviewTimestamp = 0L

    @Synchronized
    private fun nextPreviewTimestamp(): Long {
        lastPreviewTimestamp = maxOf(System.currentTimeMillis(), lastPreviewTimestamp + 1)
        return lastPreviewTimestamp
    }

    private fun CCTVData.withPreviewTimestamp(timestamp: Long): CCTVData = copy(
        url = url.trim(), token = token.trim(), previewCacheTimestamp = timestamp
    )

    private fun CCTVDataNode.withPreviewTimestamp(timestamp: Long): CCTVDataNode = copy(
        cameras = cameras?.map { it.withPreviewTimestamp(timestamp) },
        childGroups = childGroups?.map { it.withPreviewTimestamp(timestamp) }
    )

    private fun <T, R> ApiResult<T>.mapData(transform: (T) -> R): ApiResult<R> =
        ApiResult(code, name, message, transform(data))

    override suspend fun getCCTVAll(houseId: Int): CCTVGetResponse? {
        return safeApiCall {
            teledomApi.getCCTVAll(
                DataModule.BASE_URL + "cctv/all",
                CCTVAllRequest(houseId)).getResponseBody()?.let { response ->
                    val timestamp = nextPreviewTimestamp()
                    response.mapData { cameras -> cameras.map { it.withPreviewTimestamp(timestamp) } }
                }
        }
    }

    override suspend fun getCCTVAllTree(houseId: Int): CCTVTreeResponse? {
        return safeApiCall {
            teledomApi.getCCTVAllTree(
                DataModule.BASE_URL + "cctv/allTree",
                CCTVAllRequest(houseId)).getResponseBody()?.let { response ->
                    val timestamp = nextPreviewTimestamp()
                    response.mapData { it.withPreviewTimestamp(timestamp) }
                }
        }
    }

    override suspend fun recDownload(fragmentID: Int): CCTVRecDownloadResponse? {
        return safeApiCall {
            teledomApi.recDownload(
                DataModule.BASE_URL + "cctv/recDownload",
                CCTVRecDownloadRequest(fragmentID)).getResponseBody()
        }
    }

    override suspend fun recPrepare(
        cameraID: Int,
        from: String,
        to: String
    ): CCTVRecPrepareResponse? {
        return safeApiCall {
            teledomApi.recPrepare(
                DataModule.BASE_URL + "cctv/recPrepare",
                CCTVRecPrepareRequest(cameraID, from, to)).getResponseBody()
        }
    }

    override suspend fun loadPeriods(url: String): List<RangeObject>? {
        return safeApiCall {
            teledomApi.loadPeriods(url).getResponseBody()
        }
    }

    override suspend fun getCCTVOverview(): CCTVGetResponse? {
        return safeApiCall {
            teledomApi.getCCTVOverview(DataModule.BASE_URL + "cctv/overview").getResponseBody()?.let { response ->
                val timestamp = nextPreviewTimestamp()
                response.mapData { cameras ->
                    cameras.map { it.copy(url = it.url.trim(), token = it.token.trim(), previewCacheTimestamp = timestamp) }
                }
            }
        }
    }

    override suspend fun getCCTVYoutube(id: Int?): CCTVYoutubeResponse? {
        return safeApiCall {
            teledomApi.getCCTVYoutube(
                DataModule.BASE_URL + "cctv/youtube",
                CCTVYoutubeRequest(id)).getResponseBody()
        }
    }

    override suspend fun ranges(cameraID: Int): CCTVRangesResponse? {
        return safeApiCall {
            teledomApi.ranges(
                DataModule.BASE_URL + "cctv/ranges",
                CCTVRangesRequest(cameraID)).getResponseBody()
        }
    }

    private val mediaResolvers = com.sesameware.data.repository.media.MediaResolverRouter()

    override fun playbackPolicy(camera: CCTVData) = mediaResolvers.resolver(camera).policy

    override suspend fun getLiveSources(camera: CCTVData): CCTVReadySources =
        mediaResolvers.resolver(camera).playback(camera)

    override suspend fun getLiveStreamUrl(camera: CCTVData): String = getLiveSources(camera).hlsUrl

    override suspend fun getLivePreviewUrl(camera: CCTVData): String =
        mediaResolvers.resolver(camera).preview(camera)

    override suspend fun getArchiveStreamUrl(camera: CCTVData, timestampMs: Long, durationSec: Long, timeZone: String): String =
        mediaResolvers.resolver(camera).playback(camera, timestampMs, durationSec, timeZone).hlsUrl

    override suspend fun getArchivePreviewUrl(camera: CCTVData, timestampMs: Long, timeZone: String): String =
        mediaResolvers.resolver(camera).preview(camera, timestampMs, timeZone)

    override suspend fun loadPreview(camera: CCTVData, timestampMs: Long?, timeZone: String): ByteArray {
        val started = System.nanoTime()
        // Keep this identical to CCTVPreview.cacheKey; never log its credential-bearing input.
        val key = java.security.MessageDigest.getInstance("SHA-256").digest(
            "${camera.serverType}|${camera.id}|${camera.url.trim()}|${camera.token.trim()}|${camera.previewCacheTimestamp}|$timestampMs|$timeZone".toByteArray()
        ).joinToString("") { "%02x".format(it) }.take(12)
        val identity = "camera=${camera.id} server=${camera.serverType} timestampMs=$timestampMs " +
            "timeZone=${java.util.TimeZone.getTimeZone(timeZone).id} key=$key"
        fun elapsedMs() = (System.nanoTime() - started) / 1_000_000
        var stage = "resolve"
        try {
            PlayerLogger.d("[CCTV-PREVIEW] start stage=$stage $identity elapsedMs=${elapsedMs()}")
            val url = mediaResolvers.resolver(camera).preview(camera, timestampMs, timeZone)
            PlayerLogger.d("[CCTV-PREVIEW] resolved stage=$stage $identity elapsedMs=${elapsedMs()}")
            stage = "download"
            PlayerLogger.d("[CCTV-PREVIEW] start stage=$stage $identity elapsedMs=${elapsedMs()}")
            return com.sesameware.data.repository.media.mediaHttpClient.readPreviewMedia(Request.Builder().url(url).build(), identity) { response ->
                // Allowlist MIME values: even an HTTP header can contain untrusted/secret text.
                val contentType = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(java.util.Locale.ROOT)
                val safeContentType = when (contentType) {
                    null -> "MISSING"
                    "image/jpeg", "image/png", "image/webp", "image/gif", "image/avif", "image/bmp",
                    "image/heic", "image/heif", "image/svg+xml", "video/mp4", "application/json",
                    "application/octet-stream", "text/html", "text/plain", "text/xml", "application/xml" -> contentType
                    else -> "OTHER"
                }
                PlayerLogger.d(
                    "[CCTV-PREVIEW] headers stage=download $identity elapsedMs=${elapsedMs()} " +
                        "http=${response.code} contentType=$safeContentType declaredBytes=${response.header("Content-Length")?.toLongOrNull()}"
                )
                try {
                    if (!response.isSuccessful) throw com.sesameware.data.repository.media.mediaHttpFailure("image", response.code)
                    val bytes = response.body?.bytes() ?: throw com.sesameware.domain.model.response.CCTVMediaFailure(false, "image body")
                    PlayerLogger.d("[CCTV-PREVIEW] received stage=download $identity elapsedMs=${elapsedMs()} bytes=${bytes.size}")
                    bytes
                } catch (e: Exception) {
                    // readMedia normalizes body errors and may discard their cause: diagnose before that.
                    PlayerLogger.w("[CCTV-PREVIEW] response-failed stage=download $identity elapsedMs=${elapsedMs()} ${e.previewFailureSummary()}")
                    throw e
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            PlayerLogger.d("[CCTV-PREVIEW] cancelled stage=$stage $identity elapsedMs=${elapsedMs()}")
            throw e
        } catch (e: Exception) {
            PlayerLogger.w("[CCTV-PREVIEW] failed stage=$stage $identity elapsedMs=${elapsedMs()} ${e.previewFailureSummary()}")
            throw e
        }
    }

    override suspend fun getCCTVParking(cameraID: Int): CCTVParkingResponse? {
        return safeApiCall {
            teledomApi.getCCTVParking(
                DataModule.BASE_URL + "cctv/parking",
                CCTVParkingRequest(cameraID)).getResponseBody()
        }
    }

    override suspend fun getParkingFrame(url: String): ByteArray? {
        return safeApiCall {
            teledomApi.getParkingFrame(url).getResponseBody()?.use { it.bytes() }
        }
    }
}

/** Bounded, cycle-safe diagnostics. Never inspect messages, URLs, raw bodies or Throwable.toString(). */
private fun Throwable.previewFailureSummary(): String {
    val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
    val chain = mutableListOf<String>()
    var current: Throwable? = this
    while (current != null && chain.size < 8 && seen.add(current)) {
        val error = current
        val category = when (error) {
            is kotlinx.coroutines.CancellationException -> "CANCELLED"
            is java.net.SocketTimeoutException -> "TIMEOUT"
            is UnknownHostException -> "DNS"
            is SSLException -> "TLS"
            is java.net.ConnectException -> "CONNECT"
            is IOException -> "IO"
            is IllegalArgumentException -> "ARGUMENT"
            else -> "OTHER"
        }
        val media = if (error is com.sesameware.domain.model.response.CCTVMediaFailure) {
            val safeStage = when (error.stage) {
                "parameters", "allocation", "JSON", "session URL", "transport", "body", "image", "image body" -> error.stage
                else -> "OTHER"
            }
            ":mediaCategory=$safeStage:permanent=${error.permanent}:http=${error.status}"
        } else ""
        chain += "${error.javaClass.simpleName}:$category$media"
        current = error.cause
    }
    return "causeChain=${chain.joinToString("->")}${if (current != null) "->TRUNCATED" else ""}"
}

private fun Throwable.isUnknownHostException(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current is UnknownHostException) return true
        val simpleName = current.javaClass.simpleName
        if (simpleName == "UnknownHostException" || current.javaClass.name.endsWith(".UnknownHostException")) return true
        val msg = current.message
        if (msg != null && (msg.contains("UnknownHostException", ignoreCase = true) || msg.contains("Unable to resolve host", ignoreCase = true))) {
            return true
        }
        current = current.cause
    }
    return false
}

private fun Throwable.isSslException(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current is SSLException) return true
        val simpleName = current.javaClass.simpleName
        if (simpleName.contains("SSL", ignoreCase = true) || simpleName.contains("Cert", ignoreCase = true)) return true
        val msg = current.message
        if (msg != null && (msg.contains("SSL", ignoreCase = true) || msg.contains("Certificate", ignoreCase = true))) {
            return true
        }
        current = current.cause
    }
    return false
}
