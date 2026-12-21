package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.core.view.isVisible
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.signature.ObjectKey
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import timber.log.Timber
import com.sesameware.domain.model.response.CCTVData
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.databinding.ItemCctvOnlinePreviewBinding
import com.sesameware.smartyard_oem.ui.common.player.CCTVPreview

/** Only previews are recycled. The fragment owns the one live player and its controls. */
class CctvOnlineTabPlayerAdapter(
    private val previewUrlProvider: (CCTVData) -> CCTVPreview
) : RecyclerView.Adapter<CctvOnlineTabPlayerViewHolder>() {
    companion object {
        const val GEOMETRY = "fullscreen_geometry"
    }

    var items: List<CCTVData> = emptyList()
    var previewWidth = 0
    var previewHeight = 0
    var fullscreen = false

    fun previewRequest(camera: CCTVData, parent: View): RequestBuilder<Bitmap> =
        Glide.with(parent).asBitmap().load(previewUrlProvider(camera))
            .signature(ObjectKey(previewUrlProvider(camera).cacheKey))
            .override(previewWidth, previewHeight)
            .fitCenter().dontAnimate().diskCacheStrategy(DiskCacheStrategy.ALL)
            .listener(object : RequestListener<Bitmap> {
                override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Bitmap>, isFirstResource: Boolean): Boolean {
                    // Exception messages can contain URLs: log types and decoder stack locations only.
                    Timber.tag("CCTVPreview").w("GLIDE failed camera=%s size=%sx%s roots=%s", camera.id, previewWidth, previewHeight,
                        e?.rootCauses?.joinToString { cause ->
                            "${cause.javaClass.simpleName}@${cause.stackTrace.firstOrNull()}"
                        })
                    return false
                }
                override fun onResourceReady(resource: Bitmap, model: Any, target: Target<Bitmap>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                    Timber.tag("CCTVPreview").d("GLIDE ready camera=%s bitmap=%sx%s source=%s target=%s", camera.id, resource.width, resource.height, dataSource, target?.javaClass?.simpleName)
                    return false
                }
            })

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CctvOnlineTabPlayerViewHolder =
        CctvOnlineTabPlayerViewHolder(ItemCctvOnlinePreviewBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        ))

    override fun onBindViewHolder(holder: CctvOnlineTabPlayerViewHolder, position: Int) {
        holder.binding.tvFullscreenTitle.text = items[position].name
        bindGeometry(holder)
        Timber.tag("CCTVPreview").d("BIND position=%s camera=%s request=%sx%s view=%sx%s", position, items[position].id, previewWidth, previewHeight, holder.itemView.width, holder.itemView.height)
        holder.bind(previewRequest(items[position], holder.itemView))
    }

    override fun onBindViewHolder(holder: CctvOnlineTabPlayerViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == GEOMETRY }) bindGeometry(holder)
        else super.onBindViewHolder(holder, position, payloads)
    }

    private fun bindGeometry(holder: CctvOnlineTabPlayerViewHolder) {
        holder.itemView.layoutParams = holder.itemView.layoutParams.apply {
            width = previewWidth
        }
        // Keep clipping on the permanent card, not on the movable live overlay.
        holder.itemView.setBackgroundResource(
            if (fullscreen) android.R.color.black else R.drawable.background_radius_video_clip
        )
        holder.itemView.clipToOutline = !fullscreen
        holder.binding.tvFullscreenTitle.isVisible = fullscreen
    }

    override fun onViewRecycled(holder: CctvOnlineTabPlayerViewHolder) {
        Glide.with(holder.itemView).clear(holder.binding.ivPreview)
        super.onViewRecycled(holder)
    }

    override fun getItemCount() = items.size
}
