package com.androidguardian.alarm.data

import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.MorningFocusLockState
import kotlin.math.max

/**
 * Pure JVM-testable policy & enforcement evaluator for the 30-minute post-wakeup
 * Instagram + YouTube block ("Morning Focus Lock").
 */
object MorningFocusLockManager {
    const val INSTAGRAM_PACKAGE = "com.instagram.android"
    const val YOUTUBE_PACKAGE = "com.google.android.youtube"

    val MORNING_LOCK_PACKAGES: Set<String> = setOf(
        INSTAGRAM_PACKAGE,
        YOUTUBE_PACKAGE
    )

    val MORNING_LOCK_DOMAINS: List<String> = listOf(
        "instagram.com",
        "youtube.com",
        "m.youtube.com",
        "music.youtube.com",
        "youtu.be",
        "youtube-nocookie.com",
        "youtubei.googleapis.com",
        "googlevideo.com",
        "ytimg.com",
        "i.ytimg.com",
        "s.ytimg.com",
        "yt3.ggpht.com"
    )

    val MORNING_LOCK_CHROME_DOMAINS: List<String> = listOf(
        "instagram.com",
        "youtube.com",
        "youtu.be"
    )

    fun createActiveState(
        nowEpochMs: Long,
        nowElapsedMs: Long,
        bootCount: Long,
        alarmLabel: String,
        permanentlyBlockedPackages: List<String>,
        durationMs: Long = AlarmConstants.POST_WAKEUP_BLOCK_MS
    ): MorningFocusLockState {
        val permanentLower = permanentlyBlockedPackages.map { it.trim().lowercase() }.toSet()
        val newlyManaged = MORNING_LOCK_PACKAGES.filterNot { it in permanentLower }.sorted()
        return MorningFocusLockState(
            activeUntilEpochMs = nowEpochMs + durationMs,
            activeUntilElapsedMs = nowElapsedMs + durationMs,
            bootCount = bootCount,
            triggeredByAlarmLabel = alarmLabel,
            previouslySuspendedByAlarm = newlyManaged
        )
    }

    /**
     * Returns remaining milliseconds of Morning Focus Lock.
     * Combines epoch deadline with same-boot monotonic elapsed deadline so advancing
     * the system clock forward cannot bypass the 30-minute window.
     */
    fun remainingMs(
        lockState: MorningFocusLockState?,
        effectiveNowEpochMs: Long,
        nowElapsedMs: Long,
        currentBootCount: Long
    ): Long {
        if (lockState == null) return 0L
        val epochRemaining = (lockState.activeUntilEpochMs - effectiveNowEpochMs).coerceAtLeast(0L)
        val sameBootElapsedRemaining = if (lockState.activeUntilElapsedMs > 0L &&
            lockState.bootCount == currentBootCount
        ) {
            (lockState.activeUntilElapsedMs - nowElapsedMs).coerceAtLeast(0L)
        } else {
            0L
        }
        return max(epochRemaining, sameBootElapsedRemaining)
    }

    fun isActive(
        lockState: MorningFocusLockState?,
        effectiveNowEpochMs: Long,
        nowElapsedMs: Long,
        currentBootCount: Long
    ): Boolean = remainingMs(lockState, effectiveNowEpochMs, nowElapsedMs, currentBootCount) > 0L

    fun isPackageBlockedByMorningLock(
        packageName: String?,
        bypassAutoBlockedPackages: Set<String>,
        lockActive: Boolean
    ): Boolean {
        if (!lockActive) return false
        val clean = packageName?.trim()?.lowercase().orEmpty()
        if (clean.isEmpty()) return false
        if (clean in MORNING_LOCK_PACKAGES) return true
        return bypassAutoBlockedPackages.any { it.equals(clean, ignoreCase = true) }
    }

    fun isHostOrUrlBlockedByMorningLock(urlOrHost: String?, lockActive: Boolean): Boolean {
        if (!lockActive) return false
        val clean = urlOrHost?.trim()?.lowercase().orEmpty()
        if (clean.isEmpty()) return false
        val host = extractHost(clean) ?: return false
        return MORNING_LOCK_DOMAINS.any { domain ->
            host == domain || host.endsWith(".$domain")
        }
    }

    /**
     * Computes packages safe to unsuspend once Morning Focus Lock expires,
     * preserving any app already in permanent/custom blocklists or YouTube anti-bypass blocks.
     */
    fun computePackagesToUnsuspendOnExpiry(
        lockState: MorningFocusLockState?,
        permanentlyBlockedPackages: List<String>,
        bypassAutoBlockedPackages: Set<String>
    ): Set<String> {
        val blockedLower = (permanentlyBlockedPackages + bypassAutoBlockedPackages)
            .map { it.trim().lowercase() }
            .toSet()
        val candidates = lockState?.previouslySuspendedByAlarm?.takeIf { it.isNotEmpty() }
            ?: MORNING_LOCK_PACKAGES.toList()
        return candidates
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it !in blockedLower }
            .toSet()
    }

    private fun extractHost(rawLower: String): String? {
        if (rawLower.any { it.isWhitespace() }) return null
        val noScheme = rawLower.substringAfter("://", rawLower)
        val authority = noScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringAfterLast('@').substringBefore(':').trimEnd('.')
        return host.takeIf { it.contains('.') }
    }
}
