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

        if (!btGranted) {
            return WatchStatus(
                detected = false,
                watchName = null,
                bluetoothPermissionGranted = false,
                companionInstalled = companionInstalled,
                detail = if (companionInstalled) {
                    "Galaxy Watch companion installed; grant Nearby Devices permission to verify live BT pairing."
                } else {
                    "Nearby Devices (Bluetooth) permission not granted."
                }
            )
        }

        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val bonded = runCatching { bm?.adapter?.bondedDevices }.getOrNull().orEmpty()
        val matched = bonded.firstOrNull { device ->
            val name = runCatching { device.name }.getOrNull().orEmpty()
            isGalaxyWatchName(name)
        }

        return if (matched != null) {
            val watchName = runCatching { matched.name }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: "Galaxy Watch"
            WatchStatus(
                detected = true,
                watchName = watchName,
                bluetoothPermissionGranted = true,
                companionInstalled = companionInstalled,
                detail = "Paired: $watchName"
            )
        } else {
            WatchStatus(
                detected = false,
                watchName = null,
                bluetoothPermissionGranted = true,
                companionInstalled = companionInstalled,
                detail = if (companionInstalled) {
                    "Watch plugin installed, but no paired Galaxy Watch found in Bluetooth devices."
                } else {
                    "No paired Galaxy Watch 7 detected via Bluetooth."
                }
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
