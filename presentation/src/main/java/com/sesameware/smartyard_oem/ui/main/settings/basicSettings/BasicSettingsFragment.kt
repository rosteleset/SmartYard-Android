package com.sesameware.smartyard_oem.ui.main.settings.basicSettings

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.sesameware.data.DataModule
import com.sesameware.data.prefs.NightMode
import com.sesameware.domain.interfaces.NotificationChannelManager
import com.sesameware.domain.model.response.CCTVViewTypeType
import com.sesameware.smartyard_oem.BuildConfig
import com.sesameware.smartyard_oem.MessagingService
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.databinding.FragmentBasicSettingsBinding
import com.sesameware.smartyard_oem.ui.applyBottomNavInsetsToPadding
import com.sesameware.smartyard_oem.ui.common.sound.toPlayableUri
import com.sesameware.smartyard_oem.ui.firstCharacter
import com.sesameware.smartyard_oem.ui.main.settings.dialog.DialogChangeName
import com.sesameware.smartyard_oem.ui.main.settings.dialog.SelectThemeBottomSheetFragment
import com.sesameware.smartyard_oem.ui.reg.RegistrationActivity
import com.sesameware.smartyard_oem.ui.updateAllWidget
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.java.KoinJavaComponent.injectOrNull

class BasicSettingsFragment : Fragment() {
    private var _binding: FragmentBasicSettingsBinding? = null
    private val binding get() = _binding!!
    private val delegate: BasicSettingsDelegate?
        by injectOrNull(BasicSettingsDelegate::class.java)

    private val mViewModel by viewModel<BasicSettingsViewModel>()

    private var isRtl: Boolean = false

    private val ringtonePickerLauncher = registerSoundPickerLauncher(isCall = true)
    private val notificationPickerLauncher = registerSoundPickerLauncher(isCall = false)

    private fun registerSoundPickerLauncher(isCall: Boolean) =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val data = result.data ?: return@registerForActivityResult

            val pickedUri = IntentCompat.getParcelableExtra(
                data,
                RingtoneManager.EXTRA_RINGTONE_PICKED_URI,
                Uri::class.java
            )

            mViewModel.saveSound(pickedUri, isCall)
        }

    fun openSoundPicker(isCall: Boolean) {
        data class Config(
            val toneType: Int,
            val titleRes: Int,
            val defaultUri: Uri?,
            val savedUri: Uri?,
            val picker: ActivityResultLauncher<Intent>
        )

        val (toneType, titleRes, defaultUri, savedUri, picker) = if (isCall) {
            Config(
                RingtoneManager.TYPE_RINGTONE,
                R.string.choose_ringtone,
                Settings.System.DEFAULT_RINGTONE_URI,
                mViewModel.callSound.value?.toPlayableUri(),
                ringtonePickerLauncher
            )
        } else {
            Config(
                RingtoneManager.TYPE_NOTIFICATION,
                R.string.choose_notification_sound,
                Settings.System.DEFAULT_NOTIFICATION_URI,
                mViewModel.notificationSound.value?.toPlayableUri(),
                notificationPickerLauncher
            )
        }

        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, toneType)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, getString(titleRes))
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, defaultUri)
            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, savedUri)
        }

        picker.launch(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        childFragmentManager.setFragmentResultListener(
            REQUEST_NIGHT_MODE, this
        ) { _, bundle ->
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                bundle.getParcelable(NIGHT_MODE_VALUE, NightMode::class.java)
            } else {
                bundle.getParcelable(NIGHT_MODE_VALUE) as? NightMode
            } ?: return@setFragmentResultListener
            mViewModel.setNightMode(mode)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBasicSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    @SuppressLint("SetTextI18n")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        isRtl = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

        binding.scrollRoot.applyBottomNavInsetsToPadding()

        binding.ivBack.setOnClickListener {
            this.findNavController().popBackStack()
        }
        binding.cvExit.setOnClickListener {
            showDialog()
        }
        binding.swShowNotify.setOnCheckedChangeListener { _, isChecked ->
            mViewModel.setPushSetting(isChecked)
        }
        binding.sBalance.setOnCheckedChangeListener { _, isChecked ->
            mViewModel.setPushMoneySetting(isChecked)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            binding.tvNotificationSettings.setOnClickListener {
                showNotificationChannelSetup()
            }
        } else {
            binding.gSystemNotificationSettings.isVisible = false
            binding.gInAppNotificationSettings.isVisible = true

            configUserSoundControls(isCall = false)
        }

        configUserSoundControls(isCall = true)

        binding.tvTitleDomophone.setOnClickListener {
            if (binding.expandableLayoutNotif.isExpanded) {
                binding.expandableLayoutNotif.collapse()
                binding.tvTitleDomophone.setArrowDown()
            } else {
                binding.expandableLayoutNotif.expand()
                binding.tvTitleDomophone.setArrowUp()
            }
        }
        binding.swShowOnMap.isChecked = mViewModel.mPreferenceStorage.showCamerasOnMap
        binding.swShowOnMap.setOnCheckedChangeListener { _, isChecked ->
            mViewModel.saveShowOnMapPref(isChecked)
        }

        binding.tvTitleCameras.setOnClickListener {
            if (binding.expandableLayoutCameras.isExpanded) {
                binding.expandableLayoutCameras.collapse()
                binding.tvTitleCameras.setArrowDown()
            } else {
                binding.expandableLayoutCameras.expand()
                binding.tvTitleCameras.setArrowUp()
            }
        }

        binding.tvTitleSecurity.setOnClickListener {
            if (binding.expandableLayoutSecurity.isExpanded) {
                binding.expandableLayoutSecurity.collapse()
                binding.tvTitleSecurity.setArrowDown()
            } else {
                binding.expandableLayoutSecurity.expand()
                binding.tvTitleSecurity.setArrowUp()
            }
        }

        binding.ivNameEdit.setOnClickListener {
            val dialog = DialogChangeName()
            dialog.onSuccess = { mViewModel.refreshUserData() }
            dialog.show(parentFragmentManager, "")
        }
        mViewModel.logout.observe(
            viewLifecycleOwner
        ) {
            activity?.finish()
            val intent = Intent(requireContext(), RegistrationActivity::class.java)
            startActivity(intent)
            updateAllWidget(requireContext())
        }

        binding.llCameras.isVisible = (DataModule.providerConfig.cctvView == CCTVViewTypeType.USER_DEFINED)

        binding.tvTitleTheme.isVisible =
            requireContext().resources.getBoolean(R.bool.feature_night_mode_is_enabled)
        binding.tvTitleTheme.setOnClickListener {
            SelectThemeBottomSheetFragment().show(childFragmentManager, "DialogSelectThemeFragment")
        }

        mViewModel.userName.observe(
            viewLifecycleOwner
        ) {
            val text = if (DataModule.providerConfig.userHasLastName) {
                val patronymic = if (it.patronymic.isNotBlank()) "${it.patronymic}\n" else ""
                "${it.firstName}\n$patronymic${it.lastName}"
            } else {
                "${it.firstName} ${firstCharacter(it.patronymic)}"
            }
            binding.tvUserName.text = text
        }

        mViewModel.userPhone.observe(
            viewLifecycleOwner
        ) {
            if (it.isEmpty()) {
                binding.tvUserPhone.text = getString(R.string.phone_number_not_saved)
            } else {
                binding.tvUserPhone.text = it
            }
        }

        mViewModel.isPushSetting.observe(
            viewLifecycleOwner
        ) {
            binding.swShowNotify.isChecked = it
        }

        mViewModel.isPushMoneySetting.observe(
            viewLifecycleOwner
        ) {
            binding.sBalance.isChecked = it
        }

        binding.tvAppInfo.text = resources.getString(R.string.app_info,
            resources.getString(R.string.app_name),
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE,
            BuildConfig.FLAVOR_market,
            "${Build.MANUFACTURER} ${Build.MODEL}")

        delegate?.extendConfig(binding)
    }

    private fun configUserSoundControls(isCall: Boolean) {
        val onClickListener = View.OnClickListener { openSoundPicker(isCall = isCall) }

        val (titleView, nameView) = if (isCall) { binding.tvCallSound to binding.tvCallSoundName }
            else { binding.tvNotificationSound to binding.tvNotificationSoundName }
        val nameState = if (isCall) mViewModel.callName else mViewModel.notificationName
        titleView.setOnClickListener(onClickListener)
        nameView.setOnClickListener(onClickListener)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                nameState.collect { name ->
                    if (name.isNotBlank()) {
                        nameView.text = name
                    }
                }
            }
        }

        val (vibeTitle, vibeSwitch) = if (isCall) { binding.tvCallVibration to binding.swCallVibration }
            else { binding.tvNotificationVibration to binding.swNotificationVibration }
        vibeTitle.isEnabled = mViewModel.vibrationAvailable
        vibeSwitch.isEnabled = mViewModel.vibrationAvailable
        vibeSwitch.setOnClickListener { 
            mViewModel.toggleVibration(isCall)
        }
        val vibrateState = if (isCall) { mViewModel.vibrateCalls } else { mViewModel.vibrateNotifications }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                vibrateState.collect { vibeSwitch.isChecked = it }
            }
        }
    }

    private fun TextView.setArrowDown() {
        setArrow(this, R.drawable.ic_arrow_bottom)
    }

    private fun TextView.setArrowUp() {
        setArrow(this, R.drawable.ic_arrow_top)
    }

    private fun setArrow(tv: TextView, @DrawableRes arrowRes: Int) {
        val arrow = ContextCompat.getDrawable(requireContext(), arrowRes)
        tv.setCompoundDrawablesWithIntrinsicBounds(
            if (isRtl) arrow else null, null,
            if (!isRtl) arrow else null, null,
        )
        tv.invalidate()
    }

    private fun showDialog() {
        val builder: AlertDialog.Builder = AlertDialog.Builder(context, R.style.AlertDialogStyle)
        builder
            .setTitle(R.string.setting_dialog_exit_caption)
            .setMessage(R.string.setting_dialog_exit_caption_msg)
            .setPositiveButton(resources.getString(R.string.setting_dialog_exit_yes)) { _, _ ->
                mViewModel.logout(requireContext())
            }
            .setNegativeButton(resources.getString(R.string.setting_dialog_exit_no)) { _, _ ->
                return@setNegativeButton
            }.show()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun showNotificationChannelSetup() {
        val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, requireContext().applicationContext.packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, NotificationChannelManager.CHANNEL_INBOX_ID)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {

        }
    }

    companion object {
        const val REQUEST_NIGHT_MODE = "RequestNightMode"
        const val NIGHT_MODE_VALUE = "NightModeValue"
    }
}
