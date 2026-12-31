package com.androidguardian.wear

import com.androidguardian.wear.contract.LiveSleepProxyEstimator
import com.androidguardian.wear.contract.SleepEpochInput
import com.androidguardian.wear.contract.WearProtocol
import com.androidguardian.wear.contract.WearSleepProxyState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchCompanionSmokeTest {

    @Test
    fun wearModuleIdentityAndContractMatchPhonePairingRequirements() {
        assertEquals("com.androidguardian", BuildConfig.APPLICATION_ID)
        assertTrue(
            "Watch versionCode must be offset above phone versionCode",
            BuildConfig.VERSION_CODE > 1_000_000
        )
        assertEquals("guardian_watch_companion", WearProtocol.CAPABILITY_WATCH_COMPANION)
    }

    @Test
    fun wearModuleExecutesSharedEstimator() {
        val est = LiveSleepProxyEstimator()
        val out = est.processEpoch(
            SleepEpochInput(
                epochEndEpochMs = 1_800_000_000_000L,
                motionVar = 0.0,
                hrBpmSamples = emptyList(),
                offBody = true
            )
        )
        assertEquals(WearSleepProxyState.OFF_BODY_OR_UNKNOWN, out.state)
    }
}
