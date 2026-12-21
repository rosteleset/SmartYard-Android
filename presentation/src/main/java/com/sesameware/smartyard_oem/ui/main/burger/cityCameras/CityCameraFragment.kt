@file:Suppress("DEPRECATION")

package com.sesameware.smartyard_oem.ui.main.burger.cityCameras

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.signature.ObjectKey
import com.sesameware.data.DataModule
import com.sesameware.domain.model.response.ProviderConfig
import com.sesameware.domain.model.response.CCTVYoutubeData
import com.sesameware.smartyard_oem.BuildConfig
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.databinding.FragmentCityCameraBinding
import com.sesameware.smartyard_oem.ui.applyBottomNavInsetsToMargin
import com.sesameware.smartyard_oem.ui.applyBottomNavInsetsToPadding
import com.sesameware.smartyard_oem.ui.common.player.CCTVPlayerManager
import com.sesameware.smartyard_oem.ui.common.player.CCTVPlayerView
import com.sesameware.smartyard_oem.ui.common.player.CCTVPreview
import com.sesameware.smartyard_oem.ui.main.ExitFullscreenListener
import com.sesameware.smartyard_oem.ui.main.MainActivity
import com.sesameware.smartyard_oem.ui.main.burger.cityCameras.adapters.CityCameraEventAdapter
import com.sesameware.smartyard_oem.ui.main.player.log.PlayerLogFragment
import com.sesameware.smartyard_oem.ui.removeBottomNavInsetsFromMargin
import com.sesameware.smartyard_oem.ui.showStandardAlert
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.sharedStateViewModel
import org.koin.java.KoinJavaComponent.injectOrNull
import org.threeten.bp.LocalDateTime

class CityCameraFragment : Fragment(), ExitFullscreenListener {
    private var _binding: FragmentCityCameraBinding? = null
    private val binding get() = _binding!!
    private val delegate: CityCameraDelegate? by injectOrNull(CityCameraDelegate::class.java)

    private val playerManager: CCTVPlayerManager by inject()
    private var playerView: CCTVPlayerView? = null
    private val viewModel: CityCamerasViewModel by sharedStateViewModel()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?): View {
        _binding = FragmentCityCameraBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (viewModel.isFullscreen.value == true) {
                    viewModel.setFullscreen(false)
                } else {
                    isEnabled = false
                    requireActivity().onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        bindViews()
        // Clear replayed state before observers become active on this new view.
        viewModel.clearCameraScreen()
        setupObservers()
        delegate?.extendConfig(binding, viewModel, viewLifecycleOwner)
    }

    private fun bindViews() {
        // The preview stays underneath the transport-only live overlay.
        binding.videoWrap.root.background = null
        binding.videoWrap.zlOnline.removeAllViews()
        playerView = CCTVPlayerView(requireContext())
        playerView?.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        playerView?.let { binding.videoWrap.zlOnline.addView(it) }

        binding.ivBack.setOnClickListener {
            this.findNavController().popBackStack()
        }

        binding.btnEvents.isVisible =
            DataModule.providerConfig.issuesVersion.lowercase() != ProviderConfig.ISSUES_VERSION_NONE
        binding.btnEvents.setOnClickListener {
            binding.btnEvents.isVisible = false
            binding.clEvents.isVisible = true
        }

        binding.btnRequestRecord.setOnClickListener {
            this.findNavController().navigate(R.id.action_cityCameraFragment_to_requestRecordFragment)
        }

        binding.videoWrap.mFullscreen.setOnClickListener {
            viewModel.isFullscreen.value?.let {
                viewModel.setFullscreen(!it)
            }
        }

        binding.cameraVideoContainer.clipToOutline = true

        binding.clParkingCard.setOnClickListener {
            val camera = viewModel.chosenCamera.value ?: return@setOnClickListener
            this.findNavController().navigate(
                CityCameraFragmentDirections.actionCityCameraFragmentToParkingFragment(
                    camera.id,
                    camera.name,
                    camera.latitude?.toFloat() ?: Float.NaN,
                    camera.longitude?.toFloat() ?: Float.NaN
                )
            )
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        binding.videoWrap.zlOnline.resetZoom()
    }

    override fun onResume() {
        super.onResume()
        (activity as? MainActivity)?.setExitFullscreenListener(this)
    }

    override fun onPause() {
        (activity as? MainActivity)?.clearExitFullscreenListener(this)
        super.onPause()
    }

    override fun onExitFullscreen() {
        if (viewModel.isFullscreen.value == true) {
            viewModel.setFullscreen(false)
        }
    }

    private fun setupObservers() {
        viewModel.chosenCamera.observe(
            viewLifecycleOwner
        ) { camera ->
            if (camera == null) {
                Glide.with(this).clear(binding.cameraPreview)
                binding.cameraPreview.setImageDrawable(null)
                viewModel.clearCameraScreen()
                return@observe
            }
            val preview = CCTVPreview(camera)
            Glide.with(this).asBitmap().load(preview)
                .signature(ObjectKey(preview.cacheKey))
                .fitCenter().dontAnimate().diskCacheStrategy(DiskCacheStrategy.ALL)
                .into(binding.cameraPreview)
            viewModel.loadCamera(camera)
            viewModel.getEvents(camera.id)

            val slash = camera.name.indexOf("/")
            if (0 < slash && slash < camera.name.length - 1) {
                binding.tvTitle.text = camera.name.substring(0, slash).trim()
                binding.tvTitleSub.text = camera.name.substring(slash + 1).trim()
            } else {
                binding.tvTitle.text = camera.name
                binding.tvTitleSub.text = ""
            }
            binding.tvFullscreenTitle.text = binding.tvTitle.text
        }

        viewModel.streamConfig.observe(viewLifecycleOwner) { config ->
            if (config == null) {
                playerManager.detach()
                binding.videoWrap.mMute.isVisible = false
                binding.videoWrap.ivNoStream.isVisible = false
                return@observe
            }
            playerView?.let { playerView ->
                with(binding.videoWrap) {
                    playerManager.attach(
                        lifecycleOwner = this@CityCameraFragment.viewLifecycleOwner,
                        playerView = playerView,
                        config = config,
                        muteButton = mMute,
                        progressBar = mProgress,
                        noStream = ivNoStream,
                        zoomLayout = zlOnline,
                        playerLogContainerId = playerLogContainer.id,
                        playerLogButton = ivPlayerLog,
                        fragmentManager = this@CityCameraFragment.childFragmentManager
                    )

                    ivPlayerLog.isVisible =
                        BuildConfig.DEBUG && this@CityCameraFragment.viewModel.isFullscreen.value == true
                }
            }
        }

        viewModel.chosenCamera.observe(viewLifecycleOwner) { bindParkingCard() }
        viewModel.parkingSummaries.observe(viewLifecycleOwner) { bindParkingCard() }

        viewModel.streamLoading.observe(viewLifecycleOwner) { loading ->
            if (loading) {
                binding.videoWrap.mProgress.isVisible = true
                binding.videoWrap.ivNoStream.isVisible = false
            } else if (viewModel.streamConfig.value == null) {
                binding.videoWrap.mProgress.isVisible = false
            }
        }
        viewModel.streamError.observe(viewLifecycleOwner) { error ->
            if (error != null) {
                binding.videoWrap.mProgress.isVisible = false
                binding.videoWrap.ivNoStream.isVisible = true
            }
        }
        viewModel.events.observe(viewLifecycleOwner) { events ->
            binding.btnEvents.isVisible = events.isNotEmpty() &&
                DataModule.providerConfig.issuesVersion.lowercase() != ProviderConfig.ISSUES_VERSION_NONE
            binding.clEvents.isVisible = events.isEmpty()
            binding.clEvents.applyBottomNavInsetsToPadding()
            if (events.isNotEmpty()) {
                binding.btnEvents.text = resources.getString(R.string.city_camera_events_count, events.size)
            }
            setupEventAdapter(events)
        }
        viewModel.eventsError.observe(viewLifecycleOwner) { error ->
            if (error != null) {
                showStandardAlert(requireContext(), getString(R.string.error),
                    error.localizedMessage ?: getString(R.string.error))
            }
        }

        viewModel.isFullscreen.observe(
            viewLifecycleOwner
        ) { fullscreen ->
            bindParkingCard()
            if (fullscreen) {
                setFullscreenMode()
            } else {
                setNormalMode()
            }
        }
    }

    // MotionScene leaves visibility to the camera data and animates the card out in fullscreen.
    private fun bindParkingCard() {
        val summary = viewModel.chosenCamera.value?.let { viewModel.parkingSummary(it) }
        binding.clParkingCard.isVisible = summary != null
        binding.clParkingCard.isEnabled = summary != null && viewModel.isFullscreen.value != true
        summary ?: return

        val isOld = summary.isOld(LocalDateTime.now())
        binding.tvParkingFree.text = summary.freeText(resources)
        binding.tvParkingFree.setTextColor(
            ContextCompat.getColor(requireContext(), if (isOld) R.color.no_accent else R.color.marker_parking)
        )
        binding.tvParkingUpdated.text = summary.updatedText(resources, LocalDateTime.now())
        binding.tvParkingOld.isVisible = isOld
    }

    private fun setupEventAdapter(events: List<CCTVYoutubeData>) {
        binding.rvEvents.clearOnScrollListeners()
        binding.llBottom.isVisible = false
        val llm = LinearLayoutManager(requireContext())
        binding.rvEvents.layoutManager = llm
        val adapter = CityCameraEventAdapter(events, CityCamerasViewModel.CHUNK_ITEM_COUNT) {
            val youtubeIntent = Intent(Intent.ACTION_VIEW, events[it].url.toUri())
            try {
                startActivity(youtubeIntent)
            } catch (e: ActivityNotFoundException) {
                showStandardAlert(requireContext(),
                    resources.getString(R.string.error),
                    resources.getString(R.string.city_camera_youtube_msg))
            }
        }
        binding.rvEvents.adapter = adapter
        binding.rvEvents.addOnScrollListener(object: RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)

                val i1 = llm.findFirstCompletelyVisibleItemPosition()
                val i2 = llm.findLastCompletelyVisibleItemPosition()

                if (i2 == events.size - 1 && i1 > 0) {
                    binding.ivArrowUp.visibility = View.VISIBLE
                    binding.tvScroll.text = resources.getString(R.string.city_camera_scroll_up)
                    binding.llBottom.visibility = View.VISIBLE
                } else {
                    if (i2 == adapter.currentSize() - 1 && adapter.currentSize() < events.size) {
                        binding.ivArrowUp.visibility = View.INVISIBLE
                        val diff = events.size - adapter.currentSize()
                        val more =
                            if (diff < CityCamerasViewModel.CHUNK_ITEM_COUNT) diff else CityCamerasViewModel.CHUNK_ITEM_COUNT
                        binding.tvScroll.text =
                            resources.getString(R.string.city_camera_load_more, more)
                        binding.llBottom.visibility = View.VISIBLE
                    } else {
                        binding.llBottom.visibility = View.INVISIBLE
                    }
                }
            }
        })

        binding.llBottom.setOnClickListener {
            if (adapter.currentSize() < events.size) {
                adapter.setCurrentSize(adapter.currentSize() + CityCamerasViewModel.CHUNK_ITEM_COUNT)
            } else {
                llm.scrollToPosition(0)
            }
            binding.llBottom.visibility = View.INVISIBLE
        }
    }

    private fun setFullscreenMode() {
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        (activity as? MainActivity)?.hideSystemUI()

        binding.cameraVideoContainer.setBackgroundColor(android.graphics.Color.BLACK)
        binding.cameraVideoContainer.clipToOutline = false
        binding.cameraVideoContainer.setPadding(0, 0, 0, 0)
        binding.videoWrap.mFullscreen.isSelected = true
        binding.videoWrap.ivPlayerLog.isVisible = BuildConfig.DEBUG && viewModel.isFullscreen.value == true

        binding.motionLayout.transitionToEnd()
        binding.videoWrap.zlOnline.resetZoom()
        binding.videoWrap.ivPlayerLog.applyBottomNavInsetsToMargin()
        binding.videoWrap.mMute.applyBottomNavInsetsToMargin()
        binding.videoWrap.mFullscreen.applyBottomNavInsetsToMargin()
    }

    @SuppressLint("SourceLockedOrientationActivity")
    private fun setNormalMode() {
        val logFragment = childFragmentManager.findFragmentByTag(PlayerLogFragment.TAG)
        if (logFragment != null && logFragment.isAdded && !logFragment.isHidden) {
            childFragmentManager.beginTransaction().hide(logFragment).commit()
        }

        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        (activity as? MainActivity)?.showSystemUI()
        activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding.cameraVideoContainer.background = ContextCompat.getDrawable(requireContext(), R.drawable.background_radius_video_clip)
        binding.cameraVideoContainer.clipToOutline = true
        binding.videoWrap.mFullscreen.isSelected = false
        binding.videoWrap.ivPlayerLog.isVisible = false

        binding.videoWrap.ivPlayerLog.removeBottomNavInsetsFromMargin()
        binding.videoWrap.mMute.removeBottomNavInsetsFromMargin()
        binding.videoWrap.mFullscreen.removeBottomNavInsetsFromMargin()

        binding.motionLayout.transitionToStart()
        binding.videoWrap.zlOnline.resetZoom()
    }

    override fun onDestroyView() {
        (activity as? MainActivity)?.clearExitFullscreenListener(this)
        activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        playerManager.detach()
        Glide.with(this).clear(binding.cameraPreview)
        binding.cameraPreview.setImageDrawable(null)
        playerView = null
        viewModel.clearCameraScreen()
        binding.rvEvents.clearOnScrollListeners()
        binding.rvEvents.adapter = null
        super.onDestroyView()
        _binding = null
    }
}
