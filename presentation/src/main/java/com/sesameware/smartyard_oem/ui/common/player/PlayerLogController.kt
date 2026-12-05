package com.sesameware.smartyard_oem.ui.common.player

import android.view.View
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentManager
import com.sesameware.domain.interfaces.PlayerLogRepository
import com.sesameware.smartyard_oem.BuildConfig
import com.sesameware.smartyard_oem.ui.main.player.log.PlayerLogFragment

class PlayerLogController(private val playerLogRepository: PlayerLogRepository) {
    fun setup(button: View, fragmentManager: FragmentManager, containerId: Int) {
        if (BuildConfig.DEBUG) playerLogRepository.clear()

        if (!BuildConfig.DEBUG) {
            button.isVisible = false
            return
        }

        val tag = PlayerLogFragment.TAG
        if (fragmentManager.findFragmentByTag(tag) == null) {
            val fragment = PlayerLogFragment()
            fragmentManager.beginTransaction()
                .add(containerId, fragment, tag)
                .hide(fragment)
                .commit()
        }

        button.setOnClickListener {
            val currentFragment = fragmentManager.findFragmentByTag(tag)
            if (currentFragment != null && currentFragment.isAdded) {
                fragmentManager.beginTransaction()
                    .apply { if (currentFragment.isHidden) show(currentFragment) else hide(currentFragment) }
                    .commit()
            } else {
                fragmentManager.beginTransaction()
                    .add(containerId, PlayerLogFragment(), tag)
                    .commit()
            }
        }
    }

    fun clear(button: View?) {
        button?.setOnClickListener(null)
        button?.isVisible = false
    }
}