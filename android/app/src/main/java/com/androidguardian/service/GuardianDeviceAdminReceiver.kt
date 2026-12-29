package com.androidguardian.service

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.androidguardian.data.GuardianRepository

/**
 * Device Admin / Device Owner receiver for tamper-resistant Android Guardian enforcement.
 * No destructive wipe, lock, or password policies are declared.
 */
class GuardianDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        val repo = GuardianRepository.getInstance(context.applicationContext)
        val status = repo.syncDeviceOwnerEnforcement()
        val msg = if (status.isDeviceOwner) {
            "Android Guardian Device Owner enforcement active."
        } else {
            "Android Guardian Device Admin enabled."
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        GuardianRepository.getInstance(context.applicationContext).syncDeviceOwnerEnforcement()
    }

    override fun onDisabled(context: Context, intent: Intent) {
        GuardianRepository.getInstance(context.applicationContext).refreshDeviceOwnerStatus()
        Toast.makeText(context, "Android Guardian admin disabled.", Toast.LENGTH_SHORT).show()
    }
}
