package com.androidguardian.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.androidguardian.BuildConfig
import com.androidguardian.challenge.ExternalProof
import com.androidguardian.challenge.HmacStubExternalProofVerifier
import com.androidguardian.challenge.ProofVerificationResult
import com.androidguardian.data.ActiveYoutubePlayback
import com.androidguardian.data.EvalLogEntry
import com.androidguardian.data.GuardianRepository
import com.androidguardian.data.GuardianState
import com.androidguardian.data.PrivateDnsFilterMode
import com.androidguardian.service.DeviceOwnerPolicy
import com.androidguardian.service.DeviceOwnerStatus
import com.androidguardian.service.SetupStepCheck
import com.androidguardian.service.SetupWizardVerifier
import com.androidguardian.youtube.FetchedVideoMeta
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import uniffi.guardian_bridge.BudgetStatusDto
import uniffi.guardian_bridge.challengeAdvanceJson
import uniffi.guardian_bridge.challengeDevSkipEnabled
import uniffi.guardian_bridge.challengeInactivityTimeoutSecs
import uniffi.guardian_bridge.challengeStartSessionJson
import uniffi.guardian_bridge.extractYtVideoId
import uniffi.guardian_bridge.hmacGenerateKeyHex
import uniffi.guardian_bridge.isValidYtVideoId
import uniffi.guardian_bridge.normalizeDomainStr
import uniffi.guardian_bridge.verifySpokenQuoteJson
import uniffi.guardian_bridge.ytBudgetActivateOverride
import uniffi.guardian_bridge.ytBudgetStatus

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
    private val repository = GuardianRepository.getInstance(application)

    val state: StateFlow<GuardianState> = repository.state
    val evalLog: StateFlow<List<EvalLogEntry>> = repository.evalHistory
    val activePlayback: StateFlow<ActiveYoutubePlayback?> = repository.activePlayback
    val notificationListenerConnected: StateFlow<Boolean> = repository.notificationListenerConnected
    val accessibilityConnected: StateFlow<Boolean> = repository.accessibilityConnected
    val deviceOwnerStatus: StateFlow<DeviceOwnerStatus> = repository.deviceOwnerStatus

    private val _notificationAccessGranted = MutableStateFlow(
        GuardianRepository.isNotificationListenerEnabled(application)
    )
    val notificationAccessGranted: StateFlow<Boolean> = _notificationAccessGranted.asStateFlow()

    private val _accessibilityAccessGranted = MutableStateFlow(
        GuardianRepository.isAccessibilityServiceEnabled(application)
    )
    val accessibilityAccessGranted: StateFlow<Boolean> = _accessibilityAccessGranted.asStateFlow()

    private val _setupCheck = MutableStateFlow(
        SetupWizardVerifier.evaluateRuntime(
            context = application,
            state = repository.state.value,
            deviceOwnerStatus = repository.deviceOwnerStatus.value,
            accessibilityConnected = repository.accessibilityConnected.value,
            notificationListenerConnected = repository.notificationListenerConnected.value
        )
    )
    val setupCheck: StateFlow<SetupStepCheck> = _setupCheck.asStateFlow()

    init {
        viewModelScope.launch {
            repository.deviceOwnerStatus.collect { refreshSetupCheck() }
        }
        viewModelScope.launch {
            repository.accessibilityConnected.collect { refreshSetupCheck() }
        }
        viewModelScope.launch {
            repository.notificationListenerConnected.collect { refreshSetupCheck() }
        }
    }

    private val _challenge = MutableStateFlow<ActiveChallengeState?>(null)
    val challenge: StateFlow<ActiveChallengeState?> = _challenge.asStateFlow()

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

    val devSkipEnabled: Boolean = DeviceOwnerPolicy.isDevSkipAllowed(
        isDebugBuild = BuildConfig.DEBUG,
        coreFlag = runCatching { challengeDevSkipEnabled() }.getOrDefault(false)
    )
    val inactivityTimeoutSecs: Long =
        runCatching { challengeInactivityTimeoutSecs().toLong() }.getOrDefault(300L)

    fun nowEpochSec(): Long = System.currentTimeMillis() / 1000L

    fun budgetStatusAt(nowEpochSec: Long): BudgetStatusDto =
        ytBudgetStatus(state.value.youtubeBudgetJson, nowEpochSec.toULong())

    fun refreshFromDisk() {
        repository.refreshFromDisk()
    }

    fun refreshDeviceOwnerStatus() {
        repository.refreshDeviceOwnerStatus()
    }

    fun syncDeviceOwnerEnforcement() {
        repository.syncDeviceOwnerEnforcement(nowEpochSec())
    }

    fun syncDeviceOwnerEnforcementAsync() {
        repository.syncDeviceOwnerEnforcementAsync(nowEpochSec())
    }

    fun setPrivateDnsFilterMode(mode: PrivateDnsFilterMode) {
        repository.mutateState { it.copy(privateDnsFilterMode = mode) }
        refreshServicePermissions()
        _bannerMessage.value = "Private DNS set to ${mode.label} (${mode.host})."
    }

    fun activateTamperGuardIfVerified(): Boolean {
        refreshServicePermissions()
        val check = _setupCheck.value
        if (!SetupWizardVerifier.canArmTamperGuard(check)) {
            _bannerMessage.value =
                "Complete and verify all 4 setup steps before activating Tamper Guard (${check.completedCount}/4)."
            return false
        }
        repository.mutateState { it.copy(setupCompleted = true) }
        _bannerMessage.value = "All 4 setup steps verified — Tamper Guard is now active."
        return true
    }

    fun setProductionLockdownDebugging(enabled: Boolean) {
        repository.mutateState { it.copy(productionLockdownDebugging = enabled) }
        _bannerMessage.value = if (enabled) {
            "Production Lockdown: USB debugging restricted."
        } else {
            "Production Lockdown: USB debugging allowed."
        }
    }

    fun setProductionLockdownFactoryReset(enabled: Boolean) {
        repository.mutateState { it.copy(productionLockdownFactoryReset = enabled) }
        _bannerMessage.value = if (enabled) {
            "Production Lockdown: Factory reset restricted."
        } else {
            "Production Lockdown: Factory reset restriction cleared."
        }
    }

    fun refreshServicePermissions() {
        val app = getApplication<Application>()
        _notificationAccessGranted.value = GuardianRepository.isNotificationListenerEnabled(app)
        _accessibilityAccessGranted.value = GuardianRepository.isAccessibilityServiceEnabled(app)
        refreshSetupCheck()
    }

    private fun refreshSetupCheck() {
        val app = getApplication<Application>()
        _setupCheck.value = SetupWizardVerifier.evaluateRuntime(
            context = app,
            state = state.value,
            deviceOwnerStatus = deviceOwnerStatus.value,
            accessibilityConnected = accessibilityConnected.value,
            notificationListenerConnected = notificationListenerConnected.value
        )
    }

    fun trimMemory() {
        repository.trimMemory()
    }

    fun clearBanner() {
        _bannerMessage.value = null
    }

    fun addBlockedDomain(raw: String) {
        runCatching { normalizeDomainStr(raw) }
            .onSuccess { norm ->
                val cur = state.value
                if (!cur.blockedDomains.contains(norm)) {
                    repository.mutateState { it.copy(blockedDomains = (it.blockedDomains + norm).distinct()) }
                    _bannerMessage.value = "Permanently blocked domain: $norm"
                } else {
                    _bannerMessage.value = "Already blocked: $norm"
                }
            }
            .onFailure { _bannerMessage.value = "Invalid domain: ${it.message}" }
    }

    fun addCustomPackage(pkg: String) {
        val clean = pkg.trim().lowercase()
        if (clean.isBlank() || !clean.contains('.')) {
            _bannerMessage.value = "Enter a valid package name (e.g. com.example.app)"
            return
        }
        val cur = state.value
        if (!cur.blockedPackages.contains(clean)) {
            repository.mutateState { it.copy(blockedPackages = (it.blockedPackages + clean).distinct()) }
            _bannerMessage.value = "Permanently blocked app: $clean"
        } else {
            _bannerMessage.value = "Already blocked: $clean"
        }
    }

    fun activateYoutubeOverride(urlOrId: String) {
        runCatching {
            ytBudgetActivateOverride(state.value.youtubeBudgetJson, urlOrId, nowEpochSec().toULong())
        }.onSuccess { updated ->
            repository.mutateState { it.copy(youtubeBudgetJson = updated.updatedBudgetJson) }
            _bannerMessage.value = "1-video override activated (4-day cooldown started)."
        }.onFailure {
            _bannerMessage.value = "Override failed: ${it.message}"
        }
    }

    fun evaluateYoutubeManual(urlOrId: String, title: String, description: String) {
        viewModelScope.launch {
            val trimmedInput = urlOrId.trim()
            val extractedId = extractYtVideoId(trimmedInput)
                ?: trimmedInput.takeIf { isValidYtVideoId(it) }
            var thumbBitmap: Bitmap? = null

            runCatching {
                val fetchedMeta = if (extractedId != null) {
                    repository.innerTubeClient.fetchMetadata(extractedId).getOrNull()
                } else {
                    null
                }
                if (extractedId != null) {
                    val bytes = repository.innerTubeClient.fetchThumbnailBytes(extractedId)
                    if (bytes != null && bytes.isNotEmpty()) {
                        thumbBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                }

                val effectiveId = extractedId ?: trimmedInput.ifBlank { "manual" }.take(24)
                val effectiveTitle = title.trim().ifBlank { fetchedMeta?.title.orEmpty() }.ifBlank { trimmedInput }
                val effectiveDesc = description.trim().ifBlank { fetchedMeta?.description.orEmpty() }
                val meta = FetchedVideoMeta(
                    videoId = effectiveId,
                    title = effectiveTitle,
                    description = effectiveDesc,
                    channelId = fetchedMeta?.channelId?.ifBlank { "manual" } ?: "manual",
                    channelName = fetchedMeta?.channelName.orEmpty(),
                    durationSec = fetchedMeta?.durationSec
                )
                val verdict = repository.catGuardPipeline.evaluate(meta, thumbBitmap)
                val entry = EvalLogEntry(
                    videoId = effectiveId,
                    title = meta.title.ifBlank { effectiveId },
                    channelName = meta.channelName,
                    block = verdict.block,
                    reason = verdict.matchedRule ?: verdict.reason,
                    score = verdict.score,
                    timestampEpochSec = nowEpochSec(),
                    source = "Manual"
                )
                repository.recordEval(entry)
                val pct = "%.1f%%".format((verdict.score * 100f).coerceIn(0f, 100f))
                _bannerMessage.value = if (verdict.block) {
                    "BLOCKED ($pct AI): ${entry.title}"
                } else {
                    "ALLOWED ($pct AI): ${entry.title}"
                }
            }.onFailure {
                _bannerMessage.value = "Evaluation error: ${it.message}"
            }

            runCatching { thumbBitmap?.recycle() }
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
        if (!devSkipEnabled) return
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
        when (kind) {
            "pause" -> {
                val mins = targetValue.toLongOrNull() ?: 15L
                repository.mutateState { it.copy(pausedUntilEpochSec = nowEpochSec() + mins * 60L) }
            }
            "disable_youtube_guard" -> {
                repository.mutateState { it.copy(youtubeGuardEnabled = false) }
            }
            "uninstall" -> {
                val released = repository.releaseDeviceOwnerAfterChallenge()
                _bannerMessage.value = if (released) {
                    "Device Owner released cleanly. App can now be uninstalled."
                } else {
                    "Device Owner was not active or could not be released."
                }
            }
        }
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
