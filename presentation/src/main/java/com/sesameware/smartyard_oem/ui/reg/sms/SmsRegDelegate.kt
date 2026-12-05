package com.sesameware.smartyard_oem.ui.reg.sms

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import com.sesameware.domain.model.response.AuthMethod
import com.sesameware.smartyard_oem.databinding.FragmentSmsRegBinding

interface SmsRegDelegate {
    fun extendConfig(binding: FragmentSmsRegBinding, screen: SmsRegScreen)

    fun resendMethod(state: SmsRegState): String? = null
}

/** View-scoped extension API. Delegates must not retain the binding or screen. */
class SmsRegScreen(
    val lifecycleOwner: LifecycleOwner,
    val state: LiveData<SmsRegState>,
    val requestCode: (method: String, authMethodOnSuccess: AuthMethod) -> Unit
)

/** Persistent screen state, independent of any flavor's delivery policy. */
data class SmsRegState(
    val authMethod: AuthMethod = AuthMethod.SMS_CODE,
    val timerRunning: Boolean = true,
    val busy: Boolean = false,
    val codeRevision: Int = 0
) {
    val canRequestCode: Boolean get() = !timerRunning && !busy

    fun codeRequested(authMethodOnSuccess: AuthMethod?) = copy(
        authMethod = authMethodOnSuccess ?: authMethod,
        timerRunning = true,
        codeRevision = codeRevision + if (authMethodOnSuccess != null) 1 else 0
    )
}