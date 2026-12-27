package com.muzrc.mtklauncher

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.muzrc.mtklauncher.data.AppRepository
import com.muzrc.mtklauncher.data.LauncherPrefs
import com.muzrc.mtklauncher.databinding.ActivityAdminBinding
import com.muzrc.mtklauncher.model.AppBlockReason
import com.muzrc.mtklauncher.model.AppItem
import com.muzrc.mtklauncher.model.AppLimitConfig
import com.muzrc.mtklauncher.security.AppLimitManager
import com.muzrc.mtklauncher.security.BreakSoundPlayer
import com.muzrc.mtklauncher.security.DeviceOwnerManager
import com.muzrc.mtklauncher.security.UsageScheduleManager
import com.muzrc.mtklauncher.ui.AdminAppListAdapter
import com.muzrc.mtklauncher.ui.FloatingHomeOverlay
import com.muzrc.mtklauncher.ui.PinGateDialog
import com.muzrc.mtklauncher.updater.ApkDownloadService
import com.muzrc.mtklauncher.updater.ApkInstaller
import com.muzrc.mtklauncher.updater.DownloadState
import com.muzrc.mtklauncher.updater.DownloadStatus
import com.muzrc.mtklauncher.updater.SavedApkInfo
import com.muzrc.mtklauncher.updater.UpdateCheckResult
import com.muzrc.mtklauncher.updater.UpdateInfo
import com.muzrc.mtklauncher.updater.UpdateManager
import java.io.File
import java.util.Locale

class AdminActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminBinding
    private lateinit var prefs: LauncherPrefs
    private lateinit var repository: AppRepository
    private lateinit var updateManager: UpdateManager
    private lateinit var appListAdapter: AdminAppListAdapter

    private val currentWhitelist = HashSet<String>()
    private var availableUpdate: UpdateInfo? = null
    private var pendingDownloadAfterNotifPerm: UpdateInfo? = null
    private var waitingInstallPermissionApk: SavedApkInfo? = null
    private var waitingOverlayPermission = false
    private var isUpdatingDeviceOwnerSwitches = false
    private var isUpdatingControlSwitches = false

    private val downloadStateListener: (DownloadState) -> Unit = { state ->
        renderDownloadState(state)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAdminBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = LauncherPrefs(this)
        prefs.syncDirectBootMirror()
        repository = AppRepository(this, prefs)
        updateManager = UpdateManager(this, prefs)

        // Pastikan Mod Lock Task & butang terapung dilepaskan semasa berada dalam Panel Admin
        FloatingHomeOverlay.hide(this)
        DeviceOwnerManager.stopLockTaskSafe(this)
        AppLimitManager.onReturnedToLauncher(this, prefs)

        applyOrientationSetting()
        setupUpdaterSection()
        setupDeviceOwnerSection()
        setupWhitelistSection()
        setupShortcutsSection()
        setupControlsSection()
        applyTheme()
        refreshSavedApkState()
        refreshDeviceOwnerUi()
        refreshFloatingAndScheduleUi()
    }

    override fun onStart() {
        super.onStart()
        ApkDownloadService.addListener(downloadStateListener)
    }

    override fun onResume() {
        super.onResume()
        isAdminVisible = true
        FloatingHomeOverlay.hide(this)
        DeviceOwnerManager.stopLockTaskSafe(this)
        AppLimitManager.syncAllLimitsAndAlarms(this, prefs)

        if (waitingOverlayPermission) {
            waitingOverlayPermission = false
            if (FloatingHomeOverlay.canDrawOverlays(this)) {
                prefs.isFloatingHomeEnabled = true
                Toast.makeText(
                    this,
                    getString(R.string.floating_home_enabled_toast),
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                prefs.isFloatingHomeEnabled = false
                Toast.makeText(
                    this,
                    getString(R.string.floating_home_perm_denied),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        refreshSavedApkState()
        refreshDeviceOwnerUi()
        refreshFloatingAndScheduleUi()
        refreshAdminAppLimits()

        val waiting = waitingInstallPermissionApk
        if (waiting != null && ApkInstaller.canRequestPackageInstalls(this)) {
            waitingInstallPermissionApk = null
            launchApkInstall(File(waiting.filePath), manual = true)
            return
        }

        if (prefs.pendingAutoInstall) {
            val saved = updateManager.getValidSavedApk()
            if (saved != null) {
                triggerAutoInstallSafe(File(saved.filePath), saved.versionCode)
            } else {
                prefs.pendingAutoInstall = false
            }
        }
    }

    override fun onPause() {
        isAdminVisible = false
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        ApkDownloadService.removeListener(downloadStateListener)
    }

    override fun onDestroy() {
        isAdminVisible = false
        updateManager.shutdown()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            val info = pendingDownloadAfterNotifPerm
            pendingDownloadAfterNotifPerm = null
            if (info != null) {
                ApkDownloadService.startDownload(this, info)
            }
        }
    }

    private fun setupDeviceOwnerSection() {
        binding.switchLockStatusBar.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingDeviceOwnerSwitches) return@setOnCheckedChangeListener
            if (!DeviceOwnerManager.isDeviceOwner(this)) {
                revertDeviceOwnerSwitches()
                Toast.makeText(this, getString(R.string.do_err_not_active), Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }

            val ok = DeviceOwnerManager.setStatusBarLocked(this, isChecked)
            if (ok) {
                prefs.isStatusBarLocked = isChecked
                val msg = if (isChecked) {
                    R.string.do_statusbar_locked_toast
                } else {
                    R.string.do_statusbar_unlocked_toast
                }
                Toast.makeText(this, getString(msg), Toast.LENGTH_SHORT).show()
            } else {
                revertDeviceOwnerSwitches()
                Toast.makeText(this, getString(R.string.do_err_apply_policy), Toast.LENGTH_SHORT).show()
            }
        }

        binding.switchPersistentHome.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingDeviceOwnerSwitches) return@setOnCheckedChangeListener
            if (!DeviceOwnerManager.isDeviceOwner(this)) {
                revertDeviceOwnerSwitches()
                Toast.makeText(this, getString(R.string.do_err_not_active), Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }

            val ok = DeviceOwnerManager.setPersistentHomeLocked(this, isChecked)
            if (ok) {
                prefs.isPersistentHomeLocked = isChecked
                val msg = if (isChecked) {
                    R.string.do_persistent_home_enabled_toast
                } else {
                    R.string.do_persistent_home_disabled_toast
                }
                Toast.makeText(this, getString(msg), Toast.LENGTH_SHORT).show()
            } else {
                revertDeviceOwnerSwitches()
                Toast.makeText(this, getString(R.string.do_err_apply_policy), Toast.LENGTH_SHORT).show()
            }
        }

        binding.switchLockRecentItems.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingDeviceOwnerSwitches) return@setOnCheckedChangeListener
            if (!DeviceOwnerManager.isDeviceOwner(this)) {
                revertDeviceOwnerSwitches()
                Toast.makeText(this, getString(R.string.do_err_not_active), Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }

            val ok = DeviceOwnerManager.setRecentItemsLocked(this, prefs, isChecked)
            if (ok) {
                val msg = if (isChecked) {
                    R.string.do_recent_items_locked_toast
                } else {
                    R.string.do_recent_items_unlocked_toast
                }
                Toast.makeText(this, getString(msg), Toast.LENGTH_SHORT).show()
            } else {
                revertDeviceOwnerSwitches()
                Toast.makeText(this, getString(R.string.do_err_apply_policy), Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnReleaseDeviceOwner.setOnClickListener {
            confirmReleaseDeviceOwner()
        }
    }

    private fun refreshDeviceOwnerUi() {
        val isOwner = DeviceOwnerManager.isDeviceOwner(this)
        isUpdatingDeviceOwnerSwitches = true

        if (isOwner) {
            binding.tvDeviceOwnerStatusValue.text = getString(R.string.do_status_active)
            binding.tvDeviceOwnerStatusValue.setTextColor(
                ContextCompat.getColor(this, R.color.battery_high)
            )
            binding.tvDeviceOwnerHint.visibility = View.GONE
            binding.switchLockStatusBar.isEnabled = true
            binding.switchPersistentHome.isEnabled = true
            binding.switchLockRecentItems.isEnabled = true
            binding.switchLockStatusBar.isChecked = prefs.isStatusBarLocked
            binding.switchPersistentHome.isChecked = prefs.isPersistentHomeLocked
            binding.switchLockRecentItems.isChecked = prefs.isRecentItemsLocked
            binding.btnReleaseDeviceOwner.visibility = View.VISIBLE
        } else {
            binding.tvDeviceOwnerStatusValue.text = getString(R.string.do_status_inactive)
            binding.tvDeviceOwnerStatusValue.setTextColor(
                ContextCompat.getColor(this, R.color.battery_mid)
            )
            binding.tvDeviceOwnerHint.visibility = View.VISIBLE
            binding.switchLockStatusBar.isEnabled = false
            binding.switchPersistentHome.isEnabled = false
            binding.switchLockRecentItems.isEnabled = false
            binding.switchLockStatusBar.isChecked = false
            binding.switchPersistentHome.isChecked = false
            binding.switchLockRecentItems.isChecked = false
            binding.btnReleaseDeviceOwner.visibility = View.GONE
        }

        isUpdatingDeviceOwnerSwitches = false
    }

    private fun revertDeviceOwnerSwitches() {
        refreshDeviceOwnerUi()
    }

    private fun confirmReleaseDeviceOwner() {
        AlertDialog.Builder(this)
            .setTitle(R.string.do_release_dialog_title)
            .setMessage(R.string.do_release_dialog_msg)
            .setNegativeButton(R.string.btn_cancel, null)
            .setPositiveButton(R.string.do_release_confirm_btn) { _, _ ->
                val released = DeviceOwnerManager.releaseDeviceOwner(this, prefs)
                refreshDeviceOwnerUi()
                refreshFloatingAndScheduleUi()
                refreshAdminAppLimits()
                val msg = if (released) {
                    R.string.do_release_success
                } else {
                    R.string.do_release_failed
                }
                Toast.makeText(this, getString(msg), Toast.LENGTH_LONG).show()
            }
            .show()
    }

    private fun setupUpdaterSection() {
        binding.tvAppVersion.text = getString(
            R.string.admin_version_format,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )

        binding.btnCheckUpdate.setOnClickListener {
            performUpdateCheck()
        }

        binding.btnDownloadUpdate.setOnClickListener {
            if (ApkDownloadService.currentState.status == DownloadStatus.DOWNLOADING) {
                ApkDownloadService.cancelDownload(this)
            } else {
                val info = availableUpdate ?: return@setOnClickListener
                requestDownloadWithNotifCheck(info)
            }
        }

        binding.btnInstallSavedApk.setOnClickListener {
            val saved = updateManager.getValidSavedApk()
            if (saved == null) {
                Toast.makeText(this, getString(R.string.updater_err_apk_missing), Toast.LENGTH_SHORT).show()
                refreshSavedApkState()
                return@setOnClickListener
            }
            launchApkInstall(File(saved.filePath), manual = true)
        }
    }

    private fun performUpdateCheck() {
        binding.btnCheckUpdate.isEnabled = false
        binding.tvUpdaterNote.text = getString(R.string.updater_checking)

        updateManager.checkForUpdate { result ->
            if (isFinishing || isDestroyed) return@checkForUpdate
            binding.btnCheckUpdate.isEnabled = true

            when (result) {
                is UpdateCheckResult.UpToDate -> {
                    availableUpdate = null
                    binding.tvUpdaterNote.text = getString(
                        R.string.updater_up_to_date,
                        result.currentVersion
                    )
                    binding.tvReleaseNotes.visibility = View.GONE
                    refreshUpdaterActionButtons()
                }

                is UpdateCheckResult.UpdateAvailable -> {
                    availableUpdate = result.info
                    binding.tvUpdaterNote.text = getString(
                        R.string.updater_available_fmt,
                        result.info.latestVersion,
                        result.info.versionCode
                    )
                    if (result.info.releaseNotes.isNotBlank()) {
                        binding.tvReleaseNotes.text = result.info.releaseNotes
                        binding.tvReleaseNotes.visibility = View.VISIBLE
                    } else {
                        binding.tvReleaseNotes.visibility = View.GONE
                    }
                    refreshUpdaterActionButtons()
                }

                is UpdateCheckResult.Error -> {
                    binding.tvUpdaterNote.text = result.message
                    refreshUpdaterActionButtons()
                }
            }
        }
    }

    private fun requestDownloadWithNotifCheck(info: UpdateInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownloadAfterNotifPerm = info
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQ_POST_NOTIFICATIONS
            )
            return
        }
        ApkDownloadService.startDownload(this, info)
    }

    private fun renderDownloadState(state: DownloadState) {
        when (state.status) {
            DownloadStatus.IDLE -> {
                binding.downloadProgressBox.visibility = View.GONE
            }

            DownloadStatus.DOWNLOADING -> {
                binding.downloadProgressBox.visibility = View.VISIBLE
                binding.progressDownload.isIndeterminate = state.totalBytes <= 0L
                binding.progressDownload.progress = state.progress

                binding.tvDownloadProgress.text = if (state.totalBytes > 0L) {
                    getString(
                        R.string.updater_progress_bytes_fmt,
                        state.progress,
                        formatMb(state.downloadedBytes),
                        formatMb(state.totalBytes)
                    )
                } else {
                    getString(
                        R.string.updater_progress_unknown_fmt,
                        formatMb(state.downloadedBytes)
                    )
                }
                binding.tvUpdaterNote.text = getString(
                    R.string.updater_downloading_version,
                    state.targetVersion
                )
            }

            DownloadStatus.COMPLETED -> {
                binding.downloadProgressBox.visibility = View.VISIBLE
                binding.progressDownload.isIndeterminate = false
                binding.progressDownload.progress = 100
                binding.tvDownloadProgress.text = getString(R.string.updater_download_complete_bar)
                binding.tvUpdaterNote.text = getString(
                    R.string.updater_ready_to_install,
                    state.targetVersion
                )
                refreshSavedApkState()

                val path = state.apkPath
                if (!path.isNullOrBlank() && prefs.pendingAutoInstall) {
                    triggerAutoInstallSafe(File(path), state.targetVersionCode)
                }
            }

            DownloadStatus.FAILED -> {
                binding.downloadProgressBox.visibility = View.GONE
                binding.tvUpdaterNote.text = state.errorMessage
                    ?: getString(R.string.updater_err_download_failed)
            }

            DownloadStatus.CANCELLED -> {
                binding.downloadProgressBox.visibility = View.GONE
                binding.tvUpdaterNote.text = getString(R.string.updater_cancelled)
            }
        }
        refreshUpdaterActionButtons()
    }

    private fun triggerAutoInstallSafe(apkFile: File, versionCode: Int) {
        val status = ApkInstaller.tryAutoInstallOnce(this, apkFile, versionCode)
        when (status) {
            ApkInstaller.InstallLaunchStatus.LAUNCHED -> {
                prefs.pendingAutoInstall = false
            }

            ApkInstaller.InstallLaunchStatus.NEED_PERMISSION -> {
                prefs.pendingAutoInstall = false
                waitingInstallPermissionApk = updateManager.getValidSavedApk()
                Toast.makeText(
                    this,
                    getString(R.string.updater_need_install_perm),
                    Toast.LENGTH_LONG
                ).show()
                ApkInstaller.openUnknownSourcesSettings(this)
            }

            ApkInstaller.InstallLaunchStatus.ALREADY_TRIGGERED -> {
                prefs.pendingAutoInstall = false
            }

            else -> Unit
        }
    }

    private fun launchApkInstall(apkFile: File, manual: Boolean) {
        val status = if (manual) {
            ApkInstaller.installManual(this, apkFile)
        } else {
            ApkInstaller.tryAutoInstallOnce(this, apkFile, prefs.savedApkVersionCode)
        }
        when (status) {
            ApkInstaller.InstallLaunchStatus.NEED_PERMISSION -> {
                waitingInstallPermissionApk = updateManager.getValidSavedApk()
                Toast.makeText(
                    this,
                    getString(R.string.updater_need_install_perm),
                    Toast.LENGTH_LONG
                ).show()
            }

            ApkInstaller.InstallLaunchStatus.FILE_MISSING -> {
                Toast.makeText(this, getString(R.string.updater_err_apk_missing), Toast.LENGTH_SHORT).show()
                refreshSavedApkState()
            }

            ApkInstaller.InstallLaunchStatus.FAILED -> {
                Toast.makeText(this, getString(R.string.updater_err_install_failed), Toast.LENGTH_SHORT).show()
            }

            else -> Unit
        }
    }

    private fun refreshSavedApkState() {
        val saved = updateManager.getValidSavedApk()
        if (saved != null) {
            binding.btnInstallSavedApk.text = getString(
                R.string.updater_btn_install_version,
                saved.versionName
            )
            binding.btnInstallSavedApk.visibility = View.VISIBLE
        } else {
            binding.btnInstallSavedApk.visibility = View.GONE
        }
        refreshUpdaterActionButtons()
    }

    private fun refreshUpdaterActionButtons() {
        val isDownloading = ApkDownloadService.currentState.status == DownloadStatus.DOWNLOADING
        val hasAvailable = availableUpdate != null
        val hasSavedApk = binding.btnInstallSavedApk.visibility == View.VISIBLE

        if (isDownloading) {
            binding.btnDownloadUpdate.visibility = View.VISIBLE
            binding.btnDownloadUpdate.text = getString(R.string.updater_btn_cancel_download)
            binding.btnCheckUpdate.isEnabled = false
        } else if (hasAvailable) {
            binding.btnDownloadUpdate.visibility = View.VISIBLE
            binding.btnDownloadUpdate.text = getString(R.string.updater_btn_download)
            binding.btnCheckUpdate.isEnabled = true
        } else {
            binding.btnDownloadUpdate.visibility = View.GONE
            binding.btnCheckUpdate.isEnabled = true
        }

        val showDownloadBtn = binding.btnDownloadUpdate.visibility == View.VISIBLE
        binding.updaterActionRow.visibility = if (showDownloadBtn || hasSavedApk) {
            View.VISIBLE
        } else {
            View.GONE
        }

        val lp = binding.btnInstallSavedApk.layoutParams as LinearLayout.LayoutParams
        lp.marginStart = if (showDownloadBtn) dpToPx(8) else 0
        binding.btnInstallSavedApk.layoutParams = lp
    }

    private fun formatMb(bytes: Long): String {
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.2f MB", mb)
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    private fun setupWhitelistSection() {
        currentWhitelist.clear()
        currentWhitelist.addAll(prefs.getWhitelistedPackages())

        appListAdapter = AdminAppListAdapter(
            onTogglePackage = { pkg, allowed ->
                if (allowed) {
                    currentWhitelist.add(pkg)
                } else {
                    currentWhitelist.remove(pkg)
                }
                prefs.setWhitelistedPackages(currentWhitelist)
                if (DeviceOwnerManager.isDeviceOwner(this) && prefs.isRecentItemsLocked) {
                    DeviceOwnerManager.syncLockTaskPackages(this, prefs)
                }
                updateAllowedCountText()
            },
            onConfigureLimit = { app ->
                showAppLimitDialog(app)
            }
        )

        binding.rvAdminApps.layoutManager = LinearLayoutManager(this)
        binding.rvAdminApps.adapter = appListAdapter
        binding.rvAdminApps.isNestedScrollingEnabled = false
        binding.rvAdminApps.itemAnimator = null

        val allApps = repository.loadAllLaunchableApps()
        val configs = prefs.getAllAppLimitConfigs()
        val statuses = AppLimitManager.evaluateAllStatuses(prefs)
        appListAdapter.submitData(allApps, currentWhitelist, prefs.isDarkTheme, configs, statuses)
        updateAllowedCountText()

        binding.etSearchApps.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                appListAdapter.filter(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun refreshAdminAppLimits() {
        val configs = prefs.getAllAppLimitConfigs()
        val statuses = AppLimitManager.evaluateAllStatuses(prefs)
        appListAdapter.updateAppLimits(configs, statuses)
    }

    private fun showAppLimitDialog(app: AppItem) {
        val existingCfg = prefs.getAppLimitConfig(app.packageName)
        val status = AppLimitManager.evaluateAppStatus(prefs, app.packageName)

        val pad = dpToPx(20)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dpToPx(12), pad, dpToPx(4))
        }

        val tvHint = TextView(this).apply {
            textSize = 12f
            text = when {
                status == null -> getString(R.string.app_limit_dialog_hint)
                status.blockReason == AppBlockReason.COOLDOWN -> getString(
                    R.string.app_limit_dialog_status_cooldown,
                    (status.dailyUsedMs / 60_000L).toInt(),
                    UsageScheduleManager.formatCountdown(status.cooldownRemainingMs)
                )
                status.blockReason == AppBlockReason.DAILY_LIMIT -> getString(
                    R.string.app_limit_dialog_status_daily_done,
                    (status.dailyUsedMs / 60_000L).toInt()
                )
                else -> getString(
                    R.string.app_limit_dialog_status_used,
                    (status.dailyUsedMs / 60_000L).toInt()
                )
            }
        }
        body.addView(tvHint)

        val cbEntertainment = CheckBox(this).apply {
            text = getString(R.string.app_limit_dialog_entertainment_label)
            textSize = 14f
            isChecked = existingCfg?.isEntertainmentGroup == true
            setPadding(dpToPx(4), dpToPx(12), 0, dpToPx(2))
        }
        val tvEntertainmentDesc = TextView(this).apply {
            text = getString(R.string.app_limit_dialog_entertainment_desc)
            textSize = 11f
            setPadding(dpToPx(32), 0, 0, dpToPx(4))
        }
        body.addView(cbEntertainment)
        body.addView(tvEntertainmentDesc)

        fun addNumberField(labelRes: Int, currentVal: Int, maxVal: Int): EditText {
            val tv = TextView(this).apply {
                text = getString(labelRes, maxVal)
                textSize = 13f
                setPadding(0, dpToPx(12), 0, dpToPx(2))
            }
            val et = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(currentVal.toString())
                setSelection(text.length)
                hint = "0"
            }
            body.addView(tv)
            body.addView(et)
            return et
        }

        val etSession = addNumberField(
            R.string.app_limit_dialog_session_label,
            existingCfg?.sessionLimitMinutes ?: 0,
            LauncherPrefs.MAX_APP_SESSION_MINUTES
        )
        val etCooldown = addNumberField(
            R.string.app_limit_dialog_cooldown_label,
            existingCfg?.cooldownMinutes ?: 0,
            LauncherPrefs.MAX_APP_COOLDOWN_MINUTES
        )
        val etDaily = addNumberField(
            R.string.app_limit_dialog_daily_label,
            existingCfg?.dailyLimitMinutes ?: 0,
            LauncherPrefs.MAX_APP_DAILY_MINUTES
        )

        var dialogRef: AlertDialog? = null

        val hasExistingOrUsage = (existingCfg != null && existingCfg.hasAnyLimit()) ||
            (status != null && (status.dailyUsedMs > 0L || status.isBlocked))
        if (hasExistingOrUsage) {
            val isDark = prefs.isDarkTheme
            val secondaryBtnBg = if (isDark) R.drawable.bg_button_secondary_dark else R.drawable.bg_button_secondary_light
            val primaryText = ContextCompat.getColor(
                this,
                if (isDark) R.color.dark_text_primary else R.color.light_text_primary
            )

            val actionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dpToPx(14), 0, dpToPx(4))
            }

            val btnReset = Button(this).apply {
                text = getString(R.string.app_limit_btn_reset_today)
                isAllCaps = false
                textSize = 12f
                setBackgroundResource(secondaryBtnBg)
                setTextColor(primaryText)
                layoutParams = LinearLayout.LayoutParams(0, dpToPx(40), 1f).apply {
                    marginEnd = dpToPx(8)
                }
                setOnClickListener {
                    AppLimitManager.resetAppUsageToday(this@AdminActivity, prefs, app.packageName)
                    refreshAdminAppLimits()
                    Toast.makeText(
                        this@AdminActivity,
                        getString(R.string.app_limit_reset_toast, app.label),
                        Toast.LENGTH_SHORT
                    ).show()
                    dialogRef?.dismiss()
                }
            }

            val btnRemove = Button(this).apply {
                text = getString(R.string.app_limit_btn_remove)
                isAllCaps = false
                textSize = 12f
                setBackgroundResource(R.drawable.bg_button_danger)
                setTextColor(ContextCompat.getColor(this@AdminActivity, R.color.button_accent_text))
                layoutParams = LinearLayout.LayoutParams(0, dpToPx(40), 1f)
                setOnClickListener {
                    AppLimitManager.saveAppLimitConfig(
                        this@AdminActivity,
                        prefs,
                        AppLimitConfig(packageName = app.packageName)
                    )
                    refreshAdminAppLimits()
                    Toast.makeText(
                        this@AdminActivity,
                        getString(R.string.app_limit_removed_toast, app.label),
                        Toast.LENGTH_SHORT
                    ).show()
                    dialogRef?.dismiss()
                }
            }

            actionRow.addView(btnReset)
            actionRow.addView(btnRemove)
            body.addView(actionRow)
        }

        val scroll = ScrollView(this).apply {
            addView(body)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.app_limit_dialog_title_fmt, app.label))
            .setView(scroll)
            .setNegativeButton(R.string.btn_cancel, null)
            .setPositiveButton(R.string.app_limit_btn_save, null)
            .create()

        dialogRef = dialog
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val sessionMin = etSession.text?.toString()?.trim().orEmpty().ifEmpty { "0" }.toIntOrNull()
                val cooldownMin = etCooldown.text?.toString()?.trim().orEmpty().ifEmpty { "0" }.toIntOrNull()
                val dailyMin = etDaily.text?.toString()?.trim().orEmpty().ifEmpty { "0" }.toIntOrNull()

                if (sessionMin == null || sessionMin !in 0..LauncherPrefs.MAX_APP_SESSION_MINUTES) {
                    Toast.makeText(
                        this,
                        getString(R.string.app_limit_err_range_session, LauncherPrefs.MAX_APP_SESSION_MINUTES),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                if (cooldownMin == null || cooldownMin !in 0..LauncherPrefs.MAX_APP_COOLDOWN_MINUTES) {
                    Toast.makeText(
                        this,
                        getString(R.string.app_limit_err_range_cooldown, LauncherPrefs.MAX_APP_COOLDOWN_MINUTES),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                if (dailyMin == null || dailyMin !in 0..LauncherPrefs.MAX_APP_DAILY_MINUTES) {
                    Toast.makeText(
                        this,
                        getString(R.string.app_limit_err_range_daily, LauncherPrefs.MAX_APP_DAILY_MINUTES),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                val isEntertainment = cbEntertainment.isChecked
                if (!isEntertainment && sessionMin == 0 && cooldownMin > 0) {
                    Toast.makeText(
                        this,
                        getString(R.string.app_limit_err_cooldown_needs_session),
                        Toast.LENGTH_LONG
                    ).show()
                    return@setOnClickListener
                }

                val newCfg = AppLimitConfig(
                    packageName = app.packageName,
                    sessionLimitMinutes = sessionMin,
                    cooldownMinutes = cooldownMin,
                    dailyLimitMinutes = dailyMin,
                    isEntertainmentGroup = isEntertainment
                )
                AppLimitManager.saveAppLimitConfig(this, prefs, newCfg)
                refreshAdminAppLimits()

                val msg = if (newCfg.hasAnyLimit()) {
                    getString(R.string.app_limit_saved_toast, app.label)
                } else {
                    getString(R.string.app_limit_removed_toast, app.label)
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun updateAllowedCountText() {
        binding.tvAllowedCount.text = getString(R.string.admin_allowed_count, currentWhitelist.size)
    }

    private fun setupShortcutsSection() {
        binding.btnOpenWifi.setOnClickListener {
            openSystemIntent(Intent(Settings.ACTION_WIFI_SETTINGS))
        }
        binding.btnOpenSettings.setOnClickListener {
            openSystemIntent(Intent(Settings.ACTION_SETTINGS))
        }
        binding.btnSwitchHome.setOnClickListener {
            FloatingHomeOverlay.hide(this)
            DeviceOwnerManager.stopLockTaskSafe(this)
            // Jika Kunci Pelancar Kekal aktif, lepaskan dulu supaya bapa boleh tukar ke Launcher3
            if (DeviceOwnerManager.isDeviceOwner(this) && prefs.isPersistentHomeLocked) {
                DeviceOwnerManager.setPersistentHomeLocked(this, false)
                prefs.isPersistentHomeLocked = false
                refreshDeviceOwnerUi()
                Toast.makeText(
                    this,
                    getString(R.string.do_persistent_home_auto_released),
                    Toast.LENGTH_SHORT
                ).show()
            }
            val homeIntent = Intent(Settings.ACTION_HOME_SETTINGS)
            if (!openSystemIntent(homeIntent, showError = false)) {
                openSystemIntent(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }

    private fun setupControlsSection() {
        binding.switchDarkTheme.isChecked = prefs.isDarkTheme
        binding.switchDarkTheme.setOnCheckedChangeListener { _, isChecked ->
            prefs.isDarkTheme = isChecked
            applyTheme()
        }

        binding.switchImmersive.isChecked = prefs.isImmersiveMode
        binding.switchImmersive.setOnCheckedChangeListener { _, isChecked ->
            prefs.isImmersiveMode = isChecked
        }

        binding.switchAutoClearRam.isChecked = prefs.isAutoClearRamEnabled
        binding.switchAutoClearRam.setOnCheckedChangeListener { _, isChecked ->
            prefs.isAutoClearRamEnabled = isChecked
            if (!isChecked) {
                prefs.lastLaunchedAppPackage = null
            }
            val msg = if (isChecked) {
                R.string.auto_clear_ram_enabled_toast
            } else {
                R.string.auto_clear_ram_disabled_toast
            }
            Toast.makeText(this, getString(msg), Toast.LENGTH_SHORT).show()
        }

        binding.switchFloatingHome.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingControlSwitches) return@setOnCheckedChangeListener
            if (isChecked) {
                if (FloatingHomeOverlay.canDrawOverlays(this)) {
                    prefs.isFloatingHomeEnabled = true
                    Toast.makeText(
                        this,
                        getString(R.string.floating_home_enabled_toast),
                        Toast.LENGTH_SHORT
                    ).show()
                    refreshFloatingAndScheduleUi()
                } else {
                    waitingOverlayPermission = true
                    refreshFloatingAndScheduleUi()
                    Toast.makeText(
                        this,
                        getString(R.string.floating_home_need_perm),
                        Toast.LENGTH_LONG
                    ).show()
                    val overlayIntent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    if (!openSystemIntent(overlayIntent, showError = false)) {
                        openSystemIntent(Intent(Settings.ACTION_SETTINGS))
                    }
                }
            } else {
                prefs.isFloatingHomeEnabled = false
                FloatingHomeOverlay.hide(this)
                Toast.makeText(
                    this,
                    getString(R.string.floating_home_disabled_toast),
                    Toast.LENGTH_SHORT
                ).show()
                refreshFloatingAndScheduleUi()
            }
        }

        binding.btnFloatSizeMedium.setOnClickListener { selectFloatingHomeSize(LauncherPrefs.FLOATING_SIZE_MEDIUM) }
        binding.btnFloatSizeLarge.setOnClickListener { selectFloatingHomeSize(LauncherPrefs.FLOATING_SIZE_LARGE) }
        binding.btnFloatSizeXLarge.setOnClickListener { selectFloatingHomeSize(LauncherPrefs.FLOATING_SIZE_XLARGE) }

        binding.switchUsageSchedule.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingControlSwitches) return@setOnCheckedChangeListener
            prefs.isScheduleEnabled = isChecked
            if (isChecked) {
                UsageScheduleManager.scheduleNextAlarms(this, prefs)
                Toast.makeText(
                    this,
                    getString(
                        R.string.schedule_enabled_toast,
                        UsageScheduleManager.formatMinutes(prefs.scheduleStartMinutes),
                        UsageScheduleManager.formatMinutes(prefs.scheduleLockMinutes)
                    ),
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                UsageScheduleManager.cancelAlarms(this)
                Toast.makeText(
                    this,
                    getString(R.string.schedule_disabled_toast),
                    Toast.LENGTH_SHORT
                ).show()
            }
            refreshFloatingAndScheduleUi()
        }

        binding.btnScheduleStartTime.setOnClickListener {
            showScheduleTimePicker(isStartTime = true)
        }

        binding.btnScheduleLockTime.setOnClickListener {
            showScheduleTimePicker(isStartTime = false)
        }

        binding.switchScheduleLockScreen.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingControlSwitches) return@setOnCheckedChangeListener
            if (!DeviceOwnerManager.isDeviceOwner(this)) {
                refreshFloatingAndScheduleUi()
                Toast.makeText(this, getString(R.string.do_err_not_active), Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }
            prefs.isScheduleLockScreenNow = isChecked
        }

        binding.switchEyeBreak.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingControlSwitches) return@setOnCheckedChangeListener
            prefs.isEyeBreakEnabled = isChecked
            if (prefs.isScheduleEnabled) {
                UsageScheduleManager.scheduleNextAlarms(this, prefs)
            }
            val msg = if (isChecked) {
                getString(
                    R.string.eye_break_enabled_toast,
                    prefs.breakWorkMinutes,
                    prefs.breakRestMinutes
                )
            } else {
                getString(R.string.eye_break_disabled_toast)
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            refreshFloatingAndScheduleUi()
        }

        binding.btnBreakWorkMinutes.setOnClickListener {
            showMinutesInputDialog(
                title = getString(R.string.eye_break_dialog_work_title),
                currentVal = prefs.breakWorkMinutes,
                minVal = LauncherPrefs.MIN_BREAK_WORK_MINUTES,
                maxVal = LauncherPrefs.MAX_BREAK_WORK_MINUTES
            ) { newMinutes ->
                prefs.breakWorkMinutes = newMinutes
                if (prefs.isScheduleEnabled) {
                    UsageScheduleManager.scheduleNextAlarms(this, prefs)
                }
                refreshFloatingAndScheduleUi()
            }
        }

        binding.btnBreakRestMinutes.setOnClickListener {
            showMinutesInputDialog(
                title = getString(R.string.eye_break_dialog_rest_title),
                currentVal = prefs.breakRestMinutes,
                minVal = LauncherPrefs.MIN_BREAK_REST_MINUTES,
                maxVal = LauncherPrefs.MAX_BREAK_REST_MINUTES
            ) { newMinutes ->
                prefs.breakRestMinutes = newMinutes
                if (prefs.isScheduleEnabled) {
                    UsageScheduleManager.scheduleNextAlarms(this, prefs)
                }
                refreshFloatingAndScheduleUi()
            }
        }

        binding.switchEyeBreakSound.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingControlSwitches) return@setOnCheckedChangeListener
            prefs.isEyeBreakSoundEnabled = isChecked
        }

        binding.btnTestBreakSound.setOnClickListener {
            BreakSoundPlayer.playTestSound(this)
        }

        binding.etEyeBreakMessage.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingControlSwitches) return
                prefs.eyeBreakMessage = s?.toString().orEmpty()
            }
        })

        binding.btnTestEyeBreakScreen.setOnClickListener {
            if (UsageScheduleManager.isTestBreakActiveOrPending(prefs)) {
                UsageScheduleManager.stopTestEyeBreak(this, prefs)
                Toast.makeText(
                    this,
                    getString(R.string.eye_break_test_stopped_toast),
                    Toast.LENGTH_SHORT
                ).show()
                refreshFloatingAndScheduleUi()
            } else {
                val info = UsageScheduleManager.startTestEyeBreak(this, prefs)
                Toast.makeText(
                    this,
                    getString(
                        R.string.eye_break_test_started_toast,
                        info.delaySeconds,
                        info.restMinutes
                    ),
                    Toast.LENGTH_LONG
                ).show()
                finish()
            }
        }

        binding.btnOrientAuto.setOnClickListener { selectOrientation(LauncherPrefs.ORIENTATION_AUTO) }
        binding.btnOrientLandscape.setOnClickListener { selectOrientation(LauncherPrefs.ORIENTATION_LANDSCAPE) }
        binding.btnOrientPortrait.setOnClickListener { selectOrientation(LauncherPrefs.ORIENTATION_PORTRAIT) }

        binding.btnColAuto.setOnClickListener { selectGridColumns(LauncherPrefs.GRID_COLUMNS_AUTO) }
        binding.btnCol2.setOnClickListener { selectGridColumns(2) }
        binding.btnCol3.setOnClickListener { selectGridColumns(3) }
        binding.btnCol4.setOnClickListener { selectGridColumns(4) }
        binding.btnCol5.setOnClickListener { selectGridColumns(5) }
        binding.btnCol6.setOnClickListener { selectGridColumns(6) }

        binding.btnChangePin.setOnClickListener {
            PinGateDialog(
                context = this,
                prefs = prefs,
                mode = PinGateDialog.Mode.CHANGE,
                onSuccess = {
                    Toast.makeText(this, getString(R.string.pin_changed_success), Toast.LENGTH_SHORT).show()
                }
            ).show()
        }

        binding.btnBackToKidMode.setOnClickListener {
            finish()
        }
        binding.btnCloseTop.setOnClickListener {
            finish()
        }
    }

    private fun showMinutesInputDialog(
        title: String,
        currentVal: Int,
        minVal: Int,
        maxVal: Int,
        onSave: (Int) -> Unit
    ) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(currentVal.toString())
            setSelection(text.length)
            hint = getString(R.string.eye_break_dialog_range_hint, minVal, maxVal)
        }
        val container = FrameLayout(this).apply {
            val pad = dpToPx(20)
            setPadding(pad, dpToPx(8), pad, 0)
            addView(input)
        }

        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(getString(R.string.eye_break_dialog_range_hint, minVal, maxVal))
            .setView(container)
            .setNegativeButton(R.string.btn_cancel, null)
            .setPositiveButton(R.string.pin_key_ok) { _, _ ->
                val parsed = input.text?.toString()?.trim()?.toIntOrNull()
                if (parsed == null || parsed !in minVal..maxVal) {
                    Toast.makeText(
                        this,
                        getString(R.string.eye_break_err_invalid_minutes, minVal, maxVal),
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    onSave(parsed)
                }
            }
            .show()
    }

    private fun showScheduleTimePicker(isStartTime: Boolean) {
        val currentMinutes = if (isStartTime) {
            prefs.scheduleStartMinutes
        } else {
            prefs.scheduleLockMinutes
        }
        val initHour = currentMinutes / 60
        val initMinute = currentMinutes % 60

        TimePickerDialog(
            this,
            { _, hourOfDay, minute ->
                val newMinutes = hourOfDay * 60 + minute
                val otherMinutes = if (isStartTime) {
                    prefs.scheduleLockMinutes
                } else {
                    prefs.scheduleStartMinutes
                }
                if (newMinutes == otherMinutes) {
                    Toast.makeText(
                        this,
                        getString(R.string.schedule_err_same_time),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@TimePickerDialog
                }

                if (isStartTime) {
                    prefs.scheduleStartMinutes = newMinutes
                } else {
                    prefs.scheduleLockMinutes = newMinutes
                }

                if (prefs.isScheduleEnabled) {
                    UsageScheduleManager.scheduleNextAlarms(this, prefs)
                }
                refreshFloatingAndScheduleUi()
            },
            initHour,
            initMinute,
            true
        ).show()
    }

    private fun refreshFloatingAndScheduleUi() {
        isUpdatingControlSwitches = true

        val overlayGranted = FloatingHomeOverlay.canDrawOverlays(this)
        if (prefs.isFloatingHomeEnabled && !overlayGranted) {
            prefs.isFloatingHomeEnabled = false
        }
        val floatingActive = prefs.isFloatingHomeEnabled && overlayGranted
        binding.switchFloatingHome.isChecked = floatingActive
        binding.floatingHomeSizeBox.alpha = if (floatingActive) 1.0f else 0.6f
        updateFloatingSizeButtonsStyle()

        val scheduleEnabled = prefs.isScheduleEnabled
        val startStr = UsageScheduleManager.formatMinutes(prefs.scheduleStartMinutes)
        val lockStr = UsageScheduleManager.formatMinutes(prefs.scheduleLockMinutes)
        val isOwner = DeviceOwnerManager.isDeviceOwner(this)

        binding.switchUsageSchedule.isChecked = scheduleEnabled
        binding.tvScheduleDesc.text = if (scheduleEnabled) {
            getString(R.string.admin_schedule_active_desc, startStr, lockStr)
        } else {
            getString(R.string.admin_schedule_desc)
        }
        binding.btnScheduleStartTime.text = getString(R.string.admin_schedule_btn_start_fmt, startStr)
        binding.btnScheduleLockTime.text = getString(R.string.admin_schedule_btn_lock_fmt, lockStr)

        binding.scheduleControlsBox.alpha = if (scheduleEnabled) 1.0f else 0.65f
        binding.switchScheduleLockScreen.isEnabled = isOwner
        binding.switchScheduleLockScreen.isChecked = isOwner && prefs.isScheduleLockScreenNow

        val eyeBreakEnabled = prefs.isEyeBreakEnabled
        val workMin = prefs.breakWorkMinutes
        val restMin = prefs.breakRestMinutes
        binding.switchEyeBreak.isChecked = eyeBreakEnabled
        binding.tvEyeBreakDesc.text = if (eyeBreakEnabled) {
            getString(R.string.admin_eye_break_active_desc, workMin, restMin)
        } else {
            getString(R.string.admin_eye_break_desc)
        }
        binding.btnBreakWorkMinutes.text = getString(R.string.admin_eye_break_btn_work_fmt, workMin)
        binding.btnBreakRestMinutes.text = getString(R.string.admin_eye_break_btn_rest_fmt, restMin)
        binding.switchEyeBreakSound.isChecked = prefs.isEyeBreakSoundEnabled
        binding.eyeBreakControlsBox.alpha = if (eyeBreakEnabled) 1.0f else 0.6f

        val savedMsg = prefs.eyeBreakMessage
        if (binding.etEyeBreakMessage.text?.toString() != savedMsg) {
            binding.etEyeBreakMessage.setText(savedMsg)
        }

        updateTestEyeBreakButtonStyle()

        isUpdatingControlSwitches = false
    }

    private fun updateTestEyeBreakButtonStyle() {
        val isDark = prefs.isDarkTheme
        val isTesting = UsageScheduleManager.isTestBreakActiveOrPending(prefs)
        if (isTesting) {
            binding.btnTestEyeBreakScreen.text = getString(R.string.admin_eye_break_btn_stop_test)
            binding.btnTestEyeBreakScreen.setBackgroundResource(R.drawable.bg_button_danger)
            binding.btnTestEyeBreakScreen.setTextColor(
                ContextCompat.getColor(this, R.color.button_accent_text)
            )
        } else {
            binding.btnTestEyeBreakScreen.text = getString(
                R.string.admin_eye_break_btn_test_screen_fmt,
                UsageScheduleManager.TEST_BREAK_DELAY_SECONDS,
                prefs.breakRestMinutes
            )
            binding.btnTestEyeBreakScreen.setBackgroundResource(
                if (isDark) R.drawable.bg_button_secondary_dark else R.drawable.bg_button_secondary_light
            )
            binding.btnTestEyeBreakScreen.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (isDark) R.color.dark_text_primary else R.color.light_text_primary
                )
            )
        }
    }

    private fun selectOrientation(mode: Int) {
        prefs.orientationMode = mode
        applyOrientationSetting()
        updateOrientationButtonsStyle()
    }

    private fun selectGridColumns(mode: Int) {
        prefs.gridColumnMode = mode
        updateGridColumnButtonsStyle()
    }

    private fun selectFloatingHomeSize(mode: Int) {
        prefs.floatingHomeSizeMode = mode
        updateFloatingSizeButtonsStyle()
    }

    private fun applyOrientationSetting() {
        requestedOrientation = when (prefs.orientationMode) {
            LauncherPrefs.ORIENTATION_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            LauncherPrefs.ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun openSystemIntent(intent: Intent, showError: Boolean = true): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            true
        } catch (_: Exception) {
            if (showError) {
                Toast.makeText(this, getString(R.string.err_open_settings), Toast.LENGTH_SHORT).show()
            }
            false
        }
    }

    private fun applyTheme() {
        val isDark = prefs.isDarkTheme
        val windowController = WindowInsetsControllerCompat(window, window.decorView)

        val bgColor = ContextCompat.getColor(this, if (isDark) R.color.dark_bg else R.color.light_bg)
        val primaryText = ContextCompat.getColor(
            this,
            if (isDark) R.color.dark_text_primary else R.color.light_text_primary
        )
        val secondaryText = ContextCompat.getColor(
            this,
            if (isDark) R.color.dark_text_secondary else R.color.light_text_secondary
        )
        val accentText = ContextCompat.getColor(
            this,
            if (isDark) R.color.dark_accent else R.color.light_accent
        )
        val strokeColor = ContextCompat.getColor(
            this,
            if (isDark) R.color.dark_card_stroke else R.color.light_card_stroke
        )
        val cardBg = if (isDark) R.drawable.bg_card_dark else R.drawable.bg_card_light
        val secondaryBtnBg = if (isDark) R.drawable.bg_button_secondary_dark else R.drawable.bg_button_secondary_light
        val inputBg = if (isDark) R.drawable.bg_input_dark else R.drawable.bg_input_light

        binding.adminRoot.setBackgroundColor(bgColor)
        window.statusBarColor = bgColor
        window.navigationBarColor = bgColor
        windowController.isAppearanceLightStatusBars = !isDark
        windowController.isAppearanceLightNavigationBars = !isDark

        binding.tvAdminHeader.setTextColor(primaryText)
        binding.tvAdminSubheader.setTextColor(secondaryText)
        binding.btnCloseTop.setBackgroundResource(secondaryBtnBg)
        binding.btnCloseTop.setTextColor(primaryText)

        // Seksyen 1: Updater
        binding.tvSectionUpdater.setTextColor(accentText)
        binding.cardUpdater.setBackgroundResource(cardBg)
        binding.tvAppVersion.setTextColor(primaryText)
        binding.tvUpdaterNote.setTextColor(secondaryText)
        binding.tvReleaseNotes.setBackgroundResource(inputBg)
        binding.tvReleaseNotes.setTextColor(primaryText)
        binding.tvDownloadProgress.setTextColor(secondaryText)
        binding.progressDownload.progressTintList = ColorStateList.valueOf(accentText)
        binding.btnInstallSavedApk.setBackgroundResource(secondaryBtnBg)
        binding.btnInstallSavedApk.setTextColor(primaryText)

        // Seksyen 2: Device Owner
        binding.tvSectionDeviceOwner.setTextColor(accentText)
        binding.cardDeviceOwner.setBackgroundResource(cardBg)
        binding.tvDeviceOwnerStatusLabel.setTextColor(primaryText)
        binding.tvDeviceOwnerHint.setBackgroundResource(inputBg)
        binding.tvDeviceOwnerHint.setTextColor(secondaryText)
        binding.tvLockStatusBarLabel.setTextColor(primaryText)
        binding.tvLockStatusBarDesc.setTextColor(secondaryText)
        binding.tvPersistentHomeLabel.setTextColor(primaryText)
        binding.tvPersistentHomeDesc.setTextColor(secondaryText)
        binding.tvLockRecentItemsLabel.setTextColor(primaryText)
        binding.tvLockRecentItemsDesc.setTextColor(secondaryText)

        // Seksyen 3: Pintasan Sistem
        binding.tvSectionShortcuts.setTextColor(accentText)
        listOf(binding.btnOpenWifi, binding.btnOpenSettings, binding.btnSwitchHome).forEach { btn ->
            btn.setBackgroundResource(secondaryBtnBg)
            btn.setTextColor(primaryText)
        }

        // Seksyen 4: Kawalan Skrin & Keselamatan
        binding.tvSectionControls.setTextColor(accentText)
        listOf(
            binding.cardThemeRow,
            binding.cardOrientationRow,
            binding.cardGridColumnsRow,
            binding.cardFloatingHomeRow,
            binding.cardUsageScheduleRow,
            binding.cardImmersiveRow,
            binding.cardAutoClearRamRow
        ).forEach { card ->
            card.setBackgroundResource(cardBg)
        }
        listOf(
            binding.tvThemeLabel,
            binding.tvOrientationLabel,
            binding.tvGridColumnsLabel,
            binding.tvFloatingHomeLabel,
            binding.tvScheduleLabel,
            binding.tvScheduleLockScreenLabel,
            binding.tvEyeBreakLabel,
            binding.tvEyeBreakSoundLabel,
            binding.tvImmersiveLabel,
            binding.tvAutoClearRamLabel
        ).forEach { it.setTextColor(primaryText) }
        listOf(
            binding.tvThemeDesc,
            binding.tvGridColumnsDesc,
            binding.tvFloatingHomeDesc,
            binding.tvFloatingHomeSizeLabel,
            binding.tvScheduleDesc,
            binding.tvScheduleLockScreenDesc,
            binding.tvEyeBreakDesc,
            binding.tvEyeBreakSoundDesc,
            binding.tvEyeBreakMsgLabel,
            binding.tvImmersiveDesc,
            binding.tvAutoClearRamDesc
        ).forEach { it.setTextColor(secondaryText) }

        binding.dividerEyeBreak.setBackgroundColor(strokeColor)

        listOf(
            binding.btnScheduleStartTime,
            binding.btnScheduleLockTime,
            binding.btnBreakWorkMinutes,
            binding.btnBreakRestMinutes,
            binding.btnTestBreakSound
        ).forEach { btn ->
            btn.setBackgroundResource(secondaryBtnBg)
            btn.setTextColor(primaryText)
        }

        binding.etEyeBreakMessage.setBackgroundResource(inputBg)
        binding.etEyeBreakMessage.setTextColor(primaryText)
        binding.etEyeBreakMessage.setHintTextColor(secondaryText)

        binding.btnChangePin.setBackgroundResource(secondaryBtnBg)
        binding.btnChangePin.setTextColor(primaryText)

        // Seksyen 5: Whitelist
        binding.tvSectionWhitelist.setTextColor(accentText)
        binding.tvAllowedCount.setTextColor(secondaryText)
        binding.etSearchApps.setBackgroundResource(inputBg)
        binding.etSearchApps.setTextColor(primaryText)
        binding.etSearchApps.setHintTextColor(secondaryText)

        updateOrientationButtonsStyle()
        updateGridColumnButtonsStyle()
        updateFloatingSizeButtonsStyle()
        updateTestEyeBreakButtonStyle()
        appListAdapter.updateTheme(isDark)
    }

    private fun updateOrientationButtonsStyle() {
        val isDark = prefs.isDarkTheme
        val selectedMode = prefs.orientationMode
        val inactiveBg = if (isDark) R.drawable.bg_button_secondary_dark else R.drawable.bg_button_secondary_light
        val inactiveText = ContextCompat.getColor(
            this,
            if (isDark) R.color.dark_text_primary else R.color.light_text_primary
        )
        val activeText = ContextCompat.getColor(this, R.color.button_accent_text)

        fun styleBtn(btn: Button, active: Boolean) {
            if (active) {
                btn.setBackgroundResource(R.drawable.bg_button_accent)
                btn.setTextColor(activeText)
            } else {
                btn.setBackgroundResource(inactiveBg)
                btn.setTextColor(inactiveText)
            }
        }

        styleBtn(binding.btnOrientAuto, selectedMode == LauncherPrefs.ORIENTATION_AUTO)
        styleBtn(binding.btnOrientLandscape, selectedMode == LauncherPrefs.ORIENTATION_LANDSCAPE)
        styleBtn(binding.btnOrientPortrait, selectedMode == LauncherPrefs.ORIENTATION_PORTRAIT)
    }

    private fun updateGridColumnButtonsStyle() {
        val isDark = prefs.isDarkTheme
        val selectedMode = prefs.gridColumnMode
        val inactiveBg = if (isDark) R.drawable.bg_button_secondary_dark else R.drawable.bg_button_secondary_light
        val inactiveText = ContextCompat.getColor(
            this,
            if (isDark) R.color.dark_text_primary else R.color.light_text_primary
        )
        val activeText = ContextCompat.getColor(this, R.color.button_accent_text)

        fun styleBtn(btn: Button, active: Boolean) {
            if (active) {
                btn.setBackgroundResource(R.drawable.bg_button_accent)
                btn.setTextColor(activeText)
            } else {
                btn.setBackgroundResource(inactiveBg)
                btn.setTextColor(inactiveText)
            }
        }

        styleBtn(binding.btnColAuto, selectedMode == LauncherPrefs.GRID_COLUMNS_AUTO)
        styleBtn(binding.btnCol2, selectedMode == 2)
        styleBtn(binding.btnCol3, selectedMode == 3)
        styleBtn(binding.btnCol4, selectedMode == 4)
        styleBtn(binding.btnCol5, selectedMode == 5)
        styleBtn(binding.btnCol6, selectedMode == 6)
    }

    private fun updateFloatingSizeButtonsStyle() {
        val isDark = prefs.isDarkTheme
        val selectedMode = prefs.floatingHomeSizeMode
        val inactiveBg = if (isDark) R.drawable.bg_button_secondary_dark else R.drawable.bg_button_secondary_light
        val inactiveText = ContextCompat.getColor(
            this,
            if (isDark) R.color.dark_text_primary else R.color.light_text_primary
        )
        val activeText = ContextCompat.getColor(this, R.color.button_accent_text)

        fun styleBtn(btn: Button, active: Boolean) {
            if (active) {
                btn.setBackgroundResource(R.drawable.bg_button_accent)
                btn.setTextColor(activeText)
            } else {
                btn.setBackgroundResource(inactiveBg)
                btn.setTextColor(inactiveText)
            }
        }

        styleBtn(binding.btnFloatSizeMedium, selectedMode == LauncherPrefs.FLOATING_SIZE_MEDIUM)
        styleBtn(binding.btnFloatSizeLarge, selectedMode == LauncherPrefs.FLOATING_SIZE_LARGE)
        styleBtn(binding.btnFloatSizeXLarge, selectedMode == LauncherPrefs.FLOATING_SIZE_XLARGE)
    }

    companion object {
        private const val REQ_POST_NOTIFICATIONS = 401

        @Volatile
        var isAdminVisible: Boolean = false
            private set
    }
}
