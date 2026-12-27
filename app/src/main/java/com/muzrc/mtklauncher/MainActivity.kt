package com.muzrc.mtklauncher

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.GridLayoutManager
import com.muzrc.mtklauncher.data.AppRepository
import com.muzrc.mtklauncher.data.LauncherPrefs
import com.muzrc.mtklauncher.databinding.ActivityMainBinding
import com.muzrc.mtklauncher.model.AppBlockReason
import com.muzrc.mtklauncher.model.AppItem
import com.muzrc.mtklauncher.model.AppLimitStatus
import com.muzrc.mtklauncher.security.AppLimitManager
import com.muzrc.mtklauncher.security.BreakSoundPlayer
import com.muzrc.mtklauncher.security.DeviceOwnerManager
import com.muzrc.mtklauncher.security.ScheduleMode
import com.muzrc.mtklauncher.security.UsageScheduleManager
import com.muzrc.mtklauncher.ui.AppGridAdapter
import com.muzrc.mtklauncher.ui.FloatingHomeOverlay
import com.muzrc.mtklauncher.ui.PinGateDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: LauncherPrefs
    private lateinit var repository: AppRepository
    private lateinit var adapter: AppGridAdapter
    private lateinit var gridLayoutManager: GridLayoutManager

    private val clockHandler = Handler(Looper.getMainLooper())
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val dateFormat = SimpleDateFormat("EEEE, d MMM yyyy", Locale("ms", "MY"))

    private var clockTapCount = 0
    private var firstClockTapElapsed = 0L
    private var isPinDialogShowing = false
    private var isOpeningAdmin = false
    private var isActivityResumed = false
    private var isClockTickerRunning = false
    private var isBatteryCharging = false
    private var isPowerSaveModeActive = false
    private var hasObservedPowerSaveState = false
    private var isChargingPulseRunning = false
    private var chargingPulseStep = 0
    private var isPowerSaveEntryAnimRunning = false
    private var powerSaveEntryAnimStep = 0
    private var isNetworkCallbackRegistered = false
    private var isScreenLimitReceiverRegistered = false
    private var currentScheduleMode: ScheduleMode? = null
    private var currentIsTestBreak = false
    private var hasLoadedApps = false
    private var hasAnyLimitedApps = false
    private var hasActiveCooldownApps = false
    private var appLimitTickCounter = 0
    private var lastBlockedPackages: Set<String> = emptySet()
    private var pendingClearRamRunnable: Runnable? = null

    private val chargingPulseRunnable = object : Runnable {
        override fun run() {
            if (!isChargingPulseRunning || !isActivityResumed || isFinishing || isDestroyed) {
                stopBatteryChargingAnimation()
                return
            }
            val phase = (chargingPulseStep % CHARGING_PULSE_STEPS).toDouble() / CHARGING_PULSE_STEPS
            val wave = (1.0 - cos(phase * 2.0 * PI)) * 0.5
            binding.ivBattery.alpha = (1.0f - (wave * 0.65)).toFloat()
            chargingPulseStep = (chargingPulseStep + 1) % CHARGING_PULSE_STEPS
            clockHandler.postDelayed(this, CHARGING_PULSE_FRAME_MS)
        }
    }

    private val powerSaveEntryAnimRunnable = object : Runnable {
        override fun run() {
            if (!isPowerSaveEntryAnimRunning || !isActivityResumed || isFinishing || isDestroyed) {
                stopPowerSaveEntryAnimation()
                return
            }
            if (powerSaveEntryAnimStep >= POWER_SAVE_ENTRY_TOTAL_STEPS) {
                stopPowerSaveEntryAnimation()
                return
            }
            val progress = powerSaveEntryAnimStep.toDouble() / POWER_SAVE_ENTRY_TOTAL_STEPS
            // 3 denyutan sorotan lembut (kebal animator_duration_scale = 0 semasa Power Save Mode)
            val pulseWave = abs(sin(progress * POWER_SAVE_ENTRY_PULSES * PI))
            val scale = (1.0 + pulseWave * 0.07).toFloat()
            val alpha = (1.0 - pulseWave * 0.30).toFloat()
            binding.pillBattery.scaleX = scale
            binding.pillBattery.scaleY = scale
            binding.pillBattery.alpha = alpha
            powerSaveEntryAnimStep++
            clockHandler.postDelayed(this, POWER_SAVE_ENTRY_FRAME_MS)
        }
    }

    private val clockTickRunnable = object : Runnable {
        override fun run() {
            if (!isClockTickerRunning) return
            updateClockAndDate()
            refreshRestModeState(force = false, allowLiveTransitionSound = true)
            if (currentScheduleMode == ScheduleMode.ALLOWED) {
                if (hasActiveCooldownApps) {
                    appLimitTickCounter = 0
                    refreshAppLimitStatuses(forceSyncDeviceOwner = false)
                } else if (hasAnyLimitedApps) {
                    appLimitTickCounter++
                    if (appLimitTickCounter >= 30) {
                        appLimitTickCounter = 0
                        refreshAppLimitStatuses(forceSyncDeviceOwner = false)
                    }
                }
            }
            val delayMs = 1000L - (System.currentTimeMillis() % 1000L)
            clockHandler.postDelayed(this, if (delayMs < 50L) 1000L else delayMs)
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            runOnUiThread {
                if (!isDestroyed) updateWifiStatus()
            }
        }

        override fun onLost(network: Network) {
            runOnUiThread {
                if (!isDestroyed) updateWifiStatus()
            }
        }

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities
        ) {
            runOnUiThread {
                if (!isDestroyed) updateWifiStatus()
            }
        }
    }

    // Didaftar dari onCreate hingga onDestroy supaya jeda skrin padam tetap tepat semasa app budak dibuka
    private val screenAndLimitReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    AppLimitManager.onScreenOff(this@MainActivity, prefs)
                }

                Intent.ACTION_SCREEN_ON -> {
                    val blocked = AppLimitManager.onScreenOn(
                        this@MainActivity,
                        prefs,
                        isLauncherInForeground = isActivityResumed
                    )
                    if (isActivityResumed) {
                        refreshAppLimitStatuses(forceSyncDeviceOwner = false)
                    } else if (blocked != null && blocked.isBlocked && !AdminActivity.isAdminVisible) {
                        FloatingHomeOverlay.hide(this@MainActivity)
                        val homeIntent = Intent(this@MainActivity, MainActivity::class.java).apply {
                            addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                            )
                            putExtra(AppLimitManager.EXTRA_PACKAGE_NAME, blocked.packageName)
                            putExtra(AppLimitManager.EXTRA_BLOCK_REASON, blocked.blockReason.name)
                        }
                        try {
                            startActivity(homeIntent)
                        } catch (_: Exception) {
                        }
                    }
                }

                AppLimitManager.ACTION_APP_LIMIT_STATE_CHANGED -> {
                    if (isActivityResumed) {
                        refreshAppLimitStatuses(forceSyncDeviceOwner = false)
                    }
                }
            }
        }
    }

    private val timeAndBatteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_TIMEZONE_CHANGED -> {
                    val tz = TimeZone.getDefault()
                    timeFormat.timeZone = tz
                    dateFormat.timeZone = tz
                    updateClockAndDate()
                    UsageScheduleManager.scheduleNextAlarms(this@MainActivity, prefs)
                    AppLimitManager.onDeviceBootOrTimeChanged(this@MainActivity, prefs)
                    refreshRestModeState(force = true, allowLiveTransitionSound = false)
                    refreshAppLimitStatuses(forceSyncDeviceOwner = false)
                }

                Intent.ACTION_TIME_CHANGED -> {
                    updateClockAndDate()
                    UsageScheduleManager.scheduleNextAlarms(this@MainActivity, prefs)
                    AppLimitManager.onDeviceBootOrTimeChanged(this@MainActivity, prefs)
                    refreshRestModeState(force = true, allowLiveTransitionSound = false)
                    refreshAppLimitStatuses(forceSyncDeviceOwner = false)
                }

                Intent.ACTION_TIME_TICK,
                Intent.ACTION_DATE_CHANGED,
                UsageScheduleManager.ACTION_SCHEDULE_STATE_CHANGED -> {
                    updateClockAndDate()
                    refreshRestModeState(force = true, allowLiveTransitionSound = true)
                    refreshAppLimitStatuses(forceSyncDeviceOwner = intent.action == Intent.ACTION_DATE_CHANGED)
                }

                Intent.ACTION_BATTERY_CHANGED -> updateBatteryStatus(intent)

                Intent.ACTION_POWER_CONNECTED,
                Intent.ACTION_POWER_DISCONNECTED,
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> refreshBatteryOnce()

                WifiManager.NETWORK_STATE_CHANGED_ACTION -> updateWifiStatus()
            }
            if (intent?.action != WifiManager.NETWORK_STATE_CHANGED_ACTION) {
                updateWifiStatus()
            }
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            loadApps()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = LauncherPrefs(this)
        prefs.syncDirectBootMirror()
        repository = AppRepository(this, prefs)

        setupBackTrap()
        setupGrid()
        setupSecretAdminTrigger()
        setupTestBreakSkipButton()
        registerScreenAndLimitReceiver()
        applyOrientationLock()
        applyTheme()
        applyImmersiveMode()
        DeviceOwnerManager.syncPoliciesIfDeviceOwner(this, prefs)
        UsageScheduleManager.scheduleNextAlarms(this, prefs)
        AppLimitManager.onReturnedToLauncher(this, prefs)
        updateClockAndDate()
        updateWifiStatus()
        refreshBatteryOnce()
        loadApps()
        refreshRestModeState(force = true, allowLiveTransitionSound = false)
        handleScheduleIntent(intent)
        handleAppLimitIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        AppLimitManager.onReturnedToLauncher(this, prefs)
        refreshRestModeState(force = true, allowLiveTransitionSound = false)
        refreshAppLimitStatuses(forceSyncDeviceOwner = false)
        handleScheduleIntent(intent)
        handleAppLimitIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        registerSystemReceivers()
        registerNetworkCallback()
        updateClockAndDate()
        updateWifiStatus()
        refreshBatteryOnce()
    }

    override fun onStop() {
        super.onStop()
        stopClockTicker()
        stopBatteryChargingAnimation()
        stopPowerSaveEntryAnimation()
        unregisterNetworkCallback()
        unregisterSystemReceivers()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        isOpeningAdmin = false
        FloatingHomeOverlay.hide(this)
        AppLimitManager.onReturnedToLauncher(this, prefs)
        scheduleClearLastAppRamIfNeeded()
        applyOrientationLock()
        applyGridColumnCount(resources.configuration)
        applyTheme()
        applyImmersiveMode()
        DeviceOwnerManager.syncPoliciesIfDeviceOwner(this, prefs)
        UsageScheduleManager.scheduleNextAlarms(this, prefs)
        updateWifiStatus()
        refreshBatteryOnce()
        loadApps()
        refreshRestModeState(force = true, allowLiveTransitionSound = false)
        ensureAdminPinSetup()
        syncLockTaskIfNeeded()
        startClockTicker()
        if (isBatteryCharging) {
            startBatteryChargingAnimation()
        }
        handleScheduleIntent(intent)
        handleAppLimitIntent(intent)
    }

    override fun onPause() {
        isActivityResumed = false
        cancelPendingRamClear()
        stopClockTicker()
        stopBatteryChargingAnimation()
        stopPowerSaveEntryAnimation()
        super.onPause()
    }

    override fun onDestroy() {
        cancelPendingRamClear()
        stopClockTicker()
        stopBatteryChargingAnimation()
        stopPowerSaveEntryAnimation()
        unregisterScreenAndLimitReceiver()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveMode()
            syncLockTaskIfNeeded()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyGridColumnCount(newConfig)
    }

    private fun setupTestBreakSkipButton() {
        binding.btnSkipTestBreak.setOnClickListener {
            UsageScheduleManager.stopTestEyeBreak(this, prefs)
            Toast.makeText(
                this,
                getString(R.string.eye_break_test_stopped_toast),
                Toast.LENGTH_SHORT
            ).show()
            refreshRestModeState(force = true, allowLiveTransitionSound = false)
        }
    }

    private fun handleAppLimitIntent(sourceIntent: Intent?) {
        if (sourceIntent == null) return
        val pkg = sourceIntent.getStringExtra(AppLimitManager.EXTRA_PACKAGE_NAME) ?: return
        val reasonName = sourceIntent.getStringExtra(AppLimitManager.EXTRA_BLOCK_REASON).orEmpty()
        val shouldPlaySound = sourceIntent.getBooleanExtra(AppLimitManager.EXTRA_PLAY_LIMIT_SOUND, false)

        sourceIntent.removeExtra(AppLimitManager.EXTRA_PACKAGE_NAME)
        sourceIntent.removeExtra(AppLimitManager.EXTRA_BLOCK_REASON)
        sourceIntent.removeExtra(AppLimitManager.EXTRA_PLAY_LIMIT_SOUND)

        if (shouldPlaySound && prefs.isEyeBreakSoundEnabled) {
            BreakSoundPlayer.playOnceForBreak(this, System.currentTimeMillis())
        }

        val appLabel = resolveAppLabel(pkg)
        val status = AppLimitManager.evaluateAppStatus(prefs, pkg)
        val reason = try {
            AppBlockReason.valueOf(reasonName)
        } catch (_: Exception) {
            status?.blockReason ?: AppBlockReason.NONE
        }

        val toastMsg = when (reason) {
            AppBlockReason.DAILY_LIMIT -> getString(R.string.app_limit_reached_daily_toast, appLabel)
            AppBlockReason.COOLDOWN -> {
                val cdText = if (status != null && status.cooldownRemainingMs > 0L) {
                    UsageScheduleManager.formatCountdown(status.cooldownRemainingMs)
                } else {
                    val mins = prefs.getAppLimitConfig(pkg)?.cooldownMinutes ?: 0
                    UsageScheduleManager.formatCountdown(mins * 60_000L)
                }
                getString(R.string.app_limit_reached_session_toast, appLabel, cdText)
            }
            AppBlockReason.NONE -> null
        }

        if (!toastMsg.isNullOrBlank()) {
            Toast.makeText(this, toastMsg, Toast.LENGTH_LONG).show()
        }
        refreshAppLimitStatuses(forceSyncDeviceOwner = false)
    }

    private fun resolveAppLabel(packageName: String): String {
        return try {
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info)?.toString()?.trim().orEmpty().ifEmpty { packageName }
        } catch (_: Exception) {
            packageName
        }
    }

    private fun showBlockedAppToast(app: AppItem, status: AppLimitStatus) {
        val msg = when (status.blockReason) {
            AppBlockReason.DAILY_LIMIT ->
                getString(R.string.app_limit_blocked_daily_toast, app.label)
            AppBlockReason.COOLDOWN ->
                getString(
                    R.string.app_limit_blocked_cooldown_toast,
                    app.label,
                    UsageScheduleManager.formatCountdown(status.cooldownRemainingMs)
                )
            AppBlockReason.NONE -> null
        }
        if (!msg.isNullOrBlank()) {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleScheduleIntent(sourceIntent: Intent?) {
        if (sourceIntent == null) return

        val shouldPlayBreakSound =
            sourceIntent.getBooleanExtra(UsageScheduleManager.EXTRA_PLAY_BREAK_SOUND, false)
        val breakEndMillis =
            sourceIntent.getLongExtra(UsageScheduleManager.EXTRA_BREAK_END_MILLIS, 0L)
        if (shouldPlayBreakSound) {
            sourceIntent.removeExtra(UsageScheduleManager.EXTRA_PLAY_BREAK_SOUND)
            sourceIntent.removeExtra(UsageScheduleManager.EXTRA_BREAK_END_MILLIS)
            if (prefs.isEyeBreakSoundEnabled) {
                BreakSoundPlayer.playOnceForBreak(this, breakEndMillis)
            }
            refreshRestModeState(force = true, allowLiveTransitionSound = false)
        }

        val shouldLockScreen =
            sourceIntent.getBooleanExtra(UsageScheduleManager.EXTRA_LOCK_SCREEN_NOW, false)
        if (!shouldLockScreen) return

        sourceIntent.removeExtra(UsageScheduleManager.EXTRA_LOCK_SCREEN_NOW)
        refreshRestModeState(force = true, allowLiveTransitionSound = false)

        val state = UsageScheduleManager.evaluateState(prefs)
        if (state.mode == ScheduleMode.MAIN_LOCK &&
            prefs.isScheduleLockScreenNow &&
            DeviceOwnerManager.isDeviceOwner(this)
        ) {
            // Tunggu sekejap supaya Skrin Waktu Rehat sudah berada di hadapan sebelum padamkan skrin
            clockHandler.postDelayed({
                if (isFinishing || isDestroyed) return@postDelayed
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                val screenOn = pm?.isInteractive ?: true
                val latestState = UsageScheduleManager.evaluateState(prefs)
                if (screenOn &&
                    latestState.mode == ScheduleMode.MAIN_LOCK &&
                    !AdminActivity.isAdminVisible
                ) {
                    DeviceOwnerManager.lockScreenNow(this)
                }
            }, 300L)
        }
    }

    private fun refreshRestModeState(force: Boolean, allowLiveTransitionSound: Boolean) {
        val now = System.currentTimeMillis()
        val savedTestEnd = prefs.testBreakEndMillis
        if (savedTestEnd > 0L && now >= savedTestEnd) {
            prefs.clearTestBreak()
            UsageScheduleManager.cancelTestBreakAlarms(this)
        }

        val state = UsageScheduleManager.evaluateState(prefs, now)
        val previousMode = currentScheduleMode
        val stateChanged = previousMode != state.mode || currentIsTestBreak != state.isTestBreak

        if (state.mode == ScheduleMode.EYE_BREAK) {
            // Kemas kini kiraan undur setiap saat ketika dalam Rehat Mata Berkala / Mod Ujian
            binding.tvRestModeCountdown.text = UsageScheduleManager.formatCountdown(state.remainingMillis)
        }

        if (!force && !stateChanged) return
        currentScheduleMode = state.mode
        currentIsTestBreak = state.isTestBreak

        when (state.mode) {
            ScheduleMode.MAIN_LOCK -> {
                FloatingHomeOverlay.hide(this)
                val startFormatted = UsageScheduleManager.formatMinutes(prefs.scheduleStartMinutes)
                binding.ivRestModeIcon.setImageResource(R.drawable.ic_bedtime)
                binding.tvRestModeTitle.text = getString(R.string.rest_mode_title)
                binding.tvRestModeCountdown.visibility = View.GONE
                binding.tvRestModeMessage.text = getString(R.string.rest_mode_message_fmt, startFormatted)
                binding.btnSkipTestBreak.visibility = View.GONE
                binding.layoutRestMode.visibility = View.VISIBLE
                binding.rvApps.visibility = View.GONE
                binding.tvEmptyState.visibility = View.GONE
            }

            ScheduleMode.EYE_BREAK -> {
                FloatingHomeOverlay.hide(this)
                val customMsg = prefs.eyeBreakMessage.ifBlank {
                    getString(R.string.eye_break_default_message)
                }
                val resumeClock = UsageScheduleManager.formatMillisAsClock(state.endMillis)
                binding.ivRestModeIcon.setImageResource(R.drawable.ic_water_break)
                binding.tvRestModeTitle.text = getString(R.string.eye_break_screen_title)
                binding.tvRestModeCountdown.text = UsageScheduleManager.formatCountdown(state.remainingMillis)
                binding.tvRestModeCountdown.visibility = View.VISIBLE
                binding.tvRestModeMessage.text = getString(
                    R.string.eye_break_message_with_resume_fmt,
                    customMsg,
                    resumeClock
                )
                binding.btnSkipTestBreak.visibility = if (state.isTestBreak) View.VISIBLE else View.GONE
                binding.layoutRestMode.visibility = View.VISIBLE
                binding.rvApps.visibility = View.GONE
                binding.tvEmptyState.visibility = View.GONE

                if (allowLiveTransitionSound &&
                    previousMode == ScheduleMode.ALLOWED &&
                    prefs.isEyeBreakSoundEnabled &&
                    isActivityResumed
                ) {
                    BreakSoundPlayer.playOnceForBreak(this, state.endMillis)
                }
            }

            ScheduleMode.ALLOWED -> {
                binding.layoutRestMode.visibility = View.GONE
                binding.tvRestModeCountdown.visibility = View.GONE
                binding.btnSkipTestBreak.visibility = View.GONE
                if (hasLoadedApps) {
                    updateAppListVisibility(adapter.itemCount > 0)
                }
            }
        }
    }

    private fun refreshAppLimitStatuses(forceSyncDeviceOwner: Boolean) {
        if (forceSyncDeviceOwner) {
            AppLimitManager.syncAllLimitsAndAlarms(this, prefs)
        }
        val statuses = AppLimitManager.evaluateAllStatuses(prefs)
        val nowBlockedPackages = statuses.values
            .filter { it.isBlocked }
            .map { it.packageName }
            .toSet()

        // Jika ada aplikasi yang baru tamat tempoh rehat / masuk hari baharu, nyahgantung serta-merta
        if (!forceSyncDeviceOwner && (lastBlockedPackages - nowBlockedPackages).isNotEmpty()) {
            AppLimitManager.syncAllLimitsAndAlarms(this, prefs)
        }

        lastBlockedPackages = nowBlockedPackages
        hasAnyLimitedApps = statuses.isNotEmpty()
        hasActiveCooldownApps = statuses.values.any { it.blockReason == AppBlockReason.COOLDOWN }
        adapter.updateLimitStatuses(statuses)
    }

    private fun updateAppListVisibility(hasApps: Boolean) {
        if (currentScheduleMode != null && currentScheduleMode != ScheduleMode.ALLOWED) {
            binding.rvApps.visibility = View.GONE
            binding.tvEmptyState.visibility = View.GONE
            return
        }
        if (hasApps) {
            binding.tvEmptyState.visibility = View.GONE
            binding.rvApps.visibility = View.VISIBLE
        } else {
            binding.tvEmptyState.visibility = View.VISIBLE
            binding.rvApps.visibility = View.GONE
        }
    }

    private fun startClockTicker() {
        if (isClockTickerRunning) return
        isClockTickerRunning = true
        clockHandler.removeCallbacks(clockTickRunnable)
        clockTickRunnable.run()
    }

    private fun stopClockTicker() {
        isClockTickerRunning = false
        clockHandler.removeCallbacks(clockTickRunnable)
    }

    private fun syncLockTaskIfNeeded() {
        if (!isOpeningAdmin && !isPinDialogShowing && prefs.hasPin()) {
            DeviceOwnerManager.startLockTaskIfEnabled(this, prefs)
        }
    }

    private fun ensureAdminPinSetup() {
        if (!prefs.hasPin() && !isPinDialogShowing) {
            isPinDialogShowing = true
            PinGateDialog(
                context = this,
                prefs = prefs,
                mode = PinGateDialog.Mode.SETUP,
                onSuccess = {
                    isPinDialogShowing = false
                    Toast.makeText(
                        this,
                        getString(R.string.pin_setup_success),
                        Toast.LENGTH_SHORT
                    ).show()
                    syncLockTaskIfNeeded()
                }
            ).show()
        }
    }

    private fun setupBackTrap() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Perangkap butang Back supaya budak kekal di skrin pelancar
            }
        })
    }

    private fun setupGrid() {
        adapter = AppGridAdapter { app ->
            if (UsageScheduleManager.isCurrentlyLocked(prefs)) {
                refreshRestModeState(force = true, allowLiveTransitionSound = false)
                return@AppGridAdapter
            }

            val limitStatus = AppLimitManager.evaluateAppStatus(prefs, app.packageName)
            if (limitStatus != null && limitStatus.isBlocked) {
                showBlockedAppToast(app, limitStatus)
                refreshAppLimitStatuses(forceSyncDeviceOwner = true)
                return@AppGridAdapter
            }

            // Pastikan pakej dinyahgantung dahulu jika baru sahaja lepas tempoh rehat
            if (app.packageName in prefs.getSuspendedLimitPackages()) {
                AppLimitManager.syncAllLimitsAndAlarms(this, prefs)
            }

            cancelPendingRamClear()
            val prevLaunchedPkg = prefs.lastLaunchedAppPackage
            if (prefs.isAutoClearRamEnabled &&
                !prevLaunchedPkg.isNullOrBlank() &&
                prevLaunchedPkg != app.packageName
            ) {
                killBackgroundProcessSafe(prevLaunchedPkg)
                prefs.lastLaunchedAppPackage = null
            }

            val ok = repository.launchApp(app.packageName)
            if (ok) {
                if (prefs.isAutoClearRamEnabled) {
                    prefs.lastLaunchedAppPackage = app.packageName
                } else {
                    prefs.lastLaunchedAppPackage = null
                }
                AppLimitManager.onAppLaunched(this, prefs, app.packageName)
                if (prefs.isFloatingHomeEnabled && FloatingHomeOverlay.canDrawOverlays(this)) {
                    FloatingHomeOverlay.show(this, prefs.isDarkTheme)
                }
            } else {
                Toast.makeText(this, getString(R.string.err_open_app), Toast.LENGTH_SHORT).show()
            }
        }
        val spanCount = calculateSpanCount(resources.configuration)
        gridLayoutManager = GridLayoutManager(this, spanCount)
        binding.rvApps.layoutManager = gridLayoutManager
        binding.rvApps.adapter = adapter
        binding.rvApps.setHasFixedSize(true)
        binding.rvApps.itemAnimator = null
        adapter.updateSpanCount(spanCount)
    }

    private fun applyGridColumnCount(config: Configuration) {
        val spanCount = calculateSpanCount(config)
        if (gridLayoutManager.spanCount != spanCount) {
            gridLayoutManager.spanCount = spanCount
        }
        adapter.updateSpanCount(spanCount)
    }

    private fun calculateSpanCount(config: Configuration): Int {
        val configured = prefs.gridColumnMode
        if (configured in LauncherPrefs.MIN_GRID_COLUMNS..LauncherPrefs.MAX_GRID_COLUMNS) {
            return configured
        }
        return if (config.orientation == Configuration.ORIENTATION_LANDSCAPE) 4 else 3
    }

    private fun setupSecretAdminTrigger() {
        binding.clockContainer.setOnClickListener {
            val now = SystemClock.elapsedRealtime()
            if (clockTapCount == 0 || now - firstClockTapElapsed > ADMIN_TAP_WINDOW_MS) {
                firstClockTapElapsed = now
                clockTapCount = 1
            } else {
                clockTapCount++
            }

            if (clockTapCount >= ADMIN_TAP_REQUIRED) {
                clockTapCount = 0
                firstClockTapElapsed = 0L
                openAdminGate()
            }
        }
    }

    private fun openAdminGate() {
        if (!prefs.hasPin()) {
            ensureAdminPinSetup()
            return
        }
        PinGateDialog(
            context = this,
            prefs = prefs,
            mode = PinGateDialog.Mode.VERIFY,
            onSuccess = {
                // Lepaskan Mod Lock Task sementara supaya Panel Admin boleh buka Settings, Wi-Fi & Pemasang APK
                isOpeningAdmin = true
                FloatingHomeOverlay.hide(this)
                DeviceOwnerManager.stopLockTaskSafe(this)
                startActivity(Intent(this, AdminActivity::class.java))
            }
        ).show()
    }

    private fun applyOrientationLock() {
        requestedOrientation = when (prefs.orientationMode) {
            LauncherPrefs.ORIENTATION_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            LauncherPrefs.ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun applyImmersiveMode() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (prefs.isImmersiveMode) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            controller.show(WindowInsetsCompat.Type.statusBars())
        }
    }

    private fun applyTheme() {
        val isDark = prefs.isDarkTheme
        val windowController = WindowInsetsControllerCompat(window, window.decorView)

        if (isDark) {
            val bg = ContextCompat.getColor(this, R.color.dark_bg)
            val primary = ContextCompat.getColor(this, R.color.dark_text_primary)
            val secondary = ContextCompat.getColor(this, R.color.dark_text_secondary)
            val accent = ContextCompat.getColor(this, R.color.dark_accent)

            binding.rootContainer.setBackgroundColor(bg)
            window.statusBarColor = bg
            window.navigationBarColor = bg
            windowController.isAppearanceLightStatusBars = false
            windowController.isAppearanceLightNavigationBars = false

            binding.tvClock.setTextColor(primary)
            binding.tvDate.setTextColor(secondary)
            binding.tvEmptyState.setTextColor(secondary)

            binding.pillWifi.setBackgroundResource(R.drawable.bg_status_pill_dark)
            binding.pillBattery.setBackgroundResource(R.drawable.bg_status_pill_dark)
            binding.tvWifiStatus.setTextColor(primary)

            binding.cardRestMode.setBackgroundResource(R.drawable.bg_card_dark)
            binding.ivRestModeIcon.setColorFilter(accent)
            binding.tvRestModeTitle.setTextColor(primary)
            binding.tvRestModeCountdown.setTextColor(accent)
            binding.tvRestModeMessage.setTextColor(secondary)
            binding.btnSkipTestBreak.setBackgroundResource(R.drawable.bg_button_secondary_dark)
            binding.btnSkipTestBreak.setTextColor(primary)
        } else {
            val bg = ContextCompat.getColor(this, R.color.light_bg)
            val primary = ContextCompat.getColor(this, R.color.light_text_primary)
            val secondary = ContextCompat.getColor(this, R.color.light_text_secondary)
            val accent = ContextCompat.getColor(this, R.color.light_accent)

            binding.rootContainer.setBackgroundColor(bg)
            window.statusBarColor = bg
            window.navigationBarColor = bg
            windowController.isAppearanceLightStatusBars = true
            windowController.isAppearanceLightNavigationBars = true

            binding.tvClock.setTextColor(primary)
            binding.tvDate.setTextColor(secondary)
            binding.tvEmptyState.setTextColor(secondary)

            binding.pillWifi.setBackgroundResource(R.drawable.bg_status_pill_light)
            binding.pillBattery.setBackgroundResource(R.drawable.bg_status_pill_light)
            binding.tvWifiStatus.setTextColor(primary)

            binding.cardRestMode.setBackgroundResource(R.drawable.bg_card_light)
            binding.ivRestModeIcon.setColorFilter(accent)
            binding.tvRestModeTitle.setTextColor(primary)
            binding.tvRestModeCountdown.setTextColor(accent)
            binding.tvRestModeMessage.setTextColor(secondary)
            binding.btnSkipTestBreak.setBackgroundResource(R.drawable.bg_button_secondary_light)
            binding.btnSkipTestBreak.setTextColor(primary)
        }

        adapter.updateTheme(isDark)
    }

    private fun loadApps() {
        val apps = repository.loadAllowedApps()
        val spanCount = calculateSpanCount(resources.configuration)
        val statuses = AppLimitManager.evaluateAllStatuses(prefs)
        lastBlockedPackages = statuses.values
            .filter { it.isBlocked }
            .map { it.packageName }
            .toSet()
        hasAnyLimitedApps = statuses.isNotEmpty()
        hasActiveCooldownApps = statuses.values.any { it.blockReason == AppBlockReason.COOLDOWN }
        adapter.submitList(apps, prefs.isDarkTheme, spanCount, statuses)
        hasLoadedApps = true
        updateAppListVisibility(apps.isNotEmpty())
    }

    private fun updateClockAndDate() {
        val now = Date()
        binding.tvClock.text = timeFormat.format(now)
        binding.tvDate.text = dateFormat.format(now)
    }

    private fun updateWifiStatus() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork
        val caps = if (network != null) cm.getNetworkCapabilities(network) else null
        val isWifiConnected = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)

        if (isWifiConnected) {
            binding.ivWifi.setImageResource(R.drawable.ic_wifi_on)
            val accent = ContextCompat.getColor(
                this,
                if (prefs.isDarkTheme) R.color.dark_accent else R.color.light_accent
            )
            binding.ivWifi.setColorFilter(accent)
            val ssid = resolveConnectedWifiSsid(caps)
            binding.tvWifiStatus.text = ssid ?: getString(R.string.wifi_connected)
        } else {
            binding.ivWifi.setImageResource(R.drawable.ic_wifi_off)
            val muted = ContextCompat.getColor(
                this,
                if (prefs.isDarkTheme) R.color.dark_text_secondary else R.color.light_text_secondary
            )
            binding.ivWifi.setColorFilter(muted)
            binding.tvWifiStatus.text = getString(R.string.wifi_disconnected)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveConnectedWifiSsid(caps: NetworkCapabilities?): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val info = caps?.transportInfo as? WifiInfo
            val fromCaps = extractCleanSsid(info?.ssid)
            if (fromCaps != null) return fromCaps
        }
        return try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            extractCleanSsid(wm?.connectionInfo?.ssid)
        } catch (_: Exception) {
            null
        }
    }

    private fun extractCleanSsid(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().removePrefix("\"").removeSuffix("\"").trim()
        if (cleaned.isEmpty()) return null
        if (cleaned.equals("<unknown ssid>", ignoreCase = true)) return null
        if (cleaned.equals("0x", ignoreCase = true)) return null
        return cleaned
    }

    private fun refreshBatteryOnce() {
        val sticky = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (sticky != null) {
            updateBatteryStatus(sticky)
        }
    }

    private fun isPowerSaveModeNow(): Boolean {
        return try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isPowerSaveMode == true
        } catch (_: Exception) {
            false
        }
    }

    private fun updateBatteryStatus(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 0
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)

        val isPlugged = plugged != 0
        val chargingNow = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            (isPlugged && pct < 100 && status != BatteryManager.BATTERY_STATUS_DISCHARGING)
        val showChargingIcon = chargingNow || (isPlugged && status == BatteryManager.BATTERY_STATUS_FULL)

        val powerSaveNow = isPowerSaveModeNow()
        val enteredPowerSave = hasObservedPowerSaveState && !isPowerSaveModeActive && powerSaveNow
        val exitedPowerSave = hasObservedPowerSaveState && isPowerSaveModeActive && !powerSaveNow
        hasObservedPowerSaveState = true
        isPowerSaveModeActive = powerSaveNow
        isBatteryCharging = chargingNow

        val statusColor = when {
            powerSaveNow && !showChargingIcon -> ContextCompat.getColor(this, R.color.battery_saver)
            pct > 50 -> ContextCompat.getColor(this, R.color.battery_high)
            pct >= 20 -> ContextCompat.getColor(this, R.color.battery_mid)
            else -> ContextCompat.getColor(this, R.color.battery_low)
        }

        val iconRes = when {
            showChargingIcon -> R.drawable.ic_battery_charging
            powerSaveNow -> R.drawable.ic_battery_saver
            else -> R.drawable.ic_battery
        }

        binding.ivBattery.setImageResource(iconRes)
        binding.ivBattery.setColorFilter(statusColor)
        binding.tvBatteryPct.setTextColor(statusColor)
        binding.tvBatteryPct.text = if (powerSaveNow) {
            getString(R.string.battery_power_save_format, pct)
        } else {
            getString(R.string.battery_percent_format, pct)
        }

        if (exitedPowerSave) {
            stopPowerSaveEntryAnimation()
        } else if (enteredPowerSave && isActivityResumed) {
            startPowerSaveEntryAnimation()
        }

        if (chargingNow && isActivityResumed) {
            startBatteryChargingAnimation()
        } else {
            stopBatteryChargingAnimation()
        }
    }

    private fun startBatteryChargingAnimation() {
        if (isChargingPulseRunning) return
        isChargingPulseRunning = true
        chargingPulseStep = 0
        clockHandler.removeCallbacks(chargingPulseRunnable)
        chargingPulseRunnable.run()
    }

    private fun stopBatteryChargingAnimation() {
        isChargingPulseRunning = false
        clockHandler.removeCallbacks(chargingPulseRunnable)
        binding.ivBattery.alpha = 1.0f
    }

    private fun startPowerSaveEntryAnimation() {
        stopPowerSaveEntryAnimation()
        isPowerSaveEntryAnimRunning = true
        powerSaveEntryAnimStep = 0
        powerSaveEntryAnimRunnable.run()
    }

    private fun stopPowerSaveEntryAnimation() {
        isPowerSaveEntryAnimRunning = false
        clockHandler.removeCallbacks(powerSaveEntryAnimRunnable)
        binding.pillBattery.scaleX = 1.0f
        binding.pillBattery.scaleY = 1.0f
        binding.pillBattery.alpha = 1.0f
    }

    private fun registerNetworkCallback() {
        if (isNetworkCallbackRegistered) return
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.registerDefaultNetworkCallback(networkCallback)
            isNetworkCallbackRegistered = true
        } catch (_: Exception) {
            isNetworkCallbackRegistered = false
        }
    }

    private fun unregisterNetworkCallback() {
        if (!isNetworkCallbackRegistered) return
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        } finally {
            isNetworkCallbackRegistered = false
        }
    }

    private fun registerScreenAndLimitReceiver() {
        if (isScreenLimitReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(AppLimitManager.ACTION_APP_LIMIT_STATE_CHANGED)
        }
        try {
            ContextCompat.registerReceiver(
                this,
                screenAndLimitReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isScreenLimitReceiverRegistered = true
        } catch (_: Exception) {
            isScreenLimitReceiverRegistered = false
        }
    }

    private fun unregisterScreenAndLimitReceiver() {
        if (!isScreenLimitReceiverRegistered) return
        try {
            unregisterReceiver(screenAndLimitReceiver)
        } catch (_: Exception) {
        } finally {
            isScreenLimitReceiverRegistered = false
        }
    }

    private fun registerSystemReceivers() {
        val sysFilter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
            addAction(UsageScheduleManager.ACTION_SCHEDULE_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            this,
            timeAndBatteryReceiver,
            sysFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        val pkgFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            this,
            packageReceiver,
            pkgFilter,
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    private fun unregisterSystemReceivers() {
        try {
            unregisterReceiver(timeAndBatteryReceiver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(packageReceiver)
        } catch (_: Exception) {
        }
    }

    private fun scheduleClearLastAppRamIfNeeded() {
        cancelPendingRamClear()
        val pkg = prefs.lastLaunchedAppPackage ?: return
        if (!prefs.isAutoClearRamEnabled) {
            prefs.lastLaunchedAppPackage = null
            return
        }
        val task = Runnable {
            pendingClearRamRunnable = null
            if (!isActivityResumed || isOpeningAdmin || isFinishing || isDestroyed) return@Runnable
            if (!prefs.isAutoClearRamEnabled) {
                prefs.lastLaunchedAppPackage = null
                return@Runnable
            }
            if (prefs.lastLaunchedAppPackage == pkg) {
                prefs.lastLaunchedAppPackage = null
                killBackgroundProcessSafe(pkg)
            }
        }
        pendingClearRamRunnable = task
        clockHandler.postDelayed(task, AUTO_CLEAR_RAM_DELAY_MS)
    }

    private fun cancelPendingRamClear() {
        pendingClearRamRunnable?.let { clockHandler.removeCallbacks(it) }
        pendingClearRamRunnable = null
    }

    private fun killBackgroundProcessSafe(targetPackage: String) {
        val pkg = targetPackage.trim()
        if (pkg.isEmpty() || pkg == packageName || pkg in PROTECTED_SYSTEM_PACKAGES) return
        try {
            val am = applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return
            am.killBackgroundProcesses(pkg)
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val ADMIN_TAP_REQUIRED = 5
        private const val ADMIN_TAP_WINDOW_MS = 3000L
        private const val AUTO_CLEAR_RAM_DELAY_MS = 1200L
        private const val CHARGING_PULSE_FRAME_MS = 70L
        private const val CHARGING_PULSE_STEPS = 24
        private const val POWER_SAVE_ENTRY_FRAME_MS = 45L
        private const val POWER_SAVE_ENTRY_TOTAL_STEPS = 32
        private const val POWER_SAVE_ENTRY_PULSES = 3

        private val PROTECTED_SYSTEM_PACKAGES = setOf(
            "android",
            "com.android.systemui",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.google.android.gsf.login",
            "com.android.vending",
            "com.android.chrome",
            "com.android.webview",
            "com.google.android.webview"
        )
    }
}
