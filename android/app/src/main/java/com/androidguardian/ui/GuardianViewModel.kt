package com.androidguardian.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.androidguardian.challenge.ExternalProof
import com.androidguardian.challenge.HmacStubExternalProofVerifier
import com.androidguardian.challenge.ProofVerificationResult
import com.androidguardian.data.GuardianState
import com.androidguardian.data.GuardianStateStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import uniffi.guardian_bridge.BudgetStatusDto
import uniffi.guardian_bridge.CatGuardVerdictDto
import uniffi.guardian_bridge.catguardClassifyVideo
import uniffi.guardian_bridge.challengeAdvanceJson
import uniffi.guardian_bridge.challengeDevSkipEnabled
import uniffi.guardian_bridge.challengeInactivityTimeoutSecs
import uniffi.guardian_bridge.challengeStartSessionJson
import uniffi.guardian_bridge.extractYtVideoId
import uniffi.guardian_bridge.hmacGenerateKeyHex
import uniffi.guardian_bridge.normalizeDomainStr
import uniffi.guardian_bridge.verifySpokenQuoteJson
import uniffi.guardian_bridge.ytBudgetActivateOverride
import uniffi.guardian_bridge.ytBudgetStatus

data class EvalLogEntry(
    val videoId: String,
    val title: String,
    val block: Boolean,
    val reason: String,
    val score: Float,
    val timestampEpochSec: Long
)

data class ActiveChallengeState(
    val sessionId: String,
    val actionLabel: String,
    val actionKind: String,
    val targetValue: String,
    val currentQuoteIndex: Int,
    val totalQuotes: Int,
    val quoteId: String,
    val quoteText: String,
    val quoteAttribution: String,
    val quoteCategory: String,
    val audioFile: String?,
    val currentStepName: String,
    val segments: List<String>,
    val micSkipApplied: Boolean,
    val lastFeedback: String? = null,
    val lastWordDiffJson: String? = null,
    val expiresAtEpochSec: Long
)

class GuardianViewModel(application: Application) : AndroidViewModel(application) {
    private val store = GuardianStateStore(application)
    private val _state = MutableStateFlow(store.load())
    val state: StateFlow<GuardianState> = _state.asStateFlow()

    private val _challenge = MutableStateFlow<ActiveChallengeState?>(null)
    val challenge: StateFlow<ActiveChallengeState?> = _challenge.asStateFlow()

    private val _evalLog = MutableStateFlow<List<EvalLogEntry>>(emptyList())
    val evalLog: StateFlow<List<EvalLogEntry>> = _evalLog.asStateFlow()

    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    private val externalProofKeyHex: String by lazy {
        runCatching { hmacGenerateKeyHex() }.getOrDefault("00112233445566778899aabbccddeeff")
    }
    private val externalProofVerifier: HmacStubExternalProofVerifier by lazy {
        HmacStubExternalProofVerifier(externalProofKeyHex)
    }

    fun issueStubExternalProof(nonce: String = "demo1234"): String =
        externalProofVerifier.issueTestProof(nonce)

    fun verifyExternalProof(rawPayload: String, isNfc: Boolean): ProofVerificationResult {
        val proof = if (isNfc) {
            ExternalProof.NfcTagProof(tagUidHex = "04AABBCC", payload = rawPayload)
        } else {
            ExternalProof.QrPayloadProof(rawPayload = rawPayload)
        }
        val res = externalProofVerifier.verify(proof)
        _bannerMessage.value = if (res.accepted) {
            "External proof accepted (${res.source})."
        } else {
            "External proof rejected: ${res.reason}"
        }
        return res
    }

    val devSkipEnabled: Boolean = runCatching { challengeDevSkipEnabled() }.getOrDefault(false)
    val inactivityTimeoutSecs: Long =
        runCatching { challengeInactivityTimeoutSecs().toLong() }.getOrDefault(300L)

    fun nowEpochSec(): Long = System.currentTimeMillis() / 1000L

    fun currentBudgetStatus(): BudgetStatusDto =
        ytBudgetStatus(_state.value.youtubeBudgetJson, nowEpochSec().toULong())

    fun clearBanner() {
        _bannerMessage.value = null
    }

    fun addBlockedDomain(raw: String) {
        runCatching { normalizeDomainStr(raw) }
            .onSuccess { norm ->
                val cur = _state.value
                if (!cur.blockedDomains.contains(norm)) {
                    updateState(cur.copy(blockedDomains = cur.blockedDomains + norm))
                    _bannerMessage.value = "Blocked domain: $norm"
                } else {
                    _bannerMessage.value = "Already blocked: $norm"
                }
            }
            .onFailure { _bannerMessage.value = "Invalid domain: ${it.message}" }
    }

    fun toggleBlockedPackage(pkg: String) {
        val cur = _state.value
        val next = if (cur.blockedPackages.contains(pkg)) {
            cur.blockedPackages - pkg
        } else {
            cur.blockedPackages + pkg
        }
        updateState(cur.copy(blockedPackages = next))
    }

    fun addCustomPackage(pkg: String) {
        val clean = pkg.trim().lowercase()
        if (clean.isBlank() || !clean.contains('.')) {
            _bannerMessage.value = "Enter a valid package name (e.g. com.example.app)"
            return
        }
        val cur = _state.value
        if (!cur.blockedPackages.contains(clean)) {
            updateState(cur.copy(blockedPackages = cur.blockedPackages + clean))
            _bannerMessage.value = "Added package: $clean"
        }
    }

    fun updateReelsDailyLimit(limit: Int) {
        val cur = _state.value
        updateState(cur.copy(reelsDailyLimit = limit.coerceIn(0, 200)))
    }

    fun activateYoutubeOverride(urlOrId: String) {
        runCatching {
            ytBudgetActivateOverride(_state.value.youtubeBudgetJson, urlOrId, nowEpochSec().toULong())
        }.onSuccess { updated ->
            updateState(_state.value.copy(youtubeBudgetJson = updated.updatedBudgetJson))
            _bannerMessage.value = "1-video override activated (4-day cooldown started)."
        }.onFailure {
            _bannerMessage.value = "Override failed: ${it.message}"
        }
    }

    fun evaluateYoutubeManual(urlOrId: String, title: String, description: String) {
        val videoId = extractYtVideoId(urlOrId) ?: urlOrId.trim().take(11)
        val rulesToml = runCatching {
            getApplication<Application>().assets.open("rules.toml").bufferedReader().use { it.readText() }
        }.getOrDefault("")
        runCatching<CatGuardVerdictDto> {
            catguardClassifyVideo(
                rulesToml = rulesToml,
                videoId = videoId,
                channelId = "manual",
                title = title.ifBlank { urlOrId },
                description = description,
                detectedLanguage = null,
                translatedTitle = null,
                translatedDescription = null,
                decisionThreshold = 0.60f
            )
        }.onSuccess { verdict ->
            val entry = EvalLogEntry(
                videoId = videoId,
                title = title.ifBlank { videoId },
                block = verdict.block,
                reason = verdict.matchedRule ?: verdict.reason,
                score = verdict.score,
                timestampEpochSec = nowEpochSec()
            )
            _evalLog.value = listOf(entry) + _evalLog.value.take(24)
            _bannerMessage.value = if (verdict.block) {
                "BLOCKED ($videoId): ${entry.reason}"
            } else {
                "ALLOWED ($videoId): ${entry.reason}"
            }
        }.onFailure {
            _bannerMessage.value = "Evaluation error: ${it.message}"
        }
    }

    fun startChallenge(actionKind: String, targetValue: String, label: String) {
        runCatching {
            challengeStartSessionJson(actionKind, targetValue, nowEpochSec().toULong())
        }.onSuccess { rawJson ->
            _challenge.value = parseSessionView(rawJson, actionKind, targetValue, label)
        }.onFailure {
            _bannerMessage.value = "Failed to start challenge: ${it.message}"
        }
    }

    fun submitTypedSegment(text: String) {
        val active = _challenge.value ?: return
        val submission = JSONObject().apply {
            put("type", "typed_segment")
            put("text", text)
        }.toString()
        advanceChallenge(active, submission)
    }

    fun submitSpokenTranscript(transcript: String, durationMs: Long) {
        val active = _challenge.value ?: return
        runCatching {
            verifySpokenQuoteJson(
                expectedText = active.quoteText,
                transcript = transcript,
                speechDurationMs = durationMs.coerceAtLeast(0L).toULong(),
                totalRecordingMs = durationMs.coerceAtLeast(0L).toULong(),
                referenceAudioDurationMs = null,
                vadSpeechRatio = null,
                engineName = "android.speech.SpeechRecognizer"
            )
        }.onSuccess { verifyJson ->
            val parsed = JSONObject(verifyJson)
            val passed = parsed.optBoolean("passed", false)
            val diffs = parsed.optJSONArray("word_diffs")?.toString()
            if (passed) {
                val submission = JSONObject().apply {
                    put("type", "spoken_transcript")
                    put("transcript", transcript)
                    put("speech_duration_ms", durationMs.coerceAtLeast(0L))
                    put("total_recording_ms", durationMs.coerceAtLeast(0L))
                    put("engine_name", "android.speech.SpeechRecognizer")
                }.toString()
                advanceChallenge(active.copy(lastWordDiffJson = diffs), submission)
            } else {
                val msg = parsed.optJSONObject("failure")?.optString("reason") ?: "Speech did not match"
                _challenge.value = active.copy(
                    lastFeedback = "Speech check failed ($msg). Try again or skip mic once.",
                    lastWordDiffJson = diffs
                )
            }
        }.onFailure {
            _challenge.value = active.copy(lastFeedback = "Speech verify error: ${it.message}")
        }
    }

    fun skipMicOnce() {
        val active = _challenge.value ?: return
        val submission = JSONObject().apply { put("type", "skip_mic") }.toString()
        advanceChallenge(active, submission)
    }

    fun devSkipStep() {
        val active = _challenge.value ?: return
        val submission = JSONObject().apply { put("type", "dev_skip") }.toString()
        advanceChallenge(active, submission)
    }

    fun cancelChallenge() {
        _challenge.value = null
    }

    fun checkChallengeExpiry() {
        val active = _challenge.value ?: return
        if (nowEpochSec() >= active.expiresAtEpochSec) {
            _challenge.value = null
            _bannerMessage.value = "Challenge expired after 5 minutes of inactivity."
        }
    }

    private fun advanceChallenge(active: ActiveChallengeState, submissionJson: String) {
        runCatching {
            challengeAdvanceJson(active.sessionId, submissionJson, nowEpochSec().toULong())
        }.onSuccess { raw ->
            val obj = JSONObject(raw)
            when (obj.optString("status")) {
                "completed" -> {
                    applyUnlockedAction(active.actionKind, active.targetValue)
                    _challenge.value = null
                    _bannerMessage.value = "Challenge completed: ${active.actionLabel}"
                }
                "in_progress" -> {
                    val sessionObj = obj.getJSONObject("session")
                    _challenge.value = parseSessionView(
                        sessionObj.toString(),
                        active.actionKind,
                        active.targetValue,
                        active.actionLabel,
                        lastWordDiffJson = active.lastWordDiffJson
                    )
                }
            }
        }.onFailure {
            _challenge.value = active.copy(lastFeedback = it.message ?: "Step rejected")
        }
    }

    private fun applyUnlockedAction(kind: String, targetValue: String) {
        val cur = _state.value
        val next = when (kind) {
            "pause" -> {
                val mins = targetValue.toLongOrNull() ?: 15L
                cur.copy(pausedUntilEpochSec = nowEpochSec() + mins * 60L)
            }
            "remove_domain" -> cur.copy(blockedDomains = cur.blockedDomains - targetValue)
            "disable_youtube_guard" -> cur.copy(youtubeGuardEnabled = false)
            else -> cur
        }
        updateState(next)
    }

    private fun updateState(next: GuardianState) {
        _state.value = next
        store.save(next)
    }

    private fun parseSessionView(
        rawJson: String,
        actionKind: String,
        targetValue: String,
        label: String,
        lastWordDiffJson: String? = null
    ): ActiveChallengeState {
        val obj = JSONObject(rawJson)
        val q = obj.getJSONObject("current_quote")
        val segmentsJson: JSONArray? = q.optJSONArray("segments")
        val segments = if (segmentsJson != null) {
            List(segmentsJson.length()) { i -> segmentsJson.optString(i) }
        } else {
            emptyList()
        }
        val stepObj = obj.opt("current_step")
        val stepName = when (stepObj) {
            is String -> stepObj
            is JSONObject -> stepObj.keys().asSequence().firstOrNull() ?: "segment"
            else -> "segment"
        }
        return ActiveChallengeState(
            sessionId = obj.getString("session_id"),
            actionLabel = label,
            actionKind = actionKind,
            targetValue = targetValue,
            currentQuoteIndex = obj.optInt("current_quote_index", 0),
            totalQuotes = obj.optInt("total_quotes", 1),
            quoteId = q.optString("id"),
            quoteText = q.optString("text"),
            quoteAttribution = listOfNotNull(
                q.optString("author").takeIf { it.isNotBlank() },
                q.optString("source").takeIf { it.isNotBlank() }
            ).joinToString(" — "),
            quoteCategory = q.optString("category"),
            audioFile = q.optString("audio_file").takeIf { it.isNotBlank() },
            currentStepName = stepName,
            segments = segments,
            micSkipApplied = obj.optBoolean("mic_skip_penalty_applied", false),
            lastWordDiffJson = lastWordDiffJson,
            expiresAtEpochSec = obj.optLong("expires_at", nowEpochSec() + inactivityTimeoutSecs)
        )
    }
}
