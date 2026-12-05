package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.sesameware.smartyard_oem.databinding.ItemCctvOnlineButtonsPageBinding

internal class CctvOnlineButtonsAdapter(
    private var grid: CameraNumberGrid,
    allButtonCount: Int,
    private var lastSelectedIndex: Int,
    private val onButtonClick: (Int) -> Unit
) : RecyclerView.Adapter<CctvOnlineButtonsViewHolder>() {

    var allButtonCount: Int = allButtonCount
        set(value) {
            if (field == value) return
            field = value
            notifyDataSetChanged()
        }

    fun updateGeometry(value: CameraNumberGrid): Boolean {
        if (grid == value) return false
        grid = value
        notifyDataSetChanged()
        return true
    }

    fun pageFor(index: Int) = grid.pageFor(index)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CctvOnlineButtonsViewHolder =
        CctvOnlineButtonsViewHolder(ItemCctvOnlineButtonsPageBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        ), onButtonClick)

    override fun getItemCount() = grid.pageCount(allButtonCount)

    override fun onBindViewHolder(holder: CctvOnlineButtonsViewHolder, position: Int) {
        val firstIndex = grid.capacity * position
        holder.bind(grid, firstIndex, minOf(grid.capacity, allButtonCount - firstIndex), lastSelectedIndex)
    }

    override fun onBindViewHolder(holder: CctvOnlineButtonsViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty()) holder.select(lastSelectedIndex)
        else onBindViewHolder(holder, position)
    }

    /** Only the old and new selection pages need a lightweight highlight update. */
    fun selectButton(index: Int): Int {
        val page = pageFor(index)
        if (lastSelectedIndex == index) return page
        val oldPage = pageFor(lastSelectedIndex)
        lastSelectedIndex = index
        if (oldPage in 0 until itemCount) notifyItemChanged(oldPage, SELECTION)
        if (page != oldPage && page in 0 until itemCount) notifyItemChanged(page, SELECTION)
        return page
    }

    private companion object {
        const val SELECTION = "selection"
    }
}
