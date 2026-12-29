package com.androidguardian.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.androidguardian.challenge.ClozeChallengeHelper
import com.androidguardian.challenge.StepGateManager
import com.androidguardian.ui.ActiveChallengeState
import com.androidguardian.ui.theme.AccentAmber
import com.androidguardian.ui.theme.AccentEmerald
import com.androidguardian.ui.theme.QuoteAttributionStyle
import com.androidguardian.ui.theme.QuoteInputStyle
import com.androidguardian.ui.theme.QuotePassageStyle
import org.json.JSONArray
import java.util.Locale

private val NoOpTextToolbar = object : TextToolbar {
    override val status: TextToolbarStatus = TextToolbarStatus.Hidden
    override fun hide() {}
    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?
    ) {}
}

@Composable
fun ChallengeRunnerScreen(
    challenge: ActiveChallengeState?,
    nowEpochSec: Long,
    devSkipEnabled: Boolean,
    onSubmitTyped: (String) -> Unit,
    onSubmitSpoken: (String, Long) -> Unit,
    onSkipMicOnce: () -> Unit,
    onDevSkip: () -> Unit,
    onCancel: () -> Unit,
    onVerifyExternalProof: (String, Boolean) -> Boolean = { _, _ -> false },
    onIssueStubProof: () -> String = { "" }
) {
    val context = LocalContext.current
    var typedInput by remember(challenge?.sessionId, challenge?.currentQuoteIndex, challenge?.currentStepName) {
        mutableStateOf("")
    }
    var clozeMode by remember(challenge?.sessionId, challenge?.currentQuoteIndex) { mutableStateOf(false) }
    val clozeAnswers = remember(challenge?.sessionId, challenge?.currentQuoteIndex) { mutableStateMapOf<Int, String>() }
    var clozeFeedback by remember(challenge?.sessionId, challenge?.currentQuoteIndex) { mutableStateOf<String?>(null) }
    var proofInput by remember { mutableStateOf("") }
    var proofFeedback by remember { mutableStateOf<String?>(null) }
    var speechStartMs by remember { mutableStateOf(0L) }

    val stepGateManager = remember { StepGateManager(context) }
    val stepGateState by stepGateManager.state.collectAsState()
    val activityPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        stepGateManager.start()
    }
    DisposableEffect(Unit) {
        onDispose { stepGateManager.stop() }
    }

    val speechLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val transcript = matches?.firstOrNull().orEmpty()
            val duration = (System.currentTimeMillis() - speechStartMs).coerceAtLeast(1000L)
            onSubmitSpoken(transcript, duration)
        }
    }

    val player = remember {
        ExoPlayer.Builder(context).build()
    }
    DisposableEffect(Unit) {
        onDispose { player.release() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Quote Challenge", style = MaterialTheme.typography.headlineSmall)

        if (challenge == null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("No active challenge", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Challenges start automatically when you pause protection, remove a blocked domain, or disable YouTube AI Guard.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            return@Column
        }

        val remSecs = (challenge.expiresAtEpochSec - nowEpochSec).coerceAtLeast(0L)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                "Quote ${challenge.currentQuoteIndex + 1} / ${challenge.totalQuotes} • ${challenge.quoteCategory}",
                style = MaterialTheme.typography.labelMedium,
                color = AccentAmber
            )
            Text(
                "Timeout ${remSecs / 60}:${(remSecs % 60).toString().padStart(2, '0')}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Serious Serif quote passage card (selection disabled)
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            DisableSelection {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(challenge.quoteText, style = QuotePassageStyle)
                    Text(challenge.quoteAttribution, style = QuoteAttributionStyle)
                }
            }
        }

        // Media3 ExoPlayer Ogg Vorbis playback + visual fallback
        val audioFile = challenge.audioFile
        val audioAvailable = remember(audioFile) {
            if (audioFile.isNullOrBlank()) false else runCatching {
                context.assets.open("audio/$audioFile").use { true }
            }.getOrDefault(false)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    if (audioAvailable && audioFile != null) {
                        player.setMediaItem(MediaItem.fromUri(Uri.parse("asset:///audio/$audioFile")))
                        player.prepare()
                        player.play()
                    }
                },
                enabled = audioAvailable
            ) {
                Text(if (audioAvailable) "Play / Replay Audio" else "Audio Not Synced")
            }
            OutlinedButton(onClick = onCancel) {
                Text("Cancel")
            }
        }

        // Step input (typing segment / Cloze recall mode)
        val isSpeakStep = challenge.currentStepName.contains("speak", ignoreCase = true)
        if (!isSpeakStep) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !clozeMode,
                    onClick = { clozeMode = false },
                    label = { Text("Exact Typing") }
                )
                FilterChip(
                    selected = clozeMode,
                    onClick = { clozeMode = true },
                    label = { Text("Cloze Recall") }
                )
            }

            if (clozeMode) {
                val puzzle = remember(challenge.quoteText) { ClozeChallengeHelper.buildPuzzle(challenge.quoteText) }
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(puzzle.maskedText, style = QuoteInputStyle)
                        puzzle.blanks.forEach { blank ->
                            OutlinedTextField(
                                value = clozeAnswers[blank.index].orEmpty(),
                                onValueChange = { clozeAnswers[blank.index] = it },
                                label = { Text("Blank [${blank.index}]") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Button(
                            onClick = {
                                val res = ClozeChallengeHelper.verify(puzzle, clozeAnswers)
                                clozeFeedback = if (res.passed) {
                                    "All ${res.totalBlanks} blanks matched! Switch to Exact Typing to advance."
                                } else {
                                    "Matched ${res.matchedCount}/${res.totalBlanks}. Recheck blanks: ${res.wrongIndices.joinToString(", ")}"
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Check Cloze Recall")
                        }
                        clozeFeedback?.let { msg ->
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = AccentEmerald)
                        }
                    }
                }
            } else {
                CompositionLocalProvider(LocalTextToolbar provides NoOpTextToolbar) {
                    OutlinedTextField(
                        value = typedInput,
                        onValueChange = { typedInput = it },
                        textStyle = QuoteInputStyle,
                        label = { Text("Type current segment (copy/paste disabled)") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3
                    )
                }
                Button(
                    onClick = { onSubmitTyped(typedInput) },
                    enabled = typedInput.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Verify Segment")
                }
            }
        } else {
            Button(
                onClick = {
                    speechStartMs = System.currentTimeMillis()
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.ENGLISH.toLanguageTag())
                        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                        putExtra(RecognizerIntent.EXTRA_PROMPT, "Read the quote aloud")
                    }
                    runCatching { speechLauncher.launch(intent) }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Speak Quote (Offline Preferred)")
            }
            OutlinedButton(
                onClick = onSkipMicOnce,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (challenge.micSkipApplied) "Skip Mic Step"
                    else "Skip Mic (+1 Distinct Quote, once per session)"
                )
            }
        }

        if (challenge.lastFeedback != null) {
            Text(challenge.lastFeedback, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }

        // Color-coded WordDiff summary if present
        challenge.lastWordDiffJson?.let { raw ->
            val arr = runCatching { JSONArray(raw) }.getOrNull()
            if (arr != null && arr.length() > 0) {
                Text("Word Match Feedback:", style = MaterialTheme.typography.labelMedium, color = AccentEmerald)
                val summary = (0 until minOf(arr.length(), 18)).joinToString(" ") { i ->
                    val item = arr.optJSONObject(i)
                    val word = item?.optString("expected").orEmpty()
                    val status = item?.optJSONObject("kind")?.optString("status") ?: "matched"
                    when (status) {
                        "matched" -> word
                        "misheard" -> "~$word~"
                        else -> "[$word]"
                    }
                }
                Text(summary, style = QuoteInputStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        if (devSkipEnabled) {
            OutlinedButton(onClick = onDevSkip, modifier = Modifier.fillMaxWidth()) {
                Text("DEV SKIP STEP (Remove before release)")
            }
        }

        // Phase F: TYPE_STEP_COUNTER step-gate with graceful fallback
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Physical Step-Gate (Optional)", style = MaterialTheme.typography.titleSmall)
                Text(
                    stepGateState.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (stepGateState.goalReached) AccentEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !stepGateManager.hasActivityRecognitionPermission()) {
                            activityPermLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                        } else {
                            stepGateManager.start()
                        }
                    }) {
                        Text(if (stepGateState.active) "Restart Steps" else "Start Step-Gate")
                    }
                    if (stepGateState.active) {
                        OutlinedButton(onClick = { stepGateManager.stop() }) {
                            Text("Stop")
                        }
                    }
                }
            }
        }

        // Phase F: NFC / QR unlock stub hooked into ExternalProofVerifier
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("External Proof (NFC / QR Stub)", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = proofInput,
                    onValueChange = { proofInput = it },
                    label = { Text("guardian-proof:v1:<nonce>:<hmac>") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        proofInput = onIssueStubProof()
                        proofFeedback = "Sample HMAC proof generated."
                    }) {
                        Text("Generate Stub")
                    }
                    OutlinedButton(
                        onClick = {
                            val ok = onVerifyExternalProof(proofInput, false)
                            proofFeedback = if (ok) "Proof verified (stub)." else "Proof rejected."
                        },
                        enabled = proofInput.isNotBlank()
                    ) {
                        Text("Verify QR")
                    }
                    OutlinedButton(
                        onClick = {
                            val ok = onVerifyExternalProof(proofInput, true)
                            proofFeedback = if (ok) "NFC proof verified (stub)." else "NFC proof rejected."
                        },
                        enabled = proofInput.isNotBlank()
                    ) {
                        Text("Verify NFC")
                    }
                }
                proofFeedback?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = AccentAmber)
                }
            }
        }
    }
}
