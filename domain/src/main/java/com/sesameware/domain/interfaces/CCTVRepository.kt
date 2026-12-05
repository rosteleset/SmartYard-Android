package com.sesameware.domain.interfaces

import com.sesameware.domain.model.response.CCTVData
import retrofit2.http.Url
import com.sesameware.domain.model.response.CCTVGetResponse
import com.sesameware.domain.model.response.CCTVTreeResponse
import com.sesameware.domain.model.response.CCTVRecDownloadResponse
import com.sesameware.domain.model.response.CCTVRecPrepareResponse
import com.sesameware.domain.model.response.CCTVYoutubeResponse
import com.sesameware.domain.model.response.CCTVRangesResponse
import com.sesameware.domain.model.response.CCTVParkingResponse
import com.sesameware.domain.model.response.CCTVReadySources
import com.sesameware.domain.model.response.RangeObject

/**
 * @author Nail Shakurov
 * Created on 27/03/2020.
 */
sealed interface HlsManifestAvailability {
    data object AVAILABLE : HlsManifestAvailability
    data object UNAVAILABLE : HlsManifestAvailability
    data object RETRYABLE : HlsManifestAvailability
    data object SSL_ERROR : HlsManifestAvailability
    data object EXPONENTIAL_BACKOFF : HlsManifestAvailability
    data class RETRY_AFTER(val delayMillis: Long) : HlsManifestAvailability
}

interface CCTVRepository {
    /** Checks the formatted ordinary HLS URL; transport failures are inconclusive, cancellation propagates. */
    suspend fun checkHlsManifest(url: String): HlsManifestAvailability
    suspend fun getCCTVAll(houseId: Int): CCTVGetResponse?
    suspend fun getCCTVAllTree(houseId: Int): CCTVTreeResponse?
    suspend fun recDownload(fragmentID: Int): CCTVRecDownloadResponse?
    suspend fun recPrepare(cameraID: Int, from: String, to: String): CCTVRecPrepareResponse?
    suspend fun loadPeriods(@Url url: String): List<RangeObject>?
    suspend fun getCCTVOverview(): CCTVGetResponse?
    suspend fun getCCTVYoutube(id: Int?): CCTVYoutubeResponse?
    suspend fun ranges(cameraID: Int): CCTVRangesResponse?
    suspend fun getLiveSources(camera: CCTVData): CCTVReadySources
    suspend fun getLiveStreamUrl(camera: CCTVData): String
    suspend fun getLivePreviewUrl(camera: CCTVData): String
    fun playbackPolicy(camera: CCTVData): com.sesameware.domain.model.response.CCTVPlaybackPolicy
    suspend fun loadPreview(camera: CCTVData, timestampMs: Long? = null, timeZone: String = "UTC"): ByteArray
    suspend fun getArchiveStreamUrl(
        camera: CCTVData,
        timestampMs: Long,
        durationSec: Long,
        timeZone: String
    ): String
    suspend fun getArchivePreviewUrl(
        camera: CCTVData,
        timestampMs: Long,
        timeZone: String
    ): String
    suspend fun getCCTVParking(cameraID: Int): CCTVParkingResponse?
    suspend fun getParkingFrame(url: String): ByteArray?
}
