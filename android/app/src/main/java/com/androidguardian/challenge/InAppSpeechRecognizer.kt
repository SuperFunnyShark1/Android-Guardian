package com.androidguardian.challenge

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
    val partialTranscript: String = "",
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

    fun buildEnglishIntent(preferOffline: Boolean): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, Locale.US.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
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
 * In-app SpeechRecognizer wrapper that avoids the external Google Voice Search popup
 * ("Voice search isn't available" on Samsung One UI). Prefers Android 12+ on-device
 * recognition and automatically falls back to standard SpeechRecognizer if the offline
 * language pack is not yet downloaded.
 */
class InAppSpeechController(
    context: Context,
    private val onTranscriptReady: (transcript: String, durationMs: Long) -> Unit,
    private val onInteraction: () -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var speechStartMs: Long = 0L
    private var usingOnDevice: Boolean = false
    private var attemptedFallback: Boolean = false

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
            attemptedFallback = false
            val avail = SpeechRecognitionHelper.checkAvailability(appContext)
            when {
                avail.onDeviceAvailable -> startWithEngine(useOnDevice = true, preferOffline = true)
                avail.standardAvailable -> startWithEngine(useOnDevice = false, preferOffline = false)
                else -> {
                    _uiState.value = SpeechListenUiState(
                        isListening = false,
                        errorMessage = "No speech recognition engine found. Open Voice Input settings and enable 'Speech Recognition and Synthesis from Google', or use Skip Mic.",
                        needsModelDownload = true
                    )
                }
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            onInteraction()
            runCatching { recognizer?.stopListening() }
            _uiState.value = _uiState.value.copy(
                isListening = false,
                statusMessage = "Processing speech..."
            )
        }
    }

    fun cancel() {
        mainHandler.post {
            destroyRecognizerLocked()
            _uiState.value = SpeechListenUiState()
        }
    }

    fun destroy() {
        mainHandler.post {
            destroyRecognizerLocked()
        }
    }

    private fun destroyRecognizerLocked() {
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun startWithEngine(useOnDevice: Boolean, preferOffline: Boolean) {
        destroyRecognizerLocked()
        usingOnDevice = useOnDevice

        val created = runCatching {
            if (useOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
            } else {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            }
        }.getOrNull()

        if (created == null) {
            if (useOnDevice && !attemptedFallback && SpeechRecognizer.isRecognitionAvailable(appContext)) {
                attemptedFallback = true
                startWithEngine(useOnDevice = false, preferOffline = false)
                return
            }
            _uiState.value = SpeechListenUiState(
                isListening = false,
                errorMessage = "Could not initialize speech recognizer. Enable Google Speech Recognition in Voice Input settings.",
                needsModelDownload = true
            )
            return
        }

        recognizer = created
        speechStartMs = System.currentTimeMillis()
        _uiState.value = SpeechListenUiState(
            isListening = true,
            partialTranscript = "",
            statusMessage = if (useOnDevice) "Listening offline... Read the quote aloud" else "Listening... Read the quote aloud",
            errorMessage = null,
            needsModelDownload = false
        )

        created.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                _uiState.value = _uiState.value.copy(
                    isListening = true,
                    statusMessage = if (usingOnDevice) "Listening (on-device)... Read the quote aloud" else "Listening... Read the quote aloud"
                )
            }

            override fun onBeginningOfSpeech() {
                onInteraction()
                speechStartMs = System.currentTimeMillis()
            }

            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                _uiState.value = _uiState.value.copy(
                    isListening = false,
                    statusMessage = "Verifying speech..."
                )
            }

            override fun onPartialResults(partialResults: Bundle?) {
                onInteraction()
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                if (partial.isNotBlank()) {
                    _uiState.value = _uiState.value.copy(partialTranscript = partial)
                }
            }

            override fun onResults(results: Bundle?) {
                onInteraction()
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val transcript = matches?.firstOrNull().orEmpty().ifBlank { _uiState.value.partialTranscript }
                val duration = (System.currentTimeMillis() - speechStartMs).coerceAtLeast(1000L)
                destroyRecognizerLocked()
                _uiState.value = SpeechListenUiState(
                    isListening = false,
                    partialTranscript = transcript,
                    statusMessage = null,
                    errorMessage = null
                )
                onTranscriptReady(transcript, duration)
            }

            override fun onError(error: Int) {
                val partial = _uiState.value.partialTranscript
                val languagePackMissing = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE

                if (usingOnDevice && !attemptedFallback) {
                    if (languagePackMissing) {
                        SpeechRecognitionHelper.triggerOfflineEnglishModelDownload(appContext)
                    }
                    if (SpeechRecognizer.isRecognitionAvailable(appContext)) {
                        attemptedFallback = true
                        startWithEngine(useOnDevice = false, preferOffline = false)
                        return
                    }
                }

                destroyRecognizerLocked()

                // If we already captured partial words before a timeout, submit them rather than discarding
                if ((error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_NO_MATCH) &&
                    partial.isNotBlank()
                ) {
                    val duration = (System.currentTimeMillis() - speechStartMs).coerceAtLeast(1000L)
                    _uiState.value = SpeechListenUiState(isListening = false, partialTranscript = partial)
                    onTranscriptReady(partial, duration)
                    return
                }

                val message = when (error) {
                    SpeechRecognizer.ERROR_AUDIO -> "Audio recording error. Check microphone access."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission denied."
                    SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized. Speak clearly and try again."
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard. Tap 'Speak Quote' and start reading."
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
                    partialTranscript = "",
                    statusMessage = null,
                    errorMessage = message,
                    needsModelDownload = languagePackMissing ||
                        error == SpeechRecognizer.ERROR_NETWORK ||
                        error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
                        error == SpeechRecognizer.ERROR_CLIENT
                )
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        runCatching {
            created.startListening(SpeechRecognitionHelper.buildEnglishIntent(preferOffline = preferOffline))
        }.onFailure { err ->
            if (useOnDevice && !attemptedFallback && SpeechRecognizer.isRecognitionAvailable(appContext)) {
                attemptedFallback = true
                startWithEngine(useOnDevice = false, preferOffline = false)
            } else {
                destroyRecognizerLocked()
                _uiState.value = SpeechListenUiState(
                    isListening = false,
                    errorMessage = "Could not start listening (${err.message ?: "unknown error"}). Open Voice Input settings.",
                    needsModelDownload = true
                )
            }
        }
    }
}
