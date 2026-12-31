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
            // Generous silence thresholds so breathing pauses or softer voices on
            // long quotes do not cut off mid-sentence.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 5_000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4_000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 8_000L)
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
 * In-app continuous SpeechRecognizer wrapper designed for accents and long quotes:
 * - Avoids the external Google Voice Search popup ("Voice search isn't available").
 * - Prefers higher-accuracy standard/online recognition when internet is available
 *   (much stronger for accents), falling back seamlessly to Android 12+ on-device
 *   offline recognition when offline or on network error.
 * - Accumulates multiple bursts across breathing pauses on long quotes until the
 *   user taps "Done Speaking — Verify".
 * - Publishes live RMS microphone level so the user can see voice pickup clearly.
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
    private val committedParts = mutableListOf<String>()
    private var currentPartial: String = ""
    private var restartRunnable: Runnable? = null

    private val _uiState = MutableStateFlow(SpeechListenUiState())
    val uiState: StateFlow<SpeechListenUiState> = _uiState.asStateFlow()

    fun hasMicrophonePermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    fun startListening() {
        mainHandler.post {
            onInteraction()
            if (!hasMicrophonePermission()) {
                _uiState.value = SpeechListenUiState(
                    isListening = false,
                    errorMessage = "Microphone permission is required to speak the quote."
                )
                return@post
            }
            clearPendingRestart()
            committedParts.clear()
            currentPartial = ""
            sessionActive = true
            finalizing = false
            attemptedFallback = false
            sessionStartMs = System.currentTimeMillis()

            val avail = SpeechRecognitionHelper.checkAvailability(appContext)
            val online = SpeechRecognitionHelper.hasValidatedInternet(appContext)
            when {
                // When internet is available, standard cloud recognizer is far more accurate for accents
                online && avail.standardAvailable -> startBurst(useOnDevice = false, preferOffline = false)
                avail.onDeviceAvailable -> startBurst(useOnDevice = true, preferOffline = true)
                avail.standardAvailable -> startBurst(useOnDevice = false, preferOffline = false)
                else -> {
                    sessionActive = false
                    _uiState.value = SpeechListenUiState(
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
                // Safety fallback if the recognizer does not fire onResults within 1.5s
                val fallback = Runnable {
                    if (finalizing) {
                        submitAccumulatedLocked()
                    }
                }
                restartRunnable = fallback
                mainHandler.postDelayed(fallback, 1_500L)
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
            committedParts.clear()
            currentPartial = ""
            destroyRecognizerLocked()
            _uiState.value = SpeechListenUiState()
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

    private fun combinedTranscriptLocked(): String {
        val parts = if (currentPartial.isNotBlank()) {
            committedParts + currentPartial.trim()
        } else {
            committedParts.toList()
        }
        return parts.joinToString(" ").replace(Regex("\\s+"), " ").trim()
    }

    private fun submitAccumulatedLocked() {
        clearPendingRestart()
        finalizing = false
        sessionActive = false
        val transcript = combinedTranscriptLocked()
        val duration = (System.currentTimeMillis() - sessionStartMs).coerceAtLeast(1000L)
        destroyRecognizerLocked()
        committedParts.clear()
        currentPartial = ""
        _uiState.value = SpeechListenUiState(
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

    private fun scheduleNextBurstLocked(delayMs: Long = 180L) {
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
            _uiState.value = SpeechListenUiState(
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
            statusMessage = "Listening ($engineLabel)... Read the full quote, then tap 'Done Speaking — Verify'.",
            errorMessage = null,
            needsModelDownload = false
        )

        created.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (!sessionActive) return
                val mode = if (usingOnDevice) "Offline" else "Online"
                _uiState.value = _uiState.value.copy(
                    isListening = true,
                    statusMessage = "Listening ($mode)... Keep reading, tap 'Done Speaking — Verify' when finished."
                )
            }

            override fun onBeginningOfSpeech() {
                onInteraction()
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (!sessionActive) return
                // Typical Android SpeechRecognizer rmsdB range is ~ -2f to +10f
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
                    committedParts.add(segment)
                }
                _uiState.value = _uiState.value.copy(
                    liveTranscript = combinedTranscriptLocked(),
                    micLevel = 0f
                )

                if (finalizing || !sessionActive) {
                    submitAccumulatedLocked()
                } else {
                    // Automatically keep listening across breathing pauses for long quotes
                    scheduleNextBurstLocked(160L)
                }
            }

            override fun onError(error: Int) {
                if (currentPartial.isNotBlank()) {
                    committedParts.add(currentPartial.trim())
                    currentPartial = ""
                }
                _uiState.value = _uiState.value.copy(
                    liveTranscript = combinedTranscriptLocked(),
                    micLevel = 0f
                )

                if (finalizing) {
                    submitAccumulatedLocked()
                    return
                }

                // Recoverable pause errors during continuous reading: just keep listening!
                if (sessionActive && (
                        error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    )
                ) {
                    scheduleNextBurstLocked(200L)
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

                // If we already captured words before an error, submit them so work isn't lost
                val accumulated = combinedTranscriptLocked()
                if (accumulated.isNotBlank() && error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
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
                    else -> "Speech recognition error ($error). Check Voice Input settings or use Skip Mic."
                }
                _uiState.value = SpeechListenUiState(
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
            _uiState.value = SpeechListenUiState(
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
}
