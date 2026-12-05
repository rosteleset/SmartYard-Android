package com.sesameware.smartyard_oem.ui.reg.sms

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.provider.Settings.Secure
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.sesameware.domain.model.ErrorStatus
import com.sesameware.domain.model.response.AuthMethod
import com.sesameware.smartyard_oem.EventObserver
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.databinding.FragmentSmsRegBinding
import com.sesameware.smartyard_oem.checkAndRegisterPushToken
import com.sesameware.smartyard_oem.eventHandler
import com.sesameware.smartyard_oem.getColorCompat
import com.sesameware.smartyard_oem.hideKeyboardOnImeAction
import com.sesameware.smartyard_oem.ui.applyBottomNavInsetsToPadding
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.java.KoinJavaComponent.injectOrNull

/**
 * @author Nail Shakurov
 * Created on 2020-02-04.
 */
class SmsRegFragment : Fragment() {
    private var _binding: FragmentSmsRegBinding? = null
    private val binding get() = _binding!!
    private val delegate: SmsRegDelegate? by injectOrNull(SmsRegDelegate::class.java)

    private var phoneNumber: String = ""

    private val mViewModel by viewModel<SmsRegViewModel>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSmsRegBinding.inflate(inflater, container, false)
        binding.root.applyBottomNavInsetsToPadding()
        return binding.root
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callback: OnBackPressedCallback =
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    this@SmsRegFragment.findNavController()
                        .navigate(R.id.action_smsRegFragment_to_numberRegFragment)
                }
            }
        requireActivity().onBackPressedDispatcher.addCallback(this, callback)
    }

    @SuppressLint("HardwareIds")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        mViewModel.confirmError.observe(
            viewLifecycleOwner,
            EventObserver {
                toggleError(
                    true,
                    R.string.reg_sms_error_code
                )
                togglePinLineColor(true)
            }
        )
        mViewModel.sendPhoneError.observe(
            viewLifecycleOwner,
            EventObserver {
                if (it.status == ErrorStatus.BAD_RESPONSE) {
                    toggleError(true, R.string.send_sms_error_code)
                } else {
                    toggleError(true, it.status.messageId)
                }
            }
        )

        requireNotNull(arguments).run {
            phoneNumber = requireNotNull(getString(KEY_PHONE_NUMBER))
            mViewModel.initialize(AuthMethod.getType(getString(KEY_AUTH_METHOD) ?: ""))
        }


        binding.tvCorrectNumberTel.setOnClickListener {
            this.findNavController().navigate(R.id.action_smsRegFragment_to_numberRegFragment)
        }

        binding.ivBack.setOnClickListener {
            this.findNavController().navigate(R.id.action_smsRegFragment_to_numberRegFragment)
        }

        binding.pin.focus()

        binding.pin.addTextChangedListener {
            togglePinLineColor(false)
            toggleError(false)
        }
        binding.pin.setOnClickListener {
            eventHandler(binding.pin, requireContext())
        }
        binding.pin.setOnPinEnteredListener {
            val androidId = Secure.getString(requireContext().contentResolver, Secure.ANDROID_ID)
            mViewModel.confirmCode(androidId, phoneNumber, it.toString())
        }

        binding.btnResendCode.setOnClickListener {
            toggleError(false)
            val androidId = Secure.getString(requireContext().contentResolver, Secure.ANDROID_ID)
            mViewModel.resendCode(
                phoneNumber, androidId,
                delegate?.resendMethod(requireNotNull(mViewModel.state.value))
            )
        }

        mViewModel.time.observe(
            viewLifecycleOwner
        ) { time ->
            binding.tvTimer.text = getString(R.string.reg_sms_send_code_repeat, time)
        }

        var renderedRevision = 0
        mViewModel.state.observe(viewLifecycleOwner) { state ->
            binding.tvTimer.isVisible = state.timerRunning
            binding.btnResendCode.isVisible = !state.timerRunning
            binding.btnResendCode.isEnabled = state.canRequestCode
            binding.pin.isEnabled = !state.busy
            binding.tvTel.text = getString(
                if (state.authMethod == AuthMethod.FLASH_CALL) R.string.reg_flash_call_code_tel
                else R.string.reg_sms_code_tel,
                phoneNumber
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (state.authMethod == AuthMethod.FLASH_CALL) binding.pin.setAutofillHints(null)
                else binding.pin.setAutofillHints("smsOTPCode")
            }
            if (renderedRevision != state.codeRevision) {
                renderedRevision = state.codeRevision
                binding.pin.text?.clear()
                toggleError(false)
                togglePinLineColor(false)
            }
        }
        mViewModel.authenticated.observe(viewLifecycleOwner, EventObserver {
            findNavController().navigate(SmsRegFragmentDirections.actionSmsRegFragmentToAppealFragment())
            mViewModel.checkAndRegisterPushToken(requireContext().applicationContext)
        })

        delegate?.extendConfig(binding, SmsRegScreen(viewLifecycleOwner, mViewModel.state) { method, authMethod ->
            toggleError(false)
            val androidId = Secure.getString(requireContext().contentResolver, Secure.ANDROID_ID)
            mViewModel.resendCode(phoneNumber, androidId, method, authMethod)
        })
        binding.pin.hideKeyboardOnImeAction()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun togglePinLineColor(error: Boolean) {
        if (error) {
            binding.pin.setPinLineColors(ColorStateList.valueOf(resources.getColorCompat(R.color.negative)))
        } else {
            binding.pin.setPinLineColors(ColorStateList.valueOf(resources.getColorCompat(android.R.color.black)))
        }
    }

    private fun toggleError(error: Boolean, @StringRes resId: Int? = null) {
        binding.tvError.isInvisible = !error
        if (error) {
            resId?.let { id ->
                binding.tvError.setText(id)
            }
        }
    }

    companion object {
        const val KEY_PHONE_NUMBER = "phone_number"
        const val KEY_AUTH_METHOD = "method"
    }
}
