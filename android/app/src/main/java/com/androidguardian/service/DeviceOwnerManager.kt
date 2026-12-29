package com.androidguardian.service

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.util.Log
import com.androidguardian.data.GuardianState

data class ExpectedEnforcementPlan(
    val uninstallBlocked: Boolean,
    val userRestrictionsToAdd: Set<String>,
    val userRestrictionsToClear: Set<String>,
    val privateDnsHost: String?,
    val suspendBlockedPackages: Boolean,
    val chromeUrlBlocklist: List<String>
)

data class DeviceOwnerStatus(
    val isDeviceOwner: Boolean,
    val isAdminActive: Boolean,
    val uninstallBlocked: Boolean,
    val activeRestrictions: Set<String>,
    val privateDnsHost: String?,
    val suspendedPackagesCount: Int,
    val chromeBlockedDomainsCount: Int,
    val writeSecureSettingsGranted: Boolean
)

/**
 * Pure JVM-testable Device Owner policy builder and debug-gate evaluator.
 */
object DeviceOwnerPolicy {
    const val CHROME_PACKAGE = "com.android.chrome"
    const val CHROME_URL_BLOCKLIST_KEY = "URLBlocklist"

    val CORE_USER_RESTRICTIONS: Set<String> = setOf(
        UserManager.DISALLOW_APPS_CONTROL,
        UserManager.DISALLOW_CONFIG_PRIVATE_DNS,
        UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
        UserManager.DISALLOW_SAFE_BOOT
    )

    val ALL_MANAGED_RESTRICTIONS: Set<String> = CORE_USER_RESTRICTIONS + setOf(
        UserManager.DISALLOW_DEBUGGING_FEATURES,
        UserManager.DISALLOW_FACTORY_RESET
    )

    fun buildChromeUrlBlocklist(
        blockedDomains: List<String>,
        blockedUrlPaths: List<String> = emptyList()
    ): List<String> {
        val normalized = LinkedHashSet<String>()
        for (raw in blockedDomains + blockedUrlPaths) {
            var s = raw.trim().lowercase()
            if (s.isEmpty()) continue
            s = s.removePrefix("https://").removePrefix("http://").trim().trimEnd('/')
            if (s.isNotEmpty() && !s.contains(Regex("\\s"))) {
                normalized.add(s)
            }
        }
        return normalized.toList()
    }

    fun computeEnforcementPlan(state: GuardianState, nowEpochSec: Long): ExpectedEnforcementPlan {
        if (state.isPaused(nowEpochSec)) {
            return ExpectedEnforcementPlan(
                uninstallBlocked = true,
                userRestrictionsToAdd = emptySet(),
                userRestrictionsToClear = ALL_MANAGED_RESTRICTIONS,
                privateDnsHost = null,
                suspendBlockedPackages = false,
                chromeUrlBlocklist = emptyList()
            )
        }

        val toAdd = LinkedHashSet(CORE_USER_RESTRICTIONS)
        val toClear = LinkedHashSet<String>()

        if (state.productionLockdownDebugging) {
            toAdd.add(UserManager.DISALLOW_DEBUGGING_FEATURES)
        } else {
            toClear.add(UserManager.DISALLOW_DEBUGGING_FEATURES)
        }

        if (state.productionLockdownFactoryReset) {
            toAdd.add(UserManager.DISALLOW_FACTORY_RESET)
        } else {
            toClear.add(UserManager.DISALLOW_FACTORY_RESET)
        }

        return ExpectedEnforcementPlan(
            uninstallBlocked = true,
            userRestrictionsToAdd = toAdd,
            userRestrictionsToClear = toClear,
            privateDnsHost = state.privateDnsFilterMode.host,
            suspendBlockedPackages = true,
            chromeUrlBlocklist = buildChromeUrlBlocklist(state.blockedDomains)
        )
    }

    fun isDevSkipAllowed(isDebugBuild: Boolean, coreFlag: Boolean): Boolean =
        isDebugBuild && coreFlag
}

/**
 * Wraps DevicePolicyManager + GuardianDeviceAdminReceiver for tamper-resistant
 * Device Owner enforcement and clean challenge-gated exit.
 */
class DeviceOwnerManager(private val context: Context) {
    private val dpm: DevicePolicyManager? =
        context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
    private val adminComponent = ComponentName(context, GuardianDeviceAdminReceiver::class.java)

    fun isDeviceOwner(): Boolean =
        runCatching { dpm?.isDeviceOwnerApp(context.packageName) == true }.getOrDefault(false)

    fun isAdminActive(): Boolean =
        runCatching { dpm?.isAdminActive(adminComponent) == true }.getOrDefault(false)

    fun hasWriteSecureSettings(): Boolean =
        runCatching {
            context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    fun applyEnforcement(state: GuardianState, nowEpochSec: Long): DeviceOwnerStatus {
        val manager = dpm
        if (manager == null || !isDeviceOwner()) {
            return readStatus(state)
        }

        val plan = DeviceOwnerPolicy.computeEnforcementPlan(state, nowEpochSec)

        runCatching {
            manager.setUninstallBlocked(adminComponent, context.packageName, plan.uninstallBlocked)
        }.onFailure { Log.w(TAG, "setUninstallBlocked failed", it) }

        for (restriction in plan.userRestrictionsToAdd) {
            if (restriction == UserManager.DISALLOW_CONFIG_PRIVATE_DNS && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                continue
            }
            runCatching {
                manager.addUserRestriction(adminComponent, restriction)
            }.onFailure { Log.w(TAG, "addUserRestriction($restriction) failed", it) }
        }

        for (restriction in plan.userRestrictionsToClear) {
            if (restriction == UserManager.DISALLOW_CONFIG_PRIVATE_DNS && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                continue
            }
            runCatching {
                manager.clearUserRestriction(adminComponent, restriction)
            }.onFailure { Log.w(TAG, "clearUserRestriction($restriction) failed", it) }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                @Suppress("DEPRECATION")
                if (plan.privateDnsHost != null) {
                    manager.setGlobalPrivateDnsModeSpecifiedHost(adminComponent, plan.privateDnsHost)
                } else {
                    manager.setGlobalPrivateDnsModeOpportunistic(adminComponent)
                }
            }.onFailure { Log.w(TAG, "setGlobalPrivateDnsMode failed", it) }
        }

        val targetPackages = state.blockedPackages
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != context.packageName }
            .distinct()
            .toTypedArray()

        if (targetPackages.isNotEmpty()) {
            runCatching {
                manager.setPackagesSuspended(adminComponent, targetPackages, plan.suspendBlockedPackages)
            }.onFailure { Log.w(TAG, "setPackagesSuspended(${plan.suspendBlockedPackages}) failed", it) }
        }

        runCatching {
            val chromeBundle = Bundle().apply {
                if (plan.chromeUrlBlocklist.isNotEmpty()) {
                    putStringArray(
                        DeviceOwnerPolicy.CHROME_URL_BLOCKLIST_KEY,
                        plan.chromeUrlBlocklist.toTypedArray()
                    )
                }
            }
            manager.setApplicationRestrictions(
                adminComponent,
                DeviceOwnerPolicy.CHROME_PACKAGE,
                chromeBundle
            )
        }.onFailure { Log.w(TAG, "setApplicationRestrictions(Chrome) failed", it) }

        return readStatus(state)
    }

    /**
     * Cleanly clears all Device Owner restrictions, restores Private DNS & suspended packages,
     * unblocks uninstall, and exits Device Owner using ONLY `clearDeviceOwnerApp`.
     * Never calls `removeActiveAdmin()` while Device Owner is active.
     */
    fun releaseDeviceOwnerAfterChallenge(blockedPackages: List<String>): Boolean {
        val manager = dpm ?: return false
        if (!isDeviceOwner()) return false

        for (restriction in DeviceOwnerPolicy.ALL_MANAGED_RESTRICTIONS) {
            if (restriction == UserManager.DISALLOW_CONFIG_PRIVATE_DNS && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                continue
            }
            runCatching {
                manager.clearUserRestriction(adminComponent, restriction)
            }.onFailure { Log.w(TAG, "clearUserRestriction($restriction) on release failed", it) }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                @Suppress("DEPRECATION")
                manager.setGlobalPrivateDnsModeOpportunistic(adminComponent)
            }.onFailure { Log.w(TAG, "setGlobalPrivateDnsModeOpportunistic failed", it) }
        }

        val targetPackages = blockedPackages
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != context.packageName }
            .distinct()
            .toTypedArray()
        if (targetPackages.isNotEmpty()) {
            runCatching {
                manager.setPackagesSuspended(adminComponent, targetPackages, false)
            }.onFailure { Log.w(TAG, "setPackagesSuspended(false) on release failed", it) }
        }

        runCatching {
            manager.setApplicationRestrictions(
                adminComponent,
                DeviceOwnerPolicy.CHROME_PACKAGE,
                Bundle()
            )
        }.onFailure { Log.w(TAG, "clear Chrome restrictions on release failed", it) }

        runCatching {
            manager.setUninstallBlocked(adminComponent, context.packageName, false)
        }.onFailure { Log.w(TAG, "setUninstallBlocked(false) on release failed", it) }

        runCatching {
            @Suppress("DEPRECATION")
            manager.clearDeviceOwnerApp(context.packageName)
        }.onFailure { Log.w(TAG, "clearDeviceOwnerApp failed", it) }

        return !isDeviceOwner()
    }

    fun readStatus(state: GuardianState): DeviceOwnerStatus {
        val manager = dpm
        val owner = isDeviceOwner()
        val adminActive = isAdminActive()
        val writeSecure = hasWriteSecureSettings()

        if (manager == null || !owner) {
            return DeviceOwnerStatus(
                isDeviceOwner = false,
                isAdminActive = adminActive,
                uninstallBlocked = false,
                activeRestrictions = emptySet(),
                privateDnsHost = null,
                suspendedPackagesCount = 0,
                chromeBlockedDomainsCount = 0,
                writeSecureSettingsGranted = writeSecure
            )
        }

        val uninstallBlocked = runCatching {
            manager.isUninstallBlocked(adminComponent, context.packageName)
        }.getOrDefault(false)

        val restrictionsBundle = runCatching {
            manager.getUserRestrictions(adminComponent)
        }.getOrNull()
        val activeRestrictions = DeviceOwnerPolicy.ALL_MANAGED_RESTRICTIONS
            .filter { restrictionsBundle?.getBoolean(it, false) == true }
            .toSet()

        val privateDnsHost = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                @Suppress("DEPRECATION")
                manager.getGlobalPrivateDnsHost(adminComponent)
            }.getOrNull()
        } else {
            null
        }

        val suspendedCount = state.blockedPackages.count { pkg ->
            runCatching { manager.isPackageSuspended(adminComponent, pkg) }.getOrDefault(false)
        }

        val chromeCount = runCatching {
            manager.getApplicationRestrictions(adminComponent, DeviceOwnerPolicy.CHROME_PACKAGE)
                .getStringArray(DeviceOwnerPolicy.CHROME_URL_BLOCKLIST_KEY)?.size ?: 0
        }.getOrDefault(0)

        return DeviceOwnerStatus(
            isDeviceOwner = true,
            isAdminActive = adminActive,
            uninstallBlocked = uninstallBlocked,
            activeRestrictions = activeRestrictions,
            privateDnsHost = privateDnsHost,
            suspendedPackagesCount = suspendedCount,
            chromeBlockedDomainsCount = chromeCount,
            writeSecureSettingsGranted = writeSecure
        )
    }

    companion object {
        private const val TAG = "DeviceOwnerManager"
    }
}
