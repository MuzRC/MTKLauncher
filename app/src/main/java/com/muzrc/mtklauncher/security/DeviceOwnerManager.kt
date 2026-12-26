package com.muzrc.mtklauncher.security

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import com.muzrc.mtklauncher.MainActivity
import com.muzrc.mtklauncher.data.LauncherPrefs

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

    fun setStatusBarLocked(context: Context, locked: Boolean): Boolean {
        if (!isDeviceOwner(context)) return false
        return try {
            getDpm(context).setStatusBarDisabled(getAdminComponent(context), locked)
        } catch (_: Exception) {
            false
        }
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

    fun syncPoliciesIfDeviceOwner(context: Context, prefs: LauncherPrefs) {
        if (!isDeviceOwner(context)) return
        setStatusBarLocked(context, prefs.isStatusBarLocked)
        if (prefs.isPersistentHomeLocked) {
            setPersistentHomeLocked(context, true)
        }
    }

    @Suppress("DEPRECATION")
    fun releaseDeviceOwner(context: Context, prefs: LauncherPrefs): Boolean {
        if (!isDeviceOwner(context)) return false
        return try {
            val dpm = getDpm(context)
            val admin = getAdminComponent(context)

            // Pastikan semua sekatan dibuka semula sebelum melepaskan status Device Owner
            try {
                dpm.setStatusBarDisabled(admin, false)
            } catch (_: Exception) {
            }
            try {
                dpm.clearPackagePersistentPreferredActivities(admin, context.packageName)
            } catch (_: Exception) {
            }

            prefs.isStatusBarLocked = false
            prefs.isPersistentHomeLocked = false

            dpm.clearDeviceOwnerApp(context.packageName)
            !isDeviceOwner(context)
        } catch (_: Exception) {
            false
        }
    }
}
