package com.muzrc.mtklauncher.security

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import com.muzrc.mtklauncher.MainActivity
import com.muzrc.mtklauncher.data.LauncherPrefs
import com.muzrc.mtklauncher.model.ActiveAppSession
import com.muzrc.mtklauncher.model.AppBlockReason
import com.muzrc.mtklauncher.model.AppLimitConfig
import com.muzrc.mtklauncher.model.AppLimitStatus
import com.muzrc.mtklauncher.model.AppUsageRecord
import com.muzrc.mtklauncher.model.EntertainmentGroupState
import java.util.Calendar
import java.util.Locale

object AppLimitManager {

    const val ACTION_APP_LIMIT_EXPIRED = "com.muzrc.mtklauncher.action.APP_LIMIT_EXPIRED"
    const val ACTION_APP_COOLDOWN_END = "com.muzrc.mtklauncher.action.APP_COOLDOWN_END"
    const val ACTION_APP_MIDNIGHT_RESET = "com.muzrc.mtklauncher.action.APP_MIDNIGHT_RESET"
    const val ACTION_APP_LIMIT_STATE_CHANGED = "com.muzrc.mtklauncher.action.APP_LIMIT_STATE_CHANGED"

    const val EXTRA_PACKAGE_NAME = "extra_app_limit_package"
    const val EXTRA_BLOCK_REASON = "extra_app_limit_reason"
    const val EXTRA_PLAY_LIMIT_SOUND = "extra_app_limit_play_sound"

    private const val REQ_ALARM_SESSION_EXPIRE = 801
    private const val REQ_ALARM_COOLDOWN_END = 802
    private const val REQ_ALARM_MIDNIGHT_RESET = 803
    private const val REQ_ALARM_SHOW_INTENT = 804

    private const val EARLY_ALARM_SNAP_MS = 5_000L
    private const val DEFAULT_ZERO_COOLDOWN_RESET_MS = 5 * 60_000L

    // Tarikh sah minimum (2025-01-01 00:00:00 UTC) untuk elak jam boot MediaTek sebelum NTP memadam rekod harian
    private const val MIN_VALID_WALL_CLOCK_MS = 1_735_689_600_000L
    private const val CLOCK_BACKWARD_TOLERANCE_MS = 10 * 60_000L

    fun getTodayKey(nowWallMs: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance().apply { timeInMillis = nowWallMs }
        return String.format(
            Locale.US,
            "%04d-%02d-%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    private fun getCurrentBootCount(context: Context): Int {
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (_: Exception) {
            -1
        }
    }

    private fun isClockReasonable(prefs: LauncherPrefs, rawWallMs: Long): Boolean {
        if (rawWallMs < MIN_VALID_WALL_CLOCK_MS) return false
        val lastValid = prefs.lastValidWallClockMs
        if (lastValid > 0L && rawWallMs + CLOCK_BACKWARD_TOLERANCE_MS < lastValid) {
            return false
        }
        return true
    }

    private fun resolveEffectiveWallClock(prefs: LauncherPrefs, rawWallMs: Long): Long {
        val lastValid = prefs.lastValidWallClockMs
        return if (isClockReasonable(prefs, rawWallMs)) {
            if (rawWallMs > lastValid + 15_000L || lastValid == 0L) {
                prefs.lastValidWallClockMs = rawWallMs
            }
            rawWallMs
        } else if (lastValid > 0L) {
            lastValid
        } else {
            rawWallMs
        }
    }

    @Synchronized
    fun evaluateAppStatus(
        prefs: LauncherPrefs,
        packageName: String,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): AppLimitStatus? {
        val allConfigs = prefs.getAllAppLimitConfigs()
        val config = allConfigs[packageName] ?: return null
        if (!config.hasAnyLimit()) return null
        val effectiveWall = resolveEffectiveWallClock(prefs, nowWallMs)
        val clockReliable = isClockReasonable(prefs, nowWallMs)
        return evaluateAppStatusInternal(prefs, allConfigs, config, effectiveWall, nowElapsedMs, clockReliable)
    }

    @Synchronized
    fun evaluateAllStatuses(
        prefs: LauncherPrefs,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): Map<String, AppLimitStatus> {
        val allConfigs = prefs.getAllAppLimitConfigs()
        if (allConfigs.isEmpty()) return emptyMap()
        val effectiveWall = resolveEffectiveWallClock(prefs, nowWallMs)
        val clockReliable = isClockReasonable(prefs, nowWallMs)
        val result = LinkedHashMap<String, AppLimitStatus>()
        for ((pkg, cfg) in allConfigs) {
            if (!cfg.hasAnyLimit()) continue
            result[pkg] = evaluateAppStatusInternal(prefs, allConfigs, cfg, effectiveWall, nowElapsedMs, clockReliable)
        }
        return result
    }

    private fun evaluateAppStatusInternal(
        prefs: LauncherPrefs,
        allConfigs: Map<String, AppLimitConfig>,
        config: AppLimitConfig,
        nowWallMs: Long,
        nowElapsedMs: Long,
        clockReliable: Boolean
    ): AppLimitStatus {
        val packageName = config.packageName
        val normalized = normalizeRecordForNow(prefs, config, nowWallMs, clockReliable)
        val active = prefs.getActiveAppSession()

        val liveAppDeltaMs = if (active != null && active.packageName == packageName && !active.isPaused) {
            computeSafeDeltaMs(active.startedElapsedMs, nowElapsedMs)
        } else {
            0L
        }

        val dailyLimitMs = config.dailyLimitMinutes * 60_000L
        val effectiveDailyUsed = normalized.dailyUsedMs + liveAppDeltaMs
        val dailyRem = if (dailyLimitMs > 0L) {
            (dailyLimitMs - effectiveDailyUsed).coerceAtLeast(0L)
        } else {
            -1L
        }

        val effectiveSessionMin = resolveEffectiveSessionMinutes(config, allConfigs)
        val sessionLimitMs = effectiveSessionMin * 60_000L

        val effectiveSessionUsed: Long
        val cooldownUntilWallMs: Long

        if (config.isEntertainmentGroup) {
            val groupState = normalizeGroupStateForNow(prefs, allConfigs, nowWallMs, clockReliable)
            val isActiveEntertainment = active != null &&
                !active.isPaused &&
                allConfigs[active.packageName]?.isEntertainmentGroup == true
            val liveGroupDeltaMs = if (isActiveEntertainment && active != null) {
                computeSafeDeltaMs(active.startedElapsedMs, nowElapsedMs)
            } else {
                0L
            }
            effectiveSessionUsed = groupState.sessionUsedMs + liveGroupDeltaMs
            cooldownUntilWallMs = maxOf(normalized.cooldownUntilWallMs, groupState.cooldownUntilWallMs)
        } else {
            effectiveSessionUsed = normalized.sessionUsedMs + liveAppDeltaMs
            cooldownUntilWallMs = normalized.cooldownUntilWallMs
        }

        val sessionRem = if (sessionLimitMs > 0L) {
            (sessionLimitMs - effectiveSessionUsed).coerceAtLeast(0L)
        } else {
            -1L
        }

        val cooldownRem = if (cooldownUntilWallMs > nowWallMs) {
            (cooldownUntilWallMs - nowWallMs).coerceAtLeast(0L)
        } else {
            0L
        }

        val reason = when {
            dailyLimitMs > 0L && effectiveDailyUsed >= dailyLimitMs -> AppBlockReason.DAILY_LIMIT
            cooldownRem > 0L -> AppBlockReason.COOLDOWN
            else -> AppBlockReason.NONE
        }

        return AppLimitStatus(
            packageName = packageName,
            config = config,
            blockReason = reason,
            dailyUsedMs = effectiveDailyUsed,
            dailyRemainingMs = dailyRem,
            sessionUsedMs = effectiveSessionUsed,
            sessionRemainingMs = sessionRem,
            cooldownRemainingMs = cooldownRem,
            cooldownUntilWallMs = if (cooldownRem > 0L) cooldownUntilWallMs else 0L
        )
    }

    @Synchronized
    fun onAppLaunched(
        context: Context,
        prefs: LauncherPrefs,
        packageName: String
    ): AppLimitStatus? {
        val appCtx = context.applicationContext
        val rawNowWall = System.currentTimeMillis()
        val nowWall = resolveEffectiveWallClock(prefs, rawNowWall)
        val clockReliable = isClockReasonable(prefs, rawNowWall)
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowBootCount = getCurrentBootCount(appCtx)

        // Tutup sebarang sesi aktif aplikasi lain terlebih dahulu
        flushAndEndActiveSession(appCtx, prefs, rawNowWall, nowWall, clockReliable, nowElapsed, nowBootCount)

        val allConfigs = prefs.getAllAppLimitConfigs()
        val config = allConfigs[packageName] ?: return null
        if (!config.hasAnyLimit()) return null

        val status = evaluateAppStatusInternal(prefs, allConfigs, config, nowWall, nowElapsed, clockReliable)
        if (status.isBlocked) {
            syncAllLimitsAndAlarms(appCtx, prefs, rawNowWall, forceReapply = true)
            return status
        }

        val remainingForRunMs = computeNextExpiryDelayMs(status)
        val hasTimedCap = status.sessionRemainingMs >= 0L || status.dailyRemainingMs >= 0L
        if (hasTimedCap && remainingForRunMs <= 0L) {
            enforceLimitReached(prefs, allConfigs, config, nowWall, clockReliable)
            syncAllLimitsAndAlarms(appCtx, prefs, rawNowWall, forceReapply = true)
            return evaluateAppStatus(prefs, packageName, rawNowWall, nowElapsed)
        }

        // Pastikan pakej tidak digantung sebelum dilancarkan
        if (packageName in prefs.getSuspendedLimitPackages()) {
            DeviceOwnerManager.setPackageSuspended(appCtx, packageName, false)
            val updated = HashSet(prefs.getSuspendedLimitPackages())
            updated.remove(packageName)
            prefs.setSuspendedLimitPackages(updated)
        }

        val session = ActiveAppSession(
            packageName = packageName,
            startedElapsedMs = nowElapsed,
            startedWallMs = nowWall,
            isPaused = false
        )
        prefs.saveActiveAppSession(session, bootCount = nowBootCount)
        if (hasTimedCap && remainingForRunMs > 0L) {
            // Jadual berpandukan jam RTC semasa + baki ms supaya tepat walaupun jam boot baru selari
            scheduleSessionExpireAlarm(appCtx, packageName, rawNowWall + remainingForRunMs)
        } else {
            cancelSessionExpireAlarm(appCtx)
        }
        scheduleMaintenanceAlarms(appCtx, prefs, rawNowWall, nowWall)
        return status
    }

    @Synchronized
    fun onReturnedToLauncher(context: Context, prefs: LauncherPrefs) {
        val appCtx = context.applicationContext
        val rawNowWall = System.currentTimeMillis()
        val nowWall = resolveEffectiveWallClock(prefs, rawNowWall)
        val clockReliable = isClockReasonable(prefs, rawNowWall)
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowBootCount = getCurrentBootCount(appCtx)

        flushAndEndActiveSession(appCtx, prefs, rawNowWall, nowWall, clockReliable, nowElapsed, nowBootCount)
        syncAllLimitsAndAlarms(appCtx, prefs, rawNowWall, forceReapply = true)
    }

    @Synchronized
    fun onScreenOff(context: Context, prefs: LauncherPrefs) {
        val appCtx = context.applicationContext
        val active = prefs.getActiveAppSession() ?: return
        if (active.isPaused) return

        val rawNowWall = System.currentTimeMillis()
        val nowWall = resolveEffectiveWallClock(prefs, rawNowWall)
        val clockReliable = isClockReasonable(prefs, rawNowWall)
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowBootCount = getCurrentBootCount(appCtx)

        val allConfigs = prefs.getAllAppLimitConfigs()
        val config = allConfigs[active.packageName]
        if (config == null || !config.hasAnyLimit()) {
            prefs.clearActiveAppSession()
            cancelSessionExpireAlarm(appCtx)
            return
        }

        val deltaMs = computeSessionDeltaMs(
            prefs = prefs,
            allConfigs = allConfigs,
            config = config,
            active = active,
            nowWallMs = nowWall,
            clockReliable = clockReliable,
            nowElapsedMs = nowElapsed,
            nowBootCount = nowBootCount
        )
        val (record, groupState) = addDeltaToUsage(
            prefs = prefs,
            allConfigs = allConfigs,
            config = config,
            deltaMs = deltaMs,
            nowWallMs = nowWall,
            clockReliable = clockReliable
        )
        cancelSessionExpireAlarm(appCtx)

        val reached = checkAndApplyReachedLimit(prefs, allConfigs, config, record, groupState, nowWall, clockReliable)
        if (reached != AppBlockReason.NONE) {
            prefs.clearActiveAppSession()
            syncAllLimitsAndAlarms(appCtx, prefs, rawNowWall, forceReapply = true)
            broadcastStateChanged(appCtx)
        } else {
            // Jeda kiraan sesi semasa skrin padam supaya skrin gelap tidak memakan kuota budak
            prefs.saveActiveAppSession(
                active.copy(
                    startedElapsedMs = nowElapsed,
                    startedWallMs = nowWall,
                    isPaused = true
                ),
                bootCount = nowBootCount
            )
        }
    }

    @Synchronized
    fun onScreenOn(
        context: Context,
        prefs: LauncherPrefs,
        isLauncherInForeground: Boolean
    ): AppLimitStatus? {
        val appCtx = context.applicationContext
        val rawNowWall = System.currentTimeMillis()
        val nowWall = resolveEffectiveWallClock(prefs, rawNowWall)
        val clockReliable = isClockReasonable(prefs, rawNowWall)
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowBootCount = getCurrentBootCount(appCtx)

        if (isLauncherInForeground) {
            onReturnedToLauncher(appCtx, prefs)
            return null
        }

        val active = prefs.getActiveAppSession() ?: run {
            syncAllLimitsAndAlarms(appCtx, prefs, rawNowWall, forceReapply = false)
            return null
        }
        if (!active.isPaused) return null

        val allConfigs = prefs.getAllAppLimitConfigs()
        val config = allConfigs[active.packageName]
        if (config == null || !config.hasAnyLimit()) {
            prefs.clearActiveAppSession()
            cancelSessionExpireAlarm(appCtx)
            return null
        }

        val status = evaluateAppStatusInternal(prefs, allConfigs, config, nowWall, nowElapsed, clockReliable)
        if (status.isBlocked) {
            prefs.clearActiveAppSession()
            cancelSessionExpireAlarm(appCtx)
            syncAllLimitsAndAlarms(appCtx, prefs, rawNowWall, forceReapply = true)
            return status
        }

        val hasTimedCap = status.sessionRemainingMs >= 0L || status.dailyRemainingMs >= 0L
        val remainingMs = computeNextExpiryDelayMs(status)
        if (hasTimedCap && remainingMs <= 0L) {
            prefs.clearActiveAppSession()
            enforceLimitReached(prefs, allConfigs, config, nowWall, clockReliable)
            syncAllLimitsAndAlarms(appCtx, prefs, rawNowWall, forceReapply = true)
            return evaluateAppStatus(prefs, active.packageName, rawNowWall, nowElapsed)
        }

        prefs.saveActiveAppSession(
            active.copy(
                startedElapsedMs = nowElapsed,
                startedWallMs = nowWall,
                isPaused = false
            ),
            bootCount = nowBootCount
        )
        if (hasTimedCap && remainingMs > 0L) {
            scheduleSessionExpireAlarm(appCtx, active.packageName, rawNowWall + remainingMs)
        }
        return null
    }

    @Synchronized
    fun onLimitAlarmTriggered(
        context: Context,
        prefs: LauncherPrefs,
        packageName: String
    ): AppBlockReason {
        val appCtx = context.applicationContext
        val rawNowWall = System.currentTimeMillis()
        val nowWall = resolveEffectiveWallClock(prefs, rawNowWall)
        val clockReliable = isClockReasonable(prefs, rawNowWall)
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowBootCount = getCurrentBootCount(appCtx)

        val active = prefs.getActiveAppSession() ?: return AppBlockReason.NONE
        if (active.packageName != packageName || active.isPaused) {
            return AppBlockReason.NONE
        }

        val allConfigs = prefs.getAllAppLimitConfigs()
        val config = allConfigs[packageName]
        if (config == null || !config.hasAnyLimit()) {
            prefs.clearActiveAppSession()
            cancelSessionExpireAlarm(appCtx)
            return AppBlockReason.NONE
        }

        val deltaMs = computeSessionDeltaMs(
            prefs = prefs,
            allConfigs = allConfigs,
            config = config,
            active = active,
            nowWallMs = nowWall,
            clockReliable = clockReliable,
            nowElapsedMs = nowElapsed,
            nowBootCount = nowBootCount
        )
        var (record, groupState) = addDeltaToUsage(
            prefs = prefs,
            allConfigs = allConfigs,
            config = config,
            deltaMs = deltaMs,
            nowWallMs = nowWall,
            clockReliable = clockReliable
        )

        // Kemas kini titik mula sesi aktif SERTA-MERTA supaya penilaian baki tidak mengira delta dua kali
        prefs.saveActiveAppSession(
            active.copy(
                startedElapsedMs = nowElapsed,
                startedWallMs = nowWall,
                isPaused = false
            ),
            bootCount = nowBootCount
        )

        val dailyLimitMs = config.dailyLimitMinutes * 60_000L
        val sessionLimitMs = resolveEffectiveSessionMinutes(config, allConfigs) * 60_000L

        // Serap penggera awal sehingga 5 saat daripada AlarmManager
        if (dailyLimitMs > 0L && dailyLimitMs - record.dailyUsedMs in 1L..EARLY_ALARM_SNAP_MS) {
            record = record.copy(dailyUsedMs = dailyLimitMs)
            prefs.saveAppUsageRecord(packageName, record)
        }
        if (config.isEntertainmentGroup && groupState != null) {
            if (sessionLimitMs > 0L && sessionLimitMs - groupState.sessionUsedMs in 1L..EARLY_ALARM_SNAP_MS) {
                groupState = groupState.copy(sessionUsedMs = sessionLimitMs)
                prefs.saveEntertainmentGroupState(groupState)
            }
        } else {
            if (sessionLimitMs > 0L && sessionLimitMs - record.sessionUsedMs in 1L..EARLY_ALARM_SNAP_MS) {
                record = record.copy(sessionUsedMs = sessionLimitMs)
                prefs.saveAppUsageRecord(packageName, record)
            }
        }

        val reached = checkAndApplyReachedLimit(prefs, allConfigs, config, record, groupState, nowWall, clockReliable)
        if (reached != AppBlockReason.NONE) {
            prefs.clearActiveAppSession()
            cancelSessionExpireAlarm(appCtx)
            syncAllLimitsAndAlarms(appCtx, prefs, rawNowWall, forceReapply = true)
            broadcastStateChanged(appCtx)
            return reached
        }

        // Jika masa belum tamat (penggera awal), jadual semula tepat untuk baki sebenar
        val updatedStatus = evaluateAppStatusInternal(prefs, allConfigs, config, nowWall, nowElapsed, clockReliable)
        val hasTimedCap = updatedStatus.sessionRemainingMs >= 0L || updatedStatus.dailyRemainingMs >= 0L
        val remMs = computeNextExpiryDelayMs(updatedStatus)
        if (hasTimedCap && remMs <= 0L) {
            val forced = checkAndApplyReachedLimit(prefs, allConfigs, config, record, groupState, nowWall, clockReliable)
            prefs.clearActiveAppSession()
            cancelSessionExpireAlarm(appCtx)
            syncAllLimitsAndAlarms(appCtx, prefs, rawNowWall, forceReapply = true)
            broadcastStateChanged(appCtx)
            return if (forced != AppBlockReason.NONE) forced else AppBlockReason.DAILY_LIMIT
        }
        if (hasTimedCap && remMs > 0L) {
            scheduleSessionExpireAlarm(appCtx, packageName, rawNowWall + remMs.coerceAtLeast(1_000L))
        }
        return AppBlockReason.NONE
    }

    @Synchronized
    fun saveAppLimitConfig(context: Context, prefs: LauncherPrefs, config: AppLimitConfig) {
        val appCtx = context.applicationContext
        val rawNowWall = System.currentTimeMillis()
        val pkg = config.packageName.trim()
        if (pkg.isEmpty()) return

        if (config.hasAnyLimit()) {
            prefs.saveAppLimitConfig(config)
        } else {
            prefs.removeAppLimitConfig(pkg)
            prefs.removeAppUsageRecord(pkg)
            val active = prefs.getActiveAppSession()
            if (active != null && active.packageName == pkg) {
                prefs.clearActiveAppSession()
                cancelSessionExpireAlarm(appCtx)
            }
        }

        val remainingConfigs = prefs.getAllAppLimitConfigs()
        if (remainingConfigs.values.none { it.isEntertainmentGroup }) {
            prefs.clearEntertainmentGroupState()
        }

        syncAllLimitsAndAlarms(appCtx, prefs, rawNowWall, forceReapply = true)
        broadcastStateChanged(appCtx)
    }

    @Synchronized
    fun resetAppUsageToday(context: Context, prefs: LauncherPrefs, packageName: String) {
        val appCtx = context.applicationContext
        val rawNowWall = System.currentTimeMillis()
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return

        val active = prefs.getActiveAppSession()
        if (active != null && active.packageName == pkg) {
            prefs.clearActiveAppSession()
            cancelSessionExpireAlarm(appCtx)
        }
        val cfg = prefs.getAppLimitConfig(pkg)
        prefs.removeAppUsageRecord(pkg)

        // Jika app ini sebahagian daripada Kumpulan App Hiburan, buka semula tempoh rehat & sesi kumpulan sekali
        if (cfg?.isEntertainmentGroup == true) {
            prefs.clearEntertainmentGroupState()
        }

        syncAllLimitsAndAlarms(appCtx, prefs, rawNowWall, forceReapply = true)
        broadcastStateChanged(appCtx)
    }

    @Synchronized
    fun onDeviceBootOrTimeChanged(context: Context, prefs: LauncherPrefs) {
        val appCtx = context.applicationContext
        val rawNowWall = System.currentTimeMillis()
        val nowWall = resolveEffectiveWallClock(prefs, rawNowWall)
        val clockReliable = isClockReasonable(prefs, rawNowWall)
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowBootCount = getCurrentBootCount(appCtx)

        // Jika peranti baru restart semasa sesi aktif, pulihkan masa guna sebelum restart daripada jam dinding
        val active = prefs.getActiveAppSession()
        if (active != null) {
            val savedBootCount = prefs.getActiveSessionBootCount()
            val rebootDetected = (savedBootCount >= 0 && nowBootCount >= 0 && savedBootCount != nowBootCount) ||
                nowElapsed < active.startedElapsedMs
            if (rebootDetected) {
                flushAndEndActiveSession(appCtx, prefs, rawNowWall, nowWall, clockReliable, nowElapsed, nowBootCount)
            }
        }

        syncAllLimitsAndAlarms(appCtx, prefs, rawNowWall, forceReapply = true)
        broadcastStateChanged(appCtx)
    }

    @Synchronized
    fun syncAllLimitsAndAlarms(
        context: Context,
        prefs: LauncherPrefs,
        nowWallMs: Long = System.currentTimeMillis(),
        forceReapply: Boolean = false
    ) {
        val appCtx = context.applicationContext
        val effectiveWall = resolveEffectiveWallClock(prefs, nowWallMs)
        val clockReliable = isClockReasonable(prefs, nowWallMs)
        val nowElapsed = SystemClock.elapsedRealtime()

        val allConfigs = prefs.getAllAppLimitConfigs()
        val previouslySuspended = HashSet(prefs.getSuspendedLimitPackages())
        val shouldBeSuspended = HashSet<String>()

        for ((pkg, cfg) in allConfigs) {
            if (!cfg.hasAnyLimit()) continue
            val status = evaluateAppStatusInternal(
                prefs = prefs,
                allConfigs = allConfigs,
                config = cfg,
                nowWallMs = effectiveWall,
                nowElapsedMs = nowElapsed,
                clockReliable = clockReliable
            )
            if (status.isBlocked) {
                shouldBeSuspended.add(pkg)
            }
        }

        val toUnsuspend = previouslySuspended - shouldBeSuspended
        val toSuspend = if (forceReapply) shouldBeSuspended else (shouldBeSuspended - previouslySuspended)

        if (DeviceOwnerManager.isDeviceOwner(appCtx)) {
            if (toUnsuspend.isNotEmpty()) {
                DeviceOwnerManager.setPackagesSuspended(appCtx, toUnsuspend, false)
            }
            if (toSuspend.isNotEmpty()) {
                DeviceOwnerManager.setPackagesSuspended(appCtx, toSuspend, true)
            }
            prefs.setSuspendedLimitPackages(shouldBeSuspended)
        } else if (previouslySuspended.isNotEmpty()) {
            prefs.setSuspendedLimitPackages(emptySet())
        }

        scheduleMaintenanceAlarms(appCtx, prefs, nowWallMs, effectiveWall)
    }

    @Synchronized
    fun releaseAllForDeviceOwnerExit(context: Context, prefs: LauncherPrefs) {
        val appCtx = context.applicationContext
        cancelAllAlarms(appCtx)
        prefs.clearActiveAppSession()

        val allToUnsuspend = HashSet<String>()
        allToUnsuspend.addAll(prefs.getSuspendedLimitPackages())
        allToUnsuspend.addAll(prefs.getAllAppLimitConfigs().keys)
        if (allToUnsuspend.isNotEmpty() && DeviceOwnerManager.isDeviceOwner(appCtx)) {
            DeviceOwnerManager.setPackagesSuspended(appCtx, allToUnsuspend, false)
        }
        prefs.setSuspendedLimitPackages(emptySet())
    }

    fun cancelAllAlarms(context: Context) {
        val appCtx = context.applicationContext
        cancelSessionExpireAlarm(appCtx)
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try {
            am.cancel(buildAlarmPendingIntent(appCtx, ACTION_APP_COOLDOWN_END, REQ_ALARM_COOLDOWN_END))
            am.cancel(buildAlarmPendingIntent(appCtx, ACTION_APP_MIDNIGHT_RESET, REQ_ALARM_MIDNIGHT_RESET))
        } catch (_: Exception) {
        }
    }

    fun broadcastStateChanged(context: Context) {
        val appCtx = context.applicationContext
        val intent = Intent(ACTION_APP_LIMIT_STATE_CHANGED).apply {
            setPackage(appCtx.packageName)
        }
        try {
            appCtx.sendBroadcast(intent)
        } catch (_: Exception) {
        }
    }

    fun resolveEffectiveSessionMinutes(
        config: AppLimitConfig,
        allConfigs: Map<String, AppLimitConfig>
    ): Int {
        if (config.sessionLimitMinutes > 0) return config.sessionLimitMinutes
        if (!config.isEntertainmentGroup) return 0
        return allConfigs.values
            .filter { it.isEntertainmentGroup && it.sessionLimitMinutes > 0 }
            .minOfOrNull { it.sessionLimitMinutes } ?: 0
    }

    fun resolveEffectiveCooldownMinutes(
        config: AppLimitConfig,
        allConfigs: Map<String, AppLimitConfig>
    ): Int {
        if (config.cooldownMinutes > 0) return config.cooldownMinutes
        if (!config.isEntertainmentGroup) return 0
        return allConfigs.values
            .filter { it.isEntertainmentGroup && it.cooldownMinutes > 0 }
            .maxOfOrNull { it.cooldownMinutes } ?: 0
    }

    private fun resolveGroupCooldownMinutes(allConfigs: Map<String, AppLimitConfig>): Int {
        return allConfigs.values
            .filter { it.isEntertainmentGroup && it.cooldownMinutes > 0 }
            .maxOfOrNull { it.cooldownMinutes } ?: 0
    }

    private fun computeSessionDeltaMs(
        prefs: LauncherPrefs,
        allConfigs: Map<String, AppLimitConfig>,
        config: AppLimitConfig,
        active: ActiveAppSession,
        nowWallMs: Long,
        clockReliable: Boolean,
        nowElapsedMs: Long,
        nowBootCount: Int
    ): Long {
        if (active.isPaused) return 0L
        val savedBootCount = prefs.getActiveSessionBootCount()
        val rebootDetected = (savedBootCount >= 0 && nowBootCount >= 0 && savedBootCount != nowBootCount) ||
            nowElapsedMs < active.startedElapsedMs

        if (!rebootDetected) {
            return computeSafeDeltaMs(active.startedElapsedMs, nowElapsedMs)
        }

        // Peranti telah restart semasa sesi aktif: pulihkan tempoh guna daripada jam dinding jika jam sah
        if (!clockReliable || active.startedWallMs <= 0L || nowWallMs <= active.startedWallMs) {
            return 0L
        }
        val rawWallDelta = nowWallMs - active.startedWallMs
        val bootUptimeAdjustment = nowElapsedMs.coerceAtMost(rawWallDelta)
        val estimatedUsedMs = (rawWallDelta - bootUptimeAdjustment).coerceAtLeast(0L)

        // Hadkan pemulihan pasca-restart secara munasabah supaya masa tablet dipadam berjam-jam tidak melampau
        val sessionLimitMs = resolveEffectiveSessionMinutes(config, allConfigs) * 60_000L
        val dailyLimitMs = config.dailyLimitMinutes * 60_000L
        val maxRebootCapMs = when {
            sessionLimitMs > 0L -> sessionLimitMs
            dailyLimitMs > 0L -> minOf(dailyLimitMs, 60 * 60_000L)
            else -> 30 * 60_000L
        }
        return estimatedUsedMs.coerceIn(0L, maxRebootCapMs)
    }

    private fun flushAndEndActiveSession(
        appCtx: Context,
        prefs: LauncherPrefs,
        rawNowWall: Long,
        nowWall: Long,
        clockReliable: Boolean,
        nowElapsed: Long,
        nowBootCount: Int
    ) {
        val active = prefs.getActiveAppSession() ?: return
        val deltaMs_preClear: Long
        val allConfigs = prefs.getAllAppLimitConfigs()
        val config = allConfigs[active.packageName]

        deltaMs_preClear = if (config != null && config.hasAnyLimit() && !active.isPaused) {
            computeSessionDeltaMs(prefs, allConfigs, config, active, nowWall, clockReliable, nowElapsed, nowBootCount)
        } else {
            0L
        }

        prefs.clearActiveAppSession()
        cancelSessionExpireAlarm(appCtx)

        if (config == null || !config.hasAnyLimit()) return

        val record: AppUsageRecord
        val groupState: EntertainmentGroupState?

        if (active.isPaused) {
            record = normalizeRecordForNow(prefs, config, nowWall, clockReliable).copy(lastUsedWallMs = nowWall)
            prefs.saveAppUsageRecord(config.packageName, record)
            groupState = if (config.isEntertainmentGroup) {
                val gs = normalizeGroupStateForNow(prefs, allConfigs, nowWall, clockReliable)
                    .copy(lastUsedWallMs = nowWall)
                prefs.saveEntertainmentGroupState(gs)
                gs
            } else {
                null
            }
        } else {
            val added = addDeltaToUsage(prefs, allConfigs, config, deltaMs_preClear, nowWall, clockReliable)
            record = added.first
            groupState = added.second
        }

        checkAndApplyReachedLimit(prefs, allConfigs, config, record, groupState, nowWall, clockReliable)
    }

    private fun normalizeRecordForNow(
        prefs: LauncherPrefs,
        config: AppLimitConfig,
        nowWallMs: Long,
        clockReliable: Boolean
    ): AppUsageRecord {
        val today = getTodayKey(nowWallMs)
        val existing = prefs.getAppUsageRecord(config.packageName)
        if (existing == null) {
            return AppUsageRecord(dayKey = today)
        }

        // HANYA reset kuota harian jika jam sistem sah dan tarikh betul-betul mara ke hari baharu
        if (existing.dayKey != today) {
            if (clockReliable && today > existing.dayKey) {
                val fresh = AppUsageRecord(dayKey = today)
                prefs.saveAppUsageRecord(config.packageName, fresh)
                return fresh
            }
            // Jam boot belum selari NTP (tarikh lebih lama): kekalkan rekod sedia ada tanpa padam
            return existing
        }

        var updated = existing
        var dirty = false

        // Hanya padam tempoh rehat apabila jam sah dan masa rehat benar-benar sudah tamat
        if (updated.cooldownUntilWallMs > 0L && clockReliable) {
            val maxValidFuture = (config.cooldownMinutes.coerceAtLeast(1) * 60_000L) + 120_000L
            if (nowWallMs >= updated.cooldownUntilWallMs ||
                (updated.cooldownUntilWallMs - nowWallMs) > maxValidFuture
            ) {
                updated = updated.copy(cooldownUntilWallMs = 0L, sessionUsedMs = 0L)
                dirty = true
            }
        }

        // Elak helah tutup-buka app bagi app biasa (bukan kumpulan hiburan)
        if (!config.isEntertainmentGroup &&
            clockReliable &&
            updated.sessionUsedMs > 0L &&
            updated.lastUsedWallMs > 0L &&
            updated.cooldownUntilWallMs == 0L
        ) {
            val active = prefs.getActiveAppSession()
            val isCurrentlyRunning = active != null && active.packageName == config.packageName
            if (!isCurrentlyRunning) {
                val awayMs = nowWallMs - updated.lastUsedWallMs
                val requiredRestMs = if (config.cooldownMinutes > 0) {
                    config.cooldownMinutes * 60_000L
                } else {
                    DEFAULT_ZERO_COOLDOWN_RESET_MS
                }
                if (awayMs >= requiredRestMs) {
                    updated = updated.copy(sessionUsedMs = 0L)
                    dirty = true
                }
            }
        }

        if (dirty) {
            prefs.saveAppUsageRecord(config.packageName, updated)
        }
        return updated
    }

    private fun normalizeGroupStateForNow(
        prefs: LauncherPrefs,
        allConfigs: Map<String, AppLimitConfig>,
        nowWallMs: Long,
        clockReliable: Boolean
    ): EntertainmentGroupState {
        val today = getTodayKey(nowWallMs)
        val existing = prefs.getEntertainmentGroupState()
        if (existing == null) {
            return EntertainmentGroupState(dayKey = today)
        }

        // HANYA reset status kumpulan hiburan apabila jam sah dan masuk hari baharu
        if (existing.dayKey != today) {
            if (clockReliable && today > existing.dayKey) {
                val fresh = EntertainmentGroupState(dayKey = today)
                prefs.saveEntertainmentGroupState(fresh)
                return fresh
            }
            return existing
        }

        var updated = existing
        var dirty = false
        val groupCooldownMin = maxOf(updated.cooldownDurationMinutes, resolveGroupCooldownMinutes(allConfigs))

        if (updated.cooldownUntilWallMs > 0L && clockReliable) {
            val maxValidFuture = (groupCooldownMin.coerceAtLeast(1) * 60_000L) + 120_000L
            if (nowWallMs >= updated.cooldownUntilWallMs ||
                (updated.cooldownUntilWallMs - nowWallMs) > maxValidFuture
            ) {
                updated = updated.copy(
                    cooldownUntilWallMs = 0L,
                    sessionUsedMs = 0L,
                    cooldownDurationMinutes = 0
                )
                dirty = true
            }
        }

        // Baki sesi bersambung merentasi semua App Hiburan:
        // hanya reset jika anak sudah meninggalkan SEMUA app hiburan sekurang-kurangnya sepanjang tempoh rehat
        if (clockReliable &&
            updated.sessionUsedMs > 0L &&
            updated.lastUsedWallMs > 0L &&
            updated.cooldownUntilWallMs == 0L
        ) {
            val active = prefs.getActiveAppSession()
            val isRunningEntertainment = active != null &&
                allConfigs[active.packageName]?.isEntertainmentGroup == true
            if (!isRunningEntertainment) {
                val awayMs = nowWallMs - updated.lastUsedWallMs
                val requiredRestMs = if (groupCooldownMin > 0) {
                    groupCooldownMin * 60_000L
                } else {
                    DEFAULT_ZERO_COOLDOWN_RESET_MS
                }
                if (awayMs >= requiredRestMs) {
                    updated = updated.copy(sessionUsedMs = 0L)
                    dirty = true
                }
            }
        }

        if (dirty) {
            prefs.saveEntertainmentGroupState(updated)
        }
        return updated
    }

    private fun addDeltaToUsage(
        prefs: LauncherPrefs,
        allConfigs: Map<String, AppLimitConfig>,
        config: AppLimitConfig,
        deltaMs: Long,
        nowWallMs: Long,
        clockReliable: Boolean
    ): Pair<AppUsageRecord, EntertainmentGroupState?> {
        val safeDelta = deltaMs.coerceIn(0L, 86_400_000L)
        val base = normalizeRecordForNow(prefs, config, nowWallMs, clockReliable)

        val updatedRecord = base.copy(
            dailyUsedMs = base.dailyUsedMs + safeDelta,
            sessionUsedMs = if (config.isEntertainmentGroup) 0L else base.sessionUsedMs + safeDelta,
            lastUsedWallMs = maxOf(base.lastUsedWallMs, nowWallMs)
        )
        prefs.saveAppUsageRecord(config.packageName, updatedRecord)

        val updatedGroup = if (config.isEntertainmentGroup) {
            val baseGroup = normalizeGroupStateForNow(prefs, allConfigs, nowWallMs, clockReliable)
            val nextGroup = baseGroup.copy(
                sessionUsedMs = baseGroup.sessionUsedMs + safeDelta,
                lastUsedWallMs = maxOf(baseGroup.lastUsedWallMs, nowWallMs)
            )
            prefs.saveEntertainmentGroupState(nextGroup)
            nextGroup
        } else {
            null
        }

        return updatedRecord to updatedGroup
    }

    private fun checkAndApplyReachedLimit(
        prefs: LauncherPrefs,
        allConfigs: Map<String, AppLimitConfig>,
        config: AppLimitConfig,
        record: AppUsageRecord,
        groupState: EntertainmentGroupState?,
        nowWallMs: Long,
        clockReliable: Boolean
    ): AppBlockReason {
        val dailyLimitMs = config.dailyLimitMinutes * 60_000L
        val sessionLimitMs = resolveEffectiveSessionMinutes(config, allConfigs) * 60_000L
        val effectiveCooldownMin = resolveEffectiveCooldownMinutes(config, allConfigs)
        val cooldownMs = effectiveCooldownMin * 60_000L

        // 1. Semak Had Harian khusus aplikasi ini
        if (dailyLimitMs > 0L && record.dailyUsedMs >= dailyLimitMs) {
            val updatedRec = record.copy(sessionUsedMs = 0L, cooldownUntilWallMs = 0L)
            prefs.saveAppUsageRecord(config.packageName, updatedRec)

            // Bagi Kumpulan App Hiburan: apabila satu app habis had harian,
            // app hiburan lain tetap dikenakan tempoh rehat dahulu sebelum boleh dibuka
            if (config.isEntertainmentGroup) {
                val baseGroup = groupState ?: normalizeGroupStateForNow(prefs, allConfigs, nowWallMs, clockReliable)
                val targetCooldownUntil = if (cooldownMs > 0L) {
                    maxOf(baseGroup.cooldownUntilWallMs, nowWallMs + cooldownMs)
                } else {
                    baseGroup.cooldownUntilWallMs
                }
                prefs.saveEntertainmentGroupState(
                    baseGroup.copy(
                        sessionUsedMs = 0L,
                        lastUsedWallMs = nowWallMs,
                        cooldownUntilWallMs = targetCooldownUntil,
                        cooldownDurationMinutes = if (targetCooldownUntil > nowWallMs) {
                            maxOf(baseGroup.cooldownDurationMinutes, effectiveCooldownMin)
                        } else {
                            0
                        }
                    )
                )
            }
            return AppBlockReason.DAILY_LIMIT
        }

        // 2. Semak Had 1 Sesi (bersama bagi Kumpulan App Hiburan, atau asing bagi app biasa)
        val currentSessionUsed = if (config.isEntertainmentGroup) {
            (groupState ?: normalizeGroupStateForNow(prefs, allConfigs, nowWallMs, clockReliable)).sessionUsedMs
        } else {
            record.sessionUsedMs
        }

        if (sessionLimitMs > 0L && currentSessionUsed >= sessionLimitMs) {
            val cooldownUntil = if (cooldownMs > 0L) nowWallMs + cooldownMs else 0L
            if (config.isEntertainmentGroup) {
                val baseGroup = groupState ?: normalizeGroupStateForNow(prefs, allConfigs, nowWallMs, clockReliable)
                prefs.saveEntertainmentGroupState(
                    baseGroup.copy(
                        sessionUsedMs = 0L,
                        lastUsedWallMs = nowWallMs,
                        cooldownUntilWallMs = cooldownUntil,
                        cooldownDurationMinutes = if (cooldownUntil > nowWallMs) effectiveCooldownMin else 0
                    )
                )
                prefs.saveAppUsageRecord(
                    config.packageName,
                    record.copy(sessionUsedMs = 0L, lastUsedWallMs = nowWallMs)
                )
            } else {
                prefs.saveAppUsageRecord(
                    config.packageName,
                    record.copy(
                        sessionUsedMs = 0L,
                        cooldownUntilWallMs = cooldownUntil,
                        lastUsedWallMs = nowWallMs
                    )
                )
            }
            return AppBlockReason.COOLDOWN
        }

        return AppBlockReason.NONE
    }

    private fun enforceLimitReached(
        prefs: LauncherPrefs,
        allConfigs: Map<String, AppLimitConfig>,
        config: AppLimitConfig,
        nowWallMs: Long,
        clockReliable: Boolean
    ) {
        val rec = normalizeRecordForNow(prefs, config, nowWallMs, clockReliable)
        val gs = if (config.isEntertainmentGroup) {
            normalizeGroupStateForNow(prefs, allConfigs, nowWallMs, clockReliable)
        } else {
            null
        }
        checkAndApplyReachedLimit(prefs, allConfigs, config, rec, gs, nowWallMs, clockReliable)
    }

    private fun computeNextExpiryDelayMs(status: AppLimitStatus): Long {
        var minMs = Long.MAX_VALUE
        if (status.sessionRemainingMs >= 0L) {
            minMs = minOf(minMs, status.sessionRemainingMs)
        }
        if (status.dailyRemainingMs >= 0L) {
            minMs = minOf(minMs, status.dailyRemainingMs)
        }
        return if (minMs == Long.MAX_VALUE) 0L else minMs
    }

    private fun computeSafeDeltaMs(startedElapsedMs: Long, nowElapsedMs: Long): Long {
        if (startedElapsedMs <= 0L || nowElapsedMs < startedElapsedMs) return 0L
        // Hadkan satu segmen kepada maks 24 jam bagi mengelakkan limpahan tidak munasabah
        return (nowElapsedMs - startedElapsedMs).coerceIn(0L, 86_400_000L)
    }

    private fun scheduleSessionExpireAlarm(
        appCtx: Context,
        packageName: String,
        triggerAtRtcMs: Long
    ) {
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(appCtx, AppLimitAlarmReceiver::class.java).apply {
            action = ACTION_APP_LIMIT_EXPIRED
            putExtra(EXTRA_PACKAGE_NAME, packageName)
        }
        val pi = PendingIntent.getBroadcast(
            appCtx,
            REQ_ALARM_SESSION_EXPIRE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // Guna setAlarmClock supaya penggera tamat sesi/had harian kebal Power Save Mode & Doze Android 8.0
        setAlarmClockSafe(appCtx, am, triggerAtRtcMs, pi)
    }

    private fun cancelSessionExpireAlarm(appCtx: Context) {
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try {
            am.cancel(buildAlarmPendingIntent(appCtx, ACTION_APP_LIMIT_EXPIRED, REQ_ALARM_SESSION_EXPIRE))
        } catch (_: Exception) {
        }
    }

    private fun scheduleMaintenanceAlarms(
        appCtx: Context,
        prefs: LauncherPrefs,
        rawNowRtcMs: Long,
        effectiveNowWallMs: Long
    ) {
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val configs = prefs.getAllAppLimitConfigs()

        val cooldownPi = buildAlarmPendingIntent(appCtx, ACTION_APP_COOLDOWN_END, REQ_ALARM_COOLDOWN_END)
        val midnightPi = buildAlarmPendingIntent(appCtx, ACTION_APP_MIDNIGHT_RESET, REQ_ALARM_MIDNIGHT_RESET)

        try {
            am.cancel(cooldownPi)
            am.cancel(midnightPi)
        } catch (_: Exception) {
        }

        if (configs.isEmpty()) return

        var earliestCooldownEnd = Long.MAX_VALUE
        var hasDailyOrGroupConfig = false

        for ((pkg, cfg) in configs) {
            if (!cfg.hasAnyLimit()) continue
            if (cfg.dailyLimitMinutes > 0 || cfg.isEntertainmentGroup) {
                hasDailyOrGroupConfig = true
            }
            val rec = prefs.getAppUsageRecord(pkg)
            if (rec != null && rec.cooldownUntilWallMs > effectiveNowWallMs + 500L) {
                if (rec.cooldownUntilWallMs < earliestCooldownEnd) {
                    earliestCooldownEnd = rec.cooldownUntilWallMs
                }
            }
        }

        val groupState = prefs.getEntertainmentGroupState()
        if (groupState != null && groupState.cooldownUntilWallMs > effectiveNowWallMs + 500L) {
            if (groupState.cooldownUntilWallMs < earliestCooldownEnd) {
                earliestCooldownEnd = groupState.cooldownUntilWallMs
            }
        }

        if (earliestCooldownEnd != Long.MAX_VALUE) {
            val cooldownDelayMs = (earliestCooldownEnd - effectiveNowWallMs).coerceAtLeast(1_000L)
            setExactSafe(am, rawNowRtcMs + cooldownDelayMs, cooldownPi)
        }

        if (hasDailyOrGroupConfig || earliestCooldownEnd != Long.MAX_VALUE) {
            val nextMidnight = computeNextMidnightMillis(rawNowRtcMs)
            setExactSafe(am, nextMidnight, midnightPi)
        }
    }

    private fun computeNextMidnightMillis(nowWallMs: Long): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowWallMs
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 3)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    private fun buildAlarmPendingIntent(
        context: Context,
        action: String,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, AppLimitAlarmReceiver::class.java).apply {
            this.action = action
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, requestCode, intent, flags)
    }

    private fun setAlarmClockSafe(
        context: Context,
        am: AlarmManager,
        triggerAtMillis: Long,
        operation: PendingIntent
    ) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                setExactSafe(am, triggerAtMillis, operation)
                return
            }
            val showIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val showPi = PendingIntent.getActivity(
                context,
                REQ_ALARM_SHOW_INTENT,
                showIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val info = AlarmManager.AlarmClockInfo(triggerAtMillis, showPi)
            am.setAlarmClock(info, operation)
        } catch (_: Exception) {
            setExactSafe(am, triggerAtMillis, operation)
        }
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
