package com.androidguardian

import com.androidguardian.challenge.ChallengeSessionExpiry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ChallengeSessionExpiryTest {

    @Test
    fun deadlineIsWhicheverCoreLimitComesFirst() {
        // Fresh uninstall session (35 min cap): inactivity comes first
        assertEquals(1_300L, ChallengeSessionExpiry.deadlineEpochSec(3_100L, 1_000L, 300L))
        // Completing a step moves the inactivity deadline
        assertEquals(1_550L, ChallengeSessionExpiry.deadlineEpochSec(3_100L, 1_250L, 300L))
        // Near the end, the overall cap comes first
        assertEquals(3_100L, ChallengeSessionExpiry.deadlineEpochSec(3_100L, 3_000L, 300L))
    }

    @Test
    fun deadSessionErrorsEndTheChallengeButRejectedStepsDoNot() {
        assertEquals(
            ChallengeSessionExpiry.INACTIVITY_MESSAGE,
            ChallengeSessionExpiry.sessionEndedMessage("reason=challenge session reset after 5 minutes of inactivity")
        )
        assertEquals(
            ChallengeSessionExpiry.OVERALL_CAP_MESSAGE,
            ChallengeSessionExpiry.sessionEndedMessage("reason=challenge session expired")
        )
        assertNotNull(
            ChallengeSessionExpiry.sessionEndedMessage("reason=challenge session not found or already completed")
        )
        assertNull(
            ChallengeSessionExpiry.sessionEndedMessage("reason=submitted action does not match the current challenge step")
        )
        assertNull(ChallengeSessionExpiry.sessionEndedMessage(null))
    }
}
