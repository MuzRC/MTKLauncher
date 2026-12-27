package com.muzrc.mtklauncher.ui

import android.content.Context
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.muzrc.mtklauncher.R
import com.muzrc.mtklauncher.databinding.ItemAppCardBinding
import com.muzrc.mtklauncher.model.AppBlockReason
import com.muzrc.mtklauncher.model.AppItem
import com.muzrc.mtklauncher.model.AppLimitStatus
import com.muzrc.mtklauncher.security.UsageScheduleManager

class AppGridAdapter(
    private val onAppClick: (AppItem) -> Unit
) : RecyclerView.Adapter<AppGridAdapter.AppViewHolder>() {

    private val items = ArrayList<AppItem>()
    private val limitStatuses = HashMap<String, AppLimitStatus>()
    private var isDarkTheme: Boolean = true
    private var spanCount: Int = 4

    fun submitList(
        newItems: List<AppItem>,
        darkTheme: Boolean,
        columns: Int = spanCount,
        statuses: Map<String, AppLimitStatus>? = null
    ) {
        items.clear()
        items.addAll(newItems)
        if (statuses != null) {
            limitStatuses.clear()
            limitStatuses.putAll(statuses)
        }
        isDarkTheme = darkTheme
        spanCount = columns.coerceIn(2, 6)
        notifyDataSetChanged()
    }

    fun updateLimitStatuses(statuses: Map<String, AppLimitStatus>) {
        limitStatuses.clear()
        limitStatuses.putAll(statuses)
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
        val item = items[position]
        holder.bind(item, isDarkTheme, spanCount, limitStatuses[item.packageName])
    }

    override fun getItemCount(): Int = items.size

    private fun formatShortDuration(context: Context, remainingMs: Long): String {
        if (remainingMs < 60_000L) {
            return context.getString(R.string.app_limit_dur_under_min)
        }
        val totalMinutes = ((remainingMs + 59_999L) / 60_000L).toInt()
        val hours = totalMinutes / 60
        val mins = totalMinutes % 60
        return when {
            hours > 0 && mins > 0 -> context.getString(R.string.app_limit_dur_hours_mins_fmt, hours, mins)
            hours > 0 -> context.getString(R.string.app_limit_dur_hours_fmt, hours)
            else -> context.getString(R.string.app_limit_dur_mins_fmt, mins)
        }
    }

    private fun formatRemainingBadge(context: Context, status: AppLimitStatus, columns: Int): String {
        val hasSession = status.sessionRemainingMs >= 0L
        val hasDaily = status.dailyRemainingMs >= 0L

        if (hasSession && hasDaily) {
            val dailyStr = formatShortDuration(context, status.dailyRemainingMs)
            if (status.dailyRemainingMs <= status.sessionRemainingMs) {
                return context.getString(R.string.app_limit_badge_daily_only_fmt, dailyStr)
            }
            val sessionStr = formatShortDuration(context, status.sessionRemainingMs)
            return if (columns <= 4) {
                context.getString(R.string.app_limit_badge_session_daily_fmt, sessionStr, dailyStr)
            } else {
                context.getString(R.string.app_limit_badge_session_daily_compact_fmt, sessionStr, dailyStr)
            }
        }
        if (hasDaily) {
            val dailyStr = formatShortDuration(context, status.dailyRemainingMs)
            return context.getString(R.string.app_limit_badge_daily_only_fmt, dailyStr)
        }
        if (hasSession) {
            if (status.sessionRemainingMs < 60_000L) {
                return context.getString(R.string.app_limit_badge_under_min)
            }
            val totalMinutes = ((status.sessionRemainingMs + 59_999L) / 60_000L).toInt()
            val hours = totalMinutes / 60
            val mins = totalMinutes % 60
            return when {
                hours > 0 && mins > 0 -> context.getString(R.string.app_limit_badge_hours_mins_fmt, hours, mins)
                hours > 0 -> context.getString(R.string.app_limit_badge_hours_fmt, hours)
                else -> context.getString(R.string.app_limit_badge_mins_fmt, mins)
            }
        }
        return ""
    }

    inner class AppViewHolder(
        private val binding: ItemAppCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: AppItem, darkTheme: Boolean, columns: Int, limitStatus: AppLimitStatus?) {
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
            val badgeSp: Float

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
                    badgeSp = 13f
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
                    badgeSp = 12f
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
                    badgeSp = 11f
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
                    badgeSp = 10f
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
                    badgeSp = 10f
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
            binding.tvAppLimitBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, badgeSp)

            binding.ivAppIcon.setImageDrawable(item.icon)
            binding.tvAppLabel.text = item.label

            if (darkTheme) {
                binding.cardContainer.setBackgroundResource(R.drawable.bg_card_dark)
                binding.tvAppLabel.setTextColor(ContextCompat.getColor(ctx, R.color.dark_text_primary))
            } else {
                binding.cardContainer.setBackgroundResource(R.drawable.bg_card_light)
                binding.tvAppLabel.setTextColor(ContextCompat.getColor(ctx, R.color.light_text_primary))
            }

            if (limitStatus == null || !limitStatus.config.hasAnyLimit()) {
                binding.tvAppLimitBadge.visibility = View.GONE
                binding.ivAppIcon.alpha = 1.0f
                binding.tvAppLabel.alpha = 1.0f
            } else {
                binding.tvAppLimitBadge.visibility = View.VISIBLE
                when (limitStatus.blockReason) {
                    AppBlockReason.COOLDOWN -> {
                        val cd = UsageScheduleManager.formatCountdown(limitStatus.cooldownRemainingMs)
                        binding.tvAppLimitBadge.text = ctx.getString(R.string.app_limit_badge_cooldown_fmt, cd)
                        binding.tvAppLimitBadge.setTextColor(ContextCompat.getColor(ctx, R.color.battery_mid))
                        binding.ivAppIcon.alpha = 0.42f
                        binding.tvAppLabel.alpha = 0.68f
                    }

                    AppBlockReason.DAILY_LIMIT -> {
                        binding.tvAppLimitBadge.text = ctx.getString(R.string.app_limit_badge_daily_done)
                        binding.tvAppLimitBadge.setTextColor(ContextCompat.getColor(ctx, R.color.danger_red))
                        binding.ivAppIcon.alpha = 0.36f
                        binding.tvAppLabel.alpha = 0.62f
                    }

                    AppBlockReason.NONE -> {
                        val badgeText = formatRemainingBadge(ctx, limitStatus, columns)
                        if (badgeText.isEmpty()) {
                            binding.tvAppLimitBadge.visibility = View.GONE
                        } else {
                            binding.tvAppLimitBadge.text = badgeText
                            val accentColor = ContextCompat.getColor(
                                ctx,
                                if (darkTheme) R.color.dark_accent else R.color.light_accent
                            )
                            binding.tvAppLimitBadge.setTextColor(accentColor)
                        }
                        binding.ivAppIcon.alpha = 1.0f
                        binding.tvAppLabel.alpha = 1.0f
                    }
                }
            }

            binding.cardContainer.setOnClickListener {
                onAppClick(item)
            }
            // Kunci susunan: abaikan tekan lama supaya ikon tidak boleh dialih/dibuang
            binding.cardContainer.setOnLongClickListener { true }
        }
    }
}
