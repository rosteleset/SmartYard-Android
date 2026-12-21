package com.sesameware.smartyard_oem.ui.launcher

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.sesameware.smartyard_oem.CommonActivity
import com.sesameware.smartyard_oem.EventObserver
import com.sesameware.smartyard_oem.MessagingService
import com.sesameware.smartyard_oem.ui.onboarding.OnboardingActivity
import com.sesameware.smartyard_oem.ui.reg.RegistrationActivity
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber

class LauncherActivity : CommonActivity() {
    override val mViewModel by viewModel<LauncherViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {

        Timber.d("debug_dmm    onCreate in LauncherActivity")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            installSplashScreen()
        }

        enableEdgeToEdge(
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )

        super.onCreate(savedInstanceState)

        fragmentHasHeader = true

        mViewModel.launchDestination.observe(
            this,
            EventObserver { destination ->
                when (destination) {
                    LauncherViewModel.LaunchDestination.ONBOARDING_ACTIVITY -> openOnboardingActivity()
                    LauncherViewModel.LaunchDestination.REGISTRATION_ACTIVITY -> openRegistrationActivity()
                }
            }
        )
    }

    private fun openOnboardingActivity() {
        val intent = Intent(this, OnboardingActivity::class.java)
        startActivity(intent)
        finish()
    }

    private fun openRegistrationActivity() {
        Timber.d("debug_dmm   openRegistrationActivity   ${intent?.extras?.keySet()?.joinToString(", ")}")
        val regIntent = Intent(this, RegistrationActivity::class.java)
        if (intent.extras?.containsKey("action") == true) {
            regIntent.putExtra(MessagingService.NOTIFICATION_MESSAGE_TYPE, intent.extras?.getString("action"))
        }
        if (intent.extras?.containsKey(MessagingService.NOTIFICATION_MESSAGE_ID) == true) {
            regIntent.putExtra(MessagingService.NOTIFICATION_MESSAGE_ID, intent.extras?.getString(MessagingService.NOTIFICATION_MESSAGE_ID))
        }
        startActivity(regIntent)
        finish()
    }
}
