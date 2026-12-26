package com.muzrc.mtklauncher.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

object ApkInstaller {

    enum class InstallLaunchStatus {
        LAUNCHED,
        NEED_PERMISSION,
        ALREADY_TRIGGERED,
        FILE_MISSING,
        FAILED
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoInstallInFlight = AtomicBoolean(false)

    @Volatile
    private var lastAutoInstallKey: String? = null

    @Volatile
    private var lastLaunchElapsedMs: Long = 0L

    private const val MIN_RELAUNCH_INTERVAL_MS = 1500L

    fun canRequestPackageInstalls(context: Context): Boolean {
        return try {
            context.packageManager.canRequestPackageInstalls()
        } catch (_: Exception) {
            true
        }
    }

    fun openUnknownSourcesSettings(context: Context): Boolean {
        return try {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun resetAutoInstallGuard() {
        lastAutoInstallKey = null
        autoInstallInFlight.set(false)
    }

    /**
     * Laksana auto-install tepat satu kali bagi setiap fail APK yang selesai dimuat turun
     * bagi mengelakkan UI/install freeze atau tetingkap pemasangan berganda.
     */
    fun tryAutoInstallOnce(
        context: Context,
        apkFile: File,
        versionCode: Int
    ): InstallLaunchStatus {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return InstallLaunchStatus.FILE_MISSING
        }

        if (!canRequestPackageInstalls(context)) {
            return InstallLaunchStatus.NEED_PERMISSION
        }

        val key = "${apkFile.absolutePath}:$versionCode:${apkFile.length()}"
        if (lastAutoInstallKey == key) {
            return InstallLaunchStatus.ALREADY_TRIGGERED
        }

        if (!autoInstallInFlight.compareAndSet(false, true)) {
            return InstallLaunchStatus.ALREADY_TRIGGERED
        }

        lastAutoInstallKey = key
        return launchInstallNonBlocking(context.applicationContext, apkFile)
    }

    fun installManual(context: Context, apkFile: File): InstallLaunchStatus {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return InstallLaunchStatus.FILE_MISSING
        }

        if (!canRequestPackageInstalls(context)) {
            openUnknownSourcesSettings(context)
            return InstallLaunchStatus.NEED_PERMISSION
        }

        val now = SystemClock.elapsedRealtime()
        if (now - lastLaunchElapsedMs < MIN_RELAUNCH_INTERVAL_MS) {
            return InstallLaunchStatus.ALREADY_TRIGGERED
        }

        return launchInstallNonBlocking(context.applicationContext, apkFile)
    }

    private fun launchInstallNonBlocking(appContext: Context, apkFile: File): InstallLaunchStatus {
        lastLaunchElapsedMs = SystemClock.elapsedRealtime()
        return try {
            val intent = buildInstallIntent(appContext, apkFile)
            mainHandler.post {
                try {
                    appContext.startActivity(intent)
                } catch (_: Exception) {
                    // Abaikan jika sistem menyekat pelancaran latar belakang
                } finally {
                    mainHandler.postDelayed({ autoInstallInFlight.set(false) }, 1200L)
                }
            }
            InstallLaunchStatus.LAUNCHED
        } catch (_: Exception) {
            autoInstallInFlight.set(false)
            InstallLaunchStatus.FAILED
        }
    }
}
