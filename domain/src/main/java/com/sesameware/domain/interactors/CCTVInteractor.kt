package com.sesameware.domain.interactors

import org.threeten.bp.LocalDateTime
import org.threeten.bp.format.DateTimeFormatter
import retrofit2.http.Url
import com.sesameware.domain.interfaces.CCTVRepository
import com.sesameware.domain.model.response.CCTVData
import com.sesameware.domain.model.response.CCTVReadySources
import com.sesameware.domain.model.response.CCTVDataNode
import com.sesameware.domain.model.response.CCTVYoutubeData
import com.sesameware.domain.model.response.ParkingDetail
import com.sesameware.domain.model.response.RangeObject

/**
 * @author Nail Shakurov
 * Created on 11/03/2020.
 */
class CCTVInteractor(
    private val repository: CCTVRepository
) {
    suspend fun checkHlsManifest(url: String) = repository.checkHlsManifest(url)

    private val mDateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    suspend fun getCCTV(houseId: Int): List<CCTVData>? {
        return repository.getCCTVAll(houseId)?.data
    }

    suspend fun getCCTVTree(houseId: Int): CCTVDataNode? {
        return repository.getCCTVAllTree(houseId)?.data
    }

    suspend fun recDownload(fragmentID: Int): String? {
        return repository.recDownload(fragmentID)?.data
    }

    suspend fun recPrepare(
        cameraID: Int,
        from: LocalDateTime,
        to: LocalDateTime
    ): Int? {
        return repository.recPrepare(
            cameraID,
            from.format(mDateFormatter),
            to.format(mDateFormatter)
        )?.data
    }

    suspend fun loadPeriods(@Url url: String): List<RangeObject>? {
        return repository.loadPeriods(url)
    }

    suspend fun getCCTVOverview(): List<CCTVData>? {
        return repository.getCCTVOverview()?.data
    }

    suspend fun getCCTVYoutube(id: Int?): List<CCTVYoutubeData>? {
        return repository.getCCTVYoutube(id)?.data
    }

    suspend fun ranges(cameraID: Int): List<RangeObject>? {
        return repository.ranges(cameraID)?.data
    }

    suspend fun getLiveSources(camera: CCTVData): CCTVReadySources = repository.getLiveSources(camera)

    suspend fun getLiveStreamUrl(camera: CCTVData): String {
        return repository.getLiveStreamUrl(camera)
    }

    fun playbackPolicy(camera: CCTVData) = repository.playbackPolicy(camera)

    suspend fun loadPreview(camera: CCTVData, timestampMs: Long? = null, timeZone: String = "UTC") =
        repository.loadPreview(camera, timestampMs, timeZone)

    suspend fun getLivePreviewUrl(camera: CCTVData): String {
        return repository.getLivePreviewUrl(camera)
    }

    suspend fun getArchiveStreamUrl(
        camera: CCTVData,
        timestampMs: Long,
        durationSec: Long,
        timeZone: String
    ): String {
        return repository.getArchiveStreamUrl(camera, timestampMs, durationSec, timeZone)
    }

    suspend fun getArchivePreviewUrl(
        camera: CCTVData,
        timestampMs: Long,
        timeZone: String
    ): String {
        return repository.getArchivePreviewUrl(camera, timestampMs, timeZone)
    }

    suspend fun getParking(cameraID: Int): ParkingDetail? {
        return repository.getCCTVParking(cameraID)?.data
    }

    suspend fun getParkingFrame(url: String): ByteArray? {
        return repository.getParkingFrame(url)
    }

}
