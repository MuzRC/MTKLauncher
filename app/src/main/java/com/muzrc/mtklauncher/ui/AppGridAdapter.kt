package com.muzrc.mtklauncher.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.muzrc.mtklauncher.R
import com.muzrc.mtklauncher.databinding.ItemAppCardBinding
import com.muzrc.mtklauncher.model.AppItem

class AppGridAdapter(
    private val onAppClick: (AppItem) -> Unit
) : RecyclerView.Adapter<AppGridAdapter.AppViewHolder>() {

    private val items = ArrayList<AppItem>()
    private var isDarkTheme: Boolean = true

    fun submitList(newItems: List<AppItem>, darkTheme: Boolean) {
        items.clear()
        items.addAll(newItems)
        isDarkTheme = darkTheme
        notifyDataSetChanged()
    }

    fun updateTheme(darkTheme: Boolean) {
        if (isDarkTheme != darkTheme) {
            isDarkTheme = darkTheme
            notifyDataSetChanged()
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val binding = ItemAppCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AppViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        holder.bind(items[position], isDarkTheme)
    }

    override fun getItemCount(): Int = items.size

    inner class AppViewHolder(
        private val binding: ItemAppCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: AppItem, darkTheme: Boolean) {
            val ctx = binding.root.context
            binding.ivAppIcon.setImageDrawable(item.icon)
            binding.tvAppLabel.text = item.label

            if (darkTheme) {
                binding.cardContainer.setBackgroundResource(R.drawable.bg_card_dark)
                binding.tvAppLabel.setTextColor(ContextCompat.getColor(ctx, R.color.dark_text_primary))
            } else {
                binding.cardContainer.setBackgroundResource(R.drawable.bg_card_light)
                binding.tvAppLabel.setTextColor(ContextCompat.getColor(ctx, R.color.light_text_primary))
            }

            binding.cardContainer.setOnClickListener {
                onAppClick(item)
            }
            // Kunci susunan: abaikan tekan lama supaya ikon tidak boleh dialih/dibuang
            binding.cardContainer.setOnLongClickListener { true }
        }
    }
}
