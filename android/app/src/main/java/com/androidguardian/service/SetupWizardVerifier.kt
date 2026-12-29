package com.androidguardian.service

import android.content.Context
import com.androidguardian.data.GuardianRepository
import com.androidguardian.data.GuardianState
import com.androidguardian.data.PrivateDnsFilterMode

data class SetupStepCheck(
    val accessibilityVerified: Boolean = false,
    val notificationAccessVerified: Boolean = false,
    val batteryUnrestrictedVerified: Boolean = false,
    val privateDnsVerified: Boolean = false,
    val currentPrivateDnsMode: String? = null,
    val currentPrivateDnsHost: String? = null,
    val privateDnsAutoManagedByDeviceOwner: Boolean = false
) {
    val completedCount: Int
        get() = listOf(
            accessibilityVerified,
            notificationAccessVerified,
            batteryUnrestrictedVerified,
            privateDnsVerified
        ).count { it }

    val totalSteps: Int
        get() = 4

    val allVerified: Boolean
        get() = completedCount == totalSteps

    val nextPendingStepIndex: Int?
        get() = when {
            !accessibilityVerified -> 0
            !notificationAccessVerified -> 1
            !batteryUnrestrictedVerified -> 2
            !privateDnsVerified -> 3
            else -> null
        }
}

/**
 * Pure JVM-testable + runtime verifier for the 4-step Setup Wizard.
 * Tamper Guard only arms after all 4 steps are verified.
 */
object SetupWizardVerifier {
    val ACCEPTED_PRIVATE_DNS_HOSTS: Set<String> =
        PrivateDnsFilterMode.entries.map { it.host.lowercase() }.toSet()

    fun isPrivateDnsConfigured(
        expectedHost: String,
        systemMode: String?,
        systemSpecifier: String?,
        deviceOwnerEnforced: Boolean
    ): Boolean {
        if (deviceOwnerEnforced) return true
        val modeNorm = systemMode?.trim()?.lowercase().orEmpty()
        if (modeNorm != "hostname") return false
        val hostNorm = systemSpecifier?.trim()?.lowercase().orEmpty()
        if (hostNorm.isEmpty()) return false
        return hostNorm == expectedHost.trim().lowercase() || hostNorm in ACCEPTED_PRIVATE_DNS_HOSTS
    }

    fun evaluate(
        accessibilityReady: Boolean,
        notificationAccessReady: Boolean,
        batteryUnrestrictedReady: Boolean,
        expectedPrivateDnsHost: String,
        systemPrivateDnsMode: String?,
        systemPrivateDnsSpecifier: String?,
        deviceOwnerPrivateDnsEnforced: Boolean
    ): SetupStepCheck {
        val dnsOk = isPrivateDnsConfigured(
            expectedHost = expectedPrivateDnsHost,
            systemMode = systemPrivateDnsMode,
            systemSpecifier = systemPrivateDnsSpecifier,
            deviceOwnerEnforced = deviceOwnerPrivateDnsEnforced
        )
        return SetupStepCheck(
            accessibilityVerified = accessibilityReady,
            notificationAccessVerified = notificationAccessReady,
            batteryUnrestrictedVerified = batteryUnrestrictedReady,
            privateDnsVerified = dnsOk,
            currentPrivateDnsMode = systemPrivateDnsMode?.trim()?.takeIf { it.isNotEmpty() },
            currentPrivateDnsHost = systemPrivateDnsSpecifier?.trim()?.takeIf { it.isNotEmpty() },
            privateDnsAutoManagedByDeviceOwner = deviceOwnerPrivateDnsEnforced
        )
    }

    fun canArmTamperGuard(check: SetupStepCheck): Boolean = check.allVerified

    fun evaluateRuntime(
        context: Context,
        state: GuardianState,
        deviceOwnerStatus: DeviceOwnerStatus,
        accessibilityConnected: Boolean,
        notificationListenerConnected: Boolean
    ): SetupStepCheck {
        val accReady = accessibilityConnected || GuardianRepository.isAccessibilityServiceEnabled(context)
        val notifReady = notificationListenerConnected || GuardianRepository.isNotificationListenerEnabled(context)
        val batteryReady = GuardianRepository.isBatteryOptimizationIgnored(context)
        val (sysMode, sysHost) = GuardianRepository.readSystemPrivateDns(context)
        val doDnsEnforced = deviceOwnerStatus.isDeviceOwner &&
            deviceOwnerStatus.isAdminActive &&
            DeviceOwnerPolicy.isPrivateDnsEnforced(
                mode = deviceOwnerStatus.privateDnsMode,
                host = deviceOwnerStatus.privateDnsHost,
                expectedHost = state.privateDnsFilterMode.host,
                restrictions = deviceOwnerStatus.activeRestrictions
            )
        val effectiveHost = sysHost?.takeIf { it.isNotBlank() } ?: deviceOwnerStatus.privateDnsHost
        val effectiveMode = sysMode?.takeIf { it.isNotBlank() }
            ?: if (doDnsEnforced) "hostname" else null

        return evaluate(
            accessibilityReady = accReady,
            notificationAccessReady = notifReady,
            batteryUnrestrictedReady = batteryReady,
            expectedPrivateDnsHost = state.privateDnsFilterMode.host,
            systemPrivateDnsMode = effectiveMode,
            systemPrivateDnsSpecifier = effectiveHost,
            deviceOwnerPrivateDnsEnforced = doDnsEnforced
        )
    }
}
