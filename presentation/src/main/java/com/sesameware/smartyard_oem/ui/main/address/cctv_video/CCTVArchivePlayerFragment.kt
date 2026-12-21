package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.exoplayer2.ui.AspectRatioFrameLayout
import com.google.android.exoplayer2.ui.PlayerView
import com.sesameware.data.DataModule
import com.sesameware.lib.TimeInterval
import com.sesameware.smartyard_oem.EventObserver
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.clamp
import com.sesameware.smartyard_oem.databinding.FragmentCctvArchivePlayerBinding
import com.sesameware.smartyard_oem.removeTrailingZeros
import com.sesameware.smartyard_oem.show
import com.sesameware.smartyard_oem.ui.animationFadeInFadeOut
import com.sesameware.smartyard_oem.ui.applyBottomNavInsetsToMargin
import com.sesameware.smartyard_oem.ui.main.ExitFullscreenListener
import com.sesameware.smartyard_oem.ui.main.MainActivity
import com.sesameware.smartyard_oem.ui.main.UserInteractionListener
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.adapters.TimeFragmentButtonsAdapter
import com.sesameware.smartyard_oem.ui.common.player.BaseCCTVPlayer
import com.sesameware.smartyard_oem.ui.common.player.DefaultCCTVPlayer
import com.sesameware.smartyard_oem.ui.removeBottomNavInsetsFromMargin
import com.sesameware.smartyard_oem.ui.showStandardAlert
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.threeten.bp.format.DateTimeFormatter
import timber.log.Timber

open class CCTVArchivePlayerFragment : Fragment(), UserInteractionListener, ExitFullscreenListener {
    private var _binding: FragmentCctvArchivePlayerBinding? = null
    protected val binding get() = _binding!!
    private var adapter: TimeFragmentButtonsAdapter? = null

    private var mPlayer: DefaultCCTVPlayer? = null
    private var playbackController: ArchivePlaybackController? = null

    private val mDateFormatter = DateTimeFormatter.ofPattern("dd.MM.yy")
    private val mViewModel by viewModel<CCTVArchivePlayerViewModel>()
    private var mCurrentPlaybackData: CCTVArchivePlayerViewModel.PlayerIntervalChangeData? = null

    //для полноэкранного режима
    private var lpContentWrap: ViewGroup.LayoutParams? = null
    private var lpVideoWrap: ViewGroup.LayoutParams? = null
    private var lpRangeSlider: ViewGroup.LayoutParams? = null
    private var videoWrapAspectRatio = 0f
    private var playerResizeMode: Int = 0
    private var areVideoControllersShown = false
    private val hideVideoControllersHandler = Handler(Looper.getMainLooper())
    private val hideVideoControllersRunnable = Runnable {
        hideVideoControllers()
    }
    private var audioEnabled: Boolean = false
    private var isFullscreen = false
    private val fullscreenAnimator = FullscreenBoundsAnimator()
    private var fullscreenBackCallback: OnBackPressedCallback? = null
    private var originalOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    private var normalVideoBackground: Drawable? = null

    //список временных интервалов архива, которые есть на сервере, внутри выбранного пользователем интервала просмотра архива
    private var archiveRanges = mutableListOf<TimeInterval>()

    private val args: CCTVArchivePlayerFragmentArgs by navArgs()
    private val dayRanges by lazy { args.dayRanges.toList() }
    private val chosenDate by lazy { args.selectedDate }
    private val chosenCamera by lazy { args.selectedCamera }

    private fun generateArchiveRanges() {
        archiveRanges.clear()

        mCurrentPlaybackData?.interval?.run {
            val rangeFrom = this.from
            val rangeTo = this.to

            //ищем пересечения с интервалами из архива
            dayRanges.forEach { range ->
                if ((rangeFrom < range.endDate) && (range.startDate < rangeTo)) {
                    val intersectionLeft = if (rangeFrom > range.startDate) rangeFrom else range.startDate
                    val intersectionRight = if (rangeTo < range.endDate) rangeTo else range.endDate
                    archiveRanges.add(
                        TimeInterval(
                            intersectionLeft,
                            intersectionRight,
                            DataModule.serverTz
                        )
                    )
                }
            }
        }

        mViewModel.setAvailableRanges(dayRanges)
        binding.rangePlayer.setAvailableIntervals(mCurrentPlaybackData?.interval, archiveRanges)
        //rangePlayer.setBarHeight(2.dpToPx())
    }

    private fun generateTrimmerRanges(interval: TimeInterval) {
        val trimmerRanges = mutableListOf<TimeInterval>()
        val rangeFrom = interval.from
        val rangeTo = interval.to

        //ищем пересечения с интервалами из архива
        dayRanges.forEach { range ->
            if ((rangeFrom < range.endDate) && (range.startDate < rangeTo)) {
                val intersectionLeft = if (rangeFrom > range.startDate) rangeFrom else range.startDate
                val intersectionRight = if (rangeTo < range.endDate) rangeTo else range.endDate
                trimmerRanges.add(
                    TimeInterval(
                        intersectionLeft,
                        intersectionRight,
                        DataModule.serverTz
                    )
                )
            }
        }

        binding.rangeTrimmer.setAvailableIntervals(interval, trimmerRanges)
    }

    //позиционирование в указанную временную точку в миллисекундах внутри интервала
    private fun playerSeekTo(ms: Long) {
        Timber.d("__Q__  call  playerSeekTo = $ms")

        if (archiveRanges.isEmpty() || mPlayer == null) return

        playbackController?.seek(ms)
    }

    //текущая позиция видео в миллисекундах внутри интервала
    private fun playerCurrentPosition(): Long {
        return mViewModel.playbackState.value?.positionMs ?: 0L
    }

    //общая длительность интервала
    private fun playerDuration(): Long {
        return (mCurrentPlaybackData?.interval?.durationInMs ?: 0)
    }

    companion object {
        private const val MAX_SPEED_UP_VALUE = 16.0
        private const val MIN_SPEED_DOWN_VALUE = 0.25

        const val INACTIVE_PERIOD_MS = 5_000L  //период бездествия пользователя в миллисекундах, спустя который скрываются видео контроллеры
    }

    override fun onUserInteraction() {
        if (isFullscreen) {
            resetInactiveTimer()
        }
    }

    private fun resetInactiveTimer() {
        hideVideoControllersHandler.removeCallbacks(hideVideoControllersRunnable)
        hideVideoControllersHandler.postDelayed(hideVideoControllersRunnable, INACTIVE_PERIOD_MS)
    }

    private fun hideVideoControllers() {
        if (isFullscreen) {
            binding.contentWrap.visibility = View.GONE
            binding.mFullScreens.visibility = View.GONE
            binding.tvFullscreenTitle.isVisible = false
            binding.mMute.isVisible = false
            areVideoControllersShown = false
        }
    }

    private fun showVideoControllers() {
        if (isFullscreen) {
            binding.contentWrap.visibility = View.VISIBLE
            binding.mFullScreens.visibility = View.VISIBLE
            binding.tvFullscreenTitle.isVisible = true
            binding.mMute.isVisible = audioEnabled
            areVideoControllersShown = true
            resetInactiveTimer()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        (activity as? MainActivity)?.setUserInteractionListener(this)
        _binding = FragmentCctvArchivePlayerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onDestroyView() {
        fullscreenAnimator.finish()
        (activity as? MainActivity)?.clearExitFullscreenListener(this)
        if (isFullscreen) {
            activity?.requestedOrientation = originalOrientation
            (activity as? MainActivity)?.showSystemUI()
        }
        activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        (activity as? MainActivity)?.setUserInteractionListener(null)
        hideVideoControllersHandler.removeCallbacks(hideVideoControllersRunnable)
        playbackController?.detach()
        playbackController = null
        maskJobs.values.forEach { it.cancel() }
        maskJobs.clear()
        binding.rangePlayer.setMaskImages(emptyList())
        binding.rangeTrimmer.setMaskImages(emptyList())
        binding.rvTimeFragmentButtons.adapter = null
        adapter = null
        isFullscreen = false
        fullscreenBackCallback = null
        normalVideoBackground = null
        _binding = null
        super.onDestroyView()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        mViewModel.initialize(chosenCamera)
        playbackController = ArchivePlaybackController(
            viewLifecycleOwner.lifecycleScope,
            mViewModel::resolveArchiveSource,
            mViewModel::onPlaybackState,
            mViewModel::showGlobalError,
            mViewModel.playbackState.value ?: ArchivePlaybackController.State(),
            requiresFreshHlsUrl = mViewModel.requiresFreshHlsUrl
        )
        setupUi()
        setupObserve()
        additionalSetup()
    }

    protected open fun additionalSetup() {}

    override fun onResume() {
        super.onResume()
        (activity as? MainActivity)?.setExitFullscreenListener(this)
        if (isFullscreen) resetInactiveTimer()
    }

    override fun onPause() {
        fullscreenAnimator.finish()
        hideVideoControllersHandler.removeCallbacks(hideVideoControllersRunnable)
        (activity as? MainActivity)?.clearExitFullscreenListener(this)
        super.onPause()
    }

    override fun onExitFullscreen() {
        if (isFullscreen && _binding != null) changeFullscreen(false)
    }

    private fun changeFullscreen(fullscreen: Boolean) {
        if (_binding == null || isFullscreen == fullscreen) return
        isFullscreen = fullscreen
        fullscreenBackCallback?.isEnabled = fullscreen
        fullscreenAnimator.animate(
            root = binding.root,
            video = binding.videoWrap,
            surface = binding.mPlayerView.videoSurfaceView as? android.view.SurfaceView,
            window = activity?.window,
            enabled = isResumed,
            awaitFrame = { ready ->
                val player = binding.mPlayerView.player
                val listener = object : com.google.android.exoplayer2.Player.Listener {
                    override fun onRenderedFirstFrame() = ready()
                }
                player?.addListener(listener)
                val cancel: () -> Unit = { player?.removeListener(listener) }
                cancel
            },
            changeLayout = {
                hideVideoControllersHandler.removeCallbacks(hideVideoControllersRunnable)
                if (fullscreen) setFullscreenMode() else setNormalMode()
            }
        )
    }

    private fun setFullscreenMode() {
        originalOrientation = requireActivity().requestedOrientation
        lpContentWrap = ConstraintLayout.LayoutParams(binding.contentWrap.layoutParams as ConstraintLayout.LayoutParams)

        lpVideoWrap = binding.videoWrap.layoutParams
        (binding.videoWrap.parent as ViewGroup).removeView(binding.videoWrap)
        videoWrapAspectRatio = binding.videoWrap.aspectRatio
        binding.videoWrap.setAspectRatio(0f)
        binding.clVideoPlayback.addView(binding.videoWrap, 1)

        moveRangeSliderToMainActivity()

        removeTrimAndMainAction()

        //скрываем ненужные элементы
        binding.imageView.visibility = View.INVISIBLE
        binding.ivBack.visibility = View.INVISIBLE
        binding.tvTitle.visibility = View.INVISIBLE
        binding.tvFullscreenTitle.isVisible = true
        (activity as? MainActivity)?.hideSystemUI()

        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding.contentWrap.background = null
        binding.contentWrap.clipToOutline = false
        binding.videoWrap.clipToOutline = false
        binding.videoWrap.setBackgroundColor(Color.BLACK)
        binding.svContentWrap.background = null
        binding.flVideoPlayback.setBackgroundColor(Color.BLACK)
        binding.llControls.background = ColorDrawable(Color.parseColor("#77000000"))

        playerResizeMode = binding.mPlayerView.resizeMode
        binding.mPlayerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        binding.mFullScreens.isSelected = true

        val lp2 = binding.videoWrap.layoutParams as ConstraintLayout.LayoutParams
        lp2.width = ConstraintLayout.LayoutParams.MATCH_PARENT
        lp2.height = ConstraintLayout.LayoutParams.MATCH_PARENT
        lp2.setMargins(0, 0, 0, 0)
        lp2.marginStart = 0
        lp2.marginEnd = 0
        lp2.topToTop = R.id.clVideoPlayback
        lp2.bottomToBottom = R.id.clVideoPlayback
        lp2.startToStart = R.id.clVideoPlayback
        lp2.endToEnd = R.id.clVideoPlayback
        binding.videoWrap.layoutParams = lp2
        binding.videoWrap.requestLayout()

        val lp = (binding.contentWrap.layoutParams as ConstraintLayout.LayoutParams)
        lp.topToBottom = ConstraintLayout.LayoutParams.UNSET
        lp.startToStart = R.id.clVideoPlayback
        lp.endToEnd = R.id.clVideoPlayback
        lp.bottomToBottom = R.id.clVideoPlayback
        lp.height = ConstraintLayout.LayoutParams.WRAP_CONTENT
        binding.contentWrap.layoutParams = lp
        binding.contentWrap.requestLayout()
        (binding.mPlayerView.parent as TouchInterceptorZoomLayout).resetZoom()

        binding.panelPlay.applyBottomNavInsetsToMargin()

        adapter?.setFullscreen(true)
        binding.tvSpeedUp.setTextColor(ContextCompat.getColor(requireContext(), R.color.on_filled))
        binding.tvSpeedDown.setTextColor(ContextCompat.getColor(requireContext(), R.color.on_filled))
        binding.btnPlay.background = ContextCompat.getDrawable(requireContext(), R.drawable.ic_cctv_p_button_fs)

        areVideoControllersShown = true
        resetInactiveTimer()

        binding.rangePlayer.setupRV(requireContext())
    }

    protected open fun moveRangeSliderToMainActivity() {
        lpRangeSlider = FrameLayout.LayoutParams(binding.rangePlayer.layoutParams as FrameLayout.LayoutParams)
        (binding.rangePlayer.parent as ViewGroup).removeView(binding.rangePlayer)
        binding.llControls.addView(binding.rangePlayer, 0)
    }

    protected open fun removeTrimAndMainAction() {
        (binding.panelTrim.parent as ViewGroup).removeView(binding.panelTrim)
        (binding.btnMainAction.parent as ViewGroup).removeView(binding.btnMainAction)
    }

    @SuppressLint("SourceLockedOrientationActivity")
    private fun setNormalMode() {
        // Orientation is not a mode flag: the system/flavor may already be portrait.
        if (lpVideoWrap != null) {
            binding.contentWrap.visibility = View.VISIBLE
            binding.mFullScreens.visibility = View.VISIBLE
            activity?.requestedOrientation = originalOrientation
            binding.mMute.isVisible = audioEnabled
            areVideoControllersShown = true

            (binding.videoWrap.parent as ViewGroup).removeView(binding.videoWrap)
            if (videoWrapAspectRatio > 0f) binding.videoWrap.setAspectRatio(videoWrapAspectRatio)
            binding.llControls.addView(binding.videoWrap, 0)

            moveRangeSliderBackToFragment()

            addTrimAndMainAction()

            binding.panelPlay.removeBottomNavInsetsFromMargin()

            //показываем скрытые элементы
            binding.imageView.visibility = View.VISIBLE
            binding.ivBack.visibility = View.VISIBLE
            binding.tvTitle.visibility = View.VISIBLE
            binding.tvFullscreenTitle.isVisible = false
            (activity as? MainActivity)?.showSystemUI()
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

            binding.contentWrap.clipToOutline = true
            binding.videoWrap.clipToOutline = true
            binding.videoWrap.background = normalVideoBackground
            binding.contentWrap.background = ContextCompat.getDrawable(requireContext(), R.drawable.background_dialog)
            binding.svContentWrap.background =
                ColorDrawable(ContextCompat.getColor(requireContext(), R.color.dialog_background))
            binding.flVideoPlayback.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.dialog_background))
            binding.llControls.background =
                ColorDrawable(ContextCompat.getColor(requireContext(), R.color.dialog_background))

            binding.mPlayerView.resizeMode = playerResizeMode
            binding.mFullScreens.isSelected = false

            //возвращаем дефолтные layouts
            binding.videoWrap.layoutParams = lpVideoWrap
            binding.videoWrap.requestLayout()

            setRangeSliderLayoutParams()

            binding.contentWrap.layoutParams = lpContentWrap
            binding.contentWrap.requestLayout()
            (binding.mPlayerView.parent as TouchInterceptorZoomLayout).resetZoom()

            adapter?.setFullscreen(false)
            binding.tvSpeedUp.setTextColor(ContextCompat.getColor(requireContext(), R.color.no_accent))
            binding.tvSpeedDown.setTextColor(ContextCompat.getColor(requireContext(), R.color.no_accent))
            binding.btnPlay.background = ContextCompat.getDrawable(requireContext(), R.drawable.ic_cctv_p_button)

            binding.rangePlayer.setupRV(requireContext())
        }
    }

    protected open fun moveRangeSliderBackToFragment() {
        (binding.rangePlayer.parent as ViewGroup).removeView(binding.rangePlayer)
        binding.videoWrap.addView(binding.rangePlayer, 2)
    }

    protected open fun setRangeSliderLayoutParams() {
        binding.rangePlayer.layoutParams = lpRangeSlider
        binding.rangePlayer.requestLayout()
    }

    protected open fun addTrimAndMainAction() {
        binding.llControls.addView(binding.panelTrim)
        binding.llControls.addView(binding.btnMainAction)
    }

    private fun setupUi() {
        val context = requireContext()
        binding.contentWrap.clipToOutline = true
        binding.videoWrap.clipToOutline = true
        normalVideoBackground = binding.videoWrap.background
        fullscreenBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = onExitFullscreen()
        }.also { requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, it) }

        binding.ivBack.setOnClickListener {
            this.findNavController().popBackStack()
        }
        binding.mFullScreens.setOnClickListener {
            changeFullscreen(!isFullscreen)
        }

        binding.mMute.setOnClickListener {
            val isMuted = mPlayer?.isMuted != false
            setMute(!isMuted)
        }
        binding.tvTitle.text = getString(R.string.cctv_video_from_date, chosenDate.format(mDateFormatter))
        binding.tvFullscreenTitle.text = binding.tvTitle.text
        adapter = TimeFragmentButtonsAdapter(
            chosenDate, dayRanges,
            { mViewModel.changePlayerInterval(it) },
            { mViewModel.positionItemRecyclerViewInterval(it) }
        )
        adapter?.select(
            mViewModel.positionRecyclerViewInterval.value ?: 0
        )
        binding.rvTimeFragmentButtons.let {
            it.layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
            it.addItemDecoration(
                DividerItemDecoration(context, DividerItemDecoration.HORIZONTAL).apply {
                    setDrawable(ContextCompat.getDrawable(requireContext(), R.drawable.divider_empty) as Drawable)
                }
            )
            it.adapter = adapter
            toggleMainActionVisibility(adapter?.itemCount ?: 0)
        }
        binding.btnPlay.setOnClickListener { mViewModel.toggleVideoPlay() }
        binding.tvSpeedDown.setOnClickListener { mViewModel.changeSpeed(0.5) }
        binding.tvSpeedUp.setOnClickListener { mViewModel.changeSpeed(2.0) }
        binding.btnMainAction.setOnClickListener { mViewModel.pressMainButton(context) }
        binding.btnToPlayMode.setOnClickListener { mViewModel.changeUIMode(CCTVArchivePlayerViewModel.UiMode.Play) }
        binding.btnStepPlus.setOnClickListener {
            binding.rangeTrimmer.slider.interval?.let { mViewModel.changeTrimmerIntervalTo(15 * 60, it) }
        }
        binding.btnStepMinus.setOnClickListener {
            binding.rangeTrimmer.slider.interval?.let { mViewModel.changeTrimmerIntervalTo(-15 * 60, it) }
        }
        binding.rangePlayer.slider.run {
            setCurrentDate(chosenDate)
            setSeekChangeListener { progress ->
                playerSeekTo((playerDuration() * progress).toLong())
            }
        }
        binding.rangeTrimmer.slider.run {
            setCurrentDate(chosenDate)
            setSelectionChangeListener { from, to ->
                mViewModel.saveCurrentSelection(TimeInterval(from, to, DataModule.serverTz))
            }
            setTrimMoveListener { progress ->
                interval?.let { mViewModel.downloadThumbAt(progress, it) }
            }
        }
    }

    protected open fun toggleMainActionVisibility(itemCount: Int) {
        binding.btnMainAction.isVisible = itemCount > 0
    }

    private val maskJobs = mutableMapOf<Boolean, kotlinx.coroutines.Job>()
    private var previewBatchId = 0

    // Do not log exception messages: Glide may include signed URLs in them.
    private fun previewFailureTypes(error: Throwable?): String {
        val glideError = generateSequence(error) { it.cause }.take(8)
            .filterIsInstance<com.bumptech.glide.load.engine.GlideException>().firstOrNull()
        return glideError?.rootCauses?.joinToString { cause ->
            "${cause.javaClass.simpleName}@${cause.stackTrace.firstOrNull()}"
        } ?: generateSequence(error) { it.cause }.take(8)
            .joinToString(" -> ") { it.javaClass.simpleName }
    }

    private fun <T : Any> previewListener(identity: String) =
        object : com.bumptech.glide.request.RequestListener<T> {
            override fun onLoadFailed(
                e: com.bumptech.glide.load.engine.GlideException?, model: Any?,
                target: com.bumptech.glide.request.target.Target<T>, isFirstResource: Boolean
            ): Boolean {
                Timber.tag("CCTVArchivePreview").w("GLIDE failed %s roots=%s", identity, previewFailureTypes(e))
                return false
            }

            override fun onResourceReady(
                resource: T, model: Any, target: com.bumptech.glide.request.target.Target<T>,
                dataSource: com.bumptech.glide.load.DataSource, isFirstResource: Boolean
            ): Boolean {
                val size = when (resource) {
                    is Bitmap -> "${resource.width}x${resource.height}"
                    is Drawable -> "${resource.intrinsicWidth}x${resource.intrinsicHeight}"
                    else -> "unknown"
                }
                Timber.tag("CCTVArchivePreview").d("GLIDE ready %s source=%s size=%s", identity, dataSource, size)
                return false
            }
        }

    private fun loadMaskImagesWithGlide(urls: List<com.sesameware.smartyard_oem.ui.common.player.CCTVPreview>, trim: Boolean, onLoaded: (List<Bitmap?>) -> Unit) {
        val batch = ++previewBatchId
        val mode = if (trim) "Trim" else "Play"
        Timber.tag("CCTVArchivePreview").d("MASK batch=%s mode=%s count=%s replacing=%s", batch, mode, urls.size, maskJobs[trim]?.isActive)
        maskJobs.remove(trim)?.cancel()
        val requests = Glide.with(requireContext().applicationContext)
        maskJobs[trim] = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val bitmaps = withContext(Dispatchers.IO) {
                    urls.mapIndexed { index, model ->
                        val identity = "batch=$batch mode=$mode index=$index camera=${model.camera.id} timestampMs=${model.timestampMs} key=${model.cacheKey.take(12)}"
                        val started = android.os.SystemClock.elapsedRealtime()
                        Timber.tag("CCTVArchivePreview").d("MASK start %s", identity)
                        val target = requests.asBitmap().load(model)
                            .signature(com.bumptech.glide.signature.ObjectKey(model.cacheKey))
                            .listener(previewListener<Bitmap>(identity))
                            .submit(480, 270)
                        try {
                            // Copy before clearing: sliders must not hold a bitmap returned to Glide's pool.
                            kotlinx.coroutines.runInterruptible {
                                target.get(30, java.util.concurrent.TimeUnit.SECONDS).copy(Bitmap.Config.ARGB_8888, false)
                            }.also { bitmap ->
                                Timber.tag("CCTVArchivePreview").d("MASK copied %s present=%s elapsedMs=%s", identity, bitmap != null, android.os.SystemClock.elapsedRealtime() - started)
                            }
                        } catch (e: CancellationException) {
                            Timber.tag("CCTVArchivePreview").d("MASK cancelled %s", identity)
                            throw e
                        } catch (e: Exception) {
                            Timber.tag("CCTVArchivePreview").w("MASK empty %s elapsedMs=%s roots=%s", identity, android.os.SystemClock.elapsedRealtime() - started, previewFailureTypes(e))
                            null
                        } finally {
                            requests.clear(target)
                        }
                    }
                }
                Timber.tag("CCTVArchivePreview").d("MASK apply batch=%s mode=%s binding=%s slots=%s", batch, mode, _binding != null, bitmaps.map { it != null })
                if (_binding != null) onLoaded(bitmaps)
            } catch (e: CancellationException) {
                Timber.tag("CCTVArchivePreview").d("MASK batch cancelled batch=%s mode=%s", batch, mode)
                throw e
            }
        }
    }

    fun setMute(isMuted: Boolean) {
        mPlayer?.let {
            it.isMuted = isMuted
            binding.mMute.isSelected = isMuted
        }
    }

    override fun onStart() {
        super.onStart()
        Timber.d("__Q__   createPlayer from onStart")
        mViewModel.changePlayerInterval.value?.let { changeVideoSource(it) }
        mPlayer = createPlayer(binding.mPlayerView)
        playbackController?.attach(requireNotNull(mPlayer))
        playbackController?.setSpeed((mViewModel.playSpeed.value ?: 1.0).toFloat())
    }

    override fun onStop() {
        super.onStop()

        playbackController?.detach()
        setMute(true)
        mViewModel.stopVideoPlay()
        Timber.d("__Q__   releasePlayer from onStop")
        releasePlayer()
    }

    private fun setupObserve() {
        val context = requireContext()

        mViewModel.changePlayerInterval.observe(
            viewLifecycleOwner,
            { data ->
                binding.rangePlayer.slider.setIntervalPlayer(data.interval)
                changeVideoSource(data)
            }
        )

        mViewModel.changeTrimInterval.observe(
            viewLifecycleOwner,
            EventObserver {
                binding.rangeTrimmer.slider.setIntervalTrimmer(it.interval, it.reset)
                generateTrimmerRanges(it.interval)
            }
        )

        mViewModel.shiftPickerPosition.observe(
            viewLifecycleOwner,
            EventObserver { binding.rangeTrimmer.slider.shiftPickerPositionByMs(it) }
        )

        mViewModel.playState.observe(viewLifecycleOwner) { playing ->
            binding.btnPlay.isSelected = playing
            playbackController?.setPlaying(playing)
        }

        mViewModel.playSpeed.observe(viewLifecycleOwner) { num ->
            if (num == MAX_SPEED_UP_VALUE) {
                binding.tvSpeedUp.text = ""
            } else {
                val speedUpText = (num * 2).clamp(0.25, 32.0).toString().removeTrailingZeros()
                binding.tvSpeedUp.text = getString(R.string.cctv_speed_template, speedUpText)
            }
            if (num == MIN_SPEED_DOWN_VALUE) {
                binding.tvSpeedDown.text = ""
            } else {
                val speedDownText = (num * 0.5).clamp(0.125, 8.0).toString().removeTrailingZeros()
                binding.tvSpeedDown.text = getString(R.string.cctv_speed_template, speedDownText)
            }
            playbackController?.setSpeed(num.toFloat())
        }

        mViewModel.videoLoaderVisible.observe(
            viewLifecycleOwner,
            EventObserver { visible -> binding.mVideoLoader.show(visible) }
        )

        mViewModel.uiMode.observe(viewLifecycleOwner) { mode ->
            mode?.run {
                when (this) {
                    CCTVArchivePlayerViewModel.UiMode.Trim -> setTrimMode(true)
                    CCTVArchivePlayerViewModel.UiMode.Play -> setTrimMode(false)
                }
            }
        }

        mViewModel.playbackState.observe(viewLifecycleOwner) { state ->
            binding.btnPlay.isSelected = state.playing
            binding.rangePlayer.slider.setSeekFromPlayer(state.positionMs)
            if (state.playing) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        mViewModel.alertEvent.observe(
            viewLifecycleOwner,
            EventObserver { type ->
                if (type == CCTVArchivePlayerViewModel.dialogPrepareVideo) {
                    showStandardAlert(
                        context,
                        R.string.cctv_dialog_video_prepare_title,
                        R.string.cctv_dialog_video_prepare_message,
                        R.string.cctv_dialog_video_prepare_button
                    ) {}
                }
            }
        )

        mViewModel.playerMaskUrls.observe(viewLifecycleOwner) { urls ->
            loadMaskImagesWithGlide(urls, false) { bitmaps ->
                binding.rangePlayer.setMaskImages(bitmaps)
            }
        }

        mViewModel.trimmerMaskUrls.observe(viewLifecycleOwner) { urls ->
            loadMaskImagesWithGlide(urls, true) { bitmaps ->
                binding.rangeTrimmer.setMaskImages(bitmaps)
            }
        }

        mViewModel.trimmerPreviewUrl.observe(viewLifecycleOwner) { url ->
            if (url != null) {
                view?.findViewById<ImageView>(R.id.mPreview)?.let { previewView ->
                    val identity = "main camera=${url.camera.id} timestampMs=${url.timestampMs} key=${url.cacheKey.take(12)}"
                    Timber.tag("CCTVArchivePreview").d("MAIN request %s mode=%s visible=%s shown=%s size=%sx%s", identity, mViewModel.uiMode.value, previewView.visibility, previewView.isShown, previewView.width, previewView.height)
                    Glide.with(this).load(url)
                        .signature(com.bumptech.glide.signature.ObjectKey(url.cacheKey))
                        .listener(previewListener<Drawable>(identity))
                        .into(previewView)
                }
            }
        }
    }

    private fun setTrimMode(active: Boolean) {
        Timber.tag("CCTVArchivePreview").d("UI trim=%s previewFound=%s", active, view?.findViewById<ImageView>(R.id.mPreview) != null)
        view?.findViewById<ImageView>(R.id.mPreview)?.show(active)
        binding.panelTrim.show(active)
        binding.panelPlay.show(!active)
        binding.btnMainAction.setText(if (active) R.string.cctv_download_and_get_link else R.string.cctv_choose_fragment)
        binding.mFullScreens.isVisible = !active
        binding.mMute.isVisible = !active && audioEnabled
        binding.rangePlayer.show(!active, true)
        binding.rangeTrimmer.show(active, true)
        binding.rvTimeFragmentButtonsWrap.show(!active)
    }

    private fun createPlayer(
        @Suppress("DEPRECATION") videoView: PlayerView
    ): DefaultCCTVPlayer {
        Timber.d("__Q__ createPlayer()")

        val callbacks = object : BaseCCTVPlayer.Callbacks {
            override fun onPlayerStateReady(player: DefaultCCTVPlayer) {
                player.getPlayer()?.videoFormat?.let {
                    if (it.width > 0 && it.height > 0) {
                        binding.zlArchive.setAspectRatio(it.width.toFloat() / it.height.toFloat())
                    }
                }
                playbackController?.onReady()
            }

            override fun onPlayerStateEnded() {
                playbackController?.onEnded()
            }

            override fun onPlayerStateBuffering() {
                playbackController?.onBuffering()
            }

            override fun onPlayerError(exception: Exception) {
                playbackController?.onError(exception)
            }

            override fun onAudioAvailabilityChanged(isAvailable: Boolean) {
                binding.mMute.isVisible = isAvailable && (!isFullscreen || areVideoControllersShown) &&
                    mViewModel.uiMode.value == CCTVArchivePlayerViewModel.UiMode.Play
                audioEnabled = isAvailable
                if (isAvailable) setMute(true)
            }
        }

        val player = DefaultCCTVPlayer(requireContext(), callbacks)
        videoView.player = player.getPlayer()
        videoView.useController = false

        val p = videoView.parent as ViewGroup
        p.removeView(videoView)
        p.addView(videoView, 0)

        binding.zlArchive.setSingleTapConfirmedListener {
            if (isFullscreen) {
                if (areVideoControllersShown) hideVideoControllers() else showVideoControllers()
            }
        }

        //двойной тап делает перемотку вперед или назад в зависимости от места двойного тапа: слева - назад, справа - вперед
        binding.zlArchive.setDoubleTapConfirmedListener { x_pos ->
            if (mPlayer?.isReady() == true && x_pos != null) {
                var currentPosition = playerCurrentPosition()
                var seekStep = CCTVArchivePlayerViewModel.SEEK_STEP
                if (x_pos.toInt() < binding.zlArchive.width / 2) {
                    seekStep = -seekStep
                }
                currentPosition += seekStep
                if (currentPosition > playerDuration()) {
                    currentPosition = playerDuration() - 1
                }
                playerSeekTo(currentPosition)

                val ivAnimation = if (seekStep < 0) {
                    binding.ivBackwardArchive
                } else {
                    binding.ivForwardArchive
                }

                //делаем анимацию значка перемотки
                animationFadeInFadeOut(ivAnimation)
            }
        }

        return player
    }

    private fun changeVideoSource(data: CCTVArchivePlayerViewModel.PlayerIntervalChangeData) {
        mCurrentPlaybackData = data

        //создаем список проигрываемых интервалов
        generateArchiveRanges()
        val interval = data.interval
        playbackController?.select(
            interval.fromUtc * 1000,
            org.threeten.bp.ZonedDateTime.of(interval.to, org.threeten.bp.ZoneId.of(interval.timeZone)).toInstant().toEpochMilli(),
            archiveRanges.sortedBy { it.fromUtc }.map {
                ArchivePlaybackController.Segment(
                    it.fromUtc * 1000,
                    org.threeten.bp.ZonedDateTime.of(it.to, org.threeten.bp.ZoneId.of(it.timeZone)).toInstant().toEpochMilli()
                )
            },
            mViewModel.seekMode,
            mViewModel.playbackState.value ?: ArchivePlaybackController.State()
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        fullscreenAnimator.finish()
        super.onConfigurationChanged(newConfig)

        binding.rangePlayer.setupRV(requireContext())
        (binding.mPlayerView.parent as TouchInterceptorZoomLayout).resetZoom()
    }

    private fun releasePlayer() {
        Timber.d("__Q__ call releasePlayer()")
        binding.mPlayerView.player = null
        audioEnabled = false
        binding.mMute.isVisible = false
        mPlayer?.releasePlayer()
        mPlayer = null
    }
}