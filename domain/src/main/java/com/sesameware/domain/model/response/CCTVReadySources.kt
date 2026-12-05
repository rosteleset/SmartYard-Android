package com.sesameware.domain.model.response

/** Playback and preview are independently resolved; unused operations leave their fields empty. */
data class CCTVReadySources(
    val whepUrl: String = "",
    val llHlsUrl: String = "",
    val hlsUrl: String = "",
    val previewUrl: String = ""
)

/** Session sources must be obtained again for each playback attempt, never probed. */
enum class CCTVPlaybackPolicy { REUSABLE, FRESH_HLS_PER_ATTEMPT }

class CCTVMediaFailure(val permanent: Boolean, val stage: String, val status: Int? = null) :
    java.io.IOException("Media $stage failure" + (status?.let { " (HTTP $it)" } ?: ""))
