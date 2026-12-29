package com.androidguardian

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.guardian_bridge.challengeAdvanceJson
import uniffi.guardian_bridge.challengeBankQuoteCount
import uniffi.guardian_bridge.challengeStartSessionJson
import uniffi.guardian_bridge.extractYtVideoId
import uniffi.guardian_bridge.hiddenDefaultUrlPathsList
import uniffi.guardian_bridge.isYtProxyUrl
import uniffi.guardian_bridge.normalizeDomainStr
import uniffi.guardian_bridge.pingCore
import uniffi.guardian_bridge.qotdQuoteJson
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
        assertEquals(
            "dQw4w9WgXcQ",
            extractYtVideoId("https://yewtu.be/watch?v=dQw4w9WgXcQ")
        )
        assertTrue(isYtProxyUrl("https://piped.video/watch?v=dQw4w9WgXcQ"))
        assertFalse(isYtProxyUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals(3, hiddenDefaultUrlPathsList().size)
        assertEquals(338u, challengeBankQuoteCount())

        val qotdJson = qotdQuoteJson(2026, 12u, 29u, 0)
        assertTrue(qotdJson.contains("\"total_quotes\":338"))
    }

    @Test
    fun challengeAndBudgetViaUniFfi() {
        val now = 1_700_000_000uL
        val sessionJson = challengeStartSessionJson("pause", "15", now)
        assertTrue(sessionJson.contains("\"session_id\""))

        val removeDomainJson = challengeStartSessionJson("remove_domain", "example.com", now)
        assertTrue(removeDomainJson.contains("\"total_quotes\":5"))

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

    @Test
    fun challengeDevSkipAndRealStepLifecycleViaUniFfi() {
        val now = 1_700_000_000uL
        val sessionJson = challengeStartSessionJson("remove_domain", "example.com", now)
        val session = JSONObject(sessionJson)
        val sessionId = session.getString("session_id")
        assertEquals(5, session.getInt("total_quotes"))

        // Step 1: listen_audio -> audio_listened
        assertEquals("listen_audio", session.getJSONObject("current_step").getString("step_type"))
        val afterListen = JSONObject(
            challengeAdvanceJson(sessionId, """{"kind":"audio_listened"}""", now)
        )
        assertEquals("in_progress", afterListen.getString("status"))
        val step2 = afterListen.getJSONObject("session").getJSONObject("current_step")
        assertEquals("type_segment", step2.getString("step_type"))
        val expectedSeg = step2.getString("expected_text")

        // Step 2: segment_typed
        val segPayload = JSONObject().apply {
            put("kind", "segment_typed")
            put("text", expectedSeg)
        }.toString()
        val afterSeg = JSONObject(challengeAdvanceJson(sessionId, segPayload, now))
        assertEquals("in_progress", afterSeg.getString("status"))

        // Remaining steps via dev_skip_step until completed
        var status = "in_progress"
        var guard = 0
        while (status == "in_progress" && guard < 40) {
            val res = JSONObject(challengeAdvanceJson(sessionId, """{"kind":"dev_skip_step"}""", now))
            status = res.getString("status")
            guard++
        }
        assertEquals("completed", status)
    }
}
