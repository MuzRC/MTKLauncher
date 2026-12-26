package com.muzrc.mtklauncher.security

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.muzrc.mtklauncher.data.LauncherPrefs
import java.util.Calendar
import java.util.Locale

enum class ScheduleMode {
    ALLOWED,
    EYE_BREAK,
    MAIN_LOCK
}

data class ScheduleState(
    val mode: ScheduleMode,
    val endMillis: Long = 0L,
    val remainingMillis: Long = 0L,
    val nextUnlockMinutes: Int = 0,
    val isTestBreak: Boolean = false,
    val isTestBreakPending: Boolean = false,
    val testBreakStartsInMillis: Long = 0L
)

data class TestBreakInfo(
    val startMillis: Long,
    val endMillis: Long,
    val delaySeconds: Int,
    val restMinutes: Int
)

object UsageScheduleManager {

    const val ACTION_SCHEDULE_LOCK = "com.muzrc.mtklauncher.action.SCHEDULE_LOCK"
    const val ACTION_SCHEDULE_UNLOCK = "com.muzrc.mtklauncher.action.SCHEDULE_UNLOCK"
    const val ACTION_EYE_BREAK_START = "com.muzrc.mtklauncher.action.EYE_BREAK_START"
    const val ACTION_EYE_BREAK_END = "com.muzrc.mtklauncher.action.EYE_BREAK_END"
    const val ACTION_TEST_EYE_BREAK_START = "com.muzrc.mtklauncher.action.TEST_EYE_BREAK_START"
    const val ACTION_TEST_EYE_BREAK_END = "com.muzrc.mtklauncher.action.TEST_EYE_BREAK_END"
    const val ACTION_SCHEDULE_STATE_CHANGED = "com.muzrc.mtklauncher.action.SCHEDULE_STATE_CHANGED"

    const val EXTRA_LOCK_SCREEN_NOW = "extra_lock_screen_now"
    const val EXTRA_PLAY_BREAK_SOUND = "extra_play_break_sound"
    const val EXTRA_BREAK_END_MILLIS = "extra_break_end_millis"

    const val TEST_BREAK_DELAY_SECONDS = 15
    const val TEST_BREAK_DELAY_MS = TEST_BREAK_DELAY_SECONDS * 1_000L

    private const val REQ_ALARM_LOCK = 701
    private const val REQ_ALARM_UNLOCK = 702
    private const val REQ_ALARM_BREAK_START = 703
    private const val REQ_ALARM_BREAK_END = 704
    private const val REQ_ALARM_TEST_BREAK_START = 705
    private const val REQ_ALARM_TEST_BREAK_END = 706

    private data class ActiveWindow(
        val startMillis: Long,
        val endMillis: Long
    )

    fun evaluateState(
        prefs: LauncherPrefs,
        nowMillis: Long = System.currentTimeMillis()
    ): ScheduleState {
        // 1. Utamakan mod ujian Skrin Rehat (lengahan 15 saat + tempoh rehat lalai/semasa)
        if (prefs.hasActiveOrPendingTestBreak(nowMillis)) {
            val testStart = prefs.testBreakStartMillis
            val testEnd = prefs.testBreakEndMillis

            if (nowMillis < testStart) {
                val startsIn = (testStart - nowMillis).coerceAtLeast(0L)
                return ScheduleState(
                    mode = ScheduleMode.ALLOWED,
                    endMillis = testStart,
                    remainingMillis = startsIn,
                    nextUnlockMinutes = prefs.scheduleStartMinutes,
                    isTestBreak = false,
                    isTestBreakPending = true,
                    testBreakStartsInMillis = startsIn
                )
            }

            if (nowMillis < testEnd) {
                val endCal = Calendar.getInstance().apply { timeInMillis = testEnd }
                val endMinOfDay = endCal.get(Calendar.HOUR_OF_DAY) * 60 + endCal.get(Calendar.MINUTE)
                return ScheduleState(
                    mode = ScheduleMode.EYE_BREAK,
                    endMillis = testEnd,
                    remainingMillis = (testEnd - nowMillis).coerceAtLeast(0L),
                    nextUnlockMinutes = endMinOfDay,
                    isTestBreak = true,
                    isTestBreakPending = false,
                    testBreakStartsInMillis = 0L
                )
            }
        }

        // 2. Penilaian jadual waktu biasa
        if (!prefs.isScheduleEnabled) {
            return ScheduleState(mode = ScheduleMode.ALLOWED)
        }
        val startMin = prefs.scheduleStartMinutes
        val lockMin = prefs.scheduleLockMinutes
        if (startMin == lockMin) {
            return ScheduleState(mode = ScheduleMode.ALLOWED)
        }

        val activeWindow = findActiveWindow(startMin, lockMin, nowMillis)
        if (activeWindow == null) {
            val nextUnlockMs = computeNextOccurrenceMillis(startMin, nowMillis)
            return ScheduleState(
                mode = ScheduleMode.MAIN_LOCK,
                endMillis = nextUnlockMs,
                remainingMillis = (nextUnlockMs - nowMillis).coerceAtLeast(0L),
                nextUnlockMinutes = startMin
            )
        }

        if (prefs.isEyeBreakEnabled) {
            val workMs = prefs.breakWorkMinutes * 60_000L
            val restMs = prefs.breakRestMinutes * 60_000L
            val cycleMs = workMs + restMs
            if (workMs > 0L && restMs > 0L && cycleMs > 0L) {
                val elapsedMs = (nowMillis - activeWindow.startMillis).coerceAtLeast(0L)
                val cycleIndex = elapsedMs / cycleMs
                val posInCycleMs = elapsedMs % cycleMs

                if (posInCycleMs >= workMs) {
                    val rawBreakEnd = activeWindow.startMillis + (cycleIndex + 1L) * cycleMs
                    val breakEndMillis = minOf(rawBreakEnd, activeWindow.endMillis)
                    val endCal = Calendar.getInstance().apply { timeInMillis = breakEndMillis }
                    val endMinOfDay = endCal.get(Calendar.HOUR_OF_DAY) * 60 + endCal.get(Calendar.MINUTE)
                    return ScheduleState(
                        mode = ScheduleMode.EYE_BREAK,
                        endMillis = breakEndMillis,
                        remainingMillis = (breakEndMillis - nowMillis).coerceAtLeast(0L),
                        nextUnlockMinutes = endMinOfDay
                    )
                }
            }
        }

        return ScheduleState(
            mode = ScheduleMode.ALLOWED,
            endMillis = activeWindow.endMillis,
            remainingMillis = (activeWindow.endMillis - nowMillis).coerceAtLeast(0L),
            nextUnlockMinutes = startMin
        )
    }

    fun isCurrentlyLocked(
        prefs: LauncherPrefs,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        return evaluateState(prefs, nowMillis).mode != ScheduleMode.ALLOWED
    }

    fun isTestBreakActiveOrPending(
        prefs: LauncherPrefs,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        return prefs.hasActiveOrPendingTestBreak(nowMillis)
    }

    fun startTestEyeBreak(
        context: Context,
        prefs: LauncherPrefs,
        delayMillis: Long = TEST_BREAK_DELAY_MS
    ): TestBreakInfo {
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        val safeDelayMs = delayMillis.coerceIn(1_000L, 60_000L)
        val restMinutes = prefs.breakRestMinutes.coerceIn(
            LauncherPrefs.MIN_BREAK_REST_MINUTES,
            LauncherPrefs.MAX_BREAK_REST_MINUTES
        )
        val startMillis = now + safeDelayMs
        val endMillis = startMillis + restMinutes * 60_000L

        prefs.setTestBreakWindow(startMillis, endMillis)
        scheduleTestBreakAlarmsIfNeeded(appCtx, prefs, now)
        broadcastStateChanged(appCtx)

        return TestBreakInfo(
            startMillis = startMillis,
            endMillis = endMillis,
            delaySeconds = (safeDelayMs / 1_000L).toInt(),
            restMinutes = restMinutes
        )
    }

    fun stopTestEyeBreak(context: Context, prefs: LauncherPrefs) {
        val appCtx = context.applicationContext
        prefs.clearTestBreak()
        cancelTestBreakAlarms(appCtx)
        scheduleNextAlarms(appCtx, prefs)
        broadcastStateChanged(appCtx)
    }

    fun formatMinutes(totalMinutes: Int): String {
        val clamped = totalMinutes.coerceIn(0, 1439)
        val hour = clamped / 60
        val minute = clamped % 60
        return String.format(Locale.US, "%02d:%02d", hour, minute)
    }

    fun formatMillisAsClock(timeMillis: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = timeMillis }
        return String.format(
            Locale.US,
            "%02d:%02d",
            cal.get(Calendar.HOUR_OF_DAY),
            cal.get(Calendar.MINUTE)
        )
    }

    fun formatCountdown(remainingMillis: Long): String {
        val totalSeconds = ((remainingMillis + 999L) / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun scheduleNextAlarms(
        context: Context,
        prefs: LauncherPrefs,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val appCtx = context.applicationContext
        cancelAlarms(appCtx)
        scheduleTestBreakAlarmsIfNeeded(appCtx, prefs, nowMillis)

        if (!prefs.isScheduleEnabled) return
        val startMin = prefs.scheduleStartMinutes
        val lockMin = prefs.scheduleLockMinutes
        if (startMin == lockMin) return

        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return

        val nextLockMillis = computeNextOccurrenceMillis(lockMin, nowMillis)
        val nextUnlockMillis = computeNextOccurrenceMillis(startMin, nowMillis)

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

        if (prefs.isEyeBreakEnabled) {
            val (nextBreakStart, nextBreakEnd) = computeNextEyeBreakPair(prefs, nowMillis)
            if (nextBreakStart != null && nextBreakStart > nowMillis + 1_000L) {
                setExactSafe(
                    am = am,
                    triggerAtMillis = nextBreakStart,
                    pendingIntent = buildAlarmPendingIntent(
                        appCtx,
                        ACTION_EYE_BREAK_START,
                        REQ_ALARM_BREAK_START
                    )
                )
            }
            if (nextBreakEnd != null && nextBreakEnd > nowMillis + 1_000L) {
                setExactSafe(
                    am = am,
                    triggerAtMillis = nextBreakEnd,
                    pendingIntent = buildAlarmPendingIntent(
                        appCtx,
                        ACTION_EYE_BREAK_END,
                        REQ_ALARM_BREAK_END
                    )
                )
            }
        }
    }

    fun scheduleTestBreakAlarmsIfNeeded(
        context: Context,
        prefs: LauncherPrefs,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val appCtx = context.applicationContext
        cancelTestBreakAlarms(appCtx)
        if (!prefs.hasActiveOrPendingTestBreak(nowMillis)) return

        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val testStart = prefs.testBreakStartMillis
        val testEnd = prefs.testBreakEndMillis

        if (testStart > nowMillis + 500L) {
            setExactSafe(
                am = am,
                triggerAtMillis = testStart,
                pendingIntent = buildAlarmPendingIntent(
                    appCtx,
                    ACTION_TEST_EYE_BREAK_START,
                    REQ_ALARM_TEST_BREAK_START
                )
            )
        }
        if (testEnd > nowMillis + 500L) {
            setExactSafe(
                am = am,
                triggerAtMillis = testEnd,
                pendingIntent = buildAlarmPendingIntent(
                    appCtx,
                    ACTION_TEST_EYE_BREAK_END,
                    REQ_ALARM_TEST_BREAK_END
                )
            )
        }
    }

    fun cancelAlarms(context: Context) {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try {
            am.cancel(buildAlarmPendingIntent(appCtx, ACTION_SCHEDULE_LOCK, REQ_ALARM_LOCK))
            am.cancel(buildAlarmPendingIntent(appCtx, ACTION_SCHEDULE_UNLOCK, REQ_ALARM_UNLOCK))
            am.cancel(buildAlarmPendingIntent(appCtx, ACTION_EYE_BREAK_START, REQ_ALARM_BREAK_START))
            am.cancel(buildAlarmPendingIntent(appCtx, ACTION_EYE_BREAK_END, REQ_ALARM_BREAK_END))
        } catch (_: Exception) {
        }
    }

    fun cancelTestBreakAlarms(context: Context) {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try {
            am.cancel(
                buildAlarmPendingIntent(
                    appCtx,
                    ACTION_TEST_EYE_BREAK_START,
                    REQ_ALARM_TEST_BREAK_START
                )
            )
            am.cancel(
                buildAlarmPendingIntent(
                    appCtx,
                    ACTION_TEST_EYE_BREAK_END,
                    REQ_ALARM_TEST_BREAK_END
                )
            )
        } catch (_: Exception) {
        }
    }

    fun broadcastStateChanged(context: Context) {
        val appCtx = context.applicationContext
        val updateIntent = Intent(ACTION_SCHEDULE_STATE_CHANGED).apply {
            setPackage(appCtx.packageName)
        }
        try {
            appCtx.sendBroadcast(updateIntent)
        } catch (_: Exception) {
        }
    }

    private fun computeNextEyeBreakPair(
        prefs: LauncherPrefs,
        nowMillis: Long
    ): Pair<Long?, Long?> {
        val startMin = prefs.scheduleStartMinutes
        val lockMin = prefs.scheduleLockMinutes
        val workMs = prefs.breakWorkMinutes * 60_000L
        val restMs = prefs.breakRestMinutes * 60_000L
        val cycleMs = workMs + restMs
        if (workMs <= 0L || restMs <= 0L || cycleMs <= 0L) return null to null

        val activeWindow = findActiveWindow(startMin, lockMin, nowMillis)
            ?: buildNextActiveWindow(startMin, lockMin, nowMillis)

        var nextBreakStart: Long? = null
        var nextBreakEnd: Long? = null

        val elapsedMs = (nowMillis - activeWindow.startMillis).coerceAtLeast(0L)
        val currentCycle = elapsedMs / cycleMs

        // Semak kitaran semasa & kitaran seterusnya dalam tetingkap aktif
        for (idx in currentCycle..(currentCycle + 2L)) {
            val bStart = activeWindow.startMillis + idx * cycleMs + workMs
            val bEnd = minOf(activeWindow.startMillis + (idx + 1L) * cycleMs, activeWindow.endMillis)

            if (bStart >= activeWindow.endMillis) {
                break
            }
            if (nextBreakStart == null && bStart > nowMillis + 1_000L) {
                nextBreakStart = bStart
            }
            // Jangan daftar BREAK_END tepat pada waktu kunci utama (ACTION_SCHEDULE_LOCK sudah menguruskannya)
            if (nextBreakEnd == null && bEnd < activeWindow.endMillis && bEnd > nowMillis + 1_000L) {
                nextBreakEnd = bEnd
            }
            if (nextBreakStart != null && nextBreakEnd != null) {
                break
            }
        }

        // Jika tiada lagi rehat berbaki dalam tetingkap hari ini, kira rehat pertama untuk tetingkap esok
        if (nextBreakStart == null) {
            val nextWindow = buildNextActiveWindow(startMin, lockMin, activeWindow.endMillis)
            val firstBreakStart = nextWindow.startMillis + workMs
            if (firstBreakStart < nextWindow.endMillis) {
                nextBreakStart = firstBreakStart
                if (nextBreakEnd == null) {
                    val firstBreakEnd = minOf(nextWindow.startMillis + cycleMs, nextWindow.endMillis)
                    if (firstBreakEnd < nextWindow.endMillis) {
                        nextBreakEnd = firstBreakEnd
                    }
                }
            }
        }

        return nextBreakStart to nextBreakEnd
    }

    private fun findActiveWindow(
        startMin: Int,
        lockMin: Int,
        nowMillis: Long
    ): ActiveWindow? {
        val durationMs = computeActiveDurationMinutes(startMin, lockMin) * 60_000L
        val todayStart = buildDayMinuteMillis(nowMillis, dayOffset = 0, minutesOfDay = startMin)

        if (startMin < lockMin) {
            val todayEnd = todayStart + durationMs
            return if (nowMillis in todayStart until todayEnd) {
                ActiveWindow(todayStart, todayEnd)
            } else {
                null
            }
        } else {
            val yesterdayStart = buildDayMinuteMillis(nowMillis, dayOffset = -1, minutesOfDay = startMin)
            val yesterdayEnd = yesterdayStart + durationMs
            if (nowMillis in yesterdayStart until yesterdayEnd) {
                return ActiveWindow(yesterdayStart, yesterdayEnd)
            }
            val todayEnd = todayStart + durationMs
            if (nowMillis in todayStart until todayEnd) {
                return ActiveWindow(todayStart, todayEnd)
            }
            return null
        }
    }

    private fun buildNextActiveWindow(
        startMin: Int,
        lockMin: Int,
        afterMillis: Long
    ): ActiveWindow {
        val durationMs = computeActiveDurationMinutes(startMin, lockMin) * 60_000L
        val nextStart = computeNextOccurrenceMillis(startMin, afterMillis)
        return ActiveWindow(nextStart, nextStart + durationMs)
    }

    private fun computeActiveDurationMinutes(startMin: Int, lockMin: Int): Int {
        return if (startMin < lockMin) {
            lockMin - startMin
        } else {
            (1440 - startMin) + lockMin
        }
    }

    private fun buildDayMinuteMillis(
        baseMillis: Long,
        dayOffset: Int,
        minutesOfDay: Int
    ): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = baseMillis
            if (dayOffset != 0) {
                add(Calendar.DAY_OF_YEAR, dayOffset)
            }
            set(Calendar.HOUR_OF_DAY, minutesOfDay / 60)
            set(Calendar.MINUTE, minutesOfDay % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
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
