package com.muzrc.mtklauncher.security

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import com.muzrc.mtklauncher.data.LauncherPrefs

class MtkDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        val prefs = LauncherPrefs(context)
        DeviceOwnerManager.syncPoliciesIfDeviceOwner(context, prefs)
    }

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        super.onProfileProvisioningComplete(context, intent)
        val prefs = LauncherPrefs(context)
        DeviceOwnerManager.syncPoliciesIfDeviceOwner(context, prefs)
    }
}
