package com.sesameware.smartyard_oem.ui.main.address.addressVerification

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.sesameware.data.DataModule
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.databinding.FragmentAddressVerificationBinding
import com.sesameware.smartyard_oem.ui.applyBottomNavInsetsToPadding
import com.sesameware.smartyard_oem.ui.main.address.addressVerification.courier.CourierFragment
import com.sesameware.smartyard_oem.ui.main.address.addressVerification.office.OfficeFragment

class AddressVerificationFragment : Fragment() {
    private var _binding: FragmentAddressVerificationBinding? = null
    private val binding get() = _binding!!

    private var address = ""

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentAddressVerificationBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        arguments?.let {
            address = AddressVerificationFragmentArgs.fromBundle(it).address
        }
        binding.imageView7.setOnClickListener {
            this.findNavController().popBackStack()
        }
        activity?.supportFragmentManager?.let { // todo: use getChildFragmentManager instead?
            val adapter = TabAdapter(it)
            if (DataModule.providerConfig.addressVerificationTab1Visible) {
                adapter.addFragment(
                    childFragmentManager.fragmentFactory.instantiate(
                        requireContext().classLoader,
                        CourierFragment::class.java.name
                    ).apply {
                        arguments = Bundle().apply { putString(CourierFragment.ADDRESS_FIELD, address) }
                    },
                    resources.getString(R.string.address_verification_tab_title_1)
                )
            }
            if (DataModule.providerConfig.addressVerificationTab2Visible) {
                adapter.addFragment(
                    childFragmentManager.fragmentFactory.instantiate(
                        requireContext().classLoader,
                        OfficeFragment::class.java.name
                    ).apply {
                        arguments = Bundle().apply { putString(OfficeFragment.ADDRESS_FIELD, address) }
                    },
                    resources.getString(R.string.address_verification_tab_title_2)
                )
            }
            binding.vpAddressVerification.applyBottomNavInsetsToPadding()
            binding.vpAddressVerification.adapter = adapter
            binding.tlAddressVerification.setupWithViewPager(binding.vpAddressVerification)
            if (!DataModule.providerConfig.addressVerificationTabLayoutVisible) {
                binding.tlAddressVerification.visibility = View.GONE
            }
        }
    }
}
