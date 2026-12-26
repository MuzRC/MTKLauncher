package com.muzrc.mtklauncher.security

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import com.muzrc.mtklauncher.AdminActivity
import com.muzrc.mtklauncher.MainActivity
import com.muzrc.mtklauncher.data.LauncherPrefs
import com.muzrc.mtklauncher.ui.FloatingHomeOverlay

class ScheduleAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appCtx = context.applicationContext
        val prefs = LauncherPrefs(appCtx)

        // Jadualkan semula penggera hari berikutnya dengan segera
        UsageScheduleManager.scheduleNextAlarms(appCtx, prefs)

        when (action) {
            UsageScheduleManager.ACTION_SCHEDULE_LOCK -> {
                if (!UsageScheduleManager.isCurrentlyLocked(prefs)) return

                // Sorokkan butang terapung supaya tidak kekal atas skrin
                FloatingHomeOverlay.hide(appCtx)

                // Jangan ganggu ibu bapa jika Panel Admin sedang dibuka (contoh semasa kemas kini APK)
                if (AdminActivity.isAdminVisible) {
                    notifyLauncherStateChanged(appCtx)
                    return
                }

                val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val isScreenOn = pm?.isInteractive ?: true

                // Tarik skrin keluar daripada aplikasi budak kembali ke Skrin Waktu Rehat MTKLauncher
                val homeIntent = Intent(appCtx, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                    putExtra(
                        UsageScheduleManager.EXTRA_LOCK_SCREEN_NOW,
                        isScreenOn && prefs.isScheduleLockScreenNow
                    )
                }
                try {
                    appCtx.startActivity(homeIntent)
                } catch (_: Exception) {
                    if (isScreenOn && prefs.isScheduleLockScreenNow) {
                        DeviceOwnerManager.lockScreenNow(appCtx)
                    }
                }
                notifyLauncherStateChanged(appCtx)
            }

            UsageScheduleManager.ACTION_SCHEDULE_UNLOCK -> {
                notifyLauncherStateChanged(appCtx)
            }
        }
    }

    private fun notifyLauncherStateChanged(context: Context) {
        val updateIntent = Intent(UsageScheduleManager.ACTION_SCHEDULE_STATE_CHANGED).apply {
            setPackage(context.packageName)
        }
        try {
            context.sendBroadcast(updateIntent)
        } catch (_: Exception) {
        }
    }
}
