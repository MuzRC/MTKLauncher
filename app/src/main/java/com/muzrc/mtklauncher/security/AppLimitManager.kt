package com.muzrc.mtklauncher.security

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.muzrc.mtklauncher.data.LauncherPrefs
import com.muzrc.mtklauncher.model.ActiveAppSession
import com.muzrc.mtklauncher.model.AppBlockReason
import com.muzrc.mtklauncher.model.AppLimitConfig
import com.muzrc.mtklauncher.model.AppLimitStatus
import com.muzrc.mtklauncher.model.AppUsageRecord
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

    private const val EARLY_ALARM_SNAP_MS = 2_500L
    private const val DEFAULT_ZERO_COOLDOWN_RESET_MS = 5 * 60_000L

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

    @Synchronized
    fun evaluateAppStatus(
        prefs: LauncherPrefs,
        packageName: String,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): AppLimitStatus? {
        val config = prefs.getAppLimitConfig(packageName) ?: return null
        if (!config.hasAnyLimit()) return null

        val normalized = normalizeRecordForNow(prefs, config, nowWallMs)
        val active = prefs.getActiveAppSession()
        val liveDeltaMs = if (active != null && active.packageName == packageName && !active.isPaused) {
            computeSafeDeltaMs(active.startedElapsedMs, nowElapsedMs)
        } else {
            0L
        }

        val dailyLimitMs = config.dailyLimitMinutes * 60_000L
        val sessionLimitMs = config.sessionLimitMinutes * 60_000L

        val effectiveDailyUsed = normalized.dailyUsedMs + liveDeltaMs
        val effectiveSessionUsed = normalized.sessionUsedMs + liveDeltaMs

        val dailyRem = if (dailyLimitMs > 0L) {
            (dailyLimitMs - effectiveDailyUsed).coerceAtLeast(0L)
        } else {
            -1L
        }
        val sessionRem = if (sessionLimitMs > 0L) {
            (sessionLimitMs - effectiveSessionUsed).coerceAtLeast(0L)
        } else {
            -1L
        }

        val cooldownRem = if (normalized.cooldownUntilWallMs > nowWallMs) {
            (normalized.cooldownUntilWallMs - nowWallMs).coerceAtLeast(0L)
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
            cooldownUntilWallMs = if (cooldownRem > 0L) normalized.cooldownUntilWallMs else 0L
        )
    }

    @Synchronized
    fun evaluateAllStatuses(
        prefs: LauncherPrefs,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): Map<String, AppLimitStatus> {
        val configs = prefs.getAllAppLimitConfigs()
        if (configs.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, AppLimitStatus>()
        for (pkg in configs.keys) {
            val status = evaluateAppStatus(prefs, pkg, nowWallMs, nowElapsedMs)
            if (status != null) {
                result[pkg] = status
            }
        }
        return result
    }

    @Synchronized
    fun onAppLaunched(
        context: Context,
        prefs: LauncherPrefs,
        packageName: String
    ): AppLimitStatus? {
        val appCtx = context.applicationContext
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()

        // Tutup sebarang sesi aktif aplikasi lain terlebih dahulu
        flushAndEndActiveSession(appCtx, prefs, nowWall, nowElapsed)

        val config = prefs.getAppLimitConfig(packageName) ?: return null
        if (!config.hasAnyLimit()) return null

        val status = evaluateAppStatus(prefs, packageName, nowWall, nowElapsed) ?: return null
        if (status.isBlocked) {
            syncAllLimitsAndAlarms(appCtx, prefs, nowWall)
            return status
        }

        val remainingForRunMs = computeNextExpiryDelayMs(status)
        if (remainingForRunMs <= 0L) {
            enforceLimitReached(appCtx, prefs, config, nowWall)
            syncAllLimitsAndAlarms(appCtx, prefs, nowWall)
            return evaluateAppStatus(prefs, packageName, nowWall, nowElapsed)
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
        prefs.saveActiveAppSession(session)
        scheduleSessionExpireAlarm(appCtx, packageName, nowWall + remainingForRunMs)
        scheduleMaintenanceAlarms(appCtx, prefs, nowWall)
        return status
    }

    @Synchronized
    fun onReturnedToLauncher(context: Context, prefs: LauncherPrefs) {
        val appCtx = context.applicationContext
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        flushAndEndActiveSession(appCtx, prefs, nowWall, nowElapsed)
        syncAllLimitsAndAlarms(appCtx, prefs, nowWall)
    }

    @Synchronized
    fun onScreenOff(context: Context, prefs: LauncherPrefs) {
        val appCtx = context.applicationContext
        val active = prefs.getActiveAppSession() ?: return
        if (active.isPaused) return

        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val config = prefs.getAppLimitConfig(active.packageName)
        if (config == null || !config.hasAnyLimit()) {
            prefs.clearActiveAppSession()
            cancelSessionExpireAlarm(appCtx)
            return
        }

        val record = addElapsedToRecord(prefs, config, active.startedElapsedMs, nowWall, nowElapsed)
        cancelSessionExpireAlarm(appCtx)

        val reached = checkAndApplyReachedLimit(appCtx, prefs, config, record, nowWall)
        if (reached != AppBlockReason.NONE) {
            prefs.clearActiveAppSession()
            syncAllLimitsAndAlarms(appCtx, prefs, nowWall)
            broadcastStateChanged(appCtx)
        } else {
            // Jeda kiraan sesi semasa skrin padam supaya skrin gelap tidak memakan kuota budak
            prefs.saveActiveAppSession(
                active.copy(
                    startedElapsedMs = nowElapsed,
                    startedWallMs = nowWall,
                    isPaused = true
                )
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
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()

        if (isLauncherInForeground) {
            onReturnedToLauncher(appCtx, prefs)
            return null
        }

        val active = prefs.getActiveAppSession() ?: run {
            syncAllLimitsAndAlarms(appCtx, prefs, nowWall)
            return null
        }
        if (!active.isPaused) return null

        val config = prefs.getAppLimitConfig(active.packageName)
        if (config == null || !config.hasAnyLimit()) {
            prefs.clearActiveAppSession()
            cancelSessionExpireAlarm(appCtx)
            return null
        }

        val status = evaluateAppStatus(prefs, active.packageName, nowWall, nowElapsed)
        if (status == null || status.isBlocked) {
            prefs.clearActiveAppSession()
            cancelSessionExpireAlarm(appCtx)
            syncAllLimitsAndAlarms(appCtx, prefs, nowWall)
            return status
        }

        val remainingMs = computeNextExpiryDelayMs(status)
        if (remainingMs <= 0L) {
            prefs.clearActiveAppSession()
            enforceLimitReached(appCtx, prefs, config, nowWall)
            syncAllLimitsAndAlarms(appCtx, prefs, nowWall)
            return evaluateAppStatus(prefs, active.packageName, nowWall, nowElapsed)
        }

        prefs.saveActiveAppSession(
            active.copy(
                startedElapsedMs = nowElapsed,
                startedWallMs = nowWall,
                isPaused = false
            )
        )
        scheduleSessionExpireAlarm(appCtx, active.packageName, nowWall + remainingMs)
        return null
    }

    @Synchronized
    fun onLimitAlarmTriggered(
        context: Context,
        prefs: LauncherPrefs,
        packageName: String
    ): AppBlockReason {
        val appCtx = context.applicationContext
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()

        val active = prefs.getActiveAppSession() ?: return AppBlockReason.NONE
        if (active.packageName != packageName || active.isPaused) {
            return AppBlockReason.NONE
        }

        val config = prefs.getAppLimitConfig(packageName)
        if (config == null || !config.hasAnyLimit()) {
            prefs.clearActiveAppSession()
            cancelSessionExpireAlarm(appCtx)
            return AppBlockReason.NONE
        }

        var record = addElapsedToRecord(prefs, config, active.startedElapsedMs, nowWall, nowElapsed)
        val dailyLimitMs = config.dailyLimitMinutes * 60_000L
        val sessionLimitMs = config.sessionLimitMinutes * 60_000L

        // Serap penggera awal sehingga 2.5 saat daripada AlarmManager
        var snappedDaily = record.dailyUsedMs
        var snappedSession = record.sessionUsedMs
        if (dailyLimitMs > 0L && dailyLimitMs - snappedDaily in 1L..EARLY_ALARM_SNAP_MS) {
            snappedDaily = dailyLimitMs
        }
        if (sessionLimitMs > 0L && sessionLimitMs - snappedSession in 1L..EARLY_ALARM_SNAP_MS) {
            snappedSession = sessionLimitMs
        }
        if (snappedDaily != record.dailyUsedMs || snappedSession != record.sessionUsedMs) {
            record = record.copy(dailyUsedMs = snappedDaily, sessionUsedMs = snappedSession)
            prefs.saveAppUsageRecord(packageName, record)
        }

        val reached = checkAndApplyReachedLimit(appCtx, prefs, config, record, nowWall)
        if (reached != AppBlockReason.NONE) {
            prefs.clearActiveAppSession()
            cancelSessionExpireAlarm(appCtx)
            syncAllLimitsAndAlarms(appCtx, prefs, nowWall)
            broadcastStateChanged(appCtx)
            return reached
        }

        // Jika masa belum tamat (contohnya penggera awal), jadual semula untuk baki sebenar
        val updatedStatus = evaluateAppStatus(prefs, packageName, nowWall, nowElapsed)
        val remMs = if (updatedStatus != null) computeNextExpiryDelayMs(updatedStatus) else 0L
        if (remMs > 0L) {
            prefs.saveActiveAppSession(
                active.copy(
                    startedElapsedMs = nowElapsed,
                    startedWallMs = nowWall,
                    isPaused = false
                )
            )
            scheduleSessionExpireAlarm(appCtx, packageName, nowWall + remMs)
        }
        return AppBlockReason.NONE
    }

    @Synchronized
    fun saveAppLimitConfig(context: Context, prefs: LauncherPrefs, config: AppLimitConfig) {
        val appCtx = context.applicationContext
        val nowWall = System.currentTimeMillis()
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
        syncAllLimitsAndAlarms(appCtx, prefs, nowWall)
        broadcastStateChanged(appCtx)
    }

    @Synchronized
    fun resetAppUsageToday(context: Context, prefs: LauncherPrefs, packageName: String) {
        val appCtx = context.applicationContext
        val nowWall = System.currentTimeMillis()
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return

        val active = prefs.getActiveAppSession()
        if (active != null && active.packageName == pkg) {
            prefs.clearActiveAppSession()
            cancelSessionExpireAlarm(appCtx)
        }
        prefs.removeAppUsageRecord(pkg)
        syncAllLimitsAndAlarms(appCtx, prefs, nowWall)
        broadcastStateChanged(appCtx)
    }

    @Synchronized
    fun onDeviceBootOrTimeChanged(context: Context, prefs: LauncherPrefs) {
        val appCtx = context.applicationContext
        val nowWall = System.currentTimeMillis()
        // Selepas restart atau tukar jam, bersihkan sesi aktif lama yang mungkin tidak sah
        val active = prefs.getActiveAppSession()
        if (active != null) {
            val nowElapsed = SystemClock.elapsedRealtime()
            if (nowElapsed < active.startedElapsedMs) {
                prefs.clearActiveAppSession()
                cancelSessionExpireAlarm(appCtx)
            }
        }
        syncAllLimitsAndAlarms(appCtx, prefs, nowWall)
        broadcastStateChanged(appCtx)
    }

    @Synchronized
    fun syncAllLimitsAndAlarms(
        context: Context,
        prefs: LauncherPrefs,
        nowWallMs: Long = System.currentTimeMillis()
    ) {
        val appCtx = context.applicationContext
        val configs = prefs.getAllAppLimitConfigs()
        val previouslySuspended = HashSet(prefs.getSuspendedLimitPackages())
        val shouldBeSuspended = HashSet<String>()

        for ((pkg, cfg) in configs) {
            if (!cfg.hasAnyLimit()) continue
            val status = evaluateAppStatus(prefs, pkg, nowWallMs) ?: continue
            if (status.isBlocked) {
                shouldBeSuspended.add(pkg)
            }
        }

        val toUnsuspend = previouslySuspended - shouldBeSuspended
        val toSuspend = shouldBeSuspended - previouslySuspended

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

        scheduleMaintenanceAlarms(appCtx, prefs, nowWallMs)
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

    private fun flushAndEndActiveSession(
        appCtx: Context,
        prefs: LauncherPrefs,
        nowWall: Long,
        nowElapsed: Long
    ) {
        val active = prefs.getActiveAppSession() ?: return
        prefs.clearActiveAppSession()
        cancelSessionExpireAlarm(appCtx)

        val config = prefs.getAppLimitConfig(active.packageName) ?: return
        if (!config.hasAnyLimit()) return

        val record = if (active.isPaused) {
            normalizeRecordForNow(prefs, config, nowWall).copy(lastUsedWallMs = nowWall)
        } else {
            addElapsedToRecord(prefs, config, active.startedElapsedMs, nowWall, nowElapsed)
        }
        prefs.saveAppUsageRecord(config.packageName, record)
        checkAndApplyReachedLimit(appCtx, prefs, config, record, nowWall)
    }

    private fun normalizeRecordForNow(
        prefs: LauncherPrefs,
        config: AppLimitConfig,
        nowWallMs: Long
    ): AppUsageRecord {
        val today = getTodayKey(nowWallMs)
        val existing = prefs.getAppUsageRecord(config.packageName)
        if (existing == null || existing.dayKey != today) {
            val fresh = AppUsageRecord(dayKey = today)
            if (existing != null) {
                prefs.saveAppUsageRecord(config.packageName, fresh)
            }
            return fresh
        }

        var updated = existing
        var dirty = false

        // Semak jika tempoh rehat sudah tamat atau jam sistem melompat ke belakang secara tidak munasabah
        if (updated.cooldownUntilWallMs > 0L) {
            val maxValidFuture = (config.cooldownMinutes.coerceAtLeast(1) * 60_000L) + 120_000L
            if (nowWallMs >= updated.cooldownUntilWallMs ||
                (updated.cooldownUntilWallMs - nowWallMs) > maxValidFuture
            ) {
                updated = updated.copy(cooldownUntilWallMs = 0L, sessionUsedMs = 0L)
                dirty = true
            }
        }

        // Elak helah tutup-buka app: reset kiraan sesi HANYA jika telah meninggalkan app sekurang-kurangnya sepanjang tempoh rehat
        if (updated.sessionUsedMs > 0L && updated.lastUsedWallMs > 0L && updated.cooldownUntilWallMs == 0L) {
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

    private fun addElapsedToRecord(
        prefs: LauncherPrefs,
        config: AppLimitConfig,
        startedElapsedMs: Long,
        nowWallMs: Long,
        nowElapsedMs: Long
    ): AppUsageRecord {
        val base = normalizeRecordForNow(prefs, config, nowWallMs)
        val deltaMs = computeSafeDeltaMs(startedElapsedMs, nowElapsedMs)
        val updated = base.copy(
            dailyUsedMs = base.dailyUsedMs + deltaMs,
            sessionUsedMs = base.sessionUsedMs + deltaMs,
            lastUsedWallMs = nowWallMs
        )
        prefs.saveAppUsageRecord(config.packageName, updated)
        return updated
    }

    private fun checkAndApplyReachedLimit(
        appCtx: Context,
        prefs: LauncherPrefs,
        config: AppLimitConfig,
        record: AppUsageRecord,
        nowWallMs: Long
    ): AppBlockReason {
        val dailyLimitMs = config.dailyLimitMinutes * 60_000L
        val sessionLimitMs = config.sessionLimitMinutes * 60_000L

        if (dailyLimitMs > 0L && record.dailyUsedMs >= dailyLimitMs) {
            val updated = record.copy(sessionUsedMs = 0L, cooldownUntilWallMs = 0L)
            prefs.saveAppUsageRecord(config.packageName, updated)
            return AppBlockReason.DAILY_LIMIT
        }

        if (sessionLimitMs > 0L && record.sessionUsedMs >= sessionLimitMs) {
            val cooldownMs = config.cooldownMinutes * 60_000L
            val cooldownUntil = if (cooldownMs > 0L) nowWallMs + cooldownMs else 0L
            val updated = record.copy(
                sessionUsedMs = 0L,
                cooldownUntilWallMs = cooldownUntil,
                lastUsedWallMs = nowWallMs
            )
            prefs.saveAppUsageRecord(config.packageName, updated)
            return AppBlockReason.COOLDOWN
        }

        return AppBlockReason.NONE
    }

    private fun enforceLimitReached(
        appCtx: Context,
        prefs: LauncherPrefs,
        config: AppLimitConfig,
        nowWallMs: Long
    ) {
        val rec = normalizeRecordForNow(prefs, config, nowWallMs)
        checkAndApplyReachedLimit(appCtx, prefs, config, rec, nowWallMs)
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
        triggerAtWallMs: Long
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
        setExactSafe(am, triggerAtWallMs, pi)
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
        nowWallMs: Long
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
        var hasDailyLimitConfig = false

        for ((pkg, cfg) in configs) {
            if (!cfg.hasAnyLimit()) continue
            if (cfg.dailyLimitMinutes > 0) {
                hasDailyLimitConfig = true
            }
            val rec = prefs.getAppUsageRecord(pkg)
            if (rec != null && rec.cooldownUntilWallMs > nowWallMs + 500L) {
                if (rec.cooldownUntilWallMs < earliestCooldownEnd) {
                    earliestCooldownEnd = rec.cooldownUntilWallMs
                }
            }
        }

        if (earliestCooldownEnd != Long.MAX_VALUE) {
            setExactSafe(am, earliestCooldownEnd, cooldownPi)
        }

        if (hasDailyLimitConfig || earliestCooldownEnd != Long.MAX_VALUE) {
            val nextMidnight = computeNextMidnightMillis(nowWallMs)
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
