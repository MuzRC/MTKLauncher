package com.muzrc.mtklauncher.updater

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.pm.PackageInfoCompat
import com.muzrc.mtklauncher.BuildConfig
import com.muzrc.mtklauncher.data.LauncherPrefs
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class UpdateManager(
    private val context: Context,
    private val prefs: LauncherPrefs
) {

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun checkForUpdate(onResult: (UpdateCheckResult) -> Unit) {
        executor.execute {
            val result = fetchUpdateInfoSync()
            mainHandler.post {
                onResult(result)
            }
        }
    }

    private fun fetchUpdateInfoSync(): UpdateCheckResult {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("$VERSION_JSON_URL?t=${System.currentTimeMillis()}")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 15_000
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "MTKLauncher/${BuildConfig.VERSION_NAME}")
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                return UpdateCheckResult.Error("Pelayan GitHub memulangkan ralat HTTP $code.")
            }

            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)

            val latestVersion = json.optString("latestVersion", "").trim()
            val versionCode = json.optInt("versionCode", 0)
            val releaseNotes = json.optString("releaseNotes", "").trim()
            val downloadUrl = json.optString("downloadUrl", "").trim()

            if (latestVersion.isEmpty() || versionCode <= 0 || downloadUrl.isEmpty()) {
                return UpdateCheckResult.Error("Format version.json tidak sah.")
            }

            if (versionCode > BuildConfig.VERSION_CODE) {
                UpdateCheckResult.UpdateAvailable(
                    UpdateInfo(
                        latestVersion = latestVersion,
                        versionCode = versionCode,
                        releaseNotes = releaseNotes,
                        downloadUrl = downloadUrl
                    )
                )
            } else {
                UpdateCheckResult.UpToDate(
                    currentVersion = BuildConfig.VERSION_NAME,
                    currentCode = BuildConfig.VERSION_CODE
                )
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error("Gagal menyemak kemaskini: ${e.localizedMessage ?: "Tiada sambungan internet"}")
        } finally {
            conn?.disconnect()
        }
    }

    fun getValidSavedApk(): SavedApkInfo? {
        val path = prefs.savedApkPath ?: return null
        val file = File(path)
        if (!file.exists() || file.length() <= 0L) {
            prefs.clearSavedApk()
            return null
        }

        val archiveInfo = readPackageArchiveInfo(file.absolutePath)
        if (archiveInfo == null || archiveInfo.packageName != context.packageName) {
            file.delete()
            prefs.clearSavedApk()
            return null
        }

        val apkCode = PackageInfoCompat.getLongVersionCode(archiveInfo).toInt()
        if (apkCode <= BuildConfig.VERSION_CODE) {
            // APK lama sudah terpasang, bersihkan ruang storan
            file.delete()
            prefs.clearSavedApk()
            return null
        }

        val verName = archiveInfo.versionName?.takeIf { it.isNotBlank() }
            ?: prefs.savedApkVersion
            ?: apkCode.toString()

        return SavedApkInfo(
            filePath = file.absolutePath,
            versionName = verName,
            versionCode = apkCode
        )
    }

    private fun readPackageArchiveInfo(apkPath: String) = try {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkPath, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkPath, 0)
        }
    } catch (_: Exception) {
        null
    }

    fun shutdown() {
        executor.shutdownNow()
    }

    companion object {
        const val VERSION_JSON_URL =
            "https://raw.githubusercontent.com/MuzRC/MTKLauncher/main/version.json"

        fun getUpdatesDir(context: Context): File {
            val dir = File(context.filesDir, "updates")
            if (!dir.exists()) {
                dir.mkdirs()
            }
            return dir
        }

        fun cleanOldApks(context: Context, keepFileName: String? = null) {
            val dir = getUpdatesDir(context)
            dir.listFiles()?.forEach { f ->
                if (keepFileName == null || f.name != keepFileName) {
                    f.delete()
                }
            }
        }
    }
}
