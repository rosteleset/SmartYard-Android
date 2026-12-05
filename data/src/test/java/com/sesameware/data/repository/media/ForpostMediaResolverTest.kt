package com.sesameware.data.repository.media

import com.sesameware.domain.model.response.CCTVData
import com.sesameware.domain.model.response.CCTVMediaFailure
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.time.Instant

class ForpostMediaResolverTest {
    private val source = "https://api.example/GetTranslationURL?CameraID=12&AdminLogin=user&AdminPassword=s%26cret&Format=old&format=other&TS=1&TZ=2"
    private val camera = CCTVData(12, "", null, null, "", source, "forpost", false)
    private fun resolver(code: Int = 200, body: String, inspect: (Request) -> Unit = {}) =
        ForpostMediaResolver(OkHttpClient.Builder().addInterceptor { chain ->
            inspect(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("test").body(body.toResponseBody()).build()
        }.build())

    @Test fun formatAndArchiveParametersAreReplacedAndTimezoneUsesNow() {
        val now = Instant.parse("2026-07-01T12:00:00Z").toEpochMilli()
        val archive = Instant.parse("2026-01-01T12:00:00Z").toEpochMilli()
        for (format in listOf("HLS", "JPG")) {
            val request = ForpostMediaResolver().request(source, format, archive, "Europe/Berlin", now)
            assertEquals("POST", request.method)
            assertNull(request.url.query)
            val body = request.body as FormBody
            val pairs = (0 until body.size).map { body.name(it) to body.value(it) }
            assertEquals(listOf("Format" to format), pairs.filter { it.first.equals("format", true) })
            assertEquals(listOf("TS" to (archive / 1000).toString()), pairs.filter { it.first.equals("ts", true) })
            assertEquals(listOf("TZ" to "7200"), pairs.filter { it.first.equals("tz", true) })
            assertTrue(pairs.contains("AdminPassword" to "s&cret"))
        }
    }

    @Test fun playbackAndPreviewAllocateIndependently() = runBlocking {
        val formats = mutableListOf<String>()
        val resolver = resolver(body = "{\"URL\":\"https://media.example/session\"}") {
            val form = it.body as FormBody
            formats += (0 until form.size).first { index -> form.name(index) == "Format" }.let(form::value)
        }
        assertEquals("https://media.example/session", resolver.playback(camera, null, 0, "UTC").hlsUrl)
        assertEquals(listOf("HLS"), formats)
        assertEquals("https://media.example/session", resolver.preview(camera, null, "UTC"))
        assertEquals(listOf("HLS", "JPG"), formats)
    }

    @Test fun errorsAreClassifiedWithoutSecrets() = runBlocking {
        for ((code, body, permanent) in listOf(
            Triple(401, "secret", true), Triple(400, "secret", true), Triple(503, "secret", false),
            Triple(200, "{\"Error\":\"Invalid password secret\"}", true),
            Triple(200, "{\"Error\":\"Camera temporarily offline secret\"}", false),
            Triple(200, "not json secret", false), Triple(200, "{\"URL\":\"file:///secret\"}", false)
        )) {
            try {
                resolver(code, body).playback(camera, null, 0, "UTC")
                fail("Expected failure")
            } catch (e: CCTVMediaFailure) {
                assertEquals(permanent, e.permanent)
                assertFalse(e.toString().contains("secret"))
                assertFalse(e.toString().contains("api.example"))
                assertNull(e.cause)
            }
        }
    }

    @Test fun cancellationCannotDeliverLateSession() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var delivered = false
        val resolver = resolver(body = "{\"URL\":\"https://media.example/late\"}") {
            entered.countDown(); release.await(5, TimeUnit.SECONDS)
        }
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            resolver.playback(camera, null, 0, "UTC"); delivered = true
        }
        try { assertTrue(entered.await(5, TimeUnit.SECONDS)); job.cancelAndJoin() }
        finally { release.countDown() }
        assertFalse(delivered)
    }

    @Test fun productionClientCannotReplayRedirectOrLogAllocation() {
        assertFalse(mediaHttpClient.retryOnConnectionFailure)
        assertFalse(mediaHttpClient.followRedirects)
        assertFalse(mediaHttpClient.followSslRedirects)
        assertTrue(mediaHttpClient.interceptors.isEmpty())
        assertTrue(mediaHttpClient.networkInterceptors.isEmpty())
    }
}
