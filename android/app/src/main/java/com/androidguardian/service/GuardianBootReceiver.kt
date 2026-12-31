package com.androidguardian.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log
import com.androidguardian.alarm.scheduler.AlarmSystemReceiver
import com.androidguardian.data.GuardianRepository

/**
 * Re-applies Direct-Boot alarm recovery/rescheduling immediately (even before unlock)
 * and re-applies Device Owner enforcement and WRITE_SECURE_SETTINGS Accessibility self-heal
 * on boot, user unlock, and app update without touching CE storage during Direct Boot.
 */
class GuardianBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in HANDLED_ACTIONS) return

        val appCtx = context.applicationContext
        val userManager = appCtx.getSystemService(Context.USER_SERVICE) as? UserManager
        val isUnlocked = runCatching { userManager?.isUserUnlocked == true }.getOrDefault(false)

        val pendingResult = goAsync()
        Thread {
            try {
                // Always run Direct-Boot-safe alarm recovery & rescheduling even before first unlock
                AlarmSystemReceiver.recoverAndReschedule(appCtx, action)

                if (!isUnlocked) {
                    Log.i(
                        TAG,
                        "Processed Direct Boot alarm sync for $action while CE locked; deferring CE policy sync until USER_UNLOCKED"
                    )
                    return@Thread
                }

                val repo = GuardianRepository.getInstance(appCtx)
                repo.refreshFromDisk()
                val nowSec = repo.effectiveNowEpochSec()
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
        }.start()
    }

    companion object {
        private const val TAG = "GuardianBootReceiver"
        private val HANDLED_ACTIONS = setOf(
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_USER_UNLOCKED,
            Intent.ACTION_MY_PACKAGE_REPLACED
        )
    }
}
