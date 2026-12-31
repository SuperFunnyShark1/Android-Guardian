package com.androidguardian.ui.screens

import android.Manifest
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.verticalScroll
import com.androidguardian.ui.theme.GuardianIcons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.androidguardian.challenge.ClozeChallengeHelper
import com.androidguardian.challenge.InAppSpeechController
import com.androidguardian.challenge.SpeechEnginePreference
import com.androidguardian.challenge.SpeechRecognitionHelper
import com.androidguardian.alarm.challenge.photo.PhotoChallengeCatalog
import com.androidguardian.alarm.challenge.photo.VerifierStatus
import com.androidguardian.data.LoadedArtwork
import com.androidguardian.ui.ActiveChallengeState
import com.androidguardian.ui.PhotoFirstChallengeState
import com.androidguardian.ui.components.MobileClipPhotoChallengeView
import com.androidguardian.ui.theme.ChBorder
import com.androidguardian.ui.theme.ChBorderStrong
import com.androidguardian.ui.theme.ChBtnFill
import com.androidguardian.ui.theme.ChCrimson
import com.androidguardian.ui.theme.ChEmber
import com.androidguardian.ui.theme.ChMuted
import com.androidguardian.ui.theme.ChSurface
import com.androidguardian.ui.theme.ChSurfaceDeep
import com.androidguardian.ui.theme.ChText
import com.androidguardian.ui.theme.LocalGuardianColors
import com.androidguardian.ui.theme.QuoteAttributionStyle
import com.androidguardian.ui.theme.QuoteInputStyle
import com.androidguardian.ui.theme.QuotePassageStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray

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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChallengeRunnerScreen(
    challenge: ActiveChallengeState?,
    photoFirstChallenge: PhotoFirstChallengeState? = null,
    artwork: LoadedArtwork? = null,
    nowEpochSec: Long,
    devSkipEnabled: Boolean,
    photoVerifierStatus: VerifierStatus = VerifierStatus.MODEL_MISSING,
    photoVerifierDetail: String = "",
    onVerifyChallengePhoto: suspend (android.graphics.Bitmap, String) -> com.androidguardian.alarm.challenge.photo.PhotoVerificationResult = { _, k ->
        com.androidguardian.alarm.challenge.photo.PhotoVerificationResult(
            passed = false,
            itemKey = k,
            score = 0f,
            threshold = 0f,
            positiveCosine = 0f,
            maxDistractorCosine = 0f,
            reason = "Photo verifier unavailable",
            status = VerifierStatus.MODEL_MISSING
        )
    },
    onSelectPhotoFirstSlot: (Int) -> Unit = {},
    onReplacePhotoFirstSlot: (Int, String) -> Unit = { _, _ -> },
    onPhotoFirstVerified: (Int) -> Unit = {},
    onSkipPhotoFirst: () -> Unit = {},
    onCancelPhotoFirst: () -> Unit = {},
    onUnloadPhotoVerifier: () -> Unit = {},
    onAudioListened: () -> Unit = {},
    onSubmitTyped: (String) -> Unit,
    onSubmitSpoken: (String, Long) -> Unit,
    onSkipMicOnce: () -> Unit,
    onDevSkip: () -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val semantics = LocalGuardianColors.current
    var typedInput by remember(challenge?.sessionId, challenge?.currentQuoteIndex, challenge?.currentStepName, challenge?.currentSegmentIndex) {
        mutableStateOf("")
    }
    var clozeMode by remember(challenge?.sessionId, challenge?.currentQuoteIndex) { mutableStateOf(false) }
    val clozeAnswers = remember(challenge?.sessionId, challenge?.currentQuoteIndex) { mutableStateMapOf<Int, String>() }
    var clozeFeedback by remember(challenge?.sessionId, challenge?.currentQuoteIndex) { mutableStateOf<String?>(null) }
    var showExplanation by rememberSaveable(challenge?.sessionId, challenge?.currentQuoteIndex) {
        mutableStateOf(false)
    }

    val speechController = remember(context) {
        InAppSpeechController(
            context = context,
            onTranscriptReady = { transcript, duration ->
                onSubmitSpoken(transcript, duration)
            }
        )
    }
    val speechUiState by speechController.uiState.collectAsState()
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    val stopQuoteAudio: () -> Unit = {
        runCatching {
            player?.pause()
            player?.seekTo(0L)
        }
    }
    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            stopQuoteAudio()
            speechController.startListening()
        } else {
            Toast.makeText(context, "Microphone permission denied. You can also use Skip Mic.", Toast.LENGTH_SHORT).show()
        }
    }
    DisposableEffect(speechController) {
        onDispose { speechController.destroy() }
    }
    DisposableEffect(Unit) {
        onDispose {
            player?.release()
            player = null
        }
    }
    val coroutineScope = rememberCoroutineScope()
    val typingBringIntoView = remember { BringIntoViewRequester() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = when {
                photoFirstChallenge?.isUninstall == true -> "Uninstall Photo Verification"
                photoFirstChallenge != null -> "Pause Photo Verification"
                else -> "Quote Challenge"
            },
            style = MaterialTheme.typography.headlineSmall
        )

        if (photoFirstChallenge != null) {
            DisposableEffect(Unit) {
                onDispose { onUnloadPhotoVerifier() }
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = ChSurface),
                border = BorderStroke(1.dp, ChCrimson),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (photoFirstChallenge.isUninstall) {
                            "UNINSTALL ANDROID GUARDIAN"
                        } else {
                            "PAUSE YOUTUBE & REELS ONLY"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = ChCrimson
                    )
                    Text(
                        text = if (photoFirstChallenge.isUninstall) {
                            "Step 1 of 2: Take 3 photos first (swappable within the 7 allowed objects), then complete 6 quotes. Skipping adds +3 quotes (9 total). Completing this challenge disarms protection and opens Android's uninstall dialog."
                        } else {
                            "Step 1 of 2: Take 3 photos first (swappable within the 7 allowed objects), then complete 4 quotes. Skipping adds +3 quotes (7 total). Adult DNS, blocked sites/apps, Tamper Guard & blocked Instagram profiles never pause."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = ChText
                    )
                    Button(
                        onClick = onCancelPhotoFirst,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ChBtnFill,
                            contentColor = ChText
                        ),
                        border = BorderStroke(1.dp, ChBorderStrong),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Step Back & Keep Protection")
                    }
                }
            }
            MobileClipPhotoChallengeView(
                headerTitle = "Step 1 of 2 · Photo Verification",
                itemKeys = photoFirstChallenge.itemKeys,
                verifiedIndices = photoFirstChallenge.verifiedIndices,
                currentIndex = photoFirstChallenge.currentIndex,
                allowedPool = PhotoChallengeCatalog.PAUSE_POOL_KEYS,
                verifierStatus = photoVerifierStatus,
                verifierDetail = photoVerifierDetail,
                primaryAccent = ChEmber,
                cardBorderColor = ChBorder,
                skipButtonLabel = "Skip Photos (+${photoFirstChallenge.remainingCount} Quote${if (photoFirstChallenge.remainingCount == 1) "" else "s"} → ${photoFirstChallenge.nextQuotesIfSkipped} Quotes Total)",
                onSelectSlot = onSelectPhotoFirstSlot,
                onReplaceSlot = onReplacePhotoFirstSlot,
                onVerifyBitmap = onVerifyChallengePhoto,
                onSlotVerified = onPhotoFirstVerified,
                onSkipPhotos = onSkipPhotoFirst,
                onDevSimulatePhotoPass = { onPhotoFirstVerified(photoFirstChallenge.currentIndex) }
            )
            return@Column
        }

        if (challenge == null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("No active challenge", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Challenges start automatically when you pause YouTube & Reels protection, remove a blocked rule, release Device Owner, or uninstall Android Guardian.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            return@Column
        }

        challenge.notice?.let { notice ->
            Card(
                colors = CardDefaults.cardColors(containerColor = ChSurfaceDeep),
                border = BorderStroke(1.dp, ChEmber),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = ChEmber,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        val remSecs = (challenge.expiresAtEpochSec - nowEpochSec).coerceAtLeast(0L)

        // Pitch-Black Obsidian Reckoning Banner + Frictionless Step-Back CTA
        Card(
            colors = CardDefaults.cardColors(containerColor = ChSurface),
            border = BorderStroke(1.dp, ChCrimson),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "STOP. THINK. KNOW WHAT YOU ARE DOING.",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = ChCrimson
                )
                Text(
                    text = "Action: ${challenge.actionLabel}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ChText
                )
                Button(
                    onClick = onCancel,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ChBtnFill,
                        contentColor = ChText
                    ),
                    border = BorderStroke(1.dp, ChBorderStrong),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Step Back & Keep Protection")
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                "Quote ${challenge.currentQuoteIndex + 1} / ${challenge.totalQuotes} • ${challenge.quoteCategory}",
                style = MaterialTheme.typography.labelMedium,
                color = ChEmber
            )
            Text(
                "Timeout ${remSecs / 60}:${(remSecs % 60).toString().padStart(2, '0')}",
                style = MaterialTheme.typography.labelMedium,
                color = ChMuted
            )
        }

        // Persistent Western Public-Domain Painting across ALL steps of the active quote
        if (artwork != null && !artwork.bitmap.isRecycled) {
            Card(
                colors = CardDefaults.cardColors(containerColor = ChSurface),
                border = BorderStroke(1.dp, ChBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Image(
                        bitmap = artwork.bitmap.asImageBitmap(),
                        contentDescription = artwork.entry.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 160.dp, max = 260.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                    Text(
                        text = "${artwork.entry.title} — ${artwork.entry.artist} (${artwork.entry.year})",
                        style = MaterialTheme.typography.titleSmall,
                        color = ChText
                    )
                    if (artwork.entry.significance.isNotBlank()) {
                        Text(
                            text = artwork.entry.significance,
                            style = MaterialTheme.typography.bodySmall,
                            color = ChMuted
                        )
                    }
                }
            }
        }

        // Serious Serif quote passage card (selection disabled)
        Card(
            colors = CardDefaults.cardColors(containerColor = ChSurface),
            border = BorderStroke(1.dp, ChBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            DisableSelection {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(challenge.quoteText, style = QuotePassageStyle.copy(color = ChText))
                    Text(challenge.quoteAttribution, style = QuoteAttributionStyle.copy(color = ChEmber))
                }
            }
        }

        if (challenge.quoteExplanation.isNotBlank()) {
            TextButton(
                onClick = { showExplanation = !showExplanation },
                modifier = Modifier.align(Alignment.Start)
            ) {
                Text(
                    if (showExplanation) "Hide Explanation" else "Show Explanation",
                    color = ChEmber
                )
                Icon(
                    imageVector = if (showExplanation) GuardianIcons.ExpandLess else GuardianIcons.ExpandMore,
                    contentDescription = null,
                    tint = ChEmber
                )
            }
            if (showExplanation) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = ChSurfaceDeep),
                    border = BorderStroke(1.dp, ChBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = challenge.quoteExplanation,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ChText,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }

        // Media3 ExoPlayer Ogg Vorbis playback + visual fallback
        val normalizedAudioPath = remember(challenge.audioFile) {
            challenge.audioFile?.trimStart('/')?.let { raw ->
                if (raw.startsWith("audio/")) raw else "audio/$raw"
            }
        }
        val audioAvailable = remember(normalizedAudioPath) {
            if (normalizedAudioPath.isNullOrBlank()) false else runCatching {
                context.assets.open(normalizedAudioPath).use { true }
            }.getOrDefault(false)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    if (speechUiState.isListening) {
                        speechController.cancel()
                    }
                    if (audioAvailable && normalizedAudioPath != null) {
                        val activePlayer = player ?: ExoPlayer.Builder(context).build().also {
                            player = it
                        }
                        activePlayer.setMediaItem(MediaItem.fromUri(Uri.parse("asset:///$normalizedAudioPath")))
                        activePlayer.prepare()
                        activePlayer.play()
                    }
                },
                enabled = audioAvailable && !speechUiState.isListening
            ) {
                Text(
                    when {
                        !audioAvailable -> "Audio Not Synced"
                        speechUiState.isListening -> "Audio Disabled While Recording"
                        else -> "Play / Replay Audio"
                    }
                )
            }
        }

        // Step input: listen_audio / type_segment / speak_quote
        when (challenge.currentStepName) {
            "listen_audio" -> {
                Text(
                    "Step: Listen to Quote Audio",
                    style = MaterialTheme.typography.labelMedium,
                    color = ChEmber
                )
                Button(
                    onClick = onAudioListened,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("I Listened — Continue")
                }
            }
            "speak_quote" -> {
                Text(
                    "Step: Speak Quote Aloud",
                    style = MaterialTheme.typography.labelMedium,
                    color = ChEmber
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = speechUiState.preferredEngine == SpeechEnginePreference.OFFLINE,
                        enabled = !speechUiState.isListening,
                        onClick = { speechController.setPreferredEngine(SpeechEnginePreference.OFFLINE) },
                        label = { Text("Offline (On-Device)") }
                    )
                    FilterChip(
                        selected = speechUiState.preferredEngine == SpeechEnginePreference.ONLINE,
                        enabled = !speechUiState.isListening,
                        onClick = { speechController.setPreferredEngine(SpeechEnginePreference.ONLINE) },
                        label = { Text("Online") }
                    )
                }
                Button(
                    onClick = {
                        if (speechUiState.isListening) {
                            speechController.finishAndVerify()
                        } else if (!speechController.hasMicrophonePermission()) {
                            stopQuoteAudio()
                            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            stopQuoteAudio()
                            speechController.startListening()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (speechUiState.isListening) "Done Speaking — Verify"
                        else "Start Speaking"
                    )
                }
                if (speechUiState.isListening) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Mic Level",
                            style = MaterialTheme.typography.labelSmall,
                            color = ChMuted
                        )
                        LinearProgressIndicator(
                            progress = { speechUiState.micLevel.coerceIn(0.04f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                            color = ChEmber
                        )
                    }
                    OutlinedButton(
                        onClick = { speechController.cancel() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Clear & Restart Recording")
                    }
                }
                speechUiState.statusMessage?.let { status ->
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = ChEmber
                    )
                }
                if (speechUiState.liveTranscript.isNotBlank()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = ChSurfaceDeep),
                        border = BorderStroke(1.dp, ChBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Heard so far: ${speechUiState.liveTranscript}",
                            style = MaterialTheme.typography.bodySmall,
                            color = ChText,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
                speechUiState.errorMessage?.let { errMsg ->
                    Text(
                        text = errMsg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    if (speechUiState.needsModelDownload) {
                        OutlinedButton(
                            onClick = {
                                val triggered = SpeechRecognitionHelper.triggerOfflineEnglishModelDownload(context)
                                if (triggered) {
                                    Toast.makeText(
                                        context,
                                        "Requested offline English voice pack download. Also opening Voice Input settings...",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                                SpeechRecognitionHelper.openVoiceInputSettings(context)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Download / Open Voice Input Settings")
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        speechController.cancel()
                        onSkipMicOnce()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (challenge.micSkipApplied) "Skip Mic Step"
                        else "Skip Mic (+1 Distinct Quote, once per session)"
                    )
                }
            }
            else -> {
                Text(
                    "Step: Type Segment ${challenge.currentSegmentIndex + 1} / ${challenge.totalSegments}",
                    style = MaterialTheme.typography.labelMedium,
                    color = ChEmber
                )
                challenge.expectedSegmentText?.let { expectedSeg ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = ChSurfaceDeep),
                        border = BorderStroke(1.dp, ChBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        DisableSelection {
                            Text(
                                text = expectedSeg,
                                style = QuoteInputStyle.copy(color = ChText),
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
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
                                Text(msg, style = MaterialTheme.typography.bodySmall, color = semantics.success)
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .bringIntoViewRequester(typingBringIntoView),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CompositionLocalProvider(LocalTextToolbar provides NoOpTextToolbar) {
                            OutlinedTextField(
                                value = typedInput,
                                onValueChange = { typedInput = it },
                                textStyle = QuoteInputStyle,
                                label = { Text("Type current segment (copy/paste disabled)") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusEvent { focusState ->
                                        if (focusState.isFocused) {
                                            coroutineScope.launch {
                                                delay(220L)
                                                typingBringIntoView.bringIntoView()
                                            }
                                        }
                                    },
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
                }
            }
        }

        if (challenge.lastFeedback != null) {
            Text(challenge.lastFeedback, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }

        // Color-coded WordDiff summary if present
        challenge.lastWordDiffJson?.let { raw ->
            val arr = runCatching { JSONArray(raw) }.getOrNull()
            if (arr != null && arr.length() > 0) {
                Text("Word Match Feedback:", style = MaterialTheme.typography.labelMedium, color = semantics.success)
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
    }
}
