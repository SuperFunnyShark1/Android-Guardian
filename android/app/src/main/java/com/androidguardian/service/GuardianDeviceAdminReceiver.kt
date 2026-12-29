package com.androidguardian.service

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import com.androidguardian.data.GuardianRepository

/**
 * Device Admin / Device Owner receiver for tamper-resistant Android Guardian enforcement.
 * No destructive wipe, lock, or password policies are declared.
 */
class GuardianDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == DevicePolicyManager.ACTION_DEVICE_OWNER_CHANGED) {
            Log.i(TAG, "ACTION_DEVICE_OWNER_CHANGED received; syncing enforcement & self-heal")
            val appCtx = context.applicationContext
            val repo = GuardianRepository.getInstance(appCtx)
            repo.syncDeviceOwnerEnforcementAsync()
            AccessibilitySelfHealer.attemptSelfHeal(
                appCtx,
                repo.state.value,
                System.currentTimeMillis() / 1000L
            )
        }
    }

    override fun onEnabled(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        val repo = GuardianRepository.getInstance(appCtx)
        repo.syncDeviceOwnerEnforcementAsync()
        val msg = if (repo.refreshDeviceOwnerStatus().isDeviceOwner) {
            "Android Guardian Device Owner enforcement active."
        } else {
            "Android Guardian Device Admin enabled."
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        GuardianRepository.getInstance(context.applicationContext).syncDeviceOwnerEnforcementAsync()
    }

    override fun onDisabled(context: Context, intent: Intent) {
        GuardianRepository.getInstance(context.applicationContext).refreshDeviceOwnerStatus()
        Toast.makeText(context, "Android Guardian admin disabled.", Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TAG = "GuardianDeviceAdminRcvr"
    }
}
