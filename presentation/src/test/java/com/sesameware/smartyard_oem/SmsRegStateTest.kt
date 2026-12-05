package com.sesameware.smartyard_oem

import com.sesameware.domain.model.response.AuthMethod
import com.sesameware.smartyard_oem.ui.reg.sms.SmsRegDelegate
import com.sesameware.smartyard_oem.ui.reg.sms.SmsRegState
import org.junit.Assert.*
import org.junit.Test

class SmsRegStateTest {
    @Test fun requestsRequireExpiredTimerAndIdleState() {
        assertFalse(SmsRegState().canRequestCode)
        val ready = SmsRegState(authMethod = AuthMethod.FLASH_CALL, timerRunning = false)
        assertTrue(ready.canRequestCode)
        assertFalse(ready.copy(busy = true).canRequestCode)
        assertFalse(ready.codeRequested(null).canRequestCode)
    }

    @Test fun successfulDeliveryChangeRestartsCountdownAndInvalidatesOldCode() {
        val flashCall = SmsRegState(authMethod = AuthMethod.FLASH_CALL, timerRunning = false)
        val sms = flashCall.codeRequested(AuthMethod.SMS_CODE)
        assertEquals(AuthMethod.SMS_CODE, sms.authMethod)
        assertEquals(1, sms.codeRevision)
        assertTrue(sms.timerRunning)
        assertEquals(AuthMethod.FLASH_CALL, flashCall.codeRequested(null).authMethod)
        assertEquals(sms.codeRevision, sms.codeRequested(null).codeRevision)
    }

    @Test fun defaultDelegateNeverOverridesBackendMethod() {
        val delegate = object : SmsRegDelegate {
            override fun extendConfig(
                binding: com.sesameware.smartyard_oem.databinding.FragmentSmsRegBinding,
                screen: com.sesameware.smartyard_oem.ui.reg.sms.SmsRegScreen
            ) = Unit
        }
        AuthMethod.values().forEach { assertNull(delegate.resendMethod(SmsRegState(authMethod = it))) }
    }
}
