package com.muzrc.mtklauncher.security

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import com.muzrc.mtklauncher.AdminActivity
import com.muzrc.mtklauncher.MainActivity
import com.muzrc.mtklauncher.data.LauncherPrefs
import com.muzrc.mtklauncher.model.AppBlockReason
import com.muzrc.mtklauncher.ui.FloatingHomeOverlay

class AppLimitAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appCtx = context.applicationContext
        val prefs = LauncherPrefs(appCtx)

        when (action) {
            AppLimitManager.ACTION_APP_LIMIT_EXPIRED -> {
                val pkg = intent.getStringExtra(AppLimitManager.EXTRA_PACKAGE_NAME).orEmpty()
                if (pkg.isBlank()) return

                val reason = AppLimitManager.onLimitAlarmTriggered(appCtx, prefs, pkg)
                if (reason == AppBlockReason.NONE) return

                FloatingHomeOverlay.hide(appCtx)

                if (AdminActivity.isAdminVisible) {
                    AppLimitManager.broadcastStateChanged(appCtx)
                    return
                }

                val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val isScreenOn = pm?.isInteractive ?: true

                val homeIntent = Intent(appCtx, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                    putExtra(AppLimitManager.EXTRA_PACKAGE_NAME, pkg)
                    putExtra(AppLimitManager.EXTRA_BLOCK_REASON, reason.name)
                    putExtra(
                        AppLimitManager.EXTRA_PLAY_LIMIT_SOUND,
                        isScreenOn && prefs.isEyeBreakSoundEnabled
                    )
                }
                try {
                    appCtx.startActivity(homeIntent)
                } catch (_: Exception) {
                }

                if (isScreenOn && prefs.isEyeBreakSoundEnabled) {
                    BreakSoundPlayer.playOnceForBreak(appCtx, System.currentTimeMillis())
                }
                AppLimitManager.broadcastStateChanged(appCtx)
            }

            AppLimitManager.ACTION_APP_COOLDOWN_END,
            AppLimitManager.ACTION_APP_MIDNIGHT_RESET -> {
                val now = System.currentTimeMillis()
                // Tambah penimbal +2 saat supaya penggera awal sedikit terus menyahgantung app dengan tepat
                AppLimitManager.syncAllLimitsAndAlarms(appCtx, prefs, now + 2_000L)
                AppLimitManager.broadcastStateChanged(appCtx)
            }
        }
    }
}
