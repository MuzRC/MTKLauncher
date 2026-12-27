package com.muzrc.mtklauncher.data

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import com.muzrc.mtklauncher.model.ActiveAppSession
import com.muzrc.mtklauncher.model.AppLimitConfig
import com.muzrc.mtklauncher.model.AppUsageRecord
import com.muzrc.mtklauncher.model.EntertainmentGroupState
import com.muzrc.mtklauncher.security.PinSecurity
import org.json.JSONObject

class LauncherPrefs(context: Context) {

    private val appContext: Context = context.applicationContext

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val dpPrefs: SharedPreferences? = getDeviceProtectedPrefs(appContext)

    var isDarkTheme: Boolean
        get() = prefs.getBoolean(KEY_DARK_THEME, true)
        set(value) = prefs.edit().putBoolean(KEY_DARK_THEME, value).apply()

    var orientationMode: Int
        get() = prefs.getInt(KEY_ORIENTATION_MODE, ORIENTATION_AUTO)
        set(value) = prefs.edit().putInt(KEY_ORIENTATION_MODE, value).apply()

    var gridColumnMode: Int
        get() {
            val saved = prefs.getInt(KEY_GRID_COLUMN_MODE, GRID_COLUMNS_AUTO)
            return if (saved in MIN_GRID_COLUMNS..MAX_GRID_COLUMNS) saved else GRID_COLUMNS_AUTO
        }
        set(value) {
            val normalized = if (value in MIN_GRID_COLUMNS..MAX_GRID_COLUMNS) value else GRID_COLUMNS_AUTO
            prefs.edit().putInt(KEY_GRID_COLUMN_MODE, normalized).apply()
        }

    var isImmersiveMode: Boolean
        get() = prefs.getBoolean(KEY_IMMERSIVE_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_IMMERSIVE_MODE, value).apply()

    var isAutoClearRamEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CLEAR_RAM_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CLEAR_RAM_ENABLED, value).apply()

    var lastLaunchedAppPackage: String?
        get() = prefs.getString(KEY_LAST_LAUNCHED_APP_PKG, null)?.trim()?.takeIf { it.isNotEmpty() }
        set(value) {
            val cleaned = value?.trim().orEmpty()
            if (cleaned.isEmpty()) {
                prefs.edit().remove(KEY_LAST_LAUNCHED_APP_PKG).apply()
            } else {
                prefs.edit().putString(KEY_LAST_LAUNCHED_APP_PKG, cleaned).apply()
            }
        }

    var isFloatingHomeEnabled: Boolean
        get() = prefs.getBoolean(KEY_FLOATING_HOME_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_FLOATING_HOME_ENABLED, value).apply()

    var floatingHomeSizeMode: Int
        get() {
            val saved = prefs.getInt(KEY_FLOATING_HOME_SIZE_MODE, FLOATING_SIZE_LARGE)
            return if (saved in FLOATING_SIZE_MEDIUM..FLOATING_SIZE_XLARGE) saved else FLOATING_SIZE_LARGE
        }
        set(value) {
            val normalized = if (value in FLOATING_SIZE_MEDIUM..FLOATING_SIZE_XLARGE) value else FLOATING_SIZE_LARGE
            prefs.edit().putInt(KEY_FLOATING_HOME_SIZE_MODE, normalized).apply()
        }

    var floatingHomeSideRight: Boolean
        get() = prefs.getBoolean(KEY_FLOATING_HOME_SIDE_RIGHT, true)
        set(value) = prefs.edit().putBoolean(KEY_FLOATING_HOME_SIDE_RIGHT, value).apply()

    var floatingHomeXRatio: Float
        get() {
            if (prefs.contains(KEY_FLOATING_HOME_X_RATIO)) {
                return prefs.getFloat(KEY_FLOATING_HOME_X_RATIO, 1.0f).coerceIn(0f, 1f)
            }
            return if (floatingHomeSideRight) 1.0f else 0.0f
        }
        set(value) = prefs.edit().putFloat(KEY_FLOATING_HOME_X_RATIO, value.coerceIn(0f, 1f)).apply()

    var floatingHomeYRatio: Float
        get() = prefs.getFloat(KEY_FLOATING_HOME_Y_RATIO, 0.14f).coerceIn(0.02f, 0.95f)
        set(value) = prefs.edit().putFloat(KEY_FLOATING_HOME_Y_RATIO, value.coerceIn(0.02f, 0.95f)).apply()

    var isStatusBarLocked: Boolean
        get() = prefs.getBoolean(KEY_STATUS_BAR_LOCKED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_STATUS_BAR_LOCKED, value).apply()
            dpPrefs?.edit()?.putBoolean(KEY_STATUS_BAR_LOCKED, value)?.apply()
        }

    var isPersistentHomeLocked: Boolean
        get() = prefs.getBoolean(KEY_PERSISTENT_HOME_LOCKED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_PERSISTENT_HOME_LOCKED, value).apply()
            dpPrefs?.edit()?.putBoolean(KEY_PERSISTENT_HOME_LOCKED, value)?.apply()
        }

    var isRecentItemsLocked: Boolean
        get() = prefs.getBoolean(KEY_RECENT_ITEMS_LOCKED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_RECENT_ITEMS_LOCKED, value).apply()
            dpPrefs?.edit()?.putBoolean(KEY_RECENT_ITEMS_LOCKED, value)?.apply()
        }

    var isScheduleEnabled: Boolean
        get() = prefs.getBoolean(KEY_SCHEDULE_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SCHEDULE_ENABLED, value).apply()
            dpPrefs?.edit()?.putBoolean(KEY_SCHEDULE_ENABLED, value)?.apply()
        }

    var scheduleStartMinutes: Int
        get() = prefs.getInt(KEY_SCHEDULE_START_MINUTES, DEFAULT_SCHEDULE_START_MINUTES)
            .coerceIn(0, 1439)
        set(value) {
            val clamped = value.coerceIn(0, 1439)
            prefs.edit().putInt(KEY_SCHEDULE_START_MINUTES, clamped).apply()
            dpPrefs?.edit()?.putInt(KEY_SCHEDULE_START_MINUTES, clamped)?.apply()
        }

    var scheduleLockMinutes: Int
        get() = prefs.getInt(KEY_SCHEDULE_LOCK_MINUTES, DEFAULT_SCHEDULE_LOCK_MINUTES)
            .coerceIn(0, 1439)
        set(value) {
            val clamped = value.coerceIn(0, 1439)
            prefs.edit().putInt(KEY_SCHEDULE_LOCK_MINUTES, clamped).apply()
            dpPrefs?.edit()?.putInt(KEY_SCHEDULE_LOCK_MINUTES, clamped)?.apply()
        }

    var isScheduleLockScreenNow: Boolean
        get() = prefs.getBoolean(KEY_SCHEDULE_LOCK_SCREEN_NOW, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SCHEDULE_LOCK_SCREEN_NOW, value).apply()
            dpPrefs?.edit()?.putBoolean(KEY_SCHEDULE_LOCK_SCREEN_NOW, value)?.apply()
        }

    var isEyeBreakEnabled: Boolean
        get() = prefs.getBoolean(KEY_EYE_BREAK_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_EYE_BREAK_ENABLED, value).apply()
            dpPrefs?.edit()?.putBoolean(KEY_EYE_BREAK_ENABLED, value)?.apply()
        }

    var breakWorkMinutes: Int
        get() = prefs.getInt(KEY_EYE_BREAK_WORK_MINUTES, DEFAULT_BREAK_WORK_MINUTES)
            .coerceIn(MIN_BREAK_WORK_MINUTES, MAX_BREAK_WORK_MINUTES)
        set(value) {
            val clamped = value.coerceIn(MIN_BREAK_WORK_MINUTES, MAX_BREAK_WORK_MINUTES)
            prefs.edit().putInt(KEY_EYE_BREAK_WORK_MINUTES, clamped).apply()
            dpPrefs?.edit()?.putInt(KEY_EYE_BREAK_WORK_MINUTES, clamped)?.apply()
        }

    var breakRestMinutes: Int
        get() = prefs.getInt(KEY_EYE_BREAK_REST_MINUTES, DEFAULT_BREAK_REST_MINUTES)
            .coerceIn(MIN_BREAK_REST_MINUTES, MAX_BREAK_REST_MINUTES)
        set(value) {
            val clamped = value.coerceIn(MIN_BREAK_REST_MINUTES, MAX_BREAK_REST_MINUTES)
            prefs.edit().putInt(KEY_EYE_BREAK_REST_MINUTES, clamped).apply()
            dpPrefs?.edit()?.putInt(KEY_EYE_BREAK_REST_MINUTES, clamped)?.apply()
        }

    var isEyeBreakSoundEnabled: Boolean
        get() = prefs.getBoolean(KEY_EYE_BREAK_SOUND_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_EYE_BREAK_SOUND_ENABLED, value).apply()

    var eyeBreakMessage: String
        get() = prefs.getString(KEY_EYE_BREAK_MESSAGE, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_EYE_BREAK_MESSAGE, value.trim()).apply()

    val testBreakStartMillis: Long
        get() = prefs.getLong(KEY_TEST_BREAK_START_MILLIS, 0L)

    val testBreakEndMillis: Long
        get() = prefs.getLong(KEY_TEST_BREAK_END_MILLIS, 0L)

    fun setTestBreakWindow(startMillis: Long, endMillis: Long) {
        prefs.edit()
            .putLong(KEY_TEST_BREAK_START_MILLIS, startMillis)
            .putLong(KEY_TEST_BREAK_END_MILLIS, endMillis)
            .apply()
    }

    fun clearTestBreak() {
        prefs.edit()
            .remove(KEY_TEST_BREAK_START_MILLIS)
            .remove(KEY_TEST_BREAK_END_MILLIS)
            .apply()
    }

    fun hasActiveOrPendingTestBreak(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val start = testBreakStartMillis
        val end = testBreakEndMillis
        if (start <= 0L || end <= start) return false
        if (nowMillis >= end) return false
        if (start - nowMillis > MAX_TEST_BREAK_FUTURE_GUARD_MS) return false
        return true
    }

    // --------------------------------------------------------
    // FASA 9A: HAD MASA PER-APP (SIMPANAN RINGAN JSON)
    // --------------------------------------------------------

    fun getAllAppLimitConfigs(): Map<String, AppLimitConfig> {
        val raw = prefs.getString(KEY_APP_LIMIT_CONFIGS, null) ?: return emptyMap()
        if (raw.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, AppLimitConfig>()
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val pkg = keys.next().trim()
                if (pkg.isEmpty()) continue
                val obj = root.optJSONObject(pkg) ?: continue
                val sessionMin = obj.optInt("s", 0).coerceIn(0, MAX_APP_SESSION_MINUTES)
                val cooldownMin = obj.optInt("c", 0).coerceIn(0, MAX_APP_COOLDOWN_MINUTES)
                val dailyMin = obj.optInt("d", 0).coerceIn(0, MAX_APP_DAILY_MINUTES)
                val isEntertainment = obj.optBoolean("e", false)
                val cfg = AppLimitConfig(
                    packageName = pkg,
                    sessionLimitMinutes = sessionMin,
                    cooldownMinutes = cooldownMin,
                    dailyLimitMinutes = dailyMin,
                    isEntertainmentGroup = isEntertainment
                )
                if (cfg.hasAnyLimit()) {
                    result[pkg] = cfg
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun getAppLimitConfig(packageName: String): AppLimitConfig? {
        if (packageName.isBlank()) return null
        return getAllAppLimitConfigs()[packageName]
    }

    fun saveAppLimitConfig(config: AppLimitConfig) {
        val pkg = config.packageName.trim()
        if (pkg.isEmpty()) return
        val current = LinkedHashMap(getAllAppLimitConfigs())
        val normalized = AppLimitConfig(
            packageName = pkg,
            sessionLimitMinutes = config.sessionLimitMinutes.coerceIn(0, MAX_APP_SESSION_MINUTES),
            cooldownMinutes = config.cooldownMinutes.coerceIn(0, MAX_APP_COOLDOWN_MINUTES),
            dailyLimitMinutes = config.dailyLimitMinutes.coerceIn(0, MAX_APP_DAILY_MINUTES),
            isEntertainmentGroup = config.isEntertainmentGroup
        )
        if (normalized.hasAnyLimit()) {
            current[pkg] = normalized
        } else {
            current.remove(pkg)
        }
        persistAppLimitConfigs(current)
    }

    fun removeAppLimitConfig(packageName: String) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return
        val current = LinkedHashMap(getAllAppLimitConfigs())
        if (current.remove(pkg) != null) {
            persistAppLimitConfigs(current)
        }
    }

    private fun persistAppLimitConfigs(map: Map<String, AppLimitConfig>) {
        if (map.isEmpty()) {
            prefs.edit().remove(KEY_APP_LIMIT_CONFIGS).commit()
            return
        }
        val root = JSONObject()
        for ((pkg, cfg) in map) {
            if (!cfg.hasAnyLimit()) continue
            val obj = JSONObject().apply {
                put("s", cfg.sessionLimitMinutes)
                put("c", cfg.cooldownMinutes)
                put("d", cfg.dailyLimitMinutes)
                put("e", cfg.isEntertainmentGroup)
            }
            root.put(pkg, obj)
        }
        prefs.edit().putString(KEY_APP_LIMIT_CONFIGS, root.toString()).commit()
    }

    fun getAllAppUsageRecords(): Map<String, AppUsageRecord> {
        val raw = prefs.getString(KEY_APP_USAGE_RECORDS, null) ?: return emptyMap()
        if (raw.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, AppUsageRecord>()
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val pkg = keys.next().trim()
                if (pkg.isEmpty()) continue
                val obj = root.optJSONObject(pkg) ?: continue
                val dayKey = obj.optString("k", "").trim()
                if (dayKey.isEmpty()) continue
                result[pkg] = AppUsageRecord(
                    dayKey = dayKey,
                    dailyUsedMs = obj.optLong("du", 0L).coerceAtLeast(0L),
                    sessionUsedMs = obj.optLong("su", 0L).coerceAtLeast(0L),
                    lastUsedWallMs = obj.optLong("lu", 0L).coerceAtLeast(0L),
                    cooldownUntilWallMs = obj.optLong("cu", 0L).coerceAtLeast(0L)
                )
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun getAppUsageRecord(packageName: String): AppUsageRecord? {
        if (packageName.isBlank()) return null
        return getAllAppUsageRecords()[packageName]
    }

    fun saveAppUsageRecord(packageName: String, record: AppUsageRecord) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return
        val current = LinkedHashMap(getAllAppUsageRecords())
        current[pkg] = record
        persistAppUsageRecords(current)
    }

    fun removeAppUsageRecord(packageName: String) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return
        val current = LinkedHashMap(getAllAppUsageRecords())
        if (current.remove(pkg) != null) {
            persistAppUsageRecords(current)
        }
    }

    private fun persistAppUsageRecords(map: Map<String, AppUsageRecord>) {
        if (map.isEmpty()) {
            prefs.edit().remove(KEY_APP_USAGE_RECORDS).commit()
            return
        }
        val root = JSONObject()
        for ((pkg, rec) in map) {
            val obj = JSONObject().apply {
                put("k", rec.dayKey)
                put("du", rec.dailyUsedMs.coerceAtLeast(0L))
                put("su", rec.sessionUsedMs.coerceAtLeast(0L))
                put("lu", rec.lastUsedWallMs.coerceAtLeast(0L))
                put("cu", rec.cooldownUntilWallMs.coerceAtLeast(0L))
            }
            root.put(pkg, obj)
        }
        prefs.edit().putString(KEY_APP_USAGE_RECORDS, root.toString()).commit()
    }

    fun getActiveAppSession(): ActiveAppSession? {
        val raw = prefs.getString(KEY_ACTIVE_APP_SESSION, null) ?: return null
        if (raw.isBlank()) return null
        return try {
            val obj = JSONObject(raw)
            val pkg = obj.optString("p", "").trim()
            if (pkg.isEmpty()) return null
            ActiveAppSession(
                packageName = pkg,
                startedElapsedMs = obj.optLong("se", 0L),
                startedWallMs = obj.optLong("sw", 0L),
                isPaused = obj.optBoolean("pa", false)
            )
        } catch (_: Exception) {
            null
        }
    }

    fun getActiveSessionBootCount(): Int {
        val raw = prefs.getString(KEY_ACTIVE_APP_SESSION, null) ?: return -1
        if (raw.isBlank()) return -1
        return try {
            JSONObject(raw).optInt("bc", -1)
        } catch (_: Exception) {
            -1
        }
    }

    fun saveActiveAppSession(session: ActiveAppSession, bootCount: Int = -1) {
        val obj = JSONObject().apply {
            put("p", session.packageName)
            put("se", session.startedElapsedMs)
            put("sw", session.startedWallMs)
            put("pa", session.isPaused)
            if (bootCount >= 0) {
                put("bc", bootCount)
            }
        }
        prefs.edit().putString(KEY_ACTIVE_APP_SESSION, obj.toString()).commit()
    }

    fun clearActiveAppSession() {
        prefs.edit().remove(KEY_ACTIVE_APP_SESSION).commit()
    }

    var lastValidWallClockMs: Long
        get() = prefs.getLong(KEY_LAST_VALID_WALL_CLOCK_MS, 0L)
        set(value) {
            if (value > 0L) {
                prefs.edit().putLong(KEY_LAST_VALID_WALL_CLOCK_MS, value).commit()
            }
        }

    fun getEntertainmentGroupState(): EntertainmentGroupState? {
        val raw = prefs.getString(KEY_ENTERTAINMENT_GROUP_STATE, null) ?: return null
        if (raw.isBlank()) return null
        return try {
            val obj = JSONObject(raw)
            val dayKey = obj.optString("k", "").trim()
            if (dayKey.isEmpty()) return null
            EntertainmentGroupState(
                dayKey = dayKey,
                sessionUsedMs = obj.optLong("su", 0L).coerceAtLeast(0L),
                lastUsedWallMs = obj.optLong("lu", 0L).coerceAtLeast(0L),
                cooldownUntilWallMs = obj.optLong("cu", 0L).coerceAtLeast(0L),
                cooldownDurationMinutes = obj.optInt("cd", 0).coerceIn(0, MAX_APP_COOLDOWN_MINUTES)
            )
        } catch (_: Exception) {
            null
        }
    }

    fun saveEntertainmentGroupState(state: EntertainmentGroupState) {
        val obj = JSONObject().apply {
            put("k", state.dayKey)
            put("su", state.sessionUsedMs.coerceAtLeast(0L))
            put("lu", state.lastUsedWallMs.coerceAtLeast(0L))
            put("cu", state.cooldownUntilWallMs.coerceAtLeast(0L))
            put("cd", state.cooldownDurationMinutes.coerceIn(0, MAX_APP_COOLDOWN_MINUTES))
        }
        prefs.edit().putString(KEY_ENTERTAINMENT_GROUP_STATE, obj.toString()).commit()
    }

    fun clearEntertainmentGroupState() {
        prefs.edit().remove(KEY_ENTERTAINMENT_GROUP_STATE).commit()
    }

    fun getSuspendedLimitPackages(): Set<String> {
        return prefs.getStringSet(KEY_SUSPENDED_LIMIT_PACKAGES, null)?.toSet() ?: emptySet()
    }

    fun setSuspendedLimitPackages(packages: Set<String>) {
        if (packages.isEmpty()) {
            prefs.edit().remove(KEY_SUSPENDED_LIMIT_PACKAGES).commit()
        } else {
            prefs.edit().putStringSet(KEY_SUSPENDED_LIMIT_PACKAGES, packages.toSet()).commit()
        }
    }

    fun syncDirectBootMirror() {
        dpPrefs?.edit()
            ?.putBoolean(KEY_STATUS_BAR_LOCKED, isStatusBarLocked)
            ?.putBoolean(KEY_PERSISTENT_HOME_LOCKED, isPersistentHomeLocked)
            ?.putBoolean(KEY_RECENT_ITEMS_LOCKED, isRecentItemsLocked)
            ?.putBoolean(KEY_SCHEDULE_ENABLED, isScheduleEnabled)
            ?.putInt(KEY_SCHEDULE_START_MINUTES, scheduleStartMinutes)
            ?.putInt(KEY_SCHEDULE_LOCK_MINUTES, scheduleLockMinutes)
            ?.putBoolean(KEY_SCHEDULE_LOCK_SCREEN_NOW, isScheduleLockScreenNow)
            ?.putBoolean(KEY_EYE_BREAK_ENABLED, isEyeBreakEnabled)
            ?.putInt(KEY_EYE_BREAK_WORK_MINUTES, breakWorkMinutes)
            ?.putInt(KEY_EYE_BREAK_REST_MINUTES, breakRestMinutes)
            ?.apply()
    }

    val savedApkPath: String?
        get() = prefs.getString(KEY_SAVED_APK_PATH, null)

    val savedApkVersion: String?
        get() = prefs.getString(KEY_SAVED_APK_VERSION, null)

    val savedApkVersionCode: Int
        get() = prefs.getInt(KEY_SAVED_APK_CODE, 0)

    var pendingAutoInstall: Boolean
        get() = prefs.getBoolean(KEY_PENDING_AUTO_INSTALL, false)
        set(value) = prefs.edit().putBoolean(KEY_PENDING_AUTO_INSTALL, value).apply()

    fun saveDownloadedApk(
        path: String,
        versionName: String,
        versionCode: Int,
        pendingAutoInstall: Boolean
    ) {
        prefs.edit()
            .putString(KEY_SAVED_APK_PATH, path)
            .putString(KEY_SAVED_APK_VERSION, versionName)
            .putInt(KEY_SAVED_APK_CODE, versionCode)
            .putBoolean(KEY_PENDING_AUTO_INSTALL, pendingAutoInstall)
            .apply()
    }

    fun clearSavedApk() {
        prefs.edit()
            .remove(KEY_SAVED_APK_PATH)
            .remove(KEY_SAVED_APK_VERSION)
            .remove(KEY_SAVED_APK_CODE)
            .putBoolean(KEY_PENDING_AUTO_INSTALL, false)
            .apply()
    }

    fun hasPin(): Boolean {
        return !prefs.getString(KEY_PIN_HASH, null).isNullOrBlank() &&
            !prefs.getString(KEY_PIN_SALT, null).isNullOrBlank()
    }

    fun savePin(pin: String) {
        val salt = PinSecurity.generateSalt()
        val hash = PinSecurity.hashPin(pin, salt)
        prefs.edit()
            .putString(KEY_PIN_SALT, salt)
            .putString(KEY_PIN_HASH, hash)
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_UNTIL_ELAPSED, 0L)
            .apply()
    }

    fun verifyPin(inputPin: String): Boolean {
        val hash = prefs.getString(KEY_PIN_HASH, null) ?: return false
        val salt = prefs.getString(KEY_PIN_SALT, null) ?: return false
        return PinSecurity.verifyPin(inputPin, hash, salt)
    }

    fun getRemainingLockoutMs(): Long {
        val until = prefs.getLong(KEY_LOCKOUT_UNTIL_ELAPSED, 0L)
        val now = SystemClock.elapsedRealtime()
        if (until <= 0L) return 0L
        if (until - now > LOCKOUT_DURATION_MS + 5_000L) {
            resetFailedAttempts()
            return 0L
        }
        val remaining = until - now
        if (remaining <= 0L) {
            resetFailedAttempts()
            return 0L
        }
        return remaining
    }

    fun recordFailedAttempt(): Int {
        val count = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        val editor = prefs.edit().putInt(KEY_FAILED_ATTEMPTS, count)
        if (count >= MAX_FAILED_ATTEMPTS) {
            editor.putLong(
                KEY_LOCKOUT_UNTIL_ELAPSED,
                SystemClock.elapsedRealtime() + LOCKOUT_DURATION_MS
            )
            editor.putInt(KEY_FAILED_ATTEMPTS, 0)
        }
        editor.apply()
        return count
    }

    fun resetFailedAttempts() {
        prefs.edit()
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_UNTIL_ELAPSED, 0L)
            .apply()
    }

    fun getWhitelistedPackages(): Set<String> {
        val saved = prefs.getStringSet(KEY_WHITELIST, null)
        return if (saved != null) {
            saved.toSet()
        } else {
            DEFAULT_WHITELIST
        }
    }

    fun setWhitelistedPackages(packages: Set<String>) {
        prefs.edit().putStringSet(KEY_WHITELIST, packages.toSet()).apply()
    }

    companion object {
        private const val PREFS_NAME = "mtk_launcher_prefs"
        private const val DP_PREFS_NAME = "mtk_launcher_direct_boot_prefs"

        private const val KEY_DARK_THEME = "is_dark_theme"
        private const val KEY_ORIENTATION_MODE = "orientation_mode"
        private const val KEY_GRID_COLUMN_MODE = "grid_column_mode"
        private const val KEY_IMMERSIVE_MODE = "is_immersive_mode"
        private const val KEY_AUTO_CLEAR_RAM_ENABLED = "auto_clear_ram_enabled"
        private const val KEY_LAST_LAUNCHED_APP_PKG = "last_launched_app_pkg"
        private const val KEY_FLOATING_HOME_ENABLED = "floating_home_enabled"
        private const val KEY_FLOATING_HOME_SIZE_MODE = "floating_home_size_mode"
        private const val KEY_FLOATING_HOME_SIDE_RIGHT = "floating_home_side_right"
        private const val KEY_FLOATING_HOME_X_RATIO = "floating_home_x_ratio"
        private const val KEY_FLOATING_HOME_Y_RATIO = "floating_home_y_ratio"

        private const val KEY_STATUS_BAR_LOCKED = "device_owner_status_bar_locked"
        private const val KEY_PERSISTENT_HOME_LOCKED = "device_owner_persistent_home_locked"
        private const val KEY_RECENT_ITEMS_LOCKED = "device_owner_recent_items_locked"

        private const val KEY_SCHEDULE_ENABLED = "usage_schedule_enabled"
        private const val KEY_SCHEDULE_START_MINUTES = "usage_schedule_start_minutes"
        private const val KEY_SCHEDULE_LOCK_MINUTES = "usage_schedule_lock_minutes"
        private const val KEY_SCHEDULE_LOCK_SCREEN_NOW = "usage_schedule_lock_screen_now"

        private const val KEY_EYE_BREAK_ENABLED = "eye_break_enabled"
        private const val KEY_EYE_BREAK_WORK_MINUTES = "eye_break_work_minutes"
        private const val KEY_EYE_BREAK_REST_MINUTES = "eye_break_rest_minutes"
        private const val KEY_EYE_BREAK_SOUND_ENABLED = "eye_break_sound_enabled"
        private const val KEY_EYE_BREAK_MESSAGE = "eye_break_message"

        private const val KEY_TEST_BREAK_START_MILLIS = "eye_break_test_start_millis"
        private const val KEY_TEST_BREAK_END_MILLIS = "eye_break_test_end_millis"

        private const val KEY_APP_LIMIT_CONFIGS = "app_limit_configs_json"
        private const val KEY_APP_USAGE_RECORDS = "app_limit_usage_json"
        private const val KEY_ACTIVE_APP_SESSION = "app_limit_active_session_json"
        private const val KEY_SUSPENDED_LIMIT_PACKAGES = "app_limit_suspended_packages"
        private const val KEY_ENTERTAINMENT_GROUP_STATE = "app_limit_ent_group_json"
        private const val KEY_LAST_VALID_WALL_CLOCK_MS = "app_limit_last_valid_wall_ms"

        private const val KEY_WHITELIST = "whitelisted_packages"
        private const val KEY_PIN_HASH = "admin_pin_hash"
        private const val KEY_PIN_SALT = "admin_pin_salt"
        private const val KEY_FAILED_ATTEMPTS = "pin_failed_attempts"
        private const val KEY_LOCKOUT_UNTIL_ELAPSED = "pin_lockout_until_elapsed"
        private const val KEY_SAVED_APK_PATH = "updater_saved_apk_path"
        private const val KEY_SAVED_APK_VERSION = "updater_saved_apk_version"
        private const val KEY_SAVED_APK_CODE = "updater_saved_apk_code"
        private const val KEY_PENDING_AUTO_INSTALL = "updater_pending_auto_install"

        const val ORIENTATION_AUTO = 0
        const val ORIENTATION_LANDSCAPE = 1
        const val ORIENTATION_PORTRAIT = 2

        const val GRID_COLUMNS_AUTO = 0
        const val MIN_GRID_COLUMNS = 2
        const val MAX_GRID_COLUMNS = 6

        const val FLOATING_SIZE_MEDIUM = 0
        const val FLOATING_SIZE_LARGE = 1
        const val FLOATING_SIZE_XLARGE = 2

        const val DEFAULT_SCHEDULE_START_MINUTES = 12 * 60  // 12:00
        const val DEFAULT_SCHEDULE_LOCK_MINUTES = 17 * 60   // 17:00

        const val DEFAULT_BREAK_WORK_MINUTES = 55
        const val DEFAULT_BREAK_REST_MINUTES = 5
        const val MIN_BREAK_WORK_MINUTES = 1
        const val MAX_BREAK_WORK_MINUTES = 240
        const val MIN_BREAK_REST_MINUTES = 1
        const val MAX_BREAK_REST_MINUTES = 60

        const val MAX_APP_SESSION_MINUTES = 240
        const val MAX_APP_COOLDOWN_MINUTES = 180
        const val MAX_APP_DAILY_MINUTES = 720

        private const val MAX_TEST_BREAK_FUTURE_GUARD_MS = 120_000L

        const val MAX_FAILED_ATTEMPTS = 5
        const val LOCKOUT_DURATION_MS = 30_000L

        val DEFAULT_WHITELIST: Set<String> = setOf(
            "com.google.android.apps.youtube.kids",
            "com.muzrc.caturmy",
            "my.muzrc.asphaltoutlaw",
            "com.muz.banksoalan",
            "com.muzrc.unscripted",
            "com.muz.omnikit",
            "com.openai.chatgpt"
        )

        private fun getDeviceProtectedPrefs(context: Context): SharedPreferences? {
            return try {
                context.applicationContext
                    .createDeviceProtectedStorageContext()
                    .getSharedPreferences(DP_PREFS_NAME, Context.MODE_PRIVATE)
            } catch (_: Exception) {
                null
            }
        }

        fun isStatusBarLockedDirectBoot(context: Context): Boolean {
            return getDeviceProtectedPrefs(context)
                ?.getBoolean(KEY_STATUS_BAR_LOCKED, false) ?: false
        }

        fun isPersistentHomeLockedDirectBoot(context: Context): Boolean {
            return getDeviceProtectedPrefs(context)
                ?.getBoolean(KEY_PERSISTENT_HOME_LOCKED, false) ?: false
        }
    }
}
