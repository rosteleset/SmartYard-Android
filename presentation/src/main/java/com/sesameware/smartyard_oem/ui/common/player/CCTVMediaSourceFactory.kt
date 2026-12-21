package com.sesameware.smartyard_oem.ui.common.player

import android.net.Uri
import androidx.core.net.toUri
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.source.MediaSource
import com.google.android.exoplayer2.source.hls.HlsMediaSource
import com.google.android.exoplayer2.upstream.*
import com.sesameware.data.player.log.PlayerLogger
import java.io.IOException
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

// A separate context per source/transport attempt; loader-thread writes are synchronized.
// Match the actual exception chain, never the last failed URL or HTTP status from another load.
class HlsLoadErrorContext {
    private val dataTypes = WeakHashMap<Throwable, Int>()

    @Synchronized
    internal fun record(info: LoadErrorHandlingPolicy.LoadErrorInfo) {
        var error: Throwable? = info.exception
        while (error != null) {
            dataTypes[error] = info.mediaLoadData.dataType
            error = error.cause
        }
    }

    @Synchronized
    internal fun isUnsupportedManifest(exception: Throwable): Boolean {
        var error: Throwable? = exception
        while (error != null) {
            if (error is HttpDataSource.InvalidResponseCodeException &&
                dataTypes[error] == C.DATA_TYPE_MANIFEST &&
                error.responseCode in UNSUPPORTED_MANIFEST_HTTP_CODES
            ) return true
            error = error.cause
        }
        return false
    }

    @Synchronized
    internal fun isBadManifestRequest(exception: Throwable): Boolean {
        var error: Throwable? = exception
        while (error != null) {
            if (error is HttpDataSource.InvalidResponseCodeException &&
                dataTypes[error] == C.DATA_TYPE_MANIFEST &&
                error.responseCode == 400
            ) return true
            error = error.cause
        }
        return false
    }
}

private val UNSUPPORTED_MANIFEST_HTTP_CODES = setOf(404, 405, 410, 501)

class FallbackMediaSourceFactory(
    private val baseHttpFactory: HttpDataSource.Factory = DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(5000)
        .setReadTimeoutMs(12000)
        .setAllowCrossProtocolRedirects(true)
) {
    fun createSource(
        primaryUrl: String,
        fallbackUrl: String,
        oneUseInitialUrl: Boolean = false,
        isLowLatency: Boolean = false,
        loadErrorContext: HlsLoadErrorContext = HlsLoadErrorContext()
    ): MediaSource {
        val primary = primaryUrl.takeIf { it.isNotBlank() && it != fallbackUrl }?.toUri()
        val fallback = fallbackUrl.toUri()
        val initial = primary ?: fallback
        // Shared by every playlist/segment DataSource, but scoped to this playback attempt.
        val initialAttempted = AtomicBoolean(false)
        val sessionUri = AtomicReference<Uri?>(null)
        val sessionOpens = AtomicInteger(0)
        val factory = DataSource.Factory {
            val upstream = baseHttpFactory.createDataSource()
            when {
                oneUseInitialUrl -> object : HttpDataSource by upstream {
                    override fun open(dataSpec: DataSpec): Long {
                        val knownSession = sessionUri.get()
                        val isInitial = dataSpec.uri == initial
                        val isSession = isInitial || dataSpec.uri == knownSession
                        if (isInitial && knownSession == null && !initialAttempted.compareAndSet(false, true)) {
                            PlayerLogger.w("[HLS-SESSION] Entry replay blocked; fresh media source required")
                            throw IOException("Fresh media source required")
                        }
                        // The entry may allocate a session through a redirect. Never reopen that
                        // entry after success; direct media playlists remain normally reloadable.
                        val request = if (isInitial && knownSession != null) {
                            dataSpec.buildUpon().setUri(knownSession).build()
                        } else dataSpec
                        val openNumber = if (isSession) sessionOpens.incrementAndGet() else 0
                        try {
                            val length = upstream.open(request)
                            if (isSession) {
                                // Capture before close(): DefaultHttpDataSource then loses its URI.
                                val actual = upstream.uri ?: request.uri
                                sessionUri.compareAndSet(knownSession, actual)
                                PlayerLogger.d(
                                    "[HLS-SESSION] Open=$openNumber, reuse=${knownSession != null}, " +
                                            "redirect=${actual != request.uri}, HTTP=${upstream.responseCode}"
                                )
                            }
                            return length
                        } catch (e: IOException) {
                            val code = (e as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                            PlayerLogger.w(
                                "[HLS-SESSION] Open failed; session=$isSession, open=$openNumber, " +
                                        "HTTP=$code, type=${e.javaClass.simpleName}"
                            )
                            throw e
                        }
                    }

                    // Delegate the actual URI, not the entry, for relative HLS child resolution.
                    override fun getUri(): Uri? = upstream.uri
                }
                primary != null -> FallbackHttpDataSource(upstream, primary, fallback)
                else -> upstream
            }
        }
        val policy = object : DefaultLoadErrorHandlingPolicy() {
            override fun getFallbackSelectionFor(
                fallbackOptions: LoadErrorHandlingPolicy.FallbackOptions,
                loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo
            ): LoadErrorHandlingPolicy.FallbackSelection? {
                loadErrorContext.record(loadErrorInfo)
                if (isLowLatency && (loadErrorContext.isUnsupportedManifest(loadErrorInfo.exception) ||
                    loadErrorContext.isBadManifestRequest(loadErrorInfo.exception))
                ) {
                    return null
                }
                return super.getFallbackSelectionFor(fallbackOptions, loadErrorInfo)
            }

            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                loadErrorContext.record(loadErrorInfo)
                if (isLowLatency && (loadErrorContext.isUnsupportedManifest(loadErrorInfo.exception) ||
                    loadErrorContext.isBadManifestRequest(loadErrorInfo.exception))
                ) {
                    return C.TIME_UNSET
                }
                if (oneUseInitialUrl && loadErrorInfo.loadEventInfo.dataSpec.uri == initial &&
                    sessionUri.get() == null) return C.TIME_UNSET
                return super.getRetryDelayMsFor(loadErrorInfo)
            }
        }
        return HlsMediaSource.Factory(factory).setLoadErrorHandlingPolicy(policy)
            .setAllowChunklessPreparation(true).createMediaSource(MediaItem.fromUri(initial))
    }
}
