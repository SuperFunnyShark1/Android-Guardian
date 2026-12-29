package com.androidguardian.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log
import com.androidguardian.data.GuardianRepository
import java.util.concurrent.Executors

/**
 * Re-applies Device Owner enforcement and WRITE_SECURE_SETTINGS Accessibility self-heal
 * on boot, user unlock, and app update without touching CE storage during Direct Boot.
 */
class GuardianBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in HANDLED_ACTIONS) return

        val appCtx = context.applicationContext
        val userManager = appCtx.getSystemService(Context.USER_SERVICE) as? UserManager
        val isUnlocked = runCatching { userManager?.isUserUnlocked == true }.getOrDefault(false)

        if (!isUnlocked) {
            Log.i(TAG, "Received $action while CE storage locked; deferring policy sync until USER_UNLOCKED/BOOT_COMPLETED")
            return
        }

        val pendingResult = goAsync()
        executor.execute {
            try {
                val repo = GuardianRepository.getInstance(appCtx)
                val nowSec = System.currentTimeMillis() / 1000L
                val status = repo.syncDeviceOwnerEnforcement(nowSec)
                val healResult = AccessibilitySelfHealer.attemptSelfHeal(
                    context = appCtx,
                    state = repo.state.value,
                    nowEpochSec = nowSec
                )
                Log.i(
                    TAG,
                    "Processed $action: owner=${status.isDeviceOwner} " +
                        "restrictions=${status.activeRestrictions.size} " +
                        "dns=${status.privateDnsStatusText} selfHeal=$healResult"
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Failed handling $action", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "GuardianBootReceiver"
        private val executor = Executors.newSingleThreadExecutor()
        private val HANDLED_ACTIONS = setOf(
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_USER_UNLOCKED,
            Intent.ACTION_MY_PACKAGE_REPLACED
        )
    }
}
