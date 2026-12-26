package com.muzrc.mtklauncher

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.muzrc.mtklauncher.data.AppRepository
import com.muzrc.mtklauncher.data.LauncherPrefs
import com.muzrc.mtklauncher.databinding.ActivityAdminBinding
import com.muzrc.mtklauncher.ui.AdminAppListAdapter
import com.muzrc.mtklauncher.ui.PinGateDialog

class AdminActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminBinding
    private lateinit var prefs: LauncherPrefs
    private lateinit var repository: AppRepository
    private lateinit var appListAdapter: AdminAppListAdapter

    private val currentWhitelist = HashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAdminBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = LauncherPrefs(this)
        repository = AppRepository(this, prefs)

        applyOrientationSetting()
        setupVersionInfo()
        setupWhitelistSection()
        setupShortcutsSection()
        setupControlsSection()
        applyTheme()
    }

    private fun setupVersionInfo() {
        binding.tvAppVersion.text = getString(
            R.string.admin_version_format,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )
        binding.btnCheckUpdate.setOnClickListener {
            Toast.makeText(
                this,
                getString(R.string.admin_updater_phase3_notice),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun setupWhitelistSection() {
        currentWhitelist.clear()
        currentWhitelist.addAll(prefs.getWhitelistedPackages())

        appListAdapter = AdminAppListAdapter { pkg, allowed ->
            if (allowed) {
                currentWhitelist.add(pkg)
            } else {
                currentWhitelist.remove(pkg)
            }
            prefs.setWhitelistedPackages(currentWhitelist)
            updateAllowedCountText()
        }

        binding.rvAdminApps.layoutManager = LinearLayoutManager(this)
        binding.rvAdminApps.adapter = appListAdapter
        binding.rvAdminApps.isNestedScrollingEnabled = false
        binding.rvAdminApps.itemAnimator = null

        val allApps = repository.loadAllLaunchableApps()
        appListAdapter.submitData(allApps, currentWhitelist, prefs.isDarkTheme)
        updateAllowedCountText()

        binding.etSearchApps.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                appListAdapter.filter(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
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

        binding.btnOrientAuto.setOnClickListener { selectOrientation(LauncherPrefs.ORIENTATION_AUTO) }
        binding.btnOrientLandscape.setOnClickListener { selectOrientation(LauncherPrefs.ORIENTATION_LANDSCAPE) }
        binding.btnOrientPortrait.setOnClickListener { selectOrientation(LauncherPrefs.ORIENTATION_PORTRAIT) }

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

    private fun selectOrientation(mode: Int) {
        prefs.orientationMode = mode
        applyOrientationSetting()
        updateOrientationButtonsStyle()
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

        // Seksyen 2: Whitelist
        binding.tvSectionWhitelist.setTextColor(accentText)
        binding.tvAllowedCount.setTextColor(secondaryText)
        binding.etSearchApps.setBackgroundResource(inputBg)
        binding.etSearchApps.setTextColor(primaryText)
        binding.etSearchApps.setHintTextColor(secondaryText)

        // Seksyen 3: Pintasan Sistem
        binding.tvSectionShortcuts.setTextColor(accentText)
        listOf(binding.btnOpenWifi, binding.btnOpenSettings, binding.btnSwitchHome).forEach { btn ->
            btn.setBackgroundResource(secondaryBtnBg)
            btn.setTextColor(primaryText)
        }

        // Seksyen 4: Kawalan Skrin & Keselamatan
        binding.tvSectionControls.setTextColor(accentText)
        listOf(binding.cardThemeRow, binding.cardOrientationRow, binding.cardImmersiveRow).forEach { card ->
            card.setBackgroundResource(cardBg)
        }
        listOf(
            binding.tvThemeLabel,
            binding.tvOrientationLabel,
            binding.tvImmersiveLabel
        ).forEach { it.setTextColor(primaryText) }
        listOf(
            binding.tvThemeDesc,
            binding.tvImmersiveDesc
        ).forEach { it.setTextColor(secondaryText) }

        binding.btnChangePin.setBackgroundResource(secondaryBtnBg)
        binding.btnChangePin.setTextColor(primaryText)

        updateOrientationButtonsStyle()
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
}
