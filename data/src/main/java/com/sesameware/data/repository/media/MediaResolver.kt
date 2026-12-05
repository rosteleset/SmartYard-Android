package com.sesameware.data.repository.media

import com.sesameware.domain.model.response.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal interface MediaResolver {
    val policy: CCTVPlaybackPolicy get() = CCTVPlaybackPolicy.REUSABLE
    suspend fun playback(camera: CCTVData, timestampMs: Long? = null, durationSec: Long = 0, timeZone: String = "UTC"): CCTVReadySources
    suspend fun preview(camera: CCTVData, timestampMs: Long? = null, timeZone: String = "UTC"): String
}

internal fun utc(timestampMs: Long, pattern: String): String =
    SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(timestampMs))
internal fun endpoint(camera: CCTVData) = "${camera.url.trim()}&${camera.token.trim()}"

/** The router owns dispatch only; server mapping and protocols stay with each resolver. */
internal class MediaResolverRouter {
    private val resolvers = mapOf(
        MediaServerType.FLUSSONIC to FlussonicMediaResolver(),
        MediaServerType.SESAMEWARE to SesamewareMediaResolver(),
        MediaServerType.NIMBLE to NimbleMediaResolver(),
        MediaServerType.MACROSCOP to MacroscopMediaResolver(),
        MediaServerType.FORPOST to ForpostMediaResolver()
    )
    fun resolver(camera: CCTVData): MediaResolver = resolvers.getValue(camera.serverType)
}
