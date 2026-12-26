package com.muzrc.mtklauncher.data

import android.content.Context
import android.content.SharedPreferences

class LauncherPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isDarkTheme: Boolean
        get() = prefs.getBoolean(KEY_DARK_THEME, true)
        set(value) = prefs.edit().putBoolean(KEY_DARK_THEME, value).apply()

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
        private const val KEY_DARK_THEME = "is_dark_theme"
        private const val KEY_WHITELIST = "whitelisted_packages"

        val DEFAULT_WHITELIST: Set<String> = setOf(
            "com.google.android.apps.youtube.kids",
            "com.muzrc.caturmy",
            "my.muzrc.asphaltoutlaw",
            "com.muz.banksoalan",
            "com.muzrc.unscripted",
            "com.muz.omnikit",
            "com.openai.chatgpt"
        )
    }
}
