package com.sesameware.smartyard_oem.ui.main.burger.cityCameras.parking

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.viewModelScope
import com.sesameware.domain.interactors.CCTVInteractor
import com.sesameware.domain.model.CommonErrorThrowable
import com.sesameware.domain.model.response.ParkingDetail
import com.sesameware.smartyard_oem.GenericViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

sealed class ParkingState {
    object Loading : ParkingState()
    data class Content(val detail: ParkingDetail, val frame: Bitmap) : ParkingState()

    // The camera is no longer a Parking Camera
    object Unavailable : ParkingState()

    // Loading failed before any content was shown; the error itself goes to the usual error handling
    object Error : ParkingState()
}

class ParkingViewModel(
    private val cameraId: Int,
    private val cctvInteractor: CCTVInteractor
) : GenericViewModel() {
    private val _state = MutableStateFlow<ParkingState>(ParkingState.Loading)
    val state: StateFlow<ParkingState> get() = _state

    init {
        refresh()
    }

    // On a failure the last shown content stays on screen
    fun refresh() {
        viewModelScope.withProgress({
            if (_state.value !is ParkingState.Content) {
                _state.value = ParkingState.Error
            }
            true
        }) {
            var detail = getParking() ?: return@withProgress
            // The frame URL answers 404 once the next cycle replaced the frame: take the new result once
            val bytes = getFrame(detail) ?: run {
                detail = getParking() ?: return@withProgress
                cctvInteractor.getParkingFrame(detail.frameUrl)
            }
            val frame = bytes?.let {
                withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(it, 0, it.size) }
            }
            if (frame == null) {
                if (_state.value !is ParkingState.Content) {
                    _state.value = ParkingState.Error
                }
                showGlobalError(IllegalStateException("Parking frame of camera $cameraId cannot be decoded"))
                return@withProgress
            }
            _state.value = ParkingState.Content(detail, frame)
        }
    }

    // null when the camera is not a Parking Camera any more
    private suspend fun getParking(): ParkingDetail? {
        val detail = try {
            cctvInteractor.getParking(cameraId)
        } catch (e: CommonErrorThrowable) {
            if (e.data.httpCode != HTTP_NOT_FOUND) throw e
            null
        }
        if (detail == null) {
            _state.value = ParkingState.Unavailable
        }
        return detail
    }

    // null when the frame is gone
    private suspend fun getFrame(detail: ParkingDetail): ByteArray? =
        try {
            cctvInteractor.getParkingFrame(detail.frameUrl)
        } catch (e: CommonErrorThrowable) {
            if (e.data.httpCode != HTTP_NOT_FOUND) throw e
            null
        }

    companion object {
        private const val HTTP_NOT_FOUND = 404
    }
}
