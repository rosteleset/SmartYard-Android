package com.sesameware.smartyard_oem.ui.main.settings.basicSettings

import android.content.Context
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.net.toUri
import androidx.core.text.isDigitsOnly
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.sesameware.data.prefs.NightMode
import com.sesameware.data.prefs.PreferenceStorage
import com.sesameware.domain.interactors.AuthInteractor
import com.sesameware.domain.interactors.DatabaseInteractor
import com.sesameware.domain.interfaces.SoundSettingsRepository
import com.sesameware.domain.model.TF
import com.sesameware.domain.model.response.UserName
import com.sesameware.domain.model.sound.Sound
import com.sesameware.domain.model.sound.SoundType
import com.sesameware.smartyard_oem.GenericViewModel
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.ui.call.CallVibrator
import com.sesameware.smartyard_oem.ui.common.sound.toSound
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.util.regex.Pattern

/**
 * @author Nail Shakurov
 * Created on 16/03/2020.
 */
class BasicSettingsViewModel(
    override val mPreferenceStorage: PreferenceStorage,
    override val mDatabaseInteractor: DatabaseInteractor,
    override val mAuthInteractor: AuthInteractor,
    private val mSoundRepo: SoundSettingsRepository,
    private val mCallVibrator: CallVibrator,
    private val appContext: Context
) : GenericViewModel() {

    private val _callSound = MutableStateFlow<Sound?>(null)
    val callSound: StateFlow<Sound?> = _callSound.asStateFlow()
    private val _notificationSound = MutableStateFlow<Sound?>(null)
    val notificationSound: StateFlow<Sound?> = _notificationSound.asStateFlow()

    val callName: StateFlow<String> = callSound.toNameStateFlow()
    val notificationName: StateFlow<String> = notificationSound.toNameStateFlow()

    val vibrationAvailable: Boolean
        get() = mCallVibrator.isVibrationSupported()

    private val _vibrateCalls = MutableStateFlow(mPreferenceStorage.vibrateCalls)
    val vibrateCalls: StateFlow<Boolean> = _vibrateCalls.asStateFlow()

    private val _vibrateNotifications = MutableStateFlow(mPreferenceStorage.vibrateNotifications)
    val vibrateNotifications: StateFlow<Boolean> = _vibrateNotifications.asStateFlow()

    val userName = MutableLiveData<UserName>()
    val userPhone = MutableLiveData<String>()

    val isPushSetting = MutableLiveData<Boolean>()
    val isPushMoneySetting = MutableLiveData<Boolean>()

    init {
        refreshUserData()
        refreshSounds()
        refreshPushSettings()
    }

    fun toggleVibration(isCall: Boolean) {
        val state = if (isCall) {
            _vibrateCalls
        } else {
            _vibrateNotifications
        }
        state.value = !state.value

        val ps = mPreferenceStorage
        if (isCall) {
            ps.vibrateCalls = !ps.vibrateCalls
        } else {
            ps.vibrateNotifications = !ps.vibrateNotifications
        }
    }

    private fun StateFlow<Sound?>.toNameStateFlow(): StateFlow<String> = this
        .filterNotNull()
        .map { resolveName(it) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = ""
        )

    private suspend fun resolveName(sound: Sound): String = withContext(Dispatchers.IO) {
        if (sound.type == SoundType.SILENT) {
            return@withContext appContext.getString(R.string.sound_type_silent)
        }

        val uri = if (sound.type == SoundType.SYSTEM_DEFAULT) {
            val ringtoneType = if (sound.isCall) {
                RingtoneManager.TYPE_RINGTONE
            } else {
                RingtoneManager.TYPE_NOTIFICATION
            }
            RingtoneManager.getActualDefaultRingtoneUri(appContext, ringtoneType)
        } else {
            sound.uriString?.takeIf { it.isNotBlank() }?.toUri()
        } ?: return@withContext appContext.getString(R.string.error)

        var ringtone: Ringtone? = null
        val rawTitle = try {
            ringtone = RingtoneManager.getRingtone(appContext, uri)
            ringtone?.getTitle(appContext) ?: if (sound.type == SoundType.SYSTEM_DEFAULT) {
                appContext.getString(R.string.sound_type_silent)
            } else {
                appContext.getString(R.string.error)
            }
        } finally {
            ringtone?.stop()
        }

        if (sound.type == SoundType.SYSTEM_DEFAULT) {
            appContext.getString(R.string.sound_type_default, rawTitle)
        } else {
            rawTitle
        }
    }

    private fun refreshPushSettings() {
        viewModelScope.withProgress {
            val res = mAuthInteractor.userNotification(
                null, null
            )
            isPushSetting.value = TF.getString(res.data.enable)
            isPushMoneySetting.value = TF.getString(res.data.money)
        }
    }

    private fun refreshSounds() {
        viewModelScope.withProgress {
            val call = mSoundRepo.getValidatedSound(isCall = true)
            val notification = mSoundRepo.getValidatedSound(isCall = false)
            _callSound.value = call
            _notificationSound.value = notification
        }
    }

    fun saveSound(pickedUri: Uri?, isCall: Boolean) {
        val sound = pickedUri.toSound(isCall)
        mSoundRepo.saveSound(sound)
        refreshSounds()
    }

    fun setPushMoneySetting(flag: Boolean) {
        viewModelScope.withProgress {
            val res = mAuthInteractor.userNotification(
                TF.getBoolean(flag),
                null
            )
            isPushMoneySetting.value = TF.getString(res.data.money)
        }
    }

    fun setPushSetting(flag: Boolean) {
        viewModelScope.withProgress {
            mPreferenceStorage.xDmApiRefresh = true
            val res = mAuthInteractor.userNotification(
                null,
                TF.getBoolean(flag)
            )
            isPushSetting.value = TF.getString(res.data.enable)
        }
    }

    fun refreshUserData() {
        viewModelScope.withProgress {
            userName.postValue(mPreferenceStorage.userName ?: UserName("", ""))
            val phoneCode = mPreferenceStorage.countryPhoneCode
            val phone = mPreferenceStorage.phone
            val formatted = if (phone != null) {
                if (phoneCode != null) {
                    formatPhoneNumber(phoneCode, phone)
                } else {
                    "+$phone"
                }
            } else {
                ""
            }
            userPhone.postValue(formatted)
        }
    }

    private fun formatPhoneNumber(countryCodeIso: String, rawPhoneNumber: String): String {
        val cci = countryCodeIso
        if (cci.isEmpty() || cci.length > 3 || !cci.isDigitsOnly())
            throw IllegalArgumentException("countryCodeIso must contain from 1 to 3 digits only")

        val pn = Pattern.compile("\\D+").matcher(rawPhoneNumber).replaceAll("")
        if (pn.length < 10 || pn.length > 15 || !pn.isDigitsOnly())
            throw IllegalArgumentException("rawPhoneNumber must contain from 10 to 15 digits")

        val ccl = countryCodeIso.length
        val pnl = rawPhoneNumber.length
        val areaCode = rawPhoneNumber.substring(ccl until pnl - 7)
        val subscriberNumber0 = rawPhoneNumber.substring(pnl - 7 until pnl - 4)
        val subscriberNumber1 = rawPhoneNumber.substring(pnl - 4 until pnl - 2)
        val subscriberNumber2 = rawPhoneNumber.substring(pnl - 2 until pnl)

        val formatted = StringBuilder()
        formatted.append("+$countryCodeIso ", "($areaCode) ", "$subscriberNumber0-",
            "$subscriberNumber1-", subscriberNumber2)
        return formatted.toString()
    }

    fun saveShowOnMapPref(value: Boolean) {
        mPreferenceStorage.showCamerasOnMap = value
    }

    fun setNightMode(mode: NightMode) {
        with (mPreferenceStorage) {
            if (mode == nightMode) return
            nightModeHasChanged = true
            nightMode = mode
            AppCompatDelegate.setDefaultNightMode(mode.value)
        }
    }
}
