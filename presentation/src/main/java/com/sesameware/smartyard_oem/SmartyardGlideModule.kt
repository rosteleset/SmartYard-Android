package com.sesameware.smartyard_oem

import android.content.Context
import com.bumptech.glide.Glide
import com.bumptech.glide.Registry
import com.bumptech.glide.annotation.GlideModule
import com.bumptech.glide.module.AppGlideModule
import com.sesameware.domain.interactors.CCTVInteractor
import com.sesameware.smartyard_oem.ui.common.player.CCTVPreview
import com.sesameware.smartyard_oem.ui.common.player.CCTVPreviewModelLoader
import org.koin.java.KoinJavaComponent.getKoin
import java.nio.ByteBuffer

@GlideModule
class SmartyardGlideModule : AppGlideModule() {
    override fun registerComponents(context: Context, glide: Glide, registry: Registry) {
        timber.log.Timber.tag("CCTVPreview").d("MODULE registering CCTVPreview -> ByteBuffer")
        val interactor = getKoin().get<CCTVInteractor>()
        registry.prepend(
            CCTVPreview::class.java,
            ByteBuffer::class.java,
            CCTVPreviewModelLoader.Factory(interactor)
        )
    }

    override fun isManifestParsingEnabled(): Boolean = false
}
