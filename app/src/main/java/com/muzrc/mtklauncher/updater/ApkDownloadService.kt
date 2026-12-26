package com.muzrc.mtklauncher.updater

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.muzrc.mtklauncher.BuildConfig
import com.muzrc.mtklauncher.R
import com.muzrc.mtklauncher.data.LauncherPrefs
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

class ApkDownloadService : Service() {

    private lateinit var prefs: LauncherPrefs
    private lateinit var notificationManager: NotificationManager

    private val isCancelled = AtomicBoolean(false)
    private val isRunning = AtomicBoolean(false)

    private var workerThread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        prefs = LauncherPrefs(this)
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                isCancelled.set(true)
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val url = intent.getStringExtra(EXTRA_URL).orEmpty()
                val versionName = intent.getStringExtra(EXTRA_VERSION_NAME).orEmpty()
                val versionCode = intent.getIntExtra(EXTRA_VERSION_CODE, 0)

                if (url.isBlank() || versionName.isBlank()) {
                    stopSelf()
                    return START_NOT_STICKY
                }

                if (!isRunning.compareAndSet(false, true)) {
                    return START_NOT_STICKY
                }

                isCancelled.set(false)
                ApkInstaller.resetAutoInstallGuard()

                val initState = DownloadState(
                    status = DownloadStatus.DOWNLOADING,
                    progress = 0,
                    downloadedBytes = 0L,
                    totalBytes = -1L,
                    targetVersion = versionName,
                    targetVersionCode = versionCode
                )
                publishState(initState)

                val notif = buildProgressNotification(versionName, 0, indeterminate = true)
                startAsForeground(notif)
                acquireLocks()

                workerThread = Thread {
                    executeDownload(url, versionName, versionCode)
                }.apply {
                    name = "MTKLauncher-ApkDownloader"
                    start()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startAsForeground(notification: Notification) {
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_ID_PROGRESS, notification, serviceType)
    }

    private fun executeDownload(downloadUrl: String, versionName: String, versionCode: Int) {
        val updatesDir = UpdateManager.getUpdatesDir(this)
        val tempFile = File(updatesDir, "MTKLauncher-v$versionName.apk.part")
        val finalFile = File(updatesDir, "MTKLauncher-v$versionName.apk")

        var conn: HttpURLConnection? = null
        try {
            if (tempFile.exists()) tempFile.delete()

            conn = openConnectionWithRedirects(downloadUrl)
            val responseCode = conn.responseCode
            if (responseCode !in 200..299) {
                throw IllegalStateException("Ralat muat turun HTTP $responseCode")
            }

            val totalBytes = conn.contentLengthLong
            var downloaded = 0L
            var lastUiUpdateMs = 0L
            var lastPct = -1

            conn.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        if (isCancelled.get()) {
                            tempFile.delete()
                            publishState(
                                DownloadState(
                                    status = DownloadStatus.CANCELLED,
                                    targetVersion = versionName,
                                    targetVersionCode = versionCode
                                )
                            )
                            return
                        }

                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read

                        val pct = if (totalBytes > 0L) {
                            ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                        } else {
                            0
                        }

                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUiUpdateMs >= 350L || (pct != lastPct && pct % 2 == 0)) {
                            lastUiUpdateMs = now
                            lastPct = pct
                            publishState(
                                DownloadState(
                                    status = DownloadStatus.DOWNLOADING,
                                    progress = pct,
                                    downloadedBytes = downloaded,
                                    totalBytes = totalBytes,
                                    targetVersion = versionName,
                                    targetVersionCode = versionCode
                                )
                            )
                            notificationManager.notify(
                                NOTIF_ID_PROGRESS,
                                buildProgressNotification(
                                    versionName = versionName,
                                    progress = pct,
                                    indeterminate = totalBytes <= 0L
                                )
                            )
                        }
                    }
                    output.flush()
                }
            }

            if (isCancelled.get()) {
                tempFile.delete()
                publishState(
                    DownloadState(
                        status = DownloadStatus.CANCELLED,
                        targetVersion = versionName,
                        targetVersionCode = versionCode
                    )
                )
                return
            }

            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }

            UpdateManager.cleanOldApks(this, keepFileName = finalFile.name)
            prefs.saveDownloadedApk(
                path = finalFile.absolutePath,
                versionName = versionName,
                versionCode = versionCode,
                pendingAutoInstall = true
            )

            publishState(
                DownloadState(
                    status = DownloadStatus.COMPLETED,
                    progress = 100,
                    downloadedBytes = finalFile.length(),
                    totalBytes = finalFile.length(),
                    targetVersion = versionName,
                    targetVersionCode = versionCode,
                    apkPath = finalFile.absolutePath
                )
            )

            postCompletedNotification(versionName, finalFile)

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                val status = ApkInstaller.tryAutoInstallOnce(this, finalFile, versionCode)
                if (status == ApkInstaller.InstallLaunchStatus.LAUNCHED) {
                    prefs.pendingAutoInstall = false
                }
            }
        } catch (e: Exception) {
            tempFile.delete()
            publishState(
                DownloadState(
                    status = DownloadStatus.FAILED,
                    targetVersion = versionName,
                    targetVersionCode = versionCode,
                    errorMessage = e.localizedMessage ?: getString(R.string.updater_err_download_failed)
                )
            )
            postFailedNotification(versionName)
        } finally {
            conn?.disconnect()
            releaseLocks()
            isRunning.set(false)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun openConnectionWithRedirects(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = 20_000
                readTimeout = 30_000
                useCaches = false
                setRequestProperty("User-Agent", "MTKLauncher/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Pautan ubah hala (redirect) kosong.")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Terlalu banyak ubah hala pautan muat turun.")
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "MTKLauncher:ApkDownloadWakeLock"
            ).apply {
                setReferenceCounted(false)
                acquire(15 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }

        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "MTKLauncher:ApkDownloadWifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        }
        wakeLock = null

        try {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.updater_notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.updater_notif_channel_desc)
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildProgressNotification(
        versionName: String,
        progress: Int,
        indeterminate: Boolean
    ): Notification {
        val cancelIntent = Intent(this, ApkDownloadService::class.java).apply {
            action = ACTION_CANCEL
        }
        val cancelPending = PendingIntent.getService(
            this,
            NOTIF_ID_PROGRESS,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val contentText = if (indeterminate) {
            getString(R.string.updater_notif_downloading_indeterminate, versionName)
        } else {
            getString(R.string.updater_notif_downloading_pct, versionName, progress)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, indeterminate)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.btn_cancel),
                cancelPending
            )
            .build()
    }

    private fun postCompletedNotification(versionName: String, apkFile: File) {
        val installIntent = ApkInstaller.buildInstallIntent(this, apkFile)
        val pendingInstall = PendingIntent.getActivity(
            this,
            NOTIF_ID_COMPLETE,
            installIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(getString(R.string.updater_notif_done_title, versionName))
            .setContentText(getString(R.string.updater_notif_done_text))
            .setAutoCancel(true)
            .setContentIntent(pendingInstall)
            .build()

        notificationManager.notify(NOTIF_ID_COMPLETE, notif)
    }

    private fun postFailedNotification(versionName: String) {
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(getString(R.string.updater_notif_fail_title, versionName))
            .setContentText(getString(R.string.updater_notif_fail_text))
            .setAutoCancel(true)
            .build()

        notificationManager.notify(NOTIF_ID_COMPLETE, notif)
    }

    override fun onDestroy() {
        isCancelled.set(true)
        releaseLocks()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "mtk_updater_channel"
        private const val NOTIF_ID_PROGRESS = 3001
        private const val NOTIF_ID_COMPLETE = 3002

        private const val ACTION_START = "com.muzrc.mtklauncher.action.START_DOWNLOAD"
        private const val ACTION_CANCEL = "com.muzrc.mtklauncher.action.CANCEL_DOWNLOAD"
        private const val EXTRA_URL = "extra_download_url"
        private const val EXTRA_VERSION_NAME = "extra_version_name"
        private const val EXTRA_VERSION_CODE = "extra_version_code"

        private val mainHandler = Handler(Looper.getMainLooper())
        private val listeners = CopyOnWriteArraySet<(DownloadState) -> Unit>()

        @Volatile
        var currentState: DownloadState = DownloadState()
            private set

        fun addListener(listener: (DownloadState) -> Unit) {
            listeners.add(listener)
            val snapshot = currentState
            mainHandler.post { listener(snapshot) }
        }

        fun removeListener(listener: (DownloadState) -> Unit) {
            listeners.remove(listener)
        }

        private fun publishState(state: DownloadState) {
            currentState = state
            mainHandler.post {
                for (listener in listeners) {
                    listener(state)
                }
            }
        }

        fun startDownload(context: Context, info: UpdateInfo) {
            val intent = Intent(context, ApkDownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_URL, info.downloadUrl)
                putExtra(EXTRA_VERSION_NAME, info.latestVersion)
                putExtra(EXTRA_VERSION_CODE, info.versionCode)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancelDownload(context: Context) {
            val intent = Intent(context, ApkDownloadService::class.java).apply {
                action = ACTION_CANCEL
            }
            context.startService(intent)
        }
    }
}
