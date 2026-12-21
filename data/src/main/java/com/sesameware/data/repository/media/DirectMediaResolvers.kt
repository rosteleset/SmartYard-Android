package com.sesameware.data.repository.media

import com.sesameware.domain.model.response.CCTVData
import com.sesameware.domain.model.response.CCTVReadySources

internal open class FlussonicMediaResolver : MediaResolver {
    override suspend fun playback(camera: CCTVData, timestampMs: Long?, durationSec: Long, timeZone: String): CCTVReadySources {
        val base = camera.url.trim()
        val token = camera.token.trim()
        return if (timestampMs == null) CCTVReadySources(
            whepUrl = "$base/whep?token=$token", llHlsUrl = "$base/index.ll.m3u8?token=$token",
            hlsUrl = "$base/index.m3u8?token=$token"
        ) else CCTVReadySources(hlsUrl = "$base/index-${Math.floorDiv(timestampMs, 1000)}-$durationSec.m3u8?token=$token")
    }
    override suspend fun preview(camera: CCTVData, timestampMs: Long?, timeZone: String): String {
        val path = timestampMs?.let { "${utc(it, "yyyy/MM/dd/HH/mm/ss")}-preview.mp4" } ?: "preview.mp4"
        return "${camera.url.trim()}/$path?token=${camera.token.trim()}"
    }
}

internal class SesamewareMediaResolver : FlussonicMediaResolver()

internal class NimbleMediaResolver : MediaResolver {
    override suspend fun playback(camera: CCTVData, timestampMs: Long?, durationSec: Long, timeZone: String): CCTVReadySources {
        val path = timestampMs?.let { "playlist_dvr_range-${Math.floorDiv(it, 1000)}-$durationSec.m3u8" } ?: "playlist.m3u8"
        return CCTVReadySources(hlsUrl = "${camera.url.trim()}/$path?wmsAuthSign=${camera.token.trim()}")
    }
    override suspend fun preview(camera: CCTVData, timestampMs: Long?, timeZone: String): String {
        val path = timestampMs?.let { "dvr_thumbnail_${utc(it, "yyyy/MM/dd/HH/mm/ss")}.mp4" } ?: "thumbnail.mp4"
        return "${camera.url.trim()}/$path?wmsAuthSign=${camera.token.trim()}"
    }
}
