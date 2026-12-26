package com.muzrc.mtklauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Bundle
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
import com.muzrc.mtklauncher.security.DeviceOwnerManager
import com.muzrc.mtklauncher.ui.AppGridAdapter
import com.muzrc.mtklauncher.ui.PinGateDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: LauncherPrefs
    private lateinit var repository: AppRepository
    private lateinit var adapter: AppGridAdapter
    private lateinit var gridLayoutManager: GridLayoutManager

    private var clockTapCount = 0
    private var firstClockTapElapsed = 0L
    private var isPinDialogShowing = false
    private var isOpeningAdmin = false

    private val timeAndBatteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_TIME_TICK,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_DATE_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED -> updateClockAndDate()

                Intent.ACTION_BATTERY_CHANGED -> updateBatteryStatus(intent)
            }
            updateWifiStatus()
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
        repository = AppRepository(this, prefs)

        setupBackTrap()
        setupGrid()
        setupSecretAdminTrigger()
        applyOrientationLock()
        applyTheme()
        applyImmersiveMode()
        DeviceOwnerManager.syncPoliciesIfDeviceOwner(this, prefs)
        updateClockAndDate()
        updateWifiStatus()
        refreshBatteryOnce()
        loadApps()
    }

    override fun onStart() {
        super.onStart()
        registerSystemReceivers()
        updateClockAndDate()
        updateWifiStatus()
        refreshBatteryOnce()
    }

    override fun onStop() {
        super.onStop()
        unregisterSystemReceivers()
    }

    override fun onResume() {
        super.onResume()
        isOpeningAdmin = false
        applyOrientationLock()
        applyTheme()
        applyImmersiveMode()
        DeviceOwnerManager.syncPoliciesIfDeviceOwner(this, prefs)
        loadApps()
        ensureAdminPinSetup()
        syncLockTaskIfNeeded()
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
        gridLayoutManager.spanCount = calculateSpanCount(newConfig)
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
            val ok = repository.launchApp(app.packageName)
            if (!ok) {
                Toast.makeText(this, getString(R.string.err_open_app), Toast.LENGTH_SHORT).show()
            }
        }
        gridLayoutManager = GridLayoutManager(this, calculateSpanCount(resources.configuration))
        binding.rvApps.layoutManager = gridLayoutManager
        binding.rvApps.adapter = adapter
        binding.rvApps.setHasFixedSize(true)
        binding.rvApps.itemAnimator = null
    }

    private fun calculateSpanCount(config: Configuration): Int {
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
            binding.rootContainer.setBackgroundColor(bg)
            window.statusBarColor = bg
            window.navigationBarColor = bg
            windowController.isAppearanceLightStatusBars = false
            windowController.isAppearanceLightNavigationBars = false

            binding.tvClock.setTextColor(ContextCompat.getColor(this, R.color.dark_text_primary))
            binding.tvDate.setTextColor(ContextCompat.getColor(this, R.color.dark_text_secondary))
            binding.tvEmptyState.setTextColor(ContextCompat.getColor(this, R.color.dark_text_secondary))

            binding.pillWifi.setBackgroundResource(R.drawable.bg_status_pill_dark)
            binding.pillBattery.setBackgroundResource(R.drawable.bg_status_pill_dark)
            binding.tvWifiStatus.setTextColor(ContextCompat.getColor(this, R.color.dark_text_primary))
        } else {
            val bg = ContextCompat.getColor(this, R.color.light_bg)
            binding.rootContainer.setBackgroundColor(bg)
            window.statusBarColor = bg
            window.navigationBarColor = bg
            windowController.isAppearanceLightStatusBars = true
            windowController.isAppearanceLightNavigationBars = true

            binding.tvClock.setTextColor(ContextCompat.getColor(this, R.color.light_text_primary))
            binding.tvDate.setTextColor(ContextCompat.getColor(this, R.color.light_text_secondary))
            binding.tvEmptyState.setTextColor(ContextCompat.getColor(this, R.color.light_text_secondary))

            binding.pillWifi.setBackgroundResource(R.drawable.bg_status_pill_light)
            binding.pillBattery.setBackgroundResource(R.drawable.bg_status_pill_light)
            binding.tvWifiStatus.setTextColor(ContextCompat.getColor(this, R.color.light_text_primary))
        }

        adapter.updateTheme(isDark)
    }

    private fun loadApps() {
        val apps = repository.loadAllowedApps()
        adapter.submitList(apps, prefs.isDarkTheme)
        if (apps.isEmpty()) {
            binding.tvEmptyState.visibility = View.VISIBLE
            binding.rvApps.visibility = View.GONE
        } else {
            binding.tvEmptyState.visibility = View.GONE
            binding.rvApps.visibility = View.VISIBLE
        }
    }

    private fun updateClockAndDate() {
        val now = Date()
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val dateFmt = SimpleDateFormat("EEEE, d MMM yyyy", Locale("ms", "MY"))
        binding.tvClock.text = timeFmt.format(now)
        binding.tvDate.text = dateFmt.format(now)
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
            binding.tvWifiStatus.text = getString(R.string.wifi_connected)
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

    private fun refreshBatteryOnce() {
        val sticky = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (sticky != null) {
            updateBatteryStatus(sticky)
        }
    }

    private fun updateBatteryStatus(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 0

        val statusColor = when {
            pct > 50 -> ContextCompat.getColor(this, R.color.battery_high)
            pct >= 20 -> ContextCompat.getColor(this, R.color.battery_mid)
            else -> ContextCompat.getColor(this, R.color.battery_low)
        }

        binding.ivBattery.setColorFilter(statusColor)
        binding.tvBatteryPct.setTextColor(statusColor)
        binding.tvBatteryPct.text = getString(R.string.battery_percent_format, pct)
    }

    private fun registerSystemReceivers() {
        val sysFilter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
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

    companion object {
        private const val ADMIN_TAP_REQUIRED = 5
        private const val ADMIN_TAP_WINDOW_MS = 3000L
    }
}
