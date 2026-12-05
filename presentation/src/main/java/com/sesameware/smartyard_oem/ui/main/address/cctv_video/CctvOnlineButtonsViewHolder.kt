package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.databinding.ItemCctvOnlineButtonsPageBinding

internal class CctvOnlineButtonsViewHolder(
    private val binding: ItemCctvOnlineButtonsPageBinding,
    private val onButtonClick: (Int) -> Unit
) : RecyclerView.ViewHolder(binding.root) {
    private val buttons = mutableListOf<TextView>()
    private var firstIndex = 0

    fun bind(grid: CameraNumberGrid, firstIndex: Int, count: Int, selectedIndex: Int) {
        this.firstIndex = firstIndex
        binding.root.layoutParams = binding.root.layoutParams.apply {
            width = grid.width
            height = grid.height
        }
        // Reuse cells across size changes; never rebuild the adapter for each measurement.
        val inflater = LayoutInflater.from(binding.root.context)
        while (buttons.size < grid.capacity) {
            val button = inflater.inflate(R.layout.item_cctv_online_button, binding.root, false) as TextView
            binding.root.addView(button)
            buttons.add(button)
        }
        buttons.forEachIndexed { i, button ->
            button.visibility = if (i < count) View.VISIBLE else View.GONE
            if (i < count) {
                val column = i % grid.columns
                val row = i / grid.columns
                val left = if (grid.columns == 1) (grid.width - grid.buttonSize) / 2
                    else grid.inset + column * (grid.buttonSize + grid.horizontalGap)
                button.layoutParams = FrameLayout.LayoutParams(grid.buttonSize, grid.buttonSize, Gravity.TOP or Gravity.START).apply {
                    marginStart = left
                    topMargin = row * (grid.buttonSize + grid.verticalGap)
                }
                val index = firstIndex + i
                button.text = (index + 1).toString()
                button.setOnClickListener { onButtonClick(index) }
            } else {
                button.setOnClickListener(null)
            }
        }
        select(selectedIndex)
    }

    fun select(index: Int) {
        buttons.forEachIndexed { i, button ->
            val selected = firstIndex + i == index
            if (button.isSelected != selected) button.isSelected = selected
        }
    }
}
