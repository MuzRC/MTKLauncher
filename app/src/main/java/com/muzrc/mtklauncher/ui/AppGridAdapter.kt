package com.muzrc.mtklauncher.ui

import android.util.TypedValue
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
    private var spanCount: Int = 4

    fun submitList(newItems: List<AppItem>, darkTheme: Boolean, columns: Int = spanCount) {
        items.clear()
        items.addAll(newItems)
        isDarkTheme = darkTheme
        spanCount = columns.coerceIn(2, 6)
        notifyDataSetChanged()
    }

    fun updateTheme(darkTheme: Boolean) {
        if (isDarkTheme != darkTheme) {
            isDarkTheme = darkTheme
            notifyDataSetChanged()
        }
    }

    fun updateSpanCount(columns: Int) {
        val clamped = columns.coerceIn(2, 6)
        if (spanCount != clamped) {
            spanCount = clamped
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
        holder.bind(items[position], isDarkTheme, spanCount)
    }

    override fun getItemCount(): Int = items.size

    inner class AppViewHolder(
        private val binding: ItemAppCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: AppItem, darkTheme: Boolean, columns: Int) {
            val ctx = binding.root.context
            val density = ctx.resources.displayMetrics.density
            fun dp(value: Int): Int = (value * density).toInt()

            val outerPadDp: Int
            val minHeightDp: Int
            val iconSizeDp: Int
            val padHorizDp: Int
            val padTopDp: Int
            val padBottomDp: Int
            val labelTopDp: Int
            val textSp: Float

            when {
                columns <= 2 -> {
                    outerPadDp = 10
                    minHeightDp = 168
                    iconSizeDp = 84
                    padHorizDp = 16
                    padTopDp = 20
                    padBottomDp = 18
                    labelTopDp = 14
                    textSp = 17f
                }

                columns == 3 -> {
                    outerPadDp = 8
                    minHeightDp = 152
                    iconSizeDp = 74
                    padHorizDp = 12
                    padTopDp = 18
                    padBottomDp = 16
                    labelTopDp = 12
                    textSp = 15f
                }

                columns == 4 -> {
                    outerPadDp = 8
                    minHeightDp = 142
                    iconSizeDp = 66
                    padHorizDp = 10
                    padTopDp = 16
                    padBottomDp = 14
                    labelTopDp = 10
                    textSp = 14f
                }

                columns == 5 -> {
                    outerPadDp = 6
                    minHeightDp = 122
                    iconSizeDp = 54
                    padHorizDp = 8
                    padTopDp = 12
                    padBottomDp = 12
                    labelTopDp = 8
                    textSp = 13f
                }

                else -> {
                    outerPadDp = 5
                    minHeightDp = 108
                    iconSizeDp = 46
                    padHorizDp = 6
                    padTopDp = 10
                    padBottomDp = 10
                    labelTopDp = 6
                    textSp = 12f
                }
            }

            val outerPadPx = dp(outerPadDp)
            binding.cardOuterFrame.setPadding(outerPadPx, outerPadPx, outerPadPx, outerPadPx)

            binding.cardContainer.minimumHeight = dp(minHeightDp)
            binding.cardContainer.setPadding(
                dp(padHorizDp),
                dp(padTopDp),
                dp(padHorizDp),
                dp(padBottomDp)
            )

            val iconLp = binding.ivAppIcon.layoutParams
            val iconPx = dp(iconSizeDp)
            if (iconLp.width != iconPx || iconLp.height != iconPx) {
                iconLp.width = iconPx
                iconLp.height = iconPx
                binding.ivAppIcon.layoutParams = iconLp
            }

            val labelLp = binding.tvAppLabel.layoutParams as ViewGroup.MarginLayoutParams
            val topMarginPx = dp(labelTopDp)
            if (labelLp.topMargin != topMarginPx) {
                labelLp.topMargin = topMarginPx
                binding.tvAppLabel.layoutParams = labelLp
            }
            binding.tvAppLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)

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
