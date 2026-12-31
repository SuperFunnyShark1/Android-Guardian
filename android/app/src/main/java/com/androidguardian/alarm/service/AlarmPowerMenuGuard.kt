package com.androidguardian.alarm.service

/**
 * Pure JVM-testable detector for SystemUI / One UI power-off & restart dialogs
 * used ONLY while a Guardian Alarm is actively ringing or in challenge mode.
 */
object AlarmPowerMenuGuard {
    private val SYSTEM_POWER_PACKAGES = setOf(
        "com.android.systemui",
        "android",
        "com.samsung.android.globalactions"
    )

    private val POWER_CLASS_CUES = listOf(
        "globalactions",
        "poweroff",
        "shutdown",
        "restartdialog"
    )

    private val POWER_ACTION_TEXT_CUES = listOf(
        "power off",
        "restart",
        "shut down",
        "apagar",
        "reiniciar",
        "desligar",
        "power menu"
    )

    fun isPowerMenuWindow(
        packageName: String?,
        className: String?,
        visibleTexts: List<String>
    ): Boolean {
        val pkg = packageName?.trim()?.lowercase().orEmpty()
        if (pkg !in SYSTEM_POWER_PACKAGES) return false

        val cls = className?.trim()?.lowercase().orEmpty()
        if (POWER_CLASS_CUES.any { cls.contains(it) }) {
            return true
        }

        val lowered = visibleTexts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (lowered.isEmpty()) return false

        val matches = POWER_ACTION_TEXT_CUES.count { cue ->
            lowered.any { text -> text == cue || text.contains(cue) }
        }
        // Require either GlobalActions class OR >=2 explicit power cues (or exact "Power off" / "Apagar")
        return matches >= 2 || lowered.any { it == "power off" || it == "apagar" || it == "shut down" }
    }
}
