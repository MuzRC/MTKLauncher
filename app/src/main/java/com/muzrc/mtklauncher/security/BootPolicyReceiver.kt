package com.muzrc.mtklauncher.security

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import com.muzrc.mtklauncher.data.LauncherPrefs

class BootPolicyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appCtx = context.applicationContext

        when (action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED -> {
                // Dijalankan sebelum PIN skrin kunci dibuka: kunci terus bar notifikasi dari storan Direct Boot
                DeviceOwnerManager.syncDirectBootPolicies(appCtx)
            }

            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_USER_UNLOCKED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val um = appCtx.getSystemService(Context.USER_SERVICE) as? UserManager
                if (um == null || um.isUserUnlocked) {
                    val prefs = LauncherPrefs(appCtx)
                    prefs.syncDirectBootMirror()
                    DeviceOwnerManager.syncPoliciesIfDeviceOwner(appCtx, prefs)
                    UsageScheduleManager.scheduleNextAlarms(appCtx, prefs)
                    AppLimitManager.onDeviceBootOrTimeChanged(appCtx, prefs)
                } else {
                    DeviceOwnerManager.syncDirectBootPolicies(appCtx)
                }
            }
        }
    }
}
