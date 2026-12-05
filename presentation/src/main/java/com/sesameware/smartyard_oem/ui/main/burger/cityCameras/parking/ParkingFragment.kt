package com.sesameware.smartyard_oem.ui.main.burger.cityCameras.parking

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.lifecycle.asLiveData
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.ui.main.burger.cityCameras.CityCamerasViewModel
import org.koin.androidx.viewmodel.ext.android.sharedStateViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf

class ParkingFragment : Fragment() {
    private val args: ParkingFragmentArgs by navArgs()
    private val viewModel: ParkingViewModel by viewModel { parametersOf(args.cameraId) }
    private val cityCamerasViewModel: CityCamerasViewModel by sharedStateViewModel()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        // The camera name is split into title and subtitle like on the camera screen
        val slash = args.cameraName.indexOf("/")
        val (title, subtitle) = if (0 < slash && slash < args.cameraName.length - 1) {
            args.cameraName.substring(0, slash).trim() to args.cameraName.substring(slash + 1).trim()
        } else {
            args.cameraName to ""
        }

        val routeUri = parkingRouteUri(args.latitude, args.longitude, args.cameraName)

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val state by viewModel.state.collectAsState()
                MaterialTheme {
                    ParkingScreen(
                        title = title,
                        subtitle = subtitle,
                        state = state,
                        onBackClick = { findNavController().popBackStack() },
                        onRefreshClick = viewModel::refresh,
                        onRouteClick = routeUri?.let { uri -> { openRoute(uri) } }
                    )
                }
            }
        }
    }

    // The resident picks a maps app every time; with no maps app the system chooser says so itself
    private fun openRoute(uri: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        startActivity(Intent.createChooser(intent, getString(R.string.parking_route)))
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // The parking card on the camera screen shows the latest result seen here
        viewModel.state.asLiveData().observe(viewLifecycleOwner) { state ->
            if (state is ParkingState.Content) {
                cityCamerasViewModel.updateParkingSummary(args.cameraId, state.detail.summary)
            }
        }
    }
}
