package com.androidguardian.alarm.sleep

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Detects paired Galaxy Watch 7 / Samsung Wear OS watches via bonded Bluetooth devices
 * and companion package checks, degrading cleanly when BLUETOOTH_CONNECT is not granted.
 */
class GalaxyWatchDetector(private val context: Context) : WatchDetector {

    fun hasBluetoothPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    override fun checkWatchStatus(): WatchStatus {
        val btGranted = hasBluetoothPermission()
        val companionInstalled = COMPANION_PACKAGES.any { isPackageInstalled(it) }
        val wearSnap = runCatching { WearCompanionStore(context).load() }.getOrDefault(WearCompanionSnapshot())
        val nowMs = System.currentTimeMillis()
        val sampleAgeMs = wearSnap.lastSample?.let { (nowMs - it.timestampEpochMs).coerceAtLeast(0L) }
        val battery = wearSnap.lastStatus?.batteryPercent?.takeIf { it in 0..100 }
        val sensorLabel = (wearSnap.lastSample?.source ?: wearSnap.lastStatus?.sensorSource)?.let { src ->
            if (src.name == "SAMSUNG_SENSOR_SDK") "Samsung SDK" else "Standard"
        }
        val sampleState = wearSnap.lastSample?.state?.name

        if (!btGranted) {
            return WatchStatus(
                detected = wearSnap.companionReachable,
                watchName = wearSnap.companionNodeName,
                bluetoothPermissionGranted = false,
                companionInstalled = companionInstalled || wearSnap.companionInstalled,
                detail = when {
                    wearSnap.companionReachable -> "Companion connected (${wearSnap.companionNodeName ?: "Watch 7"})"
                    companionInstalled -> "Galaxy Watch companion installed; grant Nearby Devices permission to verify live BT pairing."
                    else -> "Nearby Devices (Bluetooth) permission not granted."
                },
                companionAppInstalled = wearSnap.companionInstalled,
                companionReachable = wearSnap.companionReachable,
                companionBatteryPercent = battery,
                companionSensorSource = sensorLabel,
                companionLastSampleAgeMs = sampleAgeMs,
                companionLastSampleState = sampleState
            )
        }

        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val bonded = runCatching { bm?.adapter?.bondedDevices }.getOrNull().orEmpty()
        val matched = bonded.firstOrNull { device ->
            val name = runCatching { device.name }.getOrNull().orEmpty()
            isGalaxyWatchName(name)
        }

        return if (matched != null || wearSnap.companionReachable) {
            val watchName = runCatching { matched?.name }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: wearSnap.companionNodeName
                ?: "Galaxy Watch"
            WatchStatus(
                detected = true,
                watchName = watchName,
                bluetoothPermissionGranted = true,
                companionInstalled = companionInstalled || wearSnap.companionInstalled,
                detail = if (wearSnap.companionReachable) "Paired & Companion Reachable: $watchName" else "Paired: $watchName",
                companionAppInstalled = wearSnap.companionInstalled,
                companionReachable = wearSnap.companionReachable,
                companionBatteryPercent = battery,
                companionSensorSource = sensorLabel,
                companionLastSampleAgeMs = sampleAgeMs,
                companionLastSampleState = sampleState
            )
        } else {
            WatchStatus(
                detected = false,
                watchName = wearSnap.companionNodeName,
                bluetoothPermissionGranted = true,
                companionInstalled = companionInstalled || wearSnap.companionInstalled,
                detail = if (companionInstalled || wearSnap.companionInstalled) {
                    "Watch plugin installed, but no paired Galaxy Watch found in Bluetooth devices."
                } else {
                    "No paired Galaxy Watch 7 detected via Bluetooth."
                },
                companionAppInstalled = wearSnap.companionInstalled,
                companionReachable = wearSnap.companionReachable,
                companionBatteryPercent = battery,
                companionSensorSource = sensorLabel,
                companionLastSampleAgeMs = sampleAgeMs,
                companionLastSampleState = sampleState
            )
        }
    }

    private fun isPackageInstalled(pkg: String): Boolean =
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(pkg, 0)
            }
            true
        }.getOrDefault(false)

    companion object {
        private val WATCH_NAME_TOKENS = listOf(
            "galaxy watch",
            "watch7",
            "watch 7",
            "sm-l30",
            "sm-l31",
            "sm-r9",
            "sm-r8"
        )

        private val COMPANION_PACKAGES = listOf(
            "com.samsung.android.app.watchmanager",
            "com.samsung.android.waterplugin",
            "com.samsung.android.gearoplugin",
            "com.sec.android.app.shealth"
        )

        fun isGalaxyWatchName(name: String?): Boolean {
            val lower = name?.trim()?.lowercase().orEmpty()
            if (lower.isEmpty()) return false
            return WATCH_NAME_TOKENS.any { token -> lower.contains(token) }
        }
    }
}
