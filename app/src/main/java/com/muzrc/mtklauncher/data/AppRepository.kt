package com.muzrc.mtklauncher.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.muzrc.mtklauncher.model.AppItem

class AppRepository(
    private val context: Context,
    private val prefs: LauncherPrefs
) {

    fun loadAllowedApps(): List<AppItem> {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val whitelist = prefs.getWhitelistedPackages()

        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }

        val resolved = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        val seen = HashSet<String>()
        val result = ArrayList<AppItem>()

        for (info in resolved) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == selfPkg || !seen.add(pkg)) continue
            if (pkg in RESTRICTED_SYSTEM_PACKAGES && pkg !in whitelist) continue
            if (pkg !in whitelist) continue

            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
            val icon = info.loadIcon(pm)
            result.add(AppItem(label = label, packageName = pkg, icon = icon))
        }

        return result.sortedBy { it.label.lowercase() }
    }

    fun launchApp(packageName: String): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            context.startActivity(launchIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private val RESTRICTED_SYSTEM_PACKAGES = setOf(
            "com.android.settings",
            "com.android.vending",
            "com.android.chrome",
            "com.google.android.gm",
            "com.android.calendar",
            "com.android.launcher3"
        )
    }
}
