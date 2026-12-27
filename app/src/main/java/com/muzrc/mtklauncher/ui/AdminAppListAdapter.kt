package com.muzrc.mtklauncher.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.muzrc.mtklauncher.R
import com.muzrc.mtklauncher.databinding.ItemAdminAppBinding
import com.muzrc.mtklauncher.model.AppBlockReason
import com.muzrc.mtklauncher.model.AppItem
import com.muzrc.mtklauncher.model.AppLimitConfig
import com.muzrc.mtklauncher.model.AppLimitStatus
import com.muzrc.mtklauncher.security.UsageScheduleManager

class AdminAppListAdapter(
    private val onTogglePackage: (String, Boolean) -> Unit,
    private val onConfigureLimit: (AppItem) -> Unit
) : RecyclerView.Adapter<AdminAppListAdapter.AdminAppViewHolder>() {

    private val allItems = ArrayList<AppItem>()
    private val filteredItems = ArrayList<AppItem>()
    private val allowedPackages = HashSet<String>()
    private val limitConfigs = HashMap<String, AppLimitConfig>()
    private val limitStatuses = HashMap<String, AppLimitStatus>()
    private var currentQuery: String = ""
    private var isDarkTheme: Boolean = true

    fun submitData(
        items: List<AppItem>,
        whitelist: Set<String>,
        darkTheme: Boolean,
        configs: Map<String, AppLimitConfig> = emptyMap(),
        statuses: Map<String, AppLimitStatus> = emptyMap()
    ) {
        allItems.clear()
        allItems.addAll(items)
        allowedPackages.clear()
        allowedPackages.addAll(whitelist)
        limitConfigs.clear()
        limitConfigs.putAll(configs)
        limitStatuses.clear()
        limitStatuses.putAll(statuses)
        isDarkTheme = darkTheme
        applyFilterInternal()
    }

    fun updateAppLimits(
        configs: Map<String, AppLimitConfig>,
        statuses: Map<String, AppLimitStatus>
    ) {
        limitConfigs.clear()
        limitConfigs.putAll(configs)
        limitStatuses.clear()
        limitStatuses.putAll(statuses)
        notifyDataSetChanged()
    }

    fun filter(query: String) {
        currentQuery = query.trim().lowercase()
        applyFilterInternal()
    }

    fun updateTheme(darkTheme: Boolean) {
        if (isDarkTheme != darkTheme) {
            isDarkTheme = darkTheme
            notifyDataSetChanged()
        }
    }

    private fun applyFilterInternal() {
        filteredItems.clear()
        if (currentQuery.isEmpty()) {
            filteredItems.addAll(allItems)
        } else {
            for (item in allItems) {
                if (item.label.lowercase().contains(currentQuery) ||
                    item.packageName.lowercase().contains(currentQuery)
                ) {
                    filteredItems.add(item)
                }
            }
        }
        notifyDataSetChanged()
    }

    private fun buildLimitSummary(
        ctx: Context,
        cfg: AppLimitConfig,
        status: AppLimitStatus?
    ): String {
        val parts = ArrayList<String>()
        if (cfg.isEntertainmentGroup) {
            parts.add(ctx.getString(R.string.admin_app_limit_part_entertainment))
        }
        if (cfg.sessionLimitMinutes > 0) {
            parts.add(ctx.getString(R.string.admin_app_limit_part_session, cfg.sessionLimitMinutes))
        }
        if (cfg.cooldownMinutes > 0 && (cfg.sessionLimitMinutes > 0 || cfg.isEntertainmentGroup)) {
            parts.add(ctx.getString(R.string.admin_app_limit_part_cooldown, cfg.cooldownMinutes))
        }
        if (cfg.dailyLimitMinutes > 0) {
            parts.add(ctx.getString(R.string.admin_app_limit_part_daily, cfg.dailyLimitMinutes))
        }
        if (status != null) {
            when (status.blockReason) {
                AppBlockReason.COOLDOWN -> {
                    val cd = UsageScheduleManager.formatCountdown(status.cooldownRemainingMs)
                    parts.add(ctx.getString(R.string.app_limit_badge_cooldown_fmt, cd))
                }
                AppBlockReason.DAILY_LIMIT -> {
                    parts.add(ctx.getString(R.string.app_limit_badge_daily_done))
                }
                AppBlockReason.NONE -> {
                    val usedMin = (status.dailyUsedMs / 60_000L).toInt()
                    if (usedMin > 0) {
                        parts.add(ctx.getString(R.string.admin_app_limit_part_used, usedMin))
                    }
                }
            }
        }
        return parts.joinToString(" • ")
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AdminAppViewHolder {
        val binding = ItemAdminAppBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AdminAppViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AdminAppViewHolder, position: Int) {
        holder.bind(filteredItems[position])
    }

    override fun getItemCount(): Int = filteredItems.size

    inner class AdminAppViewHolder(
        private val binding: ItemAdminAppBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: AppItem) {
            val ctx = binding.root.context
            binding.ivAdminAppIcon.setImageDrawable(item.icon)
            binding.tvAdminAppName.text = item.label
            binding.tvAdminAppPkg.text = item.packageName

            val primaryText = ContextCompat.getColor(
                ctx,
                if (isDarkTheme) R.color.dark_text_primary else R.color.light_text_primary
            )
            val secondaryText = ContextCompat.getColor(
                ctx,
                if (isDarkTheme) R.color.dark_text_secondary else R.color.light_text_secondary
            )
            val accentColor = ContextCompat.getColor(
                ctx,
                if (isDarkTheme) R.color.dark_accent else R.color.light_accent
            )
            val secondaryBtnBg = if (isDarkTheme) {
                R.drawable.bg_button_secondary_dark
            } else {
                R.drawable.bg_button_secondary_light
            }

            if (isDarkTheme) {
                binding.rowAppContainer.setBackgroundResource(R.drawable.bg_card_dark)
            } else {
                binding.rowAppContainer.setBackgroundResource(R.drawable.bg_card_light)
            }
            binding.tvAdminAppName.setTextColor(primaryText)
            binding.tvAdminAppPkg.setTextColor(secondaryText)

            val checked = item.packageName in allowedPackages
            val cfg = limitConfigs[item.packageName]
            val status = limitStatuses[item.packageName]
            val hasLimit = cfg != null && cfg.hasAnyLimit()

            if (checked) {
                binding.btnAdminAppLimit.visibility = View.VISIBLE
                if (hasLimit) {
                    binding.btnAdminAppLimit.setBackgroundResource(R.drawable.bg_button_accent)
                    binding.btnAdminAppLimit.setTextColor(
                        ContextCompat.getColor(ctx, R.color.button_accent_text)
                    )
                } else {
                    binding.btnAdminAppLimit.setBackgroundResource(secondaryBtnBg)
                    binding.btnAdminAppLimit.setTextColor(primaryText)
                }
            } else {
                binding.btnAdminAppLimit.visibility = View.GONE
            }

            if (hasLimit && cfg != null) {
                binding.tvAdminAppLimitSummary.visibility = View.VISIBLE
                binding.tvAdminAppLimitSummary.text = buildLimitSummary(ctx, cfg, status)
                val summaryColor = when (status?.blockReason) {
                    AppBlockReason.COOLDOWN -> ContextCompat.getColor(ctx, R.color.battery_mid)
                    AppBlockReason.DAILY_LIMIT -> ContextCompat.getColor(ctx, R.color.danger_red)
                    else -> accentColor
                }
                binding.tvAdminAppLimitSummary.setTextColor(summaryColor)
            } else {
                binding.tvAdminAppLimitSummary.visibility = View.GONE
            }

            binding.btnAdminAppLimit.setOnClickListener {
                onConfigureLimit(item)
            }

            binding.switchAppAllowed.setOnCheckedChangeListener(null)
            binding.switchAppAllowed.isChecked = checked

            binding.switchAppAllowed.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) {
                    allowedPackages.add(item.packageName)
                } else {
                    allowedPackages.remove(item.packageName)
                }
                onTogglePackage(item.packageName, isChecked)
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    notifyItemChanged(pos)
                }
            }

            binding.rowAppContainer.setOnClickListener {
                binding.switchAppAllowed.toggle()
            }
        }
    }
}
