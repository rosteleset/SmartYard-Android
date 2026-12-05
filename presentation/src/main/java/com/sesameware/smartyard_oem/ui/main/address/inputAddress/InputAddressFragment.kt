package com.sesameware.smartyard_oem.ui.main.address.inputAddress

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AutoCompleteTextView
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.fragment.findNavController
import com.sesameware.domain.model.response.HouseData
import com.sesameware.domain.model.response.LocationData
import com.sesameware.domain.model.response.StreetData
import com.sesameware.smartyard_oem.EventObserver
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.afterTextChanged
import com.sesameware.smartyard_oem.databinding.FragmentInputAddressBinding
import com.sesameware.smartyard_oem.hideKeyboard
import com.sesameware.smartyard_oem.hideKeyboardOnImeAction
import com.sesameware.smartyard_oem.ui.applyBottomNavInsetsToMargin
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.java.KoinJavaComponent.injectOrNull

class InputAddressFragment : Fragment() {
    private var _binding: FragmentInputAddressBinding? = null
    private val binding get() = _binding!!
    private val delegate: InputAddressDelegate?
        by injectOrNull(InputAddressDelegate::class.java)

    private val mViewModel by viewModel<InputAddressViewModel>()

    private var cityAdapter: InputAddressAdapter<LocationData>? = null
    private var streetAdapter: InputAddressAdapter<StreetData>? = null
    private var houseAdapter: InputAddressAdapter<HouseData>? = null

    private var houseId: Int? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentInputAddressBinding.inflate(inflater, container, false)
        return binding.root
    }

    private fun initAutoCompleteTextView() {
        cityAdapter = InputAddressAdapter(
            context = requireContext(),
            hint = getString(R.string.hint_city),
            getItemText = { it.name },
            getItemId = { it.locationId.toLong() }
        )
        binding.actvCity.setAdapter(cityAdapter)
        binding.actvCity.setOnItemSelectListener<LocationData>(
            getText = { it.name },
            afterTextSet = { selectedItem ->
                mViewModel.getStreets(selectedItem.locationId)
                validateFields()
            }
        )

        streetAdapter = InputAddressAdapter(
            context = requireContext(),
            hint = getString(R.string.hint_street),
            getItemText = { it.name },
            getItemId = { it.streetId.toLong() }
        )
        binding.actvStreet.setAdapter(streetAdapter)
        binding.actvStreet.setOnItemSelectListener<StreetData>(
            getText = { it.name },
            afterTextSet = { selectedItem ->
                mViewModel.getHouses(selectedItem.streetId)
                validateFields()
            }
        )

        houseAdapter = InputAddressAdapter(
            context = requireContext(),
            hint = getString(R.string.hint_house),
            getItemText = { it.number },
            getItemId = { it.houseId.toLong() }
        )
        binding.actvHouse.setAdapter(houseAdapter)
        binding.actvHouse.setOnItemSelectListener<HouseData>(
            getText = { it.number },
            afterTextSet = { selectedItem ->
                houseId = selectedItem.houseId
                validateFields()
            }
        )

        binding.root.onTouchEventIntercepted = { event: MotionEvent ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                if (binding.actvCity.hasFocus()) {
                    cityAdapter?.findExactMatch(binding.actvCity.text.toString())?.let { city ->
                        binding.actvCity.setText(city.name, false)
                        mViewModel.getStreets(city.locationId)
                        validateFields()
                    }
                }
                if (binding.actvStreet.hasFocus()) {
                    streetAdapter?.findExactMatch(binding.actvStreet.text.toString())
                        ?.let { street ->
                            binding.actvStreet.setText(street.name, false)
                            mViewModel.getHouses(street.streetId)
                            validateFields()
                        }
                }
                if (binding.actvHouse.hasFocus()) {
                    houseAdapter?.findExactMatch(binding.actvHouse.text.toString())?.let { house ->
                        binding.actvHouse.setText(house.number, false)
                        houseId = house.houseId
                        validateFields()
                    }
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        initAutoCompleteTextView()

        binding.ivBack.setOnClickListener {
            this.findNavController().popBackStack()
        }

        binding.btnCheckAvailableServices.setOnClickListener {
            hideKeyboard(requireActivity())
            mViewModel.getServices(houseId = houseId, address = getAddress())
        }

        mViewModel.navigationToNoNetwork.observe(
            viewLifecycleOwner,
            EventObserver {
                val action =
                    InputAddressFragmentDirections.actionInputAddressFragmentToNoNetworkFragment(it)
                this.findNavController().navigate(action)
            }
        )

        mViewModel.cityList.observe(
            viewLifecycleOwner
        ) {
            cityAdapter?.addData(it)
        }

        mViewModel.progressCity.observe(
            viewLifecycleOwner
        ) {
            binding.progressCity.isVisible = it
        }

        mViewModel.streetList.observe(
            viewLifecycleOwner
        ) {
            streetAdapter?.addData(it)
        }

        mViewModel.progressStreet.observe(
            viewLifecycleOwner
        ) {
            binding.progressStreet.isVisible = it
        }

        mViewModel.houseList.observe(
            viewLifecycleOwner
        ) {
            houseAdapter?.addData(it)
        }

        mViewModel.progressHouse.observe(
            viewLifecycleOwner
        ) {
            binding.progressHouse.isVisible = it
        }

        mViewModel.confirmError.observe(
            viewLifecycleOwner,
            EventObserver {
                binding.progressCity.isVisible = false
                binding.progressStreet.isVisible = false
                binding.progressHouse.isVisible = false
            }
        )

        mViewModel.servicesList.observe(
            viewLifecycleOwner,
            EventObserver {
                val address = if (binding.etApartment.text.isNotEmpty())
                    "${binding.actvCity.text}, ${binding.actvStreet.text}, ${binding.actvHouse.text}, ${binding.etApartment.text}" else
                    "${binding.actvCity.text}, ${binding.actvStreet.text}, ${binding.actvHouse.text}"
                val action =
                    InputAddressFragmentDirections.actionInputAddressFragmentToAvailableServicesFragment(
                        it.toTypedArray(),
                        address
                    )
                this.findNavController().navigate(action)
            }
        )

        binding.actvCity.afterTextChanged { onCityTextChanged() }
        binding.actvStreet.afterTextChanged { onStreetTextChanged() }
        binding.actvHouse.afterTextChanged { onHouseTextChanged() }

        binding.tvQrCode.applyBottomNavInsetsToMargin()
        binding.tvQrCode.setOnClickListener {
            NavHostFragment.findNavController(this)
                .navigate(R.id.action_inputAddressFragment_to_qrCodeFragment)
        }

        delegate?.extendConfig(binding)
        binding.etApartment.hideKeyboardOnImeAction()
    }

    private fun onCityTextChanged() {
        if (!binding.actvCity.hasFocus()) return

        if (binding.actvStreet.text.isNotEmpty()) {
            binding.actvStreet.setText("")
        }
        mViewModel.clearStreets()
        onStreetTextChanged(cascade = true)
    }

    private fun onStreetTextChanged(cascade: Boolean = false) {
        if (!cascade && !binding.actvStreet.hasFocus()) return

        if (binding.actvHouse.text.isNotEmpty()) {
            binding.actvHouse.setText("")
        }
        mViewModel.clearHouses()
        onHouseTextChanged(cascade = true)
    }

    private fun onHouseTextChanged(cascade: Boolean = false) {
        if (!cascade && !binding.actvHouse.hasFocus()) return

        if (binding.etApartment.text.isNotEmpty()) {
            binding.etApartment.setText("")
        }
        houseId = null
        validateFields()
    }

    private fun validateFields() {
        val cityText = cityAdapter?.sanitize(binding.actvCity.text.toString()).orEmpty()
        val streetText = streetAdapter?.sanitize(binding.actvStreet.text.toString()).orEmpty()
        val houseText = houseAdapter?.sanitize(binding.actvHouse.text.toString()).orEmpty()

        binding.btnCheckAvailableServices.isEnabled =
            cityText.isNotEmpty() &&
            streetText.isNotEmpty() &&
            houseText.isNotEmpty()
    }

    private fun getAddress() = ("${binding.actvCity.text} " +
            "${binding.actvStreet.text} " +
            "${binding.actvHouse.text} " +
            "${binding.etApartment.text}"
        ).trim()

    inline fun <reified T> AutoCompleteTextView.setOnItemSelectListener(
        crossinline getText: (T) -> String,
        crossinline afterTextSet: (T) -> Unit
    ) {
        setOnItemClickListener { parent, _, position, _ ->
            val selectedItem = parent?.adapter?.getItem(position) as? T
                ?: return@setOnItemClickListener
            val text = getText(selectedItem)
            setText(text, false)
            afterTextSet(selectedItem)
        }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        validateFields()
    }

    override fun onDestroyView() {
        super.onDestroyView()

        binding.actvCity.setAdapter(null)
        cityAdapter = null

        binding.actvStreet.setAdapter(null)
        streetAdapter = null

        binding.actvHouse.setAdapter(null)
        houseAdapter = null

        _binding = null
    }
}
