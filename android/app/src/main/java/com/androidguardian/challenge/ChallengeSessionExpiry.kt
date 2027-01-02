package com.androidguardian.challenge

/**
 * Mirrors the two limits the Rust core puts on a quote session: an overall cap (`expires_at`) and a
 * shorter inactivity limit counted from the last completed step (`last_progress_at`). The core drops
 * the session at whichever comes first, so the UI has to count down to that one.
 */
object ChallengeSessionExpiry {
    const val INACTIVITY_MESSAGE =
        "Challenge timed out: no step was completed for 5 minutes. Please start it again."
    const val OVERALL_CAP_MESSAGE =
        "Challenge timed out: it reached its overall time limit. Please start it again."

    /** For the alarm flow, which replaces a timed-out session itself. */
    const val RESTARTED_MESSAGE =
        "The previous quotes timed out, so a new set has started. Finish each step within 5 minutes."

    fun deadlineEpochSec(expiresAt: Long, lastProgressAt: Long, inactivityTimeoutSecs: Long): Long =
        minOf(expiresAt, lastProgressAt + inactivityTimeoutSecs)

    /**
     * User-facing message when a core error means the session no longer exists, or null when the step
     * was merely rejected and can be retried. Matches the errors of `QuoteChallengeManager::advance_at`.
     */
    fun sessionEndedMessage(coreError: String?): String? = when {
        coreError == null -> null
        "challenge session reset after" in coreError -> INACTIVITY_MESSAGE
        "challenge session expired" in coreError -> OVERALL_CAP_MESSAGE
        "challenge session not found" in coreError ->
            "This challenge session is no longer active. Please start it again."
        else -> null
    }
}
