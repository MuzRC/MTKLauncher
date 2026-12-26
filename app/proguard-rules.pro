# ============================================================
# MTKLauncher R8 / ProGuard Rules
# Sasaran: Tablet ZMX XT30J (MT6750, Android 8.0+)
# ============================================================

# Kekalkan atribut penting dan nombor baris untuk log nyahpepijat
-keepattributes *Annotation*,SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Kekalkan BuildConfig (semakan versi In-App Updater & paparan Panel Admin)
-keep class com.muzrc.mtklauncher.BuildConfig { *; }

# Kekalkan komponen Android Manifest kritikal (Launcher, Admin, Device Owner, Direct Boot, Jadual, Updater)
-keep public class com.muzrc.mtklauncher.MainActivity { *; }
-keep public class com.muzrc.mtklauncher.AdminActivity { *; }
-keep public class com.muzrc.mtklauncher.security.MtkDeviceAdminReceiver { *; }
-keep public class com.muzrc.mtklauncher.security.BootPolicyReceiver { *; }
-keep public class com.muzrc.mtklauncher.security.ScheduleAlarmReceiver { *; }
-keep public class com.muzrc.mtklauncher.updater.ApkDownloadService { *; }

# Kekalkan kelas ViewBinding yang dijana automatik
-keep class com.muzrc.mtklauncher.databinding.** { *; }

# Kekalkan enum dan model data In-App Updater
-keep class com.muzrc.mtklauncher.updater.DownloadStatus { *; }
-keep class com.muzrc.mtklauncher.updater.UpdateInfo { *; }
-keep class com.muzrc.mtklauncher.updater.SavedApkInfo { *; }
-keep class com.muzrc.mtklauncher.updater.DownloadState { *; }

# Kekalkan FileProvider untuk pemasangan APK automatik
-keep class androidx.core.content.FileProvider { *; }

# Elakkan amaran tidak relevan daripada kebergantungan pilihan AndroidX
-dontwarn kotlinx.coroutines.**
