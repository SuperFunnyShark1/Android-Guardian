package com.androidguardian.service

enum class BlockedPageExit {
    /** Leave with BACK (or HOME if the browser cannot go back). */
    LEAVE,

    /** Open a safe page in the browser, because leaving brought the same page straight back. */
    REPLACE,

    /** A safe page is already opening; BACK now would close it again. */
    WAIT
}

/**
 * Pure JVM-testable decision on how to get off a blocked browser page.
 *
 * BACK is enough for a normal navigation. A tab restored with no history only minimises the
 * browser, so reopening it lands on the same blocked page and locks the user out of the browser.
 * When the same page is still blocked [RETURN_AFTER_MS] later, it is covered by a safe page instead.
 */
class BlockedPageExitPolicy {
    private var key: String? = null
    private var firstBlockedAtMs = 0L
    private var lastBlockedAtMs = 0L
    private var replacedAtMs: Long? = null

    fun onBlocked(browserPackage: String, page: String, nowMs: Long): BlockedPageExit {
        val newKey = "$browserPackage|$page"
        val sameEpisode = newKey == key && (nowMs - lastBlockedAtMs) in 0L..EPISODE_GAP_MS
        lastBlockedAtMs = nowMs
        if (!sameEpisode) {
            key = newKey
            firstBlockedAtMs = nowMs
            replacedAtMs = null
            return BlockedPageExit.LEAVE
        }
        replacedAtMs?.let { replacedAt ->
            if (nowMs - replacedAt < REPLACE_SETTLE_MS) return BlockedPageExit.WAIT
            firstBlockedAtMs = nowMs
            replacedAtMs = null
            return BlockedPageExit.LEAVE
        }
        if (nowMs - firstBlockedAtMs < RETURN_AFTER_MS) return BlockedPageExit.LEAVE
        replacedAtMs = nowMs
        return BlockedPageExit.REPLACE
    }

    companion object {
        const val RETURN_AFTER_MS = 1_500L
        const val REPLACE_SETTLE_MS = 2_500L
        const val EPISODE_GAP_MS = 10L * 60_000L
    }
}
