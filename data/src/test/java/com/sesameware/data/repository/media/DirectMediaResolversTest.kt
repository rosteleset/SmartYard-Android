package com.sesameware.data.repository.media

import com.sesameware.domain.model.response.CCTVData
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DirectMediaResolversTest {
    private val camera = CCTVData(1, "", null, null, "key=value", "https://media.example:8443/hls?channel=3", "macroscop", true)

    @Test fun macroscopIsDirectAndHasNoLowLatencyTransports() = runBlocking {
        val resolver = MacroscopMediaResolver()
        val live = resolver.playback(camera, null, 0, "UTC")
        assertEquals("https://media.example:8443/hls?channel=3&key=value", live.hlsUrl)
        assertEquals("", live.whepUrl)
        assertEquals("", live.llHlsUrl)
        assertEquals(live.hlsUrl, resolver.preview(camera, null, "UTC"))
        assertEquals("https://media.example:8443/hls?channel=3&key=value&starttime=01.01.1970%2000:00:00&mode=archive&isForward=true&speed=1&sound=off",
            resolver.playback(camera, 0L, 300, "UTC").hlsUrl)
        assertEquals("https://media.example:8443/site?channel=3&key=value&starttime=01.01.1970%2000:00:00&resolutionx=480&resolutiony=270&streamtype=mainvideo&withcontenttype=true&mode=archive",
            resolver.preview(camera, 0L, "UTC"))
    }

    @Test fun directServersPreserveDevelopMapping() = runBlocking {
        val input = camera.copy(url = " https://media.example/camera ", token = " secret ")
        for (resolver in listOf(FlussonicMediaResolver(), SesamewareMediaResolver())) {
            val live = resolver.playback(input, null, 0, "UTC")
            assertEquals("https://media.example/camera/index.m3u8?token=secret", live.hlsUrl)
            assertEquals("https://media.example/camera/index.ll.m3u8?token=secret", live.llHlsUrl)
            assertEquals("https://media.example/camera/index-1-30.m3u8?token=secret", resolver.playback(input, 1234, 30, "UTC").hlsUrl)
            assertEquals("https://media.example/camera/1970/01/01/00/00/01-preview.mp4?token=secret", resolver.preview(input, 1234, "UTC"))
        }
        val nimble = NimbleMediaResolver()
        assertEquals("https://media.example/camera/playlist.m3u8?wmsAuthSign=secret", nimble.playback(input, null, 0, "UTC").hlsUrl)
        assertEquals("https://media.example/camera/playlist_dvr_range-1-30.m3u8?wmsAuthSign=secret", nimble.playback(input, 1234, 30, "UTC").hlsUrl)
    }
}
