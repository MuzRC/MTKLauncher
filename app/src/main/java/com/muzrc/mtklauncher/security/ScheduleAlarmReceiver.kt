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
        val now = System.currentTimeMillis()

        // Bersihkan status ujian jika penggera tamat ujian berbunyi atau tempoh ujian sudah berlalu
        val savedTestEnd = prefs.testBreakEndMillis
        if (savedTestEnd > 0L &&
            (action == UsageScheduleManager.ACTION_TEST_EYE_BREAK_END || now >= savedTestEnd) &&
            now + 5_000L >= savedTestEnd
        ) {
            prefs.clearTestBreak()
            UsageScheduleManager.cancelTestBreakAlarms(appCtx)
        }

        // Gunakan penimbal +5 saat bagi mengelakkan penggera awal beberapa milisaat menjadual semula titik sama
        val stateCheck = UsageScheduleManager.evaluateState(prefs, now + 5_000L)
        UsageScheduleManager.scheduleNextAlarms(appCtx, prefs, now + 5_000L)

        when (action) {
            UsageScheduleManager.ACTION_SCHEDULE_LOCK -> {
                if (stateCheck.mode != ScheduleMode.MAIN_LOCK) return

                FloatingHomeOverlay.hide(appCtx)

                if (AdminActivity.isAdminVisible) {
                    UsageScheduleManager.broadcastStateChanged(appCtx)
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
                UsageScheduleManager.broadcastStateChanged(appCtx)
            }

            UsageScheduleManager.ACTION_EYE_BREAK_START,
            UsageScheduleManager.ACTION_TEST_EYE_BREAK_START -> {
                if (stateCheck.mode != ScheduleMode.EYE_BREAK) return
                if (action == UsageScheduleManager.ACTION_TEST_EYE_BREAK_START && !stateCheck.isTestBreak) {
                    return
                }

                FloatingHomeOverlay.hide(appCtx)

                if (AdminActivity.isAdminVisible) {
                    UsageScheduleManager.broadcastStateChanged(appCtx)
                    return
                }

                val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val isScreenOn = pm?.isInteractive ?: true

                // Tarik skrin pulang ke Skrin Rehat Mata (biarkan skrin menyala supaya nampak mesej)
                val homeIntent = Intent(appCtx, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                    putExtra(
                        UsageScheduleManager.EXTRA_PLAY_BREAK_SOUND,
                        isScreenOn && prefs.isEyeBreakSoundEnabled
                    )
                    putExtra(
                        UsageScheduleManager.EXTRA_BREAK_END_MILLIS,
                        stateCheck.endMillis
                    )
                }
                try {
                    appCtx.startActivity(homeIntent)
                } catch (_: Exception) {
                }
                if (isScreenOn && prefs.isEyeBreakSoundEnabled) {
                    BreakSoundPlayer.playOnceForBreak(appCtx, stateCheck.endMillis)
                }
                UsageScheduleManager.broadcastStateChanged(appCtx)
            }

            UsageScheduleManager.ACTION_EYE_BREAK_END,
            UsageScheduleManager.ACTION_TEST_EYE_BREAK_END,
            UsageScheduleManager.ACTION_SCHEDULE_UNLOCK -> {
                UsageScheduleManager.broadcastStateChanged(appCtx)
            }
        }
    }
}
