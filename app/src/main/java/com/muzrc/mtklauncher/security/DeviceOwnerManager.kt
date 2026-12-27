package com.muzrc.mtklauncher.security

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import com.muzrc.mtklauncher.MainActivity
import com.muzrc.mtklauncher.data.LauncherPrefs
import com.muzrc.mtklauncher.ui.FloatingHomeOverlay

object DeviceOwnerManager {

    private fun getDpm(context: Context): DevicePolicyManager {
        return context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    }

    fun getAdminComponent(context: Context): ComponentName {
        return ComponentName(context.applicationContext, MtkDeviceAdminReceiver::class.java)
    }

    fun isDeviceOwner(context: Context): Boolean {
        return try {
            getDpm(context).isDeviceOwnerApp(context.packageName)
        } catch (_: Exception) {
            false
        }
    }

    fun setPackageSuspended(context: Context, packageName: String, suspended: Boolean): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || pkg == context.packageName) return false
        return setPackagesSuspended(context, listOf(pkg), suspended)
    }

    fun setPackagesSuspended(
        context: Context,
        packages: Collection<String>,
        suspended: Boolean
    ): Boolean {
        if (!isDeviceOwner(context)) return false
        val safeList = packages
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != context.packageName }
            .distinct()
        if (safeList.isEmpty()) return true
        return try {
            val dpm = getDpm(context)
            val admin = getAdminComponent(context)
            val failed = dpm.setPackagesSuspended(admin, safeList.toTypedArray(), suspended)
            failed == null || failed.isEmpty()
        } catch (_: Exception) {
            false
        }
    }

    fun setStatusBarLocked(context: Context, locked: Boolean): Boolean {
        if (!isDeviceOwner(context)) return false
        val dpm = getDpm(context)
        val admin = getAdminComponent(context)
        val ok = try {
            dpm.setStatusBarDisabled(admin, locked)
        } catch (_: Exception) {
            false
        }
        // Kunci juga ciri skrin kunci (kekal merentasi restart) bagi menutup celah sebelum buka PIN
        try {
            dpm.setKeyguardDisabledFeatures(
                admin,
                if (locked) {
                    DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_ALL
                } else {
                    DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_NONE
                }
            )
        } catch (_: Exception) {
        }
        return ok
    }

    fun setPersistentHomeLocked(context: Context, locked: Boolean): Boolean {
        if (!isDeviceOwner(context)) return false
        return try {
            val dpm = getDpm(context)
            val admin = getAdminComponent(context)
            if (locked) {
                val filter = IntentFilter(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addCategory(Intent.CATEGORY_DEFAULT)
                }
                val homeActivity = ComponentName(context.applicationContext, MainActivity::class.java)
                dpm.addPersistentPreferredActivity(admin, filter, homeActivity)
            } else {
                dpm.clearPackagePersistentPreferredActivities(admin, context.packageName)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun lockScreenNow(context: Context): Boolean {
        if (!isDeviceOwner(context)) return false
        return try {
            getDpm(context).lockNow()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun isInLockTaskMode(context: Context): Boolean {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
        } catch (_: Exception) {
            false
        }
    }

    fun syncLockTaskPackages(context: Context, prefs: LauncherPrefs): Boolean {
        if (!isDeviceOwner(context)) return false
        return try {
            val dpm = getDpm(context)
            val admin = getAdminComponent(context)
            if (prefs.isRecentItemsLocked) {
                val allowedPackages = LinkedHashSet<String>()
                allowedPackages.add(context.packageName)
                prefs.getWhitelistedPackages()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { allowedPackages.add(it) }

                dpm.setLockTaskPackages(admin, allowedPackages.toTypedArray())

                // Pada Android 9+ (API 28+), kekalkan Home & menu kuasa tetapi halang Overview (Recent Items).
                // Pada Android 8.0 (API 26), Mod Lock Task menyembunyikan kedua-dua Recent Items dan Home.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val features = DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
                        DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS
                    dpm.setLockTaskFeatures(admin, features)
                }
            } else {
                dpm.setLockTaskPackages(admin, emptyArray())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun setRecentItemsLocked(activity: Activity, prefs: LauncherPrefs, locked: Boolean): Boolean {
        if (!isDeviceOwner(activity)) return false
        val previous = prefs.isRecentItemsLocked
        prefs.isRecentItemsLocked = locked
        val ok = syncLockTaskPackages(activity, prefs)
        if (!ok) {
            prefs.isRecentItemsLocked = previous
            return false
        }
        if (!locked) {
            stopLockTaskSafe(activity)
        }
        return true
    }

    fun startLockTaskIfEnabled(activity: Activity, prefs: LauncherPrefs): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        if (!prefs.isRecentItemsLocked || !isDeviceOwner(activity)) return false
        return try {
            val dpm = getDpm(activity)
            if (!dpm.isLockTaskPermitted(activity.packageName)) {
                syncLockTaskPackages(activity, prefs)
            }
            if (!dpm.isLockTaskPermitted(activity.packageName)) {
                return false
            }
            if (!isInLockTaskMode(activity)) {
                activity.startLockTask()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stopLockTaskSafe(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        try {
            if (isInLockTaskMode(activity)) {
                activity.stopLockTask()
            }
        } catch (_: Exception) {
        }
    }

    fun syncPoliciesIfDeviceOwner(context: Context, prefs: LauncherPrefs) {
        if (!isDeviceOwner(context)) return
        setStatusBarLocked(context, prefs.isStatusBarLocked)
        if (prefs.isPersistentHomeLocked) {
            setPersistentHomeLocked(context, true)
        }
        syncLockTaskPackages(context, prefs)
    }

    fun syncDirectBootPolicies(context: Context) {
        if (!isDeviceOwner(context)) return
        if (LauncherPrefs.isStatusBarLockedDirectBoot(context)) {
            setStatusBarLocked(context, true)
        }
        if (LauncherPrefs.isPersistentHomeLockedDirectBoot(context)) {
            setPersistentHomeLocked(context, true)
        }
    }

    @Suppress("DEPRECATION")
    fun releaseDeviceOwner(context: Context, prefs: LauncherPrefs): Boolean {
        if (!isDeviceOwner(context)) return false
        return try {
            val dpm = getDpm(context)
            val admin = getAdminComponent(context)

            FloatingHomeOverlay.hide(context)
            UsageScheduleManager.cancelAlarms(context)
            UsageScheduleManager.cancelTestBreakAlarms(context)
            // Buka semula semua app yang pernah digantung oleh Had Masa Per-App sebelum lepas Device Owner
            AppLimitManager.releaseAllForDeviceOwnerExit(context, prefs)

            // Hentikan Mod Lock Task dahulu sebelum melepaskan polisi dan status Device Owner
            if (context is Activity) {
                stopLockTaskSafe(context)
            }
            try {
                dpm.setLockTaskPackages(admin, emptyArray())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
                }
            } catch (_: Exception) {
            }
            try {
                dpm.setStatusBarDisabled(admin, false)
            } catch (_: Exception) {
            }
            try {
                dpm.setKeyguardDisabledFeatures(
                    admin,
                    DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_NONE
                )
            } catch (_: Exception) {
            }
            try {
                dpm.clearPackagePersistentPreferredActivities(admin, context.packageName)
            } catch (_: Exception) {
            }

            prefs.isStatusBarLocked = false
            prefs.isPersistentHomeLocked = false
            prefs.isRecentItemsLocked = false

            dpm.clearDeviceOwnerApp(context.packageName)
            !isDeviceOwner(context)
        } catch (_: Exception) {
            false
        }
    }
}
