package com.muzrc.mtklauncher.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.muzrc.mtklauncher.R
import com.muzrc.mtklauncher.databinding.ItemAdminAppBinding
import com.muzrc.mtklauncher.model.AppItem

class AdminAppListAdapter(
    private val onTogglePackage: (String, Boolean) -> Unit
) : RecyclerView.Adapter<AdminAppListAdapter.AdminAppViewHolder>() {

    private val allItems = ArrayList<AppItem>()
    private val filteredItems = ArrayList<AppItem>()
    private val allowedPackages = HashSet<String>()
    private var currentQuery: String = ""
    private var isDarkTheme: Boolean = true

    fun submitData(items: List<AppItem>, whitelist: Set<String>, darkTheme: Boolean) {
        allItems.clear()
        allItems.addAll(items)
        allowedPackages.clear()
        allowedPackages.addAll(whitelist)
        isDarkTheme = darkTheme
        applyFilterInternal()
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

            if (isDarkTheme) {
                binding.rowAppContainer.setBackgroundResource(R.drawable.bg_card_dark)
                binding.tvAdminAppName.setTextColor(ContextCompat.getColor(ctx, R.color.dark_text_primary))
                binding.tvAdminAppPkg.setTextColor(ContextCompat.getColor(ctx, R.color.dark_text_secondary))
            } else {
                binding.rowAppContainer.setBackgroundResource(R.drawable.bg_card_light)
                binding.tvAdminAppName.setTextColor(ContextCompat.getColor(ctx, R.color.light_text_primary))
                binding.tvAdminAppPkg.setTextColor(ContextCompat.getColor(ctx, R.color.light_text_secondary))
            }

            binding.switchAppAllowed.setOnCheckedChangeListener(null)
            val checked = item.packageName in allowedPackages
            binding.switchAppAllowed.isChecked = checked

            binding.switchAppAllowed.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) {
                    allowedPackages.add(item.packageName)
                } else {
                    allowedPackages.remove(item.packageName)
                }
                onTogglePackage(item.packageName, isChecked)
            }

            binding.rowAppContainer.setOnClickListener {
                binding.switchAppAllowed.toggle()
            }
        }
    }
}
