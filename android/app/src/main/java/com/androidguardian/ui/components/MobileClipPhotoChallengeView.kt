package com.androidguardian.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.view.Surface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.androidguardian.BuildConfig
import com.androidguardian.alarm.challenge.photo.ExifBitmapHelper
import com.androidguardian.alarm.challenge.photo.PhotoChallengeCatalog
import com.androidguardian.alarm.challenge.photo.PhotoVerificationResult
import com.androidguardian.alarm.challenge.photo.VerifierStatus
import com.androidguardian.ui.theme.AccentEmerald
import com.androidguardian.ui.theme.ChBgBlack
import com.androidguardian.ui.theme.ChBorder
import com.androidguardian.ui.theme.ChBorderStrong
import com.androidguardian.ui.theme.ChBtnFill
import com.androidguardian.ui.theme.ChCrimson
import com.androidguardian.ui.theme.ChEmber
import com.androidguardian.ui.theme.ChMuted
import com.androidguardian.ui.theme.ChSurface
import com.androidguardian.ui.theme.ChSurfaceDeep
import com.androidguardian.ui.theme.ChText
import com.androidguardian.ui.theme.GuardianIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MobileClipPhotoChallengeView(
    headerTitle: String,
    itemKeys: List<String>,
    verifiedIndices: Set<Int>,
    currentIndex: Int,
    allowedPool: List<String>,
    verifierStatus: VerifierStatus,
    verifierDetail: String,
    primaryAccent: Color,
    cardBorderColor: Color,
    skipButtonLabel: String? = null,
    backupActionLabel: String? = null,
    onInteraction: () -> Unit = {},
    onSelectSlot: (Int) -> Unit = {},
    onReplaceSlot: (Int, String) -> Unit,
    onVerifyBitmap: suspend (Bitmap, String) -> PhotoVerificationResult,
    onSlotVerified: (Int) -> Unit,
    onSkipPhotos: (() -> Unit)? = null,
    onBackupAction: (() -> Unit)? = null,
    onDevSimulatePhotoPass: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val safeIndex = currentIndex.coerceIn(0, (itemKeys.size - 1).coerceAtLeast(0))
    val targetKey = itemKeys.getOrElse(safeIndex) { allowedPool.firstOrNull().orEmpty() }
    val targetItem = remember(targetKey) { PhotoChallengeCatalog.find(targetKey) }

    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val cameraPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
        onInteraction()
    }

    var useFrontCamera by remember(targetKey) { mutableStateOf(targetItem?.preferFrontCamera == true) }
    var flashOn by remember { mutableStateOf(false) }
    var showObjectPicker by remember(safeIndex) { mutableStateOf(false) }
    var capturedBitmap by remember(safeIndex, targetKey) { mutableStateOf<Bitmap?>(null) }
    var isVerifying by remember { mutableStateOf(false) }
    var feedback by remember(safeIndex, targetKey) { mutableStateOf<String?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var boundProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { boundProvider?.unbindAll() }
            runCatching { capturedBitmap?.recycle() }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = ChSurface),
        border = BorderStroke(1.dp, cardBorderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "$headerTitle (${verifiedIndices.size} / ${itemKeys.size} verified)",
                style = MaterialTheme.typography.titleMedium,
                color = primaryAccent
            )
            Text(
                text = "Target: ${targetItem?.displayName ?: PhotoChallengeCatalog.labelFor(targetKey)}",
                style = MaterialTheme.typography.titleSmall,
                color = ChText
            )
            Text(
                text = targetItem?.hint ?: "Frame the requested object squarely inside the center box.",
                style = MaterialTheme.typography.bodySmall,
                color = ChMuted
            )

            // Slot strip allowing visibility and selection across unverified slots
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemKeys.forEachIndexed { idx, key ->
                    val verified = idx in verifiedIndices
                    val active = idx == safeIndex
                    val chipBg = when {
                        verified -> AccentEmerald.copy(alpha = 0.16f)
                        active -> primaryAccent.copy(alpha = 0.16f)
                        else -> ChBtnFill
                    }
                    val chipBorder = when {
                        verified -> AccentEmerald
                        active -> primaryAccent
                        else -> ChBorderStrong
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = chipBg,
                        border = BorderStroke(1.dp, chipBorder),
                        modifier = Modifier.clickable(enabled = !verified) {
                            onInteraction()
                            runCatching { capturedBitmap?.recycle() }
                            capturedBitmap = null
                            onSelectSlot(idx)
                        }
                    ) {
                        Text(
                            text = "#${idx + 1} ${PhotoChallengeCatalog.labelFor(key)}${if (verified) " ✓" else ""}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (verified) AccentEmerald else if (active) primaryAccent else ChText,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            if (safeIndex !in verifiedIndices && allowedPool.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = verifierDetail,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (verifierStatus == VerifierStatus.READY) ChMuted else ChCrimson,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = {
                        onInteraction()
                        showObjectPicker = !showObjectPicker
                    }) {
                        Text(
                            text = if (showObjectPicker) "Hide Object List" else "Change Object",
                            color = primaryAccent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                if (showObjectPicker) {
                    val verifiedKeys = verifiedIndices.mapNotNull { itemKeys.getOrNull(it)?.lowercase() }.toSet()
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Select another allowed item for photo #${safeIndex + 1}:",
                            style = MaterialTheme.typography.labelMedium,
                            color = ChMuted
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            allowedPool.forEach { poolKey ->
                                val isCurrent = poolKey.equals(targetKey, ignoreCase = true)
                                val isLockedVerified = poolKey.lowercase() in verifiedKeys
                                val isOtherSlot = !isCurrent && itemKeys.any { it.equals(poolKey, ignoreCase = true) }
                                val chipLabel = buildString {
                                    append(PhotoChallengeCatalog.labelFor(poolKey))
                                    if (isLockedVerified) append(" ✓")
                                    else if (isOtherSlot) append(" (Swap)")
                                }
                                FilterChip(
                                    selected = isCurrent,
                                    enabled = !isLockedVerified && !isVerifying,
                                    onClick = {
                                        onInteraction()
                                        if (!isCurrent) {
                                            runCatching { capturedBitmap?.recycle() }
                                            capturedBitmap = null
                                            feedback = null
                                            onReplaceSlot(safeIndex, poolKey)
                                            showObjectPicker = false
                                        }
                                    },
                                    label = { Text(chipLabel, style = MaterialTheme.typography.labelSmall) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = primaryAccent.copy(alpha = 0.22f),
                                        selectedLabelColor = primaryAccent,
                                        containerColor = ChBtnFill,
                                        labelColor = ChText,
                                        disabledContainerColor = ChSurfaceDeep,
                                        disabledLabelColor = ChMuted
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (verifierStatus != VerifierStatus.READY) {
        Card(
            colors = CardDefaults.cardColors(containerColor = ChSurfaceDeep),
            border = BorderStroke(1.dp, ChCrimson),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = verifierDetail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ChText
                )
                if (backupActionLabel != null && onBackupAction != null) {
                    Button(
                        onClick = onBackupAction,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = primaryAccent,
                            contentColor = Color(0xFF0A0803)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(backupActionLabel)
                    }
                }
                if (BuildConfig.DEBUG) {
                    OutlinedButton(
                        onClick = onDevSimulatePhotoPass,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ChText),
                        border = BorderStroke(1.dp, ChBorderStrong),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("DEV: Simulate Photo Pass")
                    }
                }
            }
        }
    }

    if (!hasCameraPerm) {
        Card(
            colors = CardDefaults.cardColors(containerColor = ChSurface),
            border = BorderStroke(1.dp, ChBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Camera permission is needed for live Photo Verification.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ChText
                )
                Button(
                    onClick = { cameraPermLauncher.launch(Manifest.permission.CAMERA) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Grant Camera Permission")
                }
            }
        }
    } else if (capturedBitmap != null) {
        val bmp = capturedBitmap!!
        Card(
            colors = CardDefaults.cardColors(containerColor = ChSurface),
            border = BorderStroke(1.dp, cardBorderColor),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Captured challenge photo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(12.dp))
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onInteraction()
                            runCatching { capturedBitmap?.recycle() }
                            capturedBitmap = null
                            feedback = null
                        },
                        border = BorderStroke(1.dp, ChBorderStrong),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Retake", color = ChText)
                    }
                    Button(
                        enabled = !isVerifying && verifierStatus == VerifierStatus.READY,
                        onClick = {
                            onInteraction()
                            isVerifying = true
                            feedback = null
                            scope.launch {
                                val res = onVerifyBitmap(bmp, targetKey)
                                isVerifying = false
                                if (res.passed) {
                                    runCatching { capturedBitmap?.recycle() }
                                    capturedBitmap = null
                                    feedback = "Verified ${PhotoChallengeCatalog.labelFor(targetKey)}."
                                    onSlotVerified(safeIndex)
                                } else {
                                    feedback = res.reason
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = primaryAccent,
                            contentColor = Color(0xFF0A0803)
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isVerifying) "Verifying..." else "Verify Photo")
                    }
                }
            }
        }
    } else {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black)
                .border(1.dp, cardBorderColor, RoundedCornerShape(14.dp))
        ) {
            val previewView = remember { PreviewView(context) }

            LaunchedEffect(useFrontCamera, flashOn) {
                val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
                cameraProviderFuture.addListener({
                    val provider = runCatching { cameraProviderFuture.get() }.getOrNull() ?: return@addListener
                    boundProvider = provider
                    val desired = if (useFrontCamera) {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    } else {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }
                    val hasDesired = runCatching { provider.hasCamera(desired) }.getOrDefault(false)
                    val selector = when {
                        hasDesired -> desired
                        runCatching { provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrDefault(false) -> {
                            if (useFrontCamera) {
                                feedback = "Front camera unavailable on this device — using back camera."
                            }
                            CameraSelector.DEFAULT_BACK_CAMERA
                        }
                        runCatching { provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false) ->
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        else -> desired
                    }
                    val isUsingFront = selector == CameraSelector.DEFAULT_FRONT_CAMERA
                    val preview = Preview.Builder().build().apply {
                        setSurfaceProvider(previewView.surfaceProvider)
                    }
                    val capture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .setTargetRotation(previewView.display?.rotation ?: Surface.ROTATION_0)
                        .setFlashMode(if (flashOn && !isUsingFront) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF)
                        .build()
                    runCatching {
                        provider.unbindAll()
                        provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                        imageCapture = capture
                    }.onFailure { err ->
                        feedback = "Camera unavailable: ${err.message}"
                    }
                }, ContextCompat.getMainExecutor(context))
            }

            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize()
            )

            // Centered square encoder crop guide box
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(0.78f)
                    .aspectRatio(1f)
                    .border(2.dp, primaryAccent.copy(alpha = 0.85f), RoundedCornerShape(8.dp))
                    .semantics { contentDescription = "Square photo framing guide" }
            )

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = {
                        onInteraction()
                        flashOn = !flashOn
                    },
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(ChBgBlack.copy(alpha = 0.72f))
                ) {
                    Icon(
                        imageVector = if (flashOn) GuardianIcons.FlashOn else GuardianIcons.FlashOff,
                        contentDescription = "Toggle flash",
                        tint = ChText
                    )
                }
                IconButton(
                    onClick = {
                        onInteraction()
                        useFrontCamera = !useFrontCamera
                    },
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(ChBgBlack.copy(alpha = 0.72f))
                ) {
                    Icon(
                        imageVector = GuardianIcons.FlipCamera,
                        contentDescription = "Flip camera",
                        tint = ChText
                    )
                }
            }

            Button(
                enabled = imageCapture != null,
                onClick = {
                    onInteraction()
                    val cap = imageCapture ?: return@Button
                    val photoFile = File(
                        context.createDeviceProtectedStorageContext().cacheDir,
                        "challenge_photo_capture.jpg"
                    )
                    val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).build()
                    cap.takePicture(
                        outputOptions,
                        ContextCompat.getMainExecutor(context),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                scope.launch {
                                    val decoded = withContext(Dispatchers.IO) {
                                        try {
                                            ExifBitmapHelper.decodeAndRotateFile(photoFile)
                                        } finally {
                                            runCatching { photoFile.delete() }
                                        }
                                    }
                                    if (decoded != null) {
                                        runCatching { capturedBitmap?.recycle() }
                                        capturedBitmap = decoded
                                        feedback = null
                                    } else {
                                        feedback = "Failed to decode captured photo."
                                    }
                                }
                            }

                            override fun onError(exception: ImageCaptureException) {
                                runCatching { photoFile.delete() }
                                feedback = "Capture failed: ${exception.message}"
                            }
                        }
                    )
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = primaryAccent,
                    contentColor = Color(0xFF0A0803)
                ),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(14.dp)
            ) {
                Icon(GuardianIcons.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Capture Photo", fontWeight = FontWeight.Bold)
            }
        }
    }

    feedback?.let { msg ->
        Text(
            text = msg,
            style = MaterialTheme.typography.bodyMedium,
            color = ChEmber
        )
    }

    if (skipButtonLabel != null && onSkipPhotos != null) {
        OutlinedButton(
            onClick = {
                onInteraction()
                onSkipPhotos()
            },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = ChEmber),
            border = BorderStroke(1.dp, ChEmber.copy(alpha = 0.65f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(skipButtonLabel, fontWeight = FontWeight.SemiBold)
        }
    }

    if (BuildConfig.DEBUG && verifierStatus == VerifierStatus.READY) {
        OutlinedButton(
            onClick = {
                onInteraction()
                onDevSimulatePhotoPass()
            },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = ChMuted),
            border = BorderStroke(1.dp, ChBorderStrong),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("DEV: Pass Photo Step (${PhotoChallengeCatalog.labelFor(targetKey)})")
        }
    }
}
