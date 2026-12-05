package com.sesameware.smartyard_oem

import android.app.Application
import com.jakewharton.threetenabp.AndroidThreeTen
import com.sesameware.data.player.log.PlayerDebugTree
import com.sesameware.smartyard_oem.di.Modules
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.fragment.koin.fragmentFactory
import org.koin.core.context.startKoin
import timber.log.Timber

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        initLogger()
        initKoin()
        AndroidThreeTen.init(this)
        // Glide 4.12's annotation processor is not a KSP processor. Register explicitly
        // so all Glide.with(...) callers can load CCTVPreview without generated modules.
        val glide = com.bumptech.glide.Glide.get(this)
        SmartyardGlideModule().registerComponents(this, glide, glide.registry)
    }

    private fun initKoin() {
        startKoin {
            androidContext(this@App)
            fragmentFactory()
            modules(Modules.get())
        }
    }

    private fun initLogger() {
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
            Timber.plant(PlayerDebugTree())
        }
        //Timber.plant(Timber.DebugTree())
    }

    companion object {
        const val release = "release"
    }
}
