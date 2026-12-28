package com.androidguardian

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.guardian_bridge.challengeBankQuoteCount
import uniffi.guardian_bridge.challengeStartSessionJson
import uniffi.guardian_bridge.extractYtVideoId
import uniffi.guardian_bridge.normalizeDomainStr
import uniffi.guardian_bridge.pingCore
import uniffi.guardian_bridge.verifySpokenQuoteJson
import uniffi.guardian_bridge.ytBudgetDefaultJson
import uniffi.guardian_bridge.ytBudgetRecordWatch

@RunWith(AndroidJUnit4::class)
class GuardianBridgeInstrumentedTest {

    @Test
    fun bridgeSmokeAndNormalizer() {
        assertEquals("guardian_core_ok", pingCore())
        assertEquals("tiktok.com", normalizeDomainStr("HTTPS://WWW.TikTok.com/"))
        assertEquals(
            "dQw4w9WgXcQ",
            extractYtVideoId("https://m.youtube.com/shorts/dQw4w9WgXcQ")
        )
        assertEquals(398u, challengeBankQuoteCount())
    }

    @Test
    fun challengeAndBudgetViaUniFfi() {
        val now = 1_700_000_000uL
        val sessionJson = challengeStartSessionJson("pause", "15", now)
        assertTrue(sessionJson.contains("\"session_id\""))

        val defaultBudget = ytBudgetDefaultJson()
        val updated = ytBudgetRecordWatch(defaultBudget, 60uL, now)
        assertEquals(60uL, updated.status.usedSecs)
        assertFalse(updated.status.blockingActive)

        val spoken = verifySpokenQuoteJson(
            expectedText = "Hold fast to what is good.",
            transcript = "Hold fast to what is good.",
            speechDurationMs = 2000uL,
            totalRecordingMs = 2200uL,
            referenceAudioDurationMs = 2200uL,
            vadSpeechRatio = null,
            engineName = "android.speech.SpeechRecognizer"
        )
        assertNotNull(spoken)
        assertTrue(spoken.contains("\"passed\":true"))
    }
}
