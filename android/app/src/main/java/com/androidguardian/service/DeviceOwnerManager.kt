package com.androidguardian.service

import android.Manifest
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.util.Log
import com.androidguardian.alarm.data.MorningFocusLockManager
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
    val writeSecureSettingsGranted: Boolean,
    val privateDnsMode: Int = DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN,
    val lastPrivateDnsResultCode: Int? = null,
    val privateDnsStatusText: String = "Off"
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
        blockedUrlPaths: List<String> = emptyList(),
        youtubeProxyDomains: List<String> = emptyList(),
        hiddenDefaultUrlPaths: List<String> = emptyList()
    ): List<String> {
        val normalized = LinkedHashSet<String>()
        for (raw in blockedDomains + blockedUrlPaths + youtubeProxyDomains + hiddenDefaultUrlPaths) {
            var s = raw.trim().lowercase()
            if (s.isEmpty()) continue
            s = s.removePrefix("https://").removePrefix("http://").trim().trimEnd('/')
            if (s.isNotEmpty() && !s.contains(Regex("\\s"))) {
                normalized.add(s)
            }
        }
        return normalized.toList()
    }

    fun computeEnforcementPlan(
        state: GuardianState,
        nowEpochSec: Long,
        youtubeProxyDomains: List<String> = emptyList(),
        hiddenDefaultUrlPaths: List<String> = emptyList(),
        morningFocusLockActive: Boolean = false
    ): ExpectedEnforcementPlan {
        val isPaused = state.isPaused(nowEpochSec)
        val effectiveYoutubeGuard = state.youtubeGuardEnabled && !isPaused
        val effectiveMorningFocus = morningFocusLockActive && !isPaused

        val toAdd = LinkedHashSet(CORE_USER_RESTRICTIONS)
        val toClear = LinkedHashSet<String>()

        if (!state.setupCompleted) {
            toAdd.remove(UserManager.DISALLOW_APPS_CONTROL)
            toClear.add(UserManager.DISALLOW_APPS_CONTROL)
        }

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

        val effectiveProxies = if (effectiveYoutubeGuard) youtubeProxyDomains else emptyList()
        val extraMorningDomains = if (effectiveMorningFocus) {
            MorningFocusLockManager.MORNING_LOCK_CHROME_DOMAINS
        } else {
            emptyList()
        }
        return ExpectedEnforcementPlan(
            uninstallBlocked = true,
            userRestrictionsToAdd = toAdd,
            userRestrictionsToClear = toClear,
            privateDnsHost = state.privateDnsFilterMode.host,
            suspendBlockedPackages = true,
            chromeUrlBlocklist = buildChromeUrlBlocklist(
                blockedDomains = state.blockedDomains + extraMorningDomains,
                blockedUrlPaths = state.blockedUrlPaths,
                youtubeProxyDomains = effectiveProxies,
                hiddenDefaultUrlPaths = hiddenDefaultUrlPaths
            )
        )
    }

    fun isDevSkipAllowed(isDebugBuild: Boolean, coreFlag: Boolean): Boolean =
        isDebugBuild && coreFlag

    fun describePrivateDnsResult(code: Int?): String = when (code) {
        null -> "Not attempted"
        DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR -> "OK (0)"
        DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING -> "Host not serving (1)"
        DevicePolicyManager.PRIVATE_DNS_SET_ERROR_FAILURE_SETTING -> "Failure setting (2)"
        else -> "Error ($code)"
    }

    fun describePrivateDnsMode(mode: Int): String = when (mode) {
        DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME -> "Strict Hostname"
        DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC -> "Opportunistic"
        DevicePolicyManager.PRIVATE_DNS_MODE_OFF -> "Off"
        else -> "Unknown"
    }

    fun isPrivateDnsEnforced(
        mode: Int,
        host: String?,
        expectedHost: String?,
        restrictions: Set<String>
    ): Boolean =
        UserManager.DISALLOW_CONFIG_PRIVATE_DNS in restrictions &&
            mode == DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME &&
            !host.isNullOrBlank() &&
            (expectedHost == null || host.equals(expectedHost, ignoreCase = true))
}

/**
 * Wraps DevicePolicyManager + GuardianDeviceAdminReceiver for tamper-resistant
 * Device Owner enforcement and clean challenge-gated exit.
 */
class DeviceOwnerManager(private val context: Context) {
    private val dpm: DevicePolicyManager? =
        context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
    private val connectivityManager: ConnectivityManager? =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val adminComponent = ComponentName(context, GuardianDeviceAdminReceiver::class.java)
    private val enforcementLock = Any()
    private val callbackLock = Any()

    @Volatile
    private var lastPrivateDnsResultCode: Int? = null

    @Volatile
    private var onNetworkAvailableForRetry: (() -> Unit)? = null

    private var registeredNetworkCallback: ConnectivityManager.NetworkCallback? = null

    fun setPrivateDnsRetryCallback(onRetry: () -> Unit) {
        onNetworkAvailableForRetry = onRetry
    }

    fun isDeviceOwner(): Boolean =
        runCatching { dpm?.isDeviceOwnerApp(context.packageName) == true }.getOrDefault(false)

    fun isAdminActive(): Boolean =
        runCatching { dpm?.isAdminActive(adminComponent) == true }.getOrDefault(false)

    fun hasWriteSecureSettings(): Boolean =
        runCatching {
            context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    fun applyEnforcement(
        state: GuardianState,
        nowEpochSec: Long,
        extraBlockedPackages: Set<String> = emptySet(),
        youtubeProxyDomains: List<String> = emptyList(),
        hiddenDefaultUrlPaths: List<String> = emptyList(),
        morningFocusLockActive: Boolean = false,
        extraMorningLockPackages: Set<String> = emptySet(),
        unsuspendMorningLockPackages: Set<String> = emptySet()
    ): DeviceOwnerStatus =
        synchronized(enforcementLock) {
            val manager = dpm
            val owner = isDeviceOwner()
            val adminActive = isAdminActive()
            if (manager == null || !owner || !adminActive) {
                if (owner && !adminActive) {
                    Log.w(
                        TAG,
                        "Split-brain state: isDeviceOwner=true but isAdminActive=false; cannot apply policies until admin is re-activated"
                    )
                }
                disarmPrivateDnsRetry()
                return@synchronized readStatus(state)
            }

            val plan = DeviceOwnerPolicy.computeEnforcementPlan(
                state = state,
                nowEpochSec = nowEpochSec,
                youtubeProxyDomains = youtubeProxyDomains,
                hiddenDefaultUrlPaths = hiddenDefaultUrlPaths,
                morningFocusLockActive = morningFocusLockActive
            )

            runCatching {
                manager.setUninstallBlocked(adminComponent, context.packageName, plan.uninstallBlocked)
            }.onFailure { Log.w(TAG, "setUninstallBlocked failed", it) }

            // Clear restrictions before updating Private DNS so DISALLOW_CONFIG_PRIVATE_DNS
            // does not block reconfiguring or releasing Private DNS mode.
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
                    val rc = if (plan.privateDnsHost != null) {
                        manager.setGlobalPrivateDnsModeSpecifiedHost(adminComponent, plan.privateDnsHost)
                    } else {
                        manager.setGlobalPrivateDnsModeOpportunistic(adminComponent)
                    }
                    lastPrivateDnsResultCode = rc
                    val targetLabel = plan.privateDnsHost ?: "opportunistic"
                    val rcDesc = DeviceOwnerPolicy.describePrivateDnsResult(rc)
                    if (rc == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
                        Log.i(TAG, "setGlobalPrivateDns($targetLabel) rc=$rc ($rcDesc)")
                        disarmPrivateDnsRetry()
                    } else {
                        Log.w(TAG, "setGlobalPrivateDns($targetLabel) rc=$rc ($rcDesc)")
                        if (plan.privateDnsHost != null) {
                            armPrivateDnsRetryIfNeeded()
                        } else {
                            disarmPrivateDnsRetry()
                        }
                    }
                }.onFailure {
                    Log.w(TAG, "setGlobalPrivateDnsMode threw exception", it)
                    if (plan.privateDnsHost != null) {
                        armPrivateDnsRetryIfNeeded()
                    }
                }
            }

            for (restriction in plan.userRestrictionsToAdd) {
                if (restriction == UserManager.DISALLOW_CONFIG_PRIVATE_DNS && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    continue
                }
                runCatching {
                    manager.addUserRestriction(adminComponent, restriction)
                }.onFailure { Log.w(TAG, "addUserRestriction($restriction) failed", it) }
            }

            val isPaused = state.isPaused(nowEpochSec)
            val effectiveYoutubeGuard = state.youtubeGuardEnabled && !isPaused
            val effectiveMorningFocus = morningFocusLockActive && !isPaused

            val basePackages = if (effectiveYoutubeGuard) {
                state.blockedPackages + extraBlockedPackages
            } else {
                state.blockedPackages
            }
            val effectivePackages = if (effectiveMorningFocus) {
                basePackages + extraMorningLockPackages
            } else {
                basePackages
            }
            val targetPackages = effectivePackages
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != context.packageName }
                .distinct()
                .toTypedArray()

            // If YouTube guard is paused or turned off, unsuspend extra bypass packages unless permanently blocked.
            if (!effectiveYoutubeGuard && extraBlockedPackages.isNotEmpty()) {
                val blockedLower = state.blockedPackages.map { it.trim().lowercase() }.toSet()
                val toUnsuspend = extraBlockedPackages
                    .map { it.trim() }
                    .filter {
                        it.isNotEmpty() &&
                            it.lowercase() !in blockedLower &&
                            (!effectiveMorningFocus || it !in extraMorningLockPackages) &&
                            it != context.packageName
                    }
                    .distinct()
                    .toTypedArray()
                if (toUnsuspend.isNotEmpty()) {
                    runCatching { manager.setPackagesSuspended(adminComponent, toUnsuspend, false) }
                }
            }

            // Unsuspend packages managed exclusively by Morning Focus Lock when paused or expired.
            if (!effectiveMorningFocus && unsuspendMorningLockPackages.isNotEmpty()) {
                val blockedLower = state.blockedPackages.map { it.trim().lowercase() }.toSet()
                val bypassLower = if (effectiveYoutubeGuard) {
                    extraBlockedPackages.map { it.trim().lowercase() }.toSet()
                } else {
                    emptySet()
                }
                val toUnsuspendMorning = unsuspendMorningLockPackages
                    .map { it.trim() }
                    .filter {
                        it.isNotEmpty() &&
                            it.lowercase() !in blockedLower &&
                            it.lowercase() !in bypassLower &&
                            it != context.packageName
                    }
                    .distinct()
                    .toTypedArray()
                if (toUnsuspendMorning.isNotEmpty()) {
                    runCatching { manager.setPackagesSuspended(adminComponent, toUnsuspendMorning, false) }
                }
            }

            if (targetPackages.isNotEmpty()) {
                runCatching {
                    val failedSuspend = manager.setPackagesSuspended(
                        adminComponent,
                        targetPackages,
                        plan.suspendBlockedPackages
                    )
                    Log.i(
                        TAG,
                        "setPackagesSuspended(suspend=${plan.suspendBlockedPackages}) targets=${targetPackages.size} failed=${failedSuspend?.size ?: 0}"
                    )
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

            val status = readStatus(state)
            Log.i(
                TAG,
                "applyEnforcement complete: owner=${status.isDeviceOwner} " +
                    "uninstallBlocked=${status.uninstallBlocked} " +
                    "restrictions=${status.activeRestrictions} " +
                    "dnsMode=${DeviceOwnerPolicy.describePrivateDnsMode(status.privateDnsMode)} " +
                    "dnsHost=${status.privateDnsHost} " +
                    "dnsRc=$lastPrivateDnsResultCode " +
                    "suspended=${status.suspendedPackagesCount} " +
                    "chromeRules=${status.chromeBlockedDomainsCount}"
            )
            status
        }

    /**
     * Cleanly clears all Device Owner restrictions, restores Private DNS & suspended packages,
     * unblocks uninstall, and exits Device Owner using ONLY `clearDeviceOwnerApp`.
     * Never calls `removeActiveAdmin()` while Device Owner is active.
     */
    fun releaseDeviceOwnerAfterChallenge(blockedPackages: List<String>): Boolean =
        synchronized(enforcementLock) {
            val manager = dpm ?: return@synchronized false
            if (!isDeviceOwner()) return@synchronized false

            disarmPrivateDnsRetry()
            lastPrivateDnsResultCode = null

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

            val targetPackages = (blockedPackages + MorningFocusLockManager.MORNING_LOCK_PACKAGES)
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
                manager.setLockTaskPackages(adminComponent, emptyArray())
            }.onFailure { Log.w(TAG, "clear setLockTaskPackages on release failed", it) }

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

            val released = !isDeviceOwner()
            Log.i(TAG, "releaseDeviceOwnerAfterChallenge: released=$released")
            released
        }

    /**
     * Releases Device Owner and/or removes non-owner Device Admin after passing the
     * authorized Uninstall challenge so Android's uninstall dialog proceeds cleanly.
     */
    fun releaseAllAfterAuthorizedChallenge(blockedPackages: List<String>): Boolean =
        synchronized(enforcementLock) {
            val manager = dpm ?: return@synchronized true
            if (isDeviceOwner()) {
                releaseDeviceOwnerAfterChallenge(blockedPackages)
            }
            if (isAdminActive()) {
                runCatching { manager.removeActiveAdmin(adminComponent) }
                    .onFailure { Log.w(TAG, "removeActiveAdmin failed during authorized uninstall", it) }
            }
            !isDeviceOwner() && !isAdminActive()
        }

    /**
     * Development-only helper for fast uninstall: clears Device Owner if active OR
     * removes non-owner Device Admin so Android's uninstall dialog proceeds immediately.
     */
    fun releaseAllForFastDevUninstall(blockedPackages: List<String>): Boolean =
        releaseAllAfterAuthorizedChallenge(blockedPackages)

    fun enterAlarmLockTask(activity: Activity, setupCompleted: Boolean): Boolean {
        val manager = dpm ?: return false
        if (!setupCompleted || !isDeviceOwner() || !isAdminActive()) return false
        return runCatching {
            manager.setLockTaskPackages(adminComponent, arrayOf(context.packageName))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                // Omit LOCK_TASK_FEATURE_GLOBAL_ACTIONS, Home, Overview, Notifications, and Keyguard
                // so the power menu and exits are suppressed cleanly during active ringing/challenges.
                manager.setLockTaskFeatures(adminComponent, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
            }
            activity.startLockTask()
            true
        }.getOrElse { err ->
            Log.w(TAG, "enterAlarmLockTask failed", err)
            false
        }
    }

    fun exitAlarmLockTask(activity: Activity?) {
        runCatching { activity?.stopLockTask() }
        val manager = dpm ?: return
        if (isDeviceOwner() && isAdminActive()) {
            runCatching { manager.setLockTaskPackages(adminComponent, emptyArray()) }
        }
    }

    fun readStatus(state: GuardianState): DeviceOwnerStatus {
        val manager = dpm
        val owner = isDeviceOwner()
        val adminActive = isAdminActive()
        val writeSecure = hasWriteSecureSettings()

        if (manager == null || !owner || !adminActive) {
            return DeviceOwnerStatus(
                isDeviceOwner = owner,
                isAdminActive = adminActive,
                uninstallBlocked = false,
                activeRestrictions = emptySet(),
                privateDnsHost = null,
                suspendedPackagesCount = 0,
                chromeBlockedDomainsCount = 0,
                writeSecureSettingsGranted = writeSecure,
                privateDnsMode = DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN,
                lastPrivateDnsResultCode = lastPrivateDnsResultCode,
                privateDnsStatusText = if (owner && !adminActive) "Admin inactive (re-provision)" else "Off"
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

        val privateDnsMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                @Suppress("DEPRECATION")
                manager.getGlobalPrivateDnsMode(adminComponent)
            }.getOrDefault(DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN)
        } else {
            DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN
        }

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

        val dnsResultCode = lastPrivateDnsResultCode
        val privateDnsStatusText = when {
            DeviceOwnerPolicy.isPrivateDnsEnforced(
                privateDnsMode,
                privateDnsHost,
                state.privateDnsFilterMode.host,
                activeRestrictions
            ) -> "Locked ($privateDnsHost)"
            dnsResultCode != null && dnsResultCode != DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR ->
                "Retry pending: ${DeviceOwnerPolicy.describePrivateDnsResult(dnsResultCode)}"
            else ->
                "${DeviceOwnerPolicy.describePrivateDnsMode(privateDnsMode)}${privateDnsHost?.let { " ($it)" }.orEmpty()}"
        }

        return DeviceOwnerStatus(
            isDeviceOwner = true,
            isAdminActive = adminActive,
            uninstallBlocked = uninstallBlocked,
            activeRestrictions = activeRestrictions,
            privateDnsHost = privateDnsHost,
            suspendedPackagesCount = suspendedCount,
            chromeBlockedDomainsCount = chromeCount,
            writeSecureSettingsGranted = writeSecure,
            privateDnsMode = privateDnsMode,
            lastPrivateDnsResultCode = dnsResultCode,
            privateDnsStatusText = privateDnsStatusText
        )
    }

    private fun armPrivateDnsRetryIfNeeded() {
        val cm = connectivityManager ?: return
        val hasNetPerm = runCatching {
            context.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!hasNetPerm) return

        synchronized(callbackLock) {
            if (registeredNetworkCallback != null) return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    disarmPrivateDnsRetry()
                    onNetworkAvailableForRetry?.invoke()
                }
            }
            runCatching {
                cm.registerDefaultNetworkCallback(cb)
                registeredNetworkCallback = cb
            }.onFailure {
                Log.w(TAG, "registerDefaultNetworkCallback failed", it)
            }
        }
    }

    private fun disarmPrivateDnsRetry() {
        val cm = connectivityManager ?: return
        synchronized(callbackLock) {
            val cb = registeredNetworkCallback ?: return
            registeredNetworkCallback = null
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
    }

    companion object {
        private const val TAG = "DeviceOwnerManager"
    }
}
