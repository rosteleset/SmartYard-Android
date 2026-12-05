package com.sesameware.smartyard_oem.ui.common.player

import android.net.Uri
import com.google.android.exoplayer2.upstream.DataSpec
import com.google.android.exoplayer2.upstream.HttpDataSource
import java.io.IOException

class FallbackHttpDataSource(
    private val upstream: HttpDataSource,
    private val primaryUri: Uri,
    private val fallbackUri: Uri
) : HttpDataSource by upstream {
    override fun open(dataSpec: DataSpec): Long {
        if (dataSpec.uri != primaryUri) return upstream.open(dataSpec)
        if (StreamFallbackCache.isFailed(primaryUri)) return openFallback(dataSpec)
        try {
            val result = upstream.open(dataSpec)
            StreamFallbackCache.markSuccess(primaryUri)
            return result
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            // Only affirmative protocol non-support is remembered. Auth/rate-limit/server
            // failures must not poison this camera across sessions.
            if (e.responseCode !in listOf(404, 405, 410, 501)) throw e
            StreamFallbackCache.markFailed(primaryUri)
            return openFallback(dataSpec)
        } catch (e: IOException) {
            // Timeouts, TLS, DNS, and cancellation belong to the guarded playback owner.
            throw e
        }
    }
    private fun openFallback(dataSpec: DataSpec): Long {
        runCatching { upstream.close() }
        return upstream.open(dataSpec.buildUpon().setUri(fallbackUri).build())
    }
    // Preserve redirects so relative child playlists/segments resolve against the actual URL.
    override fun getUri(): Uri? = upstream.uri
}
