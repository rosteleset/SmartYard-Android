package com.sesameware.smartyard_oem.ui.main.address.cctv_video

sealed interface PlayerAction {
    data object OnFullScreenClick : PlayerAction
    data object OnMuteClick : PlayerAction
}