package com.sesameware.data.repository.media

import com.sesameware.domain.model.response.CCTVData
import com.sesameware.domain.model.response.CCTVReadySources

/** Macroscop returns media directly: mapping only, never GET an intermediate filename. */
internal class MacroscopMediaResolver : MediaResolver {
    override suspend fun playback(camera: CCTVData, timestampMs: Long?, durationSec: Long, timeZone: String): CCTVReadySources =
        CCTVReadySources(hlsUrl = endpoint(camera) + (timestampMs?.let {
            "&starttime=${utc(it, "dd.MM.yyyy%20HH:mm:ss")}&mode=archive&isForward=true&speed=1&sound=off"
        } ?: ""))

    override suspend fun preview(camera: CCTVData, timestampMs: Long?, timeZone: String): String =
        if (timestampMs == null) endpoint(camera) else endpoint(camera.copy(url = camera.url.replace("/hls?", "/site?"))) +
            "&starttime=${utc(timestampMs, "dd.MM.yyyy%20HH:mm:ss")}&resolutionx=480&resolutiony=270&streamtype=mainvideo&withcontenttype=true&mode=archive"
}
