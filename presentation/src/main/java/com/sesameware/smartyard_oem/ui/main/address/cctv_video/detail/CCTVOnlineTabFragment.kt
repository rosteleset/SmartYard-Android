@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")

package com.sesameware.smartyard_oem.ui.main.address.cctv_video.detail

import android.R.attr.clipToOutline
import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContentProviderCompat.requireContext
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.fragment.app.Fragment
import com.bumptech.glide.ListPreloader
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.integration.recyclerview.RecyclerViewPreloader
import com.sesameware.domain.model.response.CCTVData
import com.sesameware.smartyard_oem.BuildConfig
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.databinding.FragmentCctvOnlineTabBinding
import com.sesameware.smartyard_oem.databinding.ItemLivePlayerBinding
import com.sesameware.smartyard_oem.ui.applyBottomNavInsetsToMargin
import com.sesameware.smartyard_oem.ui.common.player.CCTVPlayerManager
import com.sesameware.smartyard_oem.ui.common.player.CCTVPlayerView
import com.sesameware.smartyard_oem.ui.common.player.StreamSourceConfig
import com.sesameware.smartyard_oem.ui.main.ExitFullscreenListener
import com.sesameware.smartyard_oem.ui.main.MainActivity
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.FullscreenBoundsAnimator
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.CCTVDetailFragment
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.CCTVViewModel
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.CameraCarouselSelection
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.CameraNumberGrid
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.CctvOnlineButtonsAdapter
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.CctvOnlineTabPlayerAdapter
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.CctvOnlineTabPlayerViewHolder
import com.sesameware.smartyard_oem.ui.main.player.log.PlayerLogFragment
import com.sesameware.smartyard_oem.ui.removeBottomNavInsetsFromMargin
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.sharedStateViewModel
import timber.log.Timber
import kotlin.math.abs

class CCTVOnlineTabFragment : Fragment(), ExitFullscreenListener {
    private var _binding: FragmentCctvOnlineTabBinding? = null
    private val binding get() = _binding!!
    private val viewModel: CCTVViewModel by sharedStateViewModel()
    private val playerManager: CCTVPlayerManager by inject()
    private var playerView: CCTVPlayerView? = null
    private var liveBinding: ItemLivePlayerBinding? = null
    private var playersAdapter: CctvOnlineTabPlayerAdapter? = null
    private var playersLayoutManager: LinearLayoutManager? = null
    private var buttonsAdapter: CctvOnlineButtonsAdapter? = null
    private val playerSnap = PagerSnapHelper()
    private val buttonSnap = PagerSnapHelper()
    private val carouselSelection = CameraCarouselSelection()
    private var normalConstraints: ConstraintSet? = null
    private var attachedConfig: StreamSourceConfig? = null
    private var active = false
    private var appliedFullscreen = false
    private val fullscreenAnimator = FullscreenBoundsAnimator()
    private var changingFullscreen = false
    private var originalOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    private var backCallback: OnBackPressedCallback? = null
    private val detail: CCTVDetailFragment?
        get() = generateSequence(parentFragment) { it.parentFragment }
            .filterIsInstance<CCTVDetailFragment>().firstOrNull()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentCctvOnlineTabBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewModel.clearCameraScreen()
        viewModel.setFullscreen(false)
        normalConstraints = ConstraintSet().also { it.clone(binding.root) }
        liveBinding = ItemLivePlayerBinding.inflate(layoutInflater).also { live ->
            // The shared player owns both preview and video. ZoomLayout transforms
            // their single common parent, keeping fit/zoom/pan identical.
            live.root.background = null
            live.zlOnline.removeAllViews()
            playerView = CCTVPlayerView(requireContext()).also {
                live.zlOnline.addView(it, FrameLayout.LayoutParams(-1, -1))
            }
            live.mFullscreen.setOnClickListener { viewModel.setFullscreen(viewModel.isFullscreen.value != true) }
            binding.playerParking.addView(live.root, FrameLayout.LayoutParams(-1, -1))
        }
        backCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = onExitFullscreen()
        }.also { requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, it) }
        setupPlayers()
        setupButtons()
        setupObservers()
    }

    private fun setupPlayers() {
        val adapter = CctvOnlineTabPlayerAdapter(viewModel::getLivePreviewUrl)
        playersAdapter = adapter
        playersLayoutManager = binding.cctvPlayers.layoutManager as? LinearLayoutManager
        // Attach only after measurement: binding cards now would give them a 1px width.
        binding.cctvPlayers.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                val spacing = if (appliedFullscreen) 0 else (8 * resources.displayMetrics.density).toInt()
                outRect.set(spacing / 2, 0, spacing - spacing / 2, 0)
            }
        })
        // Geometry payloads must not cross-fade/recreate the holder containing the live surface.
        binding.cctvPlayers.itemAnimator = null
        playerSnap.attachToRecyclerView(binding.cctvPlayers)
        binding.cctvPlayers.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                val current = _binding ?: return
                val pos = current.cctvPlayers.getChildAdapterPosition(view)
                if (pos == viewModel.chosenIndex.value) {
                    current.cctvPlayers.post {
                        if (_binding === current) movePlayerToSelection()
                    }
                }            }
            override fun onChildViewDetachedFromWindow(view: View) {
                val current = _binding ?: return
                val live = liveBinding ?: return
                if (!changingFullscreen && live.root.parent === view) {
                    (live.root.parent as? ViewGroup)?.removeView(live.root)
                    current.playerParking.addView(live.root, FrameLayout.LayoutParams(-1, -1))
                }
            }
        })
        binding.cctvPlayers.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) carouselSelection.onUserDrag()
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    recyclerView.post {
                        if (_binding != null && recyclerView.scrollState == RecyclerView.SCROLL_STATE_IDLE) {
                            onCarouselSettled()
                        }
                    }
                }
            }
        })
        binding.cctvPlayers.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateCarouselGeometry()
        }
        val provider = object : ListPreloader.PreloadModelProvider<CCTVData> {
            override fun getPreloadItems(position: Int): List<CCTVData> =
                if (adapter.previewWidth > 0 && adapter.previewHeight > 0) {
                    adapter.items.getOrNull(position)?.let { listOf(it) }.orEmpty()
                } else emptyList()
            override fun getPreloadRequestBuilder(item: CCTVData): RequestBuilder<Bitmap>? {
                val current = _binding ?: return null
                return playersAdapter?.previewRequest(item, current.cctvPlayers)
            }
        }
        val sizes = ListPreloader.PreloadSizeProvider<CCTVData> { _, _, _ ->
            intArrayOf(adapter.previewWidth.coerceAtLeast(1), adapter.previewHeight.coerceAtLeast(1))
        }
        binding.cctvPlayers.addOnScrollListener(RecyclerViewPreloader(this, provider, sizes, 10))
    }

    private fun updateCarouselGeometry() {
        val current = _binding ?: return
        val adapter = playersAdapter ?: return
        val recycler = current.cctvPlayers
        val width = if (appliedFullscreen) recycler.width else (recycler.width * 0.9f).toInt()
        val height = recycler.height
        if (width <= 0 || height <= 0) return
        if (adapter.previewWidth == width && adapter.previewHeight == height && adapter.fullscreen == appliedFullscreen) return
        adapter.previewWidth = width
        adapter.previewHeight = height
        adapter.fullscreen = appliedFullscreen
        val spacing = if (appliedFullscreen) 0 else (8 * resources.displayMetrics.density).toInt()
        val inset = ((recycler.width - width - spacing) / 2).coerceAtLeast(0)
        recycler.setPadding(inset, 0, inset, 0)
        recycler.post {
            if (_binding === current) {
                recycler.invalidateItemDecorations()
                if (recycler.adapter == null) {
                    // Geometry and padding are ready before the very first item is laid out.
                    recycler.adapter = adapter
                } else {
                    adapter.notifyItemRangeChanged(0, adapter.itemCount, CctvOnlineTabPlayerAdapter.GEOMETRY)
                }
                centerSelectedCamera()
                recycler.post { if (_binding === current) movePlayerToSelection() }
            }
        }
    }

    private fun centerSelectedCamera() {
        val current = _binding ?: return
        val index = viewModel.chosenIndex.value ?: 0

        // Guard IDLE callbacks produced by cancelling an earlier smooth scroll.
        current.cctvPlayers.stopScroll()
        carouselSelection.request(index)
        playersLayoutManager?.scrollToPositionWithOffset(index, 0)
    }

    private fun setupButtons() {
        buttonSnap.attachToRecyclerView(binding.cctvButtons)
        binding.cctvButtons.itemAnimator = null
        binding.cctvButtons.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateButtonGeometry()
        }
        val current = binding
        current.cctvButtons.post { if (_binding === current) updateButtonGeometry() }
    }

    private fun updateButtonGeometry() {
        val current = _binding ?: return
        val recycler = current.cctvButtons
        if (appliedFullscreen || !recycler.isVisible) return
        val minSpacing = resources.getDimensionPixelSize(R.dimen.cctv_online_slider_spacing)
        // The card itself starts at 5% of the player viewport. Align the grid
        // inside that edge by another 8dp, without changing video width/gaps.
        val videoInset = (current.cctvPlayers.width - (current.cctvPlayers.width * 0.9f).toInt()) / 2
        val grid = CameraNumberGrid.measure(
            recycler.width - recycler.paddingLeft - recycler.paddingRight,
            recycler.height - recycler.paddingTop - recycler.paddingBottom,
            resources.getDimensionPixelSize(R.dimen.cctv_online_button_size),
            videoInset + minSpacing,
            maxOf(minSpacing, resources.getDimensionPixelSize(R.dimen.cctv_buttons_hor)),
            maxOf(minSpacing, resources.getDimensionPixelSize(R.dimen.cctv_buttons_ver))
        ) ?: return
        val adapter = buttonsAdapter
        if (adapter == null) {
            buttonsAdapter = CctvOnlineButtonsAdapter(grid,
                viewModel.cameraList.value?.size ?: 0, viewModel.chosenIndex.value ?: 0,
                ::onCameraButtonClick).also { recycler.adapter = it }
        } else if (!adapter.updateGeometry(grid)) {
            return
        }
        // Resizing changes capacity: restore the selected camera's new page,
        // not the old page index. Independent manual number paging stays intact
        // when geometry is unchanged.
        revealSelectedNumberPage(smooth = false)
    }

    private fun onCameraButtonClick(index: Int) {
        val current = _binding ?: return
        if (playersAdapter?.items?.getOrNull(index) == null) return

        current.cctvPlayers.stopScroll()
        carouselSelection.request(index)
        if (viewModel.chosenIndex.value != index) viewModel.chooseCamera(index)
        else updateSelectedButton()

        val manager = playersLayoutManager
        if (manager != null) {
            val firstVisible = manager.findFirstVisibleItemPosition()
            val lastVisible = manager.findLastVisibleItemPosition()
            if (firstVisible != RecyclerView.NO_POSITION && lastVisible != RecyclerView.NO_POSITION) {
                val anchor = (firstVisible + lastVisible) / 2
                if (abs(index - anchor) > 2) {
                    val jumpTo = if (index > anchor) index - 1 else index + 1
                    manager.scrollToPositionWithOffset(jumpTo, 0)
                }
            }
        }
        current.cctvPlayers.smoothScrollToPosition(index)
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun setupObservers() {
        viewModel.cameraList.observe(viewLifecycleOwner) { list ->
            // Scroll preloading alone does not warm a restored list before the first swipe.
            viewModel.prewarmPreviews(list.orEmpty())
            playersAdapter?.items = list.orEmpty()
            playersAdapter?.notifyDataSetChanged()
            buttonsAdapter?.allButtonCount = list?.size ?: 0
            if (!list.isNullOrEmpty()) {
                val index = (viewModel.chosenIndex.value ?: 0).coerceIn(list.indices)
                viewModel.chooseCamera(index)
                centerSelectedCamera()
                binding.cctvPlayers.post { movePlayerToSelection() }
            } else {
                carouselSelection.onUserDrag()
                releasePlayer()
            }
        }
        viewModel.chosenIndex.observe(viewLifecycleOwner) { updateSelectedButton() }
        viewModel.chosenCamera.observe(viewLifecycleOwner) { camera ->
            // loadCamera clears the old config (and detaches its player) before resolution.
            if (active && camera != null) viewModel.loadCamera(camera) else releasePlayer()
            movePlayerToSelection()
        }
        viewModel.streamConfig.observe(viewLifecycleOwner) { config ->
            if (config == null) {
                playerManager.detach()
                attachedConfig = null
                liveBinding?.mMute?.isVisible = false
                liveBinding?.ivNoStream?.isVisible = false
            } else if (active) attachPlayer(config)
        }
        viewModel.streamLoading.observe(viewLifecycleOwner) { loading ->
            if (loading) {
                liveBinding?.mProgress?.isVisible = true
                liveBinding?.ivNoStream?.isVisible = false
            } else if (viewModel.streamConfig.value == null) {
                liveBinding?.mProgress?.isVisible = false
            }
        }
        viewModel.streamError.observe(viewLifecycleOwner) { error ->
            if (error != null) {
                liveBinding?.mProgress?.isVisible = false
                liveBinding?.ivNoStream?.isVisible = true
            }
        }
        viewModel.isFullscreen.observe(viewLifecycleOwner) { applyFullscreen(it && active) }
    }

    private fun updateSelectedButton() {
        val index = viewModel.chosenIndex.value ?: return
        buttonsAdapter?.selectButton(index)
        revealSelectedNumberPage(smooth = true)
    }

    private fun revealSelectedNumberPage(smooth: Boolean) {
        val current = _binding ?: return
        val adapter = buttonsAdapter ?: return
        val index = viewModel.chosenIndex.value ?: return
        val page = adapter.pageFor(index)
        if (page !in 0 until adapter.itemCount || appliedFullscreen) return
        current.cctvButtons.stopScroll()
        if (smooth) current.cctvButtons.smoothScrollToPosition(page)
        else (current.cctvButtons.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(page, 0)
    }

    private fun onCarouselSettled() {
        if (_binding == null || changingFullscreen) return
        val manager = playersLayoutManager ?: return
        val view = playerSnap.findSnapView(manager) ?: return
        val index = manager.getPosition(view)
        if (index == RecyclerView.NO_POSITION) return

        val target = carouselSelection.pendingTarget
        if (target != null && target != index) {
            if (playersAdapter?.items?.getOrNull(target) != null) {
                carouselSelection.acceptSnap(target)
                manager.scrollToPositionWithOffset(target, 0)
                binding.cctvPlayers.post {
                    if (_binding != null && !changingFullscreen) movePlayerToSelection()
                }
                return
            }

            carouselSelection.onUserDrag()
        }

        if (playersAdapter?.items?.getOrNull(index) == null) return
        selectSnappedCamera(index)
    }

    private fun selectSnappedCamera(index: Int) {
        carouselSelection.acceptSnap(index)
        if (viewModel.chosenIndex.value != index) viewModel.chooseCamera(index)
        movePlayerToSelection()
    }

    private fun movePlayerToSelection() {
        if (_binding == null || changingFullscreen) return
        val index = viewModel.chosenIndex.value ?: return
        val holder = binding.cctvPlayers.findViewHolderForAdapterPosition(index) as? CctvOnlineTabPlayerViewHolder
        val live = liveBinding ?: return
        val target = holder?.binding?.root ?: binding.playerParking
        if (live.root.parent !== target) {
            (live.root.parent as? ViewGroup)?.removeView(live.root)
            // Keep the item's title above the movable live player.
            target.addView(live.root, if (holder != null) 1 else 0, FrameLayout.LayoutParams(-1, -1))
            ViewCompat.requestApplyInsets(live.root)
        }
        if (active && holder != null) viewModel.streamConfig.value?.let(::attachPlayer)
    }

    private fun attachPlayer(config: StreamSourceConfig) {
        val current = _binding ?: return
        if (attachedConfig === config) return
        val live = liveBinding ?: return
        val player = playerView ?: return
        val index = viewModel.chosenIndex.value ?: return
        val holder = current.cctvPlayers.findViewHolderForAdapterPosition(index) as? CctvOnlineTabPlayerViewHolder ?: return
        if (live.root.parent !== holder.binding.root) return
        playerManager.attach(viewLifecycleOwner, player, config, live.mMute, live.ivPlayerLog,
            live.mProgress, live.ivNoStream, live.zlOnline, childFragmentManager, live.playerLogContainer.id)
        attachedConfig = config
        live.ivPlayerLog.isVisible = BuildConfig.DEBUG && appliedFullscreen
    }

    override fun onResume() {
        super.onResume()
        updateActiveState()
    }

    override fun setUserVisibleHint(isVisibleToUser: Boolean) {
        super.setUserVisibleHint(isVisibleToUser)
        if (_binding != null) updateActiveState()
    }

    private fun updateActiveState() {
        val shouldPlay = isResumed && userVisibleHint
        if (active == shouldPlay) return
        active = shouldPlay
        if (active) {
            originalOrientation = requireActivity().requestedOrientation
            (activity as? MainActivity)?.setExitFullscreenListener(this)
            viewModel.clearCameraScreen()
            viewModel.cameraList.value?.getOrNull(viewModel.chosenIndex.value ?: 0)?.let(viewModel::loadCamera)
            binding.cctvPlayers.post { movePlayerToSelection() }
        } else {
            releasePlayer()
            viewModel.setFullscreen(false)
            applyFullscreen(false)
            (activity as? MainActivity)?.clearExitFullscreenListener(this)
        }
    }

    fun releasePlayer() {
        playerManager.detach()
        attachedConfig = null
        viewModel.clearCameraScreen()
    }

    override fun onPause() {
        fullscreenAnimator.finish()
        active = false
        releasePlayer()
        viewModel.setFullscreen(false)
        applyFullscreen(false)
        (activity as? MainActivity)?.clearExitFullscreenListener(this)
        super.onPause()
    }

    override fun onExitFullscreen() {
        viewModel.setFullscreen(false)
    }

    private fun applyFullscreen(fullscreen: Boolean) {
        if (_binding == null || (!changingFullscreen && appliedFullscreen == fullscreen)) return
        backCallback?.isEnabled = fullscreen
        val parent = detail
        val liveRoot = liveBinding?.root
        val animate = active && isResumed && parent != null && liveRoot != null
        carouselSelection.request(viewModel.chosenIndex.value ?: 0)
        if (animate) {
            changingFullscreen = true
            binding.cctvPlayers.stopScroll()
            fullscreenAnimator.animate(
                root = parent.fullscreenAnimationRoot,
                video = liveRoot,
                surface = playerView?.let { playerManager.fullscreenSurface(it) },
                window = activity?.window,
                enabled = true,
                layoutReady = {
                    val recycler = binding.cctvPlayers
                    !recycler.isLayoutRequested && !recycler.hasPendingAdapterUpdates() &&
                        !recycler.isComputingLayout
                },
                awaitFrame = playerManager::awaitFullscreenFrame,
                destination = {
                    // Geometry is final now. Move once, without Glide, source resolution or
                    // changing selection; never reparent/rebind during animation frames.
                    val index = viewModel.chosenIndex.value ?: 0
                    val target = (binding.cctvPlayers.findViewHolderForAdapterPosition(index)
                        as? CctvOnlineTabPlayerViewHolder)?.binding?.root
                    if (target != null && liveRoot.parent !== target) {
                        (liveRoot.parent as? ViewGroup)?.removeView(liveRoot)
                        // Preview, live player, then the item's fullscreen title.
                        target.addView(liveRoot, 1, FrameLayout.LayoutParams(-1, -1))
                    }
                    target ?: liveRoot
                },
                changeLayout = {
                    changingFullscreen = true
                    applyFullscreenLayout(fullscreen)
                },
                onFinished = { onFullscreenTransitionFinished() }
            )
        } else {
            fullscreenAnimator.finish()
            changingFullscreen = false
            applyFullscreenLayout(fullscreen)
            onFullscreenTransitionFinished()
        }
    }

    private fun onFullscreenTransitionFinished() {
        changingFullscreen = false
        val current = _binding ?: return
        // RecyclerView may have replaced the animation's saved holder. Retry after
        // its pending layout, including moves skipped while the animation ran.
        current.cctvPlayers.post {
            if (_binding !== current || changingFullscreen) return@post
            movePlayerToSelection()
            updateButtonGeometry()
            revealSelectedNumberPage(smooth = false)
            liveBinding?.root?.let { ViewCompat.requestApplyInsets(it) }
        }
    }

    private fun applyFullscreenLayout(fullscreen: Boolean) {
        appliedFullscreen = fullscreen
        backCallback?.isEnabled = fullscreen
        detail?.setOnlineFullscreen(fullscreen)
        binding.root.setBackgroundColor(if (fullscreen) android.graphics.Color.BLACK
            else androidx.core.content.ContextCompat.getColor(requireContext(), R.color.dialog_background))
        val live = liveBinding
        live?.mFullscreen?.isSelected = fullscreen
        live?.ivPlayerLog?.isVisible = BuildConfig.DEBUG && fullscreen
        binding.cctvButtons.isVisible = !fullscreen
        if (fullscreen) {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            (activity as? MainActivity)?.hideSystemUI()
            live?.mFullscreen?.applyBottomNavInsetsToMargin()
            live?.ivPlayerLog?.applyBottomNavInsetsToMargin()
            live?.mMute?.applyBottomNavInsetsToMargin()
            binding.root.setPadding(0, 0, 0, 0)
            ConstraintSet().apply {
                clone(binding.root)
                setDimensionRatio(R.id.cctvPlayers, null)
                connect(R.id.cctvPlayers, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
                setMargin(R.id.cctvPlayers, ConstraintSet.TOP, 0)
                applyTo(binding.root)
            }
        } else {
            live?.mFullscreen?.removeBottomNavInsetsFromMargin()
            live?.ivPlayerLog?.removeBottomNavInsetsFromMargin()
            live?.mMute?.removeBottomNavInsetsFromMargin()
            childFragmentManager.findFragmentByTag(PlayerLogFragment.TAG)?.let {
                if (it.isAdded && !childFragmentManager.isStateSaved) childFragmentManager.beginTransaction().hide(it).commit()
            }
            activity?.requestedOrientation = originalOrientation
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            (activity as? MainActivity)?.showSystemUI()
            binding.root.setPadding(0, 0, 0, (10 * resources.displayMetrics.density).toInt())
            normalConstraints?.applyTo(binding.root)
        }
        binding.cctvPlayers.post { if (_binding != null) updateCarouselGeometry() }
        live?.root?.apply {
            // The permanent card owns the background and clipping. An opaque overlay
            // hides its preview even while both video outputs have alpha = 0.
            background = null
            clipToOutline = false
        }
        live?.zlOnline?.resetZoom()
    }

    @SuppressLint("ChromeOsOnConfigurationChanged")
    override fun onConfigurationChanged(newConfig: Configuration) {
        fullscreenAnimator.finish()
        super.onConfigurationChanged(newConfig)
        updateCarouselGeometry()
        liveBinding?.zlOnline?.resetZoom()
    }

    override fun onDestroyView() {
        fullscreenAnimator.finish()
        active = false
        releasePlayer()
        applyFullscreen(false)
        viewModel.setFullscreen(false)
        (activity as? MainActivity)?.clearExitFullscreenListener(this)
        (liveBinding?.root?.parent as? ViewGroup)?.removeView(liveBinding?.root)
        binding.cctvPlayers.clearOnScrollListeners()
        playerSnap.attachToRecyclerView(null)
        buttonSnap.attachToRecyclerView(null)
        binding.cctvPlayers.adapter = null
        binding.cctvButtons.adapter = null
        playersAdapter = null
        buttonsAdapter = null
        carouselSelection.onUserDrag()
        liveBinding = null
        playerView = null
        normalConstraints = null
        backCallback = null
        _binding = null
        super.onDestroyView()
    }
}
