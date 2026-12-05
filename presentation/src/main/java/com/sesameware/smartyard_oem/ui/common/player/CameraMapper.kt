package com.sesameware.smartyard_oem.ui.common.player

import com.sesameware.domain.interactors.CCTVInteractor
import com.sesameware.domain.model.response.CCTVData
import com.sesameware.domain.model.response.CCTVReadySources
import com.sesameware.domain.model.response.CCTVPlaybackPolicy
import com.sesameware.domain.model.response.CamMap

internal suspend fun CCTVInteractor.streamConfig(camera: CCTVData): StreamSourceConfig {
    val policy = playbackPolicy(camera)
    // A session is allocated only when the lifecycle/network owner starts an attempt.
    val urls = if (policy == CCTVPlaybackPolicy.FRESH_HLS_PER_ATTEMPT) CCTVReadySources() else getLiveSources(camera)
    return StreamSourceConfig(urls.whepUrl, urls.llHlsUrl, urls.hlsUrl, camera.hasSound, policy, camera)
        .also { it.sourceProvider = { getLiveSources(camera) } }
}

/** Address tiles need images only. They must not allocate playback while assembling a list. */
internal fun CamMap.toStreamSourceConfigs(): List<StreamSourceConfig> {
    fun previewConfig(camera: CCTVData): StreamSourceConfig {
        return StreamSourceConfig("", "", "", camera.hasSound, camera = camera)
    }
    return listOf(previewConfig(CCTVData(
        id = domophoneId, name = "", latitude = null, longitude = null,
        token = token, url = url, _serverType = serverType.value,
        _hasSound = hasSound, previewCacheTimestamp = timestamp
    ))) + altCameras.orEmpty().map {
        previewConfig(CCTVData(it.cameraId, "", null, null, it.token, it.url, it.serverType.value, it.hasSound, previewCacheTimestamp = timestamp))
    }
}
