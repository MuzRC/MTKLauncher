package com.muzrc.mtklauncher.security

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.muzrc.mtklauncher.data.LauncherPrefs
import java.util.Calendar
import java.util.Locale

object UsageScheduleManager {

    const val ACTION_SCHEDULE_LOCK = "com.muzrc.mtklauncher.action.SCHEDULE_LOCK"
    const val ACTION_SCHEDULE_UNLOCK = "com.muzrc.mtklauncher.action.SCHEDULE_UNLOCK"
    const val ACTION_SCHEDULE_STATE_CHANGED = "com.muzrc.mtklauncher.action.SCHEDULE_STATE_CHANGED"
    const val EXTRA_LOCK_SCREEN_NOW = "extra_lock_screen_now"

    private const val REQ_ALARM_LOCK = 701
    private const val REQ_ALARM_UNLOCK = 702

    fun isCurrentlyLocked(
        prefs: LauncherPrefs,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        if (!prefs.isScheduleEnabled) return false
        val startMin = prefs.scheduleStartMinutes
        val lockMin = prefs.scheduleLockMinutes
        if (startMin == lockMin) return false

        val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val currentMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)

        val isAllowed = if (startMin < lockMin) {
            // Contoh biasa: mula 08:00, kunci 21:00 -> dibenarkan antara 08:00..20:59
            currentMin in startMin until lockMin
        } else {
            // Contoh rentas tengah malam: mula 20:00, kunci 06:00 -> dibenarkan 20:00..23:59 atau 00:00..05:59
            currentMin >= startMin || currentMin < lockMin
        }
        return !isAllowed
    }

    fun formatMinutes(totalMinutes: Int): String {
        val clamped = totalMinutes.coerceIn(0, 1439)
        val hour = clamped / 60
        val minute = clamped % 60
        return String.format(Locale.US, "%02d:%02d", hour, minute)
    }

    fun scheduleNextAlarms(context: Context, prefs: LauncherPrefs) {
        cancelAlarms(context)
        if (!prefs.isScheduleEnabled) return
        if (prefs.scheduleStartMinutes == prefs.scheduleLockMinutes) return

        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val now = System.currentTimeMillis()

        val nextLockMillis = computeNextOccurrenceMillis(prefs.scheduleLockMinutes, now)
        val nextUnlockMillis = computeNextOccurrenceMillis(prefs.scheduleStartMinutes, now)

        setExactSafe(
            am = am,
            triggerAtMillis = nextLockMillis,
            pendingIntent = buildAlarmPendingIntent(appCtx, ACTION_SCHEDULE_LOCK, REQ_ALARM_LOCK)
        )
        setExactSafe(
            am = am,
            triggerAtMillis = nextUnlockMillis,
            pendingIntent = buildAlarmPendingIntent(appCtx, ACTION_SCHEDULE_UNLOCK, REQ_ALARM_UNLOCK)
        )
    }

    fun cancelAlarms(context: Context) {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try {
            am.cancel(buildAlarmPendingIntent(appCtx, ACTION_SCHEDULE_LOCK, REQ_ALARM_LOCK))
            am.cancel(buildAlarmPendingIntent(appCtx, ACTION_SCHEDULE_UNLOCK, REQ_ALARM_UNLOCK))
        } catch (_: Exception) {
        }
    }

    private fun computeNextOccurrenceMillis(targetMinutes: Int, nowMillis: Long): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, targetMinutes / 60)
            set(Calendar.MINUTE, targetMinutes % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowMillis + 1_000L) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun buildAlarmPendingIntent(
        context: Context,
        action: String,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, ScheduleAlarmReceiver::class.java).apply {
            this.action = action
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, requestCode, intent, flags)
    }

    private fun setExactSafe(
        am: AlarmManager,
        triggerAtMillis: Long,
        pendingIntent: PendingIntent
    ) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                }
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            }
        } catch (_: SecurityException) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            } catch (_: Exception) {
            }
        } catch (_: Exception) {
        }
    }
}
