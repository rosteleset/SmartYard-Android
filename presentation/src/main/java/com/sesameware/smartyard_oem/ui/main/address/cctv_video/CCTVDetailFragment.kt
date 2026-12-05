package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.navigation.NavController
import com.sesameware.smartyard_oem.ui.main.BottomNavProvider
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.fragment.findNavController
import com.google.android.material.tabs.TabLayout
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.databinding.FragmentCctvDetailBinding
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.detail.CCTVOnlineTabFragmentDirections
import org.koin.androidx.viewmodel.ext.android.sharedStateViewModel
import org.koin.java.KoinJavaComponent.injectOrNull

class CCTVDetailFragment : Fragment() {
    private var _binding: FragmentCctvDetailBinding? = null
    private val binding get() = _binding!!
    private val delegate: CctvDetailDelegate? by injectOrNull(CctvDetailDelegate::class.java)

    private val mCCTVViewModel: CCTVViewModel by sharedStateViewModel()
    private var normalConstraints: ConstraintSet? = null
    private var onlineFullscreen = false
    private var nestedNavController: NavController? = null
    private var destinationListener: NavController.OnDestinationChangedListener? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentCctvDetailBinding.inflate(inflater, container, false)
        // Fullscreen must not retain the detail screen's bottom navigation padding.
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bottom = if (onlineFullscreen) 0 else maxOf(
                insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()).bottom,
                (activity as? BottomNavProvider)?.getBottomNavHeight() ?: 0
            )
            view.setPadding(0, 0, 0, bottom)
            insets
        }
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        normalConstraints = ConstraintSet().also { it.clone(binding.detailContent) }
        bindViews()
        setupObserve()
    }

    private fun bindViews() {
        binding.ivBack.setOnClickListener {
            this.findNavController().popBackStack()
        }

        val nestedNavHostFragment = childFragmentManager.findFragmentById(R.id.cctvDetailNavHost) as NavHostFragment
        val nestedNavController = nestedNavHostFragment.navController
        this.nestedNavController = nestedNavController

        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                when (tab.position) {
                    0 -> {
                        if (nestedNavController.currentDestination?.id == R.id.ArchCalFragment) {
                            nestedNavController.popBackStack()
                        }
                    }
                    1 -> {
                        if (nestedNavController.currentDestination?.id == R.id.OnlineFragment) {
                            mCCTVViewModel.chosenCamera.value?.let {
                                val action = CCTVOnlineTabFragmentDirections
                                    .actionOnlineFragmentToArchCalFragment(it)
                                nestedNavController.navigate(action)
                            }
                        }
                    }
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {}

            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        destinationListener = NavController.OnDestinationChangedListener { _, destination, _ ->
            val expectedPosition = when (destination.id) {
                R.id.OnlineFragment -> 0
                R.id.ArchCalFragment -> 1
                else -> -1
            }

            if (expectedPosition != -1 && binding.tabLayout.selectedTabPosition != expectedPosition) {
                binding.tabLayout.getTabAt(expectedPosition)?.select()
            }
        }

        destinationListener?.let(nestedNavController::addOnDestinationChangedListener)
        delegate?.extendConfig(binding)
    }

    private fun setupObserve() {
        mCCTVViewModel.chosenCamera.observe(
            viewLifecycleOwner
        ) {
            binding.tvTitle.text = it?.name
        }
        mCCTVViewModel.cctvModel.observe(
            viewLifecycleOwner
        ) {
            binding.tvTitleSub.text = it?.address
        }
        mCCTVViewModel.hasArchive.observe(
            viewLifecycleOwner
        ) { hasArchive ->
            val tab = binding.tabLayout.getTabAt(1) ?: return@observe

            tab.view.isEnabled = hasArchive
            val textRes = if (hasArchive) {
                R.string.cctv_detail_tab_archive
            } else {
                R.string.cctv_detail_tab_archive_is_missing
            }
            tab.text = getString(textRes)
        }
    }

    internal val fullscreenAnimationRoot get() = binding.root
    internal val fullscreenFadingViews get() = listOf<View>(
        binding.imageView, binding.ivBack, binding.tvTitle, binding.tvTitleSub, binding.tabLayout
    )

    /** Expand the tab host itself, rather than just enlarging a child inside its header bounds. */
    fun setOnlineFullscreen(fullscreen: Boolean) {
        if (_binding == null || onlineFullscreen == fullscreen) return
        onlineFullscreen = fullscreen
        if (fullscreen) {
            ConstraintSet().apply {
                clone(binding.detailContent)
                for (id in intArrayOf(R.id.imageView, R.id.ivBack, R.id.tvTitle, R.id.tvTitleSub)) {
                    setVisibility(id, View.INVISIBLE)
                }
                clear(R.id.contentWrap, ConstraintSet.TOP)
                connect(R.id.contentWrap, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
                setMargin(R.id.contentWrap, ConstraintSet.TOP, 0)
                applyTo(binding.detailContent)
            }
            binding.tabLayout.visibility = View.GONE
            binding.contentWrap.setBackgroundColor(android.graphics.Color.BLACK)
        } else {
            normalConstraints?.applyTo(binding.detailContent)
            binding.tabLayout.visibility = View.VISIBLE
            binding.contentWrap.setBackgroundResource(R.drawable.background_surface_inverted)
        }
        if (fullscreen) binding.root.setPadding(0, 0, 0, 0)
        ViewCompat.requestApplyInsets(binding.root)
    }

    override fun onDestroyView() {
        destinationListener?.let { nestedNavController?.removeOnDestinationChangedListener(it) }
        destinationListener = null
        nestedNavController = null
        normalConstraints = null
        onlineFullscreen = false
        super.onDestroyView()
        _binding = null
    }
}
