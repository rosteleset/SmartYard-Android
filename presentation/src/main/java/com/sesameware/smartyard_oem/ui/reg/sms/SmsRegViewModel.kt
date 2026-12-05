package com.sesameware.smartyard_oem.ui.reg.sms

import android.os.CountDownTimer
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.sesameware.data.DataModule
import com.sesameware.data.prefs.PreferenceStorage
import com.sesameware.domain.interactors.AuthInteractor
import com.sesameware.domain.model.CommonError
import com.sesameware.domain.model.response.AuthMethod
import com.sesameware.domain.model.response.UserName
import com.sesameware.smartyard_oem.Event
import com.sesameware.smartyard_oem.GenericViewModel

/**
 * @author Nail Shakurov
 * Created on 2020-02-05.
 */
class SmsRegViewModel(
    override val mAuthInteractor: AuthInteractor,
    override val mPreferenceStorage: PreferenceStorage
) : GenericViewModel() {

    val time = MutableLiveData<String>()

    private val _state = MutableLiveData(SmsRegState())
    val state: LiveData<SmsRegState> = _state
    private var initialized = false
    val authenticated = MutableLiveData<Event<Unit>>()
    val confirmError = MutableLiveData<Event<CommonError>>()
    val sendPhoneError = MutableLiveData<Event<CommonError>>()

    private var countDownTimer = object : CountDownTimer(60000, 1000) {
        override fun onFinish() {
            updateState { copy(timerRunning = false) }
        }

        override fun onTick(millisUntilFinished: Long) {
            time.value = convertSecondsToHMmSs(millisUntilFinished) ?: ""
        }
    }

    init {
        startResendTimer()
    }

    fun initialize(authMethod: AuthMethod) {
        if (!initialized) {
            initialized = true
            updateState { copy(authMethod = authMethod) }
        }
    }

    private fun updateState(update: SmsRegState.() -> SmsRegState) {
        _state.value = requireNotNull(_state.value).update()
    }

    fun confirmCode(deviceToken: String, phone: String, code: String) {
        if (requireNotNull(state.value).busy) return
        updateState { copy(busy = true) }
        viewModelScope.withProgress({
            confirmError.value = Event(it)
            false
        }) {
            var completed = false
            try {
                val res = mAuthInteractor.confirmCode(phone, code, deviceToken)
                mPreferenceStorage.authToken = res.data.accessToken

                //получение настроек
                mAuthInteractor.getOptions()?.let { result ->
                    DataModule.providerConfig = result.data
                }

                mPreferenceStorage.userName = if (res.data.names is Boolean) {
                    UserName()
                } else {
                    Gson().fromJson<UserName>(Gson().toJson(res.data.names), UserName::class.java)
                }

                completed = true
                authenticated.value = Event(Unit)
            } finally {
                if (!completed) updateState { copy(busy = false) }
            }
        }
    }

    fun resendCode(
        phone: String,
        deviceToken: String,
        method: String? = null,
        authMethodOnSuccess: AuthMethod? = null
    ) {
        if (!requireNotNull(state.value).canRequestCode) return
        updateState { copy(busy = true) }
        viewModelScope.withProgress({
            sendPhoneError.value = Event(it)
            true
        }) {
            try {
                mAuthInteractor.requestCode(phone, deviceToken, method)
                updateState { codeRequested(authMethodOnSuccess) }
                startResendTimer()
            } finally {
                updateState { copy(busy = false) }
            }
        }
    }

    private fun startResendTimer() {
        countDownTimer.cancel()
        time.value = "01:00"
        updateState { copy(timerRunning = true) }
        countDownTimer.start()
    }

    override fun onCleared() {
        countDownTimer.cancel()
        super.onCleared()
    }

    private fun convertSecondsToHMmSs(milliseconds: Long): String? {
        val seconds = (milliseconds / 1000).toInt() % 60
        val minutes = (milliseconds / (1000 * 60) % 60).toInt()
        return String.format("%02d:%02d", minutes, seconds)
    }
}