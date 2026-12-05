package com.sesameware.smartyard_oem.ui.common.player

import android.os.Parcelable
import com.sesameware.domain.model.isCorrectUrl
import com.sesameware.domain.model.response.CCTVData
import com.sesameware.domain.model.response.CCTVPlaybackPolicy
import com.sesameware.domain.model.response.CCTVReadySources
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize

@Parcelize
data class StreamSourceConfig(
    val whepUrl: String,
    val llHlsUrl: String,
    val hlsUrl: String,
    val enableSound: Boolean,
    val playbackPolicy: CCTVPlaybackPolicy = CCTVPlaybackPolicy.REUSABLE,
    val camera: CCTVData? = null
) : Parcelable {
    @IgnoredOnParcel
    var sourceProvider: (suspend () -> CCTVReadySources)? = null
    val requiresFreshHlsUrl: Boolean get() = playbackPolicy == CCTVPlaybackPolicy.FRESH_HLS_PER_ATTEMPT
    val isValid: Boolean get() = hlsUrl.isCorrectUrl() || camera?.url?.isCorrectUrl() == true
}
