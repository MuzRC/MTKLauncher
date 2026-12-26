package com.muzrc.mtklauncher.updater

data class UpdateInfo(
    val latestVersion: String,
    val versionCode: Int,
    val releaseNotes: String,
    val downloadUrl: String
)

sealed class UpdateCheckResult {
    data class UpToDate(val currentVersion: String, val currentCode: Int) : UpdateCheckResult()
    data class UpdateAvailable(val info: UpdateInfo) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

enum class DownloadStatus {
    IDLE,
    DOWNLOADING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class DownloadState(
    val status: DownloadStatus = DownloadStatus.IDLE,
    val progress: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val targetVersion: String = "",
    val targetVersionCode: Int = 0,
    val apkPath: String? = null,
    val errorMessage: String? = null
)

data class SavedApkInfo(
    val filePath: String,
    val versionName: String,
    val versionCode: Int
)
