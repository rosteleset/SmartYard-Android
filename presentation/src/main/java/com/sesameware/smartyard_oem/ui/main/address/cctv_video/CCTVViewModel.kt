package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sesameware.data.DataModule
import com.sesameware.data.prefs.PreferenceStorage
import com.sesameware.domain.interactors.CCTVInteractor
import com.sesameware.domain.model.response.CCTVData
import com.sesameware.domain.model.response.CCTVDataNode
import com.sesameware.domain.model.response.CCTVRepresentationType
import com.sesameware.domain.model.response.CCTVViewTypeType
import com.sesameware.domain.utils.listenerEmpty
import com.sesameware.smartyard_oem.GenericViewModel
import com.sesameware.smartyard_oem.ui.common.player.StreamSourceConfig
import com.sesameware.smartyard_oem.ui.common.player.streamConfig
import com.sesameware.smartyard_oem.ui.common.player.CCTVPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import com.sesameware.smartyard_oem.ui.main.address.models.interfaces.VideoCameraModelP
import timber.log.Timber

class CCTVViewModel(
    private val state: SavedStateHandle,
    override val mPreferenceStorage: PreferenceStorage,
    private val cctvInteractor: CCTVInteractor,
    applicationContext: Context
) : GenericViewModel() {
    private val previewPrewarmer = CCTVPreviewPrewarmer(applicationContext, viewModelScope)
    val cctvModel = state.getLiveData<VideoCameraModelP?>(cctvModel_Key, null)
    val cameraList = state.getLiveData<List<CCTVData>?>(cameraList_Key, null)
    val cameraGroups = state.getLiveData<CCTVDataNode?>(cameraGroups_Key, null)
    val chosenIndex = state.getLiveData<Int?>(chosenIndex_Key, null)
    val chosenGroup = state.getLiveData<Int?>(chosenGroup_Key, null)
    var chosenGroupName: String? = null
    val chosenCamera = state.getLiveData<CCTVData?>(chosenCamera_Key, null)
    private val _isFullScreen = MutableLiveData<Boolean>(false)
    val isFullscreen: LiveData<Boolean> get() = _isFullScreen
    val hasArchive = MutableLiveData<Boolean>(false)
    private val _streamConfig = MutableLiveData<StreamSourceConfig?>(null)
    val streamConfig: LiveData<StreamSourceConfig?> get() = _streamConfig
    private val _streamLoading = MutableLiveData(false)
    val streamLoading: LiveData<Boolean> get() = _streamLoading
    private val _streamError = MutableLiveData<Exception?>(null)
    val streamError: LiveData<Exception?> get() = _streamError
    private var streamJob: Job? = null
    private var archiveJob: Job? = null

    fun setFullscreen(flag: Boolean) {
        _isFullScreen.value = flag
    }

    // A ready source may be a one-use Forpost URL. Never save or preload it.
    fun loadCamera(camera: CCTVData) {
        clearCameraScreen()
        _streamLoading.value = true
        streamJob = viewModelScope.launch {
            try {
                val config = cctvInteractor.streamConfig(camera)
                coroutineContext.ensureActive()
                _streamConfig.value = config
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                _streamError.value = e
            } finally {
                if (coroutineContext[Job]?.isActive == true) _streamLoading.value = false
            }
        }
    }

    fun clearCameraScreen() {
        streamJob?.cancel()
        streamJob = null
        _streamConfig.value = null
        _streamLoading.value = false
        _streamError.value = null
    }

    fun getCameras(model: VideoCameraModelP, onComplete: listenerEmpty) {
        viewModelScope.withProgress {
            cctvInteractor.getCCTV(model.houseId)?.let {
                previewPrewarmer.prewarm(it)

                //для теста имитация просроченного токена
                /*it.forEach { item ->
                    item.token = "qqq"
                }*/

                state[cameraList_Key] = it.filter { camera ->
                    camera.latitude != null && camera.longitude != null  // игнорируем камеры с неуказанными координатами
                }
                state[cctvModel_Key] = model
                onComplete()
            }
        }
    }

    fun getCamerasTree(model: VideoCameraModelP, onComplete: listenerEmpty = {}) {
        viewModelScope.withProgress {
            cctvInteractor.getCCTVTree(model.houseId)?.let {
                previewPrewarmer.prewarm(it)
                state[cctvModel_Key] = model
                state[cameraGroups_Key] = it
                onComplete()
            }
        }
    }

    private fun findGroupById(data: CCTVDataNode?, groupId: Int): CCTVDataNode? {
        data?.let {group ->
            if (group.groupId == groupId) {
                return group
            } else {
                group.childGroups?.forEach() {child ->
                    val found = findGroupById(child, groupId)
                    if (found != null) {
                        return found
                    }
                }
            }
        }

        return null
    }

    fun prewarmPreviews(cameras: List<CCTVData>) {
        previewPrewarmer.prewarm(cameras)
    }

    fun getCameraList(cameras: List<CCTVData>, groupType: CCTVRepresentationType = CCTVRepresentationType.MAP, onComplete: listenerEmpty = {}) {
        previewPrewarmer.prewarm(cameras)
        state[cameraList_Key] = cameras.filter { camera ->
            when (groupType) {
                CCTVRepresentationType.MAP -> camera.latitude != null && camera.longitude != null  // игнорируем камеры с неуказанными координатами
                else -> true
            }
        }
        onComplete()
    }

    fun refreshCameras(model: VideoCameraModelP, onComplete: listenerEmpty = {}) {
        Timber.d("__Q__   call refreshCameras")
        if (DataModule.providerConfig.cctvView == CCTVViewTypeType.TREE
            || DataModule.providerConfig.cctvView == CCTVViewTypeType.USER_DEFINED && !mPreferenceStorage.showCamerasOnMap)
        {
            getCamerasTree(model) {
                Timber.d("__Q__   call findGroupById    ${chosenGroup.value}")
                findGroupById(cameraGroups.value, chosenGroup.value ?: CCTVDataNode.DEFAULT_GROUP_ID)?.let { group ->
                    Timber.d("__Q__   found group  ${group.groupName}")
                    getCameraList(group.cameras ?: listOf(), group.type)
                    chosenIndex.value?.let { it1 -> chooseCamera(it1) }
                    onComplete()
                }
            }
        } else {
            viewModelScope.withProgress {
                mPreferenceStorage.xDmApiRefresh = true
                cctvInteractor.getCCTV(model.houseId)?.let {
                    previewPrewarmer.prewarm(it)
                    state[cameraList_Key] = it.filter { camera ->
                        camera.latitude != null && camera.longitude != null  // игнорируем камеры с неуказанными координатами
                    }
                    state[cctvModel_Key] = model
                    chosenIndex.value?.let { it1 -> chooseCamera(it1) }
                    onComplete()
                }
            }
        }
    }

    fun chooseCamera(index: Int) {
        Timber.d("__Q__  call chooseCamera with index = $index")
        val camera = cameraList.value?.getOrNull(index) ?: return
        state[chosenIndex_Key] = index
        if (chosenCamera.value != camera) state[chosenCamera_Key] = camera
        checkHasArchive(camera.id)
    }

    private fun checkHasArchive(cameraId: Int) {
        archiveJob?.cancel()
        hasArchive.value = false
        archiveJob = viewModelScope.launch {
            try {
                val available = !cctvInteractor.ranges(cameraId)?.firstOrNull()?.ranges.isNullOrEmpty()
                coroutineContext.ensureActive()
                hasArchive.value = available
            } catch (e: CancellationException) {
                throw e
            } catch (e: com.sesameware.domain.model.CommonErrorThrowable) {
                coroutineContext.ensureActive()
                Timber.tag("PLAYER_DEBUG").w("[ARCHIVE] Availability failed camera=%s status=%s http=%s cause=%s", cameraId, e.data.status, e.data.httpCode, e.data.cause?.javaClass?.simpleName)
                hasArchive.value = false
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                hasArchive.value = false
            }
        }
    }

    fun chooseGroup(index: Int, groupName: String? = null) {
        state[chosenGroup_Key] = index
        chosenGroupName = groupName
    }

    fun getLivePreviewUrl(camera: CCTVData): CCTVPreview = CCTVPreview(camera)

    companion object {
        private const val cctvModel_Key = "cctvModel_Key"
        private const val cameraList_Key = "cameraList_Key"
        private const val cameraGroups_Key = "cameraGroups_Key"
        private const val chosenIndex_Key = "chosenIndex_Key"
        private const val chosenCamera_Key = "chosenCamera_Key"
        private const val chosenGroup_Key = "chosenGroup_Key"
    }
}