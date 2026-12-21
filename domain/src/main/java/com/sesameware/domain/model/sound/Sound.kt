package com.sesameware.domain.model.sound

data class Sound(
    val type: SoundType,
    val uriString: String? = null,
    val isCall: Boolean
)
