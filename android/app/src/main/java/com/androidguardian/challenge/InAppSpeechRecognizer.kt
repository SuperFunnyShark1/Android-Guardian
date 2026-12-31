package com.androidguardian.challenge

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class SpeechEnginePreference {
    OFFLINE,
    ONLINE
}

data class SpeechAvailability(
    val onDeviceAvailable: Boolean,
    val standardAvailable: Boolean,
    val microphonePermissionGranted: Boolean
) {
    val anyEngineAvailable: Boolean get() = onDeviceAvailable || standardAvailable
    val readyForQuotes: Boolean get() = anyEngineAvailable && microphonePermissionGranted
}

data class SpeechListenUiState(
    val isListening: Boolean = false,
    /** Live combined transcript (committed segments + current partial). */
    val liveTranscript: String = "",
    /** Normalized 0f..1f microphone volume level derived from onRmsChanged. */
    val micLevel: Float = 0f,
    val preferredEngine: SpeechEnginePreference = SpeechEnginePreference.OFFLINE,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val needsModelDownload: Boolean = false
)

/**
 * Queries speech recognition availability, triggers Android 13+ on-device English
 * model downloads, and opens Voice Input / Offline Speech settings cleanly.
 */
object SpeechRecognitionHelper {
    fun checkAvailability(context: Context): SpeechAvailability {
        val onDevice = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
        } else {
            false
        }
        val standard = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
        val micGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        return SpeechAvailability(
            onDeviceAvailable = onDevice,
            standardAvailable = standard,
            microphonePermissionGranted = micGranted
        )
    }

    fun hasValidatedInternet(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun buildEnglishIntent(preferOffline: Boolean): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, Locale.US.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            // Balanced silence thresholds: long enough for natural breaths on big quotes,
            // short enough to avoid over-capturing background room noise.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2_800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2_000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 3_500L)
            if (preferOffline) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
        }

    /**
     * Requests Android 13+ on-device English model download when supported.
     * Returns true if a download trigger was dispatched.
     */
    fun triggerOfflineEnglishModelDownload(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return false
        return runCatching {
            val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer.triggerModelDownload(buildEnglishIntent(preferOffline = true))
            Handler(Looper.getMainLooper()).postDelayed({
                runCatching { recognizer.destroy() }
            }, 3_000L)
            true
        }.getOrDefault(false)
    }

    fun openVoiceInputSettings(context: Context) {
        val candidates = listOf(
            Intent("android.settings.VOICE_INPUT_SETTINGS"),
            Intent("com.google.android.googlequicksearchbox.action.VOICE_SETTINGS"),
            Intent(Settings.ACTION_INPUT_METHOD_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            val launched = runCatching {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            }.getOrElse { err ->
                if (err is ActivityNotFoundException || err is SecurityException) false else false
            }
            if (launched) return
        }
        Toast.makeText(context, "Open Settings -> General management -> Voice input.", Toast.LENGTH_LONG).show()
    }
}

/**
 * In-app continuous SpeechRecognizer wrapper tuned for accents and long quotes:
 * - Avoids the external Google Voice Search popup ("Voice search isn't available").
 * - Lets the user pick Offline (On-Device) vs Online, with automatic fallback.
 * - Uses balanced silence timeouts + boundary deduplication + silent-burst cap
 *   so long quotes don't cut off early without over-capturing background noise.
 */
class InAppSpeechController(
    context: Context,
    private val onTranscriptReady: (transcript: String, durationMs: Long) -> Unit,
    private val onInteraction: () -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var sessionActive: Boolean = false
    private var finalizing: Boolean = false
    private var sessionStartMs: Long = 0L
    private var usingOnDevice: Boolean = false
    private var attemptedFallback: Boolean = false
    private var consecutiveSilentBursts: Int = 0
    private val committedWords = mutableListOf<String>()
    private var currentPartial: String = ""
    private var restartRunnable: Runnable? = null

    private val _uiState = MutableStateFlow(SpeechListenUiState())
    val uiState: StateFlow<SpeechListenUiState> = _uiState.asStateFlow()

    fun setPreferredEngine(pref: SpeechEnginePreference) {
        mainHandler.post {
            _uiState.value = _uiState.value.copy(preferredEngine = pref)
        }
    }

    fun hasMicrophonePermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    fun startListening() {
        mainHandler.post {
            onInteraction()
            if (!hasMicrophonePermission()) {
                _uiState.value = _uiState.value.copy(
                    isListening = false,
                    errorMessage = "Microphone permission is required to speak the quote."
                )
                return@post
            }
            clearPendingRestart()
            committedWords.clear()
            currentPartial = ""
            consecutiveSilentBursts = 0
            sessionActive = true
            finalizing = false
            attemptedFallback = false
            sessionStartMs = System.currentTimeMillis()

            val avail = SpeechRecognitionHelper.checkAvailability(appContext)
            val pref = _uiState.value.preferredEngine
            val preferOnline = pref == SpeechEnginePreference.ONLINE && SpeechRecognitionHelper.hasValidatedInternet(appContext)
            when {
                preferOnline && avail.standardAvailable -> startBurst(useOnDevice = false, preferOffline = false)
                !preferOnline && avail.onDeviceAvailable -> startBurst(useOnDevice = true, preferOffline = true)
                avail.standardAvailable -> startBurst(useOnDevice = false, preferOffline = false)
                avail.onDeviceAvailable -> startBurst(useOnDevice = true, preferOffline = true)
                else -> {
                    sessionActive = false
                    _uiState.value = _uiState.value.copy(
                        isListening = false,
                        errorMessage = "No speech recognition engine found. Open Voice Input settings and enable 'Speech Recognition and Synthesis from Google', or use Skip Mic.",
                        needsModelDownload = true
                    )
                }
            }
        }
    }

    /** Stops continuous listening and submits the full accumulated transcript. */
    fun finishAndVerify() {
        mainHandler.post {
            onInteraction()
            if (!sessionActive) return@post
            clearPendingRestart()
            finalizing = true
            sessionActive = false
            if (recognizer != null) {
                _uiState.value = _uiState.value.copy(
                    isListening = false,
                    micLevel = 0f,
                    statusMessage = "Finalizing & verifying speech..."
                )
                runCatching { recognizer?.stopListening() }
                val fallback = Runnable {
                    if (finalizing) {
                        submitAccumulatedLocked()
                    }
                }
                restartRunnable = fallback
                mainHandler.postDelayed(fallback, 1_200L)
            } else {
                submitAccumulatedLocked()
            }
        }
    }

    fun cancel() {
        mainHandler.post {
            clearPendingRestart()
            sessionActive = false
            finalizing = false
            committedWords.clear()
            currentPartial = ""
            consecutiveSilentBursts = 0
            destroyRecognizerLocked()
            _uiState.value = SpeechListenUiState(preferredEngine = _uiState.value.preferredEngine)
        }
    }

    fun destroy() {
        mainHandler.post {
            clearPendingRestart()
            sessionActive = false
            finalizing = false
            destroyRecognizerLocked()
        }
    }

    private fun clearPendingRestart() {
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        restartRunnable = null
    }

    /**
     * Appends recognized words while deduplicating up to 3 overlapping boundary words
     * across consecutive bursts so continuous recording never doubles words.
     */
    private fun appendSegmentDedupedLocked(segment: String) {
        val newWords = segment.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (newWords.isEmpty()) return
        val maxOverlap = minOf(3, committedWords.size, newWords.size)
        var overlap = 0
        for (k in maxOverlap downTo 1) {
            var matches = true
            for (i in 0 until k) {
                val a = committedWords[committedWords.size - k + i].lowercase()
                val b = newWords[i].lowercase()
                if (a != b) {
                    matches = false
                    break
                }
            }
            if (matches) {
                overlap = k
                break
            }
        }
        for (i in overlap until newWords.size) {
            committedWords.add(newWords[i])
        }
    }

    private fun combinedTranscriptLocked(): String {
        val base = committedWords.joinToString(" ")
        val partial = currentPartial.trim()
        return when {
            base.isEmpty() -> partial
            partial.isEmpty() -> base
            else -> "$base $partial"
        }.trim()
    }

    private fun submitAccumulatedLocked() {
        clearPendingRestart()
        finalizing = false
        sessionActive = false
        if (currentPartial.isNotBlank()) {
            appendSegmentDedupedLocked(currentPartial)
            currentPartial = ""
        }
        val transcript = committedWords.joinToString(" ").trim()
        val duration = (System.currentTimeMillis() - sessionStartMs).coerceAtLeast(1000L)
        destroyRecognizerLocked()
        committedWords.clear()
        consecutiveSilentBursts = 0
        _uiState.value = _uiState.value.copy(
            isListening = false,
            liveTranscript = transcript,
            micLevel = 0f,
            statusMessage = null,
            errorMessage = if (transcript.isBlank()) "No speech was heard. Hold the phone closer and speak at a steady pace." else null
        )
        if (transcript.isNotBlank()) {
            onTranscriptReady(transcript, duration)
        }
    }

    private fun scheduleNextBurstLocked(delayMs: Long = 220L) {
        clearPendingRestart()
        if (!sessionActive) return
        val r = Runnable {
            if (sessionActive) {
                startBurst(useOnDevice = usingOnDevice, preferOffline = usingOnDevice)
            }
        }
        restartRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun destroyRecognizerLocked() {
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun startBurst(useOnDevice: Boolean, preferOffline: Boolean) {
        destroyRecognizerLocked()
        usingOnDevice = useOnDevice
        currentPartial = ""

        val created = runCatching {
            if (useOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
            } else {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            }
        }.getOrNull()

        if (created == null) {
            if (!attemptedFallback && trySwitchEngineLocked()) return
            sessionActive = false
            _uiState.value = _uiState.value.copy(
                isListening = false,
                errorMessage = "Could not initialize speech recognizer. Enable Google Speech Recognition in Voice Input settings.",
                needsModelDownload = true
            )
            return
        }

        recognizer = created
        val engineLabel = if (useOnDevice) "Offline" else "Online"
        _uiState.value = _uiState.value.copy(
            isListening = true,
            liveTranscript = combinedTranscriptLocked(),
            statusMessage = "Listening ($engineLabel)... Read the quote, then tap 'Done Speaking — Verify'.",
            errorMessage = null,
            needsModelDownload = false
        )

        created.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (!sessionActive) return
                val mode = if (usingOnDevice) "Offline" else "Online"
                _uiState.value = _uiState.value.copy(
                    isListening = true,
                    statusMessage = "Listening ($mode)... Tap 'Done Speaking — Verify' when finished."
                )
            }

            override fun onBeginningOfSpeech() {
                onInteraction()
                consecutiveSilentBursts = 0
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (!sessionActive) return
                val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                if (kotlin.math.abs(normalized - _uiState.value.micLevel) >= 0.05f) {
                    _uiState.value = _uiState.value.copy(micLevel = normalized)
                }
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                if (finalizing) {
                    _uiState.value = _uiState.value.copy(micLevel = 0f, statusMessage = "Verifying speech...")
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                onInteraction()
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                if (partial.isNotBlank()) {
                    consecutiveSilentBursts = 0
                    currentPartial = partial
                    _uiState.value = _uiState.value.copy(liveTranscript = combinedTranscriptLocked())
                }
            }

            override fun onResults(results: Bundle?) {
                onInteraction()
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val segment = matches?.firstOrNull().orEmpty().ifBlank { currentPartial }.trim()
                currentPartial = ""
                if (segment.isNotBlank()) {
                    consecutiveSilentBursts = 0
                    appendSegmentDedupedLocked(segment)
                } else {
                    consecutiveSilentBursts++
                }
                _uiState.value = _uiState.value.copy(
                    liveTranscript = combinedTranscriptLocked(),
                    micLevel = 0f
                )

                if (finalizing || !sessionActive) {
                    submitAccumulatedLocked()
                } else if (consecutiveSilentBursts >= MAX_CONSECUTIVE_SILENT_BURSTS) {
                    // Auto-finish after sustained silence so we don't keep capturing background noise
                    submitAccumulatedLocked()
                } else {
                    scheduleNextBurstLocked(220L)
                }
            }

            override fun onError(error: Int) {
                if (currentPartial.isNotBlank()) {
                    appendSegmentDedupedLocked(currentPartial)
                    currentPartial = ""
                    consecutiveSilentBursts = 0
                }
                _uiState.value = _uiState.value.copy(
                    liveTranscript = combinedTranscriptLocked(),
                    micLevel = 0f
                )

                if (finalizing) {
                    submitAccumulatedLocked()
                    return
                }

                if (sessionActive && (
                        error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    )
                ) {
                    consecutiveSilentBursts++
                    if (consecutiveSilentBursts >= MAX_CONSECUTIVE_SILENT_BURSTS) {
                        // Stop listening after 2 silent bursts so mic doesn't linger capturing room noise
                        submitAccumulatedLocked()
                    } else {
                        scheduleNextBurstLocked(260L)
                    }
                    return
                }

                val languagePackMissing = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                val networkFailure = error == SpeechRecognizer.ERROR_NETWORK ||
                    error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT

                if (sessionActive && !attemptedFallback && (languagePackMissing || networkFailure || error == SpeechRecognizer.ERROR_CLIENT)) {
                    if (languagePackMissing && usingOnDevice) {
                        SpeechRecognitionHelper.triggerOfflineEnglishModelDownload(appContext)
                    }
                    if (trySwitchEngineLocked()) return
                }

                sessionActive = false
                destroyRecognizerLocked()

                if (committedWords.isNotEmpty() && error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    submitAccumulatedLocked()
                    return
                }

                val message = when (error) {
                    SpeechRecognizer.ERROR_AUDIO -> "Audio recording error. Check microphone access."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission denied."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "Network unavailable and offline English pack is not installed yet. Download it in Setup -> Step 5."
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy. Wait a moment and try again."
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                        "Offline English voice model not downloaded yet. Tap 'Download / Open Voice Settings' below or Setup -> Step 5."
                    else -> "Speech recognition error ($error). Try switching Offline/Online or use Skip Mic."
                }
                _uiState.value = _uiState.value.copy(
                    isListening = false,
                    liveTranscript = "",
                    micLevel = 0f,
                    statusMessage = null,
                    errorMessage = message,
                    needsModelDownload = languagePackMissing || networkFailure || error == SpeechRecognizer.ERROR_CLIENT
                )
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        runCatching {
            created.startListening(SpeechRecognitionHelper.buildEnglishIntent(preferOffline = preferOffline))
        }.onFailure { err ->
            if (sessionActive && !attemptedFallback && trySwitchEngineLocked()) {
                return
            }
            sessionActive = false
            destroyRecognizerLocked()
            _uiState.value = _uiState.value.copy(
                isListening = false,
                errorMessage = "Could not start listening (${err.message ?: "unknown error"}). Open Voice Input settings.",
                needsModelDownload = true
            )
        }
    }

    private fun trySwitchEngineLocked(): Boolean {
        val avail = SpeechRecognitionHelper.checkAvailability(appContext)
        attemptedFallback = true
        return if (usingOnDevice && avail.standardAvailable) {
            startBurst(useOnDevice = false, preferOffline = false)
            true
        } else if (!usingOnDevice && avail.onDeviceAvailable) {
            startBurst(useOnDevice = true, preferOffline = true)
            true
        } else {
            false
        }
    }

    companion object {
        private const val MAX_CONSECUTIVE_SILENT_BURSTS = 2
    }
}
