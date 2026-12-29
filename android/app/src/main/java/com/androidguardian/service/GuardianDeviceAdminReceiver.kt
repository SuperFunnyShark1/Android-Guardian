package com.androidguardian.service

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * Minimal opt-in Device Admin receiver strictly for uninstall-friction (OFF by default).
 * No wipe, lock, or password policies are declared.
 */
class GuardianDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        Toast.makeText(context, "Android Guardian uninstall friction enabled.", Toast.LENGTH_SHORT).show()
    }

    override fun onDisabled(context: Context, intent: Intent) {
        Toast.makeText(context, "Android Guardian uninstall friction disabled.", Toast.LENGTH_SHORT).show()
    }
}
