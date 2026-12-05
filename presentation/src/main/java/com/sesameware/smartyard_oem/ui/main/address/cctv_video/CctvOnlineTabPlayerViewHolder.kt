package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import android.graphics.Bitmap
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.RequestBuilder
import com.sesameware.smartyard_oem.databinding.ItemCctvOnlinePreviewBinding

class CctvOnlineTabPlayerViewHolder(
    val binding: ItemCctvOnlinePreviewBinding
) : RecyclerView.ViewHolder(binding.root) {
    fun bind(request: RequestBuilder<Bitmap>) {
        request.into(binding.ivPreview)
    }
}
