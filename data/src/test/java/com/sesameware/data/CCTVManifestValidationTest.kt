package com.sesameware.data

import com.sesameware.data.remote.TeledomApi
import com.sesameware.data.repository.CCTVRepositoryImpl
import com.sesameware.domain.interfaces.HlsManifestAvailability
import com.squareup.moshi.Moshi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Retrofit

class CCTVManifestValidationTest {
    private val repository = CCTVRepositoryImpl(
        Retrofit.Builder().baseUrl("https://example.invalid/").build()
            .create(TeledomApi::class.java),
        Moshi.Builder().build()
    )

    @Test
    fun malformedManifestUrlsReturnUnavailableInsteadOfThrowing() = runBlocking {
        // Includes URLs produced by a missing or slash-only camera base URL.
        val urls = listOf(
            "", " ", "/", "//index.m3u8?token=", "//whep?token=",
            "index.m3u8", "https://", "http://:8443/index.m3u8",
            "ftp://example.invalid/index.m3u8"
        )
        for (url in urls) {
            assertEquals(
                "Malformed manifest URL must be rejected: $url",
                HlsManifestAvailability.UNAVAILABLE,
                repository.checkHlsManifest(url)
            )
        }
    }
}
