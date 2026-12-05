package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.signature.ObjectKey
import com.sesameware.smartyard_oem.ui.common.player.CCTVPreview
import com.sesameware.domain.interactors.CCTVInteractor
import com.sesameware.smartyard_oem.ui.common.player.streamConfig
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import com.sesameware.smartyard_oem.BuildConfig
import com.sesameware.smartyard_oem.databinding.FragmentEntranceCameraBinding
import com.sesameware.smartyard_oem.ui.applyBottomNavInsetsToPadding
import com.sesameware.smartyard_oem.ui.common.player.CCTVPlayerManager
import com.sesameware.smartyard_oem.ui.main.MainActivity
import com.sesameware.smartyard_oem.ui.main.address.AddressViewModel
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.sharedViewModel
import timber.log.Timber

class EntranceCameraFragment : Fragment() {
    private var _binding: FragmentEntranceCameraBinding? = null
    private val binding get() = _binding!!

    private val args: EntranceCameraFragmentArgs by navArgs()
    private val viewModel by sharedViewModel<AddressViewModel>()
    private val playerManager: CCTVPlayerManager by inject()
    private val cctvInteractor: CCTVInteractor by inject()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentEntranceCameraBinding.inflate(inflater, container, false)
        binding.root.applyBottomNavInsetsToPadding()
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        enterFullscreen()
        activity?.volumeControlStream = AudioManager.STREAM_MUSIC
        bindViews()

        val camera = args.cameraConfig.camera ?: return
        val preview = CCTVPreview(camera)
        Glide.with(this).asBitmap().load(preview)
            .signature(ObjectKey(preview.cacheKey))
            .fitCenter().dontAnimate().diskCacheStrategy(DiskCacheStrategy.ALL)
            .into(binding.cameraPreview)

        viewLifecycleOwner.lifecycleScope.launch {
            val config = cctvInteractor.streamConfig(camera)
            playerManager.attach(
            lifecycleOwner = viewLifecycleOwner,
            playerView = binding.cctvPlayerView,
            config = config,
            muteButton = binding.muteWrapper,
            playerLogButton = binding.ivPlayerLog,
            progressBar = binding.mProgress,
            noStream = binding.ivNoStream,
            zoomLayout = binding.zlOnline,
            fragmentManager = childFragmentManager,
            playerLogContainerId = binding.entrancePlayerLogContainer.id
        )
            binding.ivPlayerLog.isVisible = BuildConfig.DEBUG
        }
    }

    private fun bindViews() {
        binding.ivBack.setOnClickListener { findNavController().popBackStack() }
        binding.tbOpen.setOnClickListener {
            Timber.d(
                "%s%s",
                "debug_dmm Opening door: domophoneId=${args.lock.domophoneId}, ",
                "doorId=${args.lock.doorId}"
            )
            runCatching { viewModel.openDoor(args.lock) }
            _binding?.tbOpen?.isClickable = false
            _binding?.root?.postDelayed(
                {
                    _binding?.tbOpen?.isChecked = false
                    _binding?.tbOpen?.isClickable = true
                },
                3000
            )
        }
    }

    private fun enterFullscreen() {
        (activity as? MainActivity)?.hideSystemUI()
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    @SuppressLint("SourceLockedOrientationActivity")
    private fun exitFullscreen() {
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        (activity as? MainActivity)?.showSystemUI()
        activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        _binding?.zlOnline?.resetZoom()
    }

    override fun onDestroyView() {
        playerManager.detach()
        Glide.with(this).clear(binding.cameraPreview)
        binding.cameraPreview.setImageDrawable(null)
        exitFullscreen()
        _binding = null
        super.onDestroyView()
    }
}
