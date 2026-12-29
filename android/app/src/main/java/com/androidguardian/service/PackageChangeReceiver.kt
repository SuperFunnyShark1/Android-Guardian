package com.androidguardian.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.androidguardian.data.GuardianRepository
import java.util.concurrent.Executors

/**
 * Invalidates the YouTube alternative scan cache and re-applies Device Owner suspension
 * immediately whenever a package is installed or updated (catching sideloaded ReVanced/NewPipe APKs).
 */
class PackageChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_PACKAGE_ADDED && action != Intent.ACTION_PACKAGE_REPLACED) return
        val pkg = intent.data?.schemeSpecificPart
        val appCtx = context.applicationContext
        val pendingResult = goAsync()
        executor.execute {
            try {
                val repo = GuardianRepository.getInstance(appCtx)
                val scan = repo.refreshYoutubeBypassScan()
                repo.syncDeviceOwnerEnforcement()
                Log.i(TAG, "Processed $action for $pkg (autoBlocked=${scan.autoBlockedPackages.size})")
            } catch (t: Throwable) {
                Log.w(TAG, "Failed handling $action for $pkg", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "PackageChangeReceiver"
        private val executor = Executors.newSingleThreadExecutor()
    }
}
