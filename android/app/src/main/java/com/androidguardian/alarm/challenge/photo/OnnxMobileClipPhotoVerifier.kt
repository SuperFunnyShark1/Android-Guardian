package com.androidguardian.alarm.challenge.photo

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Plug-in MobileCLIP2-S2 ONNX Runtime Mobile verifier.
 *
 * Looks in `assets/mobileclip2/` for:
 * - `challenge_config.json`
 * - `mobileclip2_s2_visual.onnx` (or `model_info.model_filename` from `challenge_config.json`)
 *
 * Mirrors `OnnxCatGuardClassifier` memory hygiene:
 * - Lazy load on `Dispatchers.Default`
 * - CPU arena allocator disabled, 2 intra-op / 1 inter-op threads, spinning off
 * - Copies ONNX model to `cacheDir/mobileclip2/` once for mmap
 * - 60-second idle auto-unload + immediate `unload()` on alarm dismiss or `onTrimMemory`
 * - Returns `MODEL_MISSING` cleanly with zero crashes until files are dropped in
 */
class OnnxMobileClipPhotoVerifier(
    private val context: Context,
    private val assetDir: String = DEFAULT_ASSET_DIR,
    private val configAssetName: String = DEFAULT_CONFIG_ASSET
) : PhotoChallengeVerifier {
    private val mutex = Mutex()
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val pendingUnload = AtomicBoolean(false)

    @Volatile
    private var idleUnloadJob: Job? = null

    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var parsedConfig: MobileClipConfig? = null
    private var cachedStatus: VerifierStatus? = null
    private var cachedStatusDetail: String = "Checking assets/$assetDir/..."

    override fun status(): VerifierStatus {
        cachedStatus?.let { return it }
        return inspectAssetsStatus()
    }

    override fun statusDetail(): String {
        status()
        return cachedStatusDetail
    }

    override fun availableItems(): List<PhotoChallengeItem> {
        val cfg = runCatching { ensureConfigLoaded() }.getOrNull()
        if (cfg == null || cfg.classes.isEmpty()) return PhotoChallengeCatalog.ALL_ITEMS
        return cfg.classes.values.map { cls ->
            val known = PhotoChallengeCatalog.find(cls.key)
            PhotoChallengeItem(
                key = cls.key,
                displayName = cls.label,
                hint = known?.hint ?: "Frame ${cls.label} clearly inside the square guide.",
                preferFrontCamera = known?.preferFrontCamera ?: (cls.key == "me_shirtless")
            )
        }
    }

    override suspend fun verify(
        bitmap: Bitmap,
        itemKey: String,
        thresholdProfile: ThresholdProfile
    ): PhotoVerificationResult = withContext(Dispatchers.Default) {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        mutex.withLock {
            try {
                val curStatus = inspectAssetsStatus()
                if (curStatus != VerifierStatus.READY) {
                    return@withLock PhotoVerificationResult(
                        passed = false,
                        itemKey = itemKey,
                        score = 0f,
                        threshold = 1f,
                        positiveCosine = 0f,
                        maxDistractorCosine = 0f,
                        reason = cachedStatusDetail,
                        status = curStatus
                    )
                }
                val cfg = ensureConfigLoaded()
                val ortSession = ensureSessionLoadedLocked(cfg)
                    ?: return@withLock PhotoVerificationResult(
                        passed = false,
                        itemKey = itemKey,
                        score = 0f,
                        threshold = 1f,
                        positiveCosine = 0f,
                        maxDistractorCosine = 0f,
                        reason = cachedStatusDetail,
                        status = cachedStatus ?: VerifierStatus.LOAD_ERROR
                    )

                val embedding = runVisualEmbeddingLocked(ortSession, bitmap, cfg)
                MobileClipScoring.scoreEmbedding(embedding, itemKey, cfg, thresholdProfile)
            } catch (t: Throwable) {
                Log.w(TAG, "MobileCLIP2 verification failed", t)
                PhotoVerificationResult(
                    passed = false,
                    itemKey = itemKey,
                    score = 0f,
                    threshold = 1f,
                    positiveCosine = 0f,
                    maxDistractorCosine = 0f,
                    reason = "Inference error: ${t.javaClass.simpleName}: ${t.message}",
                    status = VerifierStatus.LOAD_ERROR
                )
            } finally {
                if (pendingUnload.getAndSet(false)) {
                    unloadLocked()
                } else if (session != null) {
                    scheduleIdleUnloadLocked()
                }
            }
        }
    }

    override suspend fun runGoldenVectorCheck(
        goldenJson: String,
        imageLoader: suspend (String) -> Bitmap?
    ): GoldenParityReport = withContext(Dispatchers.Default) {
        mutex.withLock {
            try {
                val curStatus = inspectAssetsStatus()
                if (curStatus != VerifierStatus.READY) {
                    return@withLock GoldenParityReport(0, 0, 0f, 0f, false, emptyList())
                }
                val cfg = ensureConfigLoaded()
                val ortSession = ensureSessionLoadedLocked(cfg)
                    ?: return@withLock GoldenParityReport(0, 0, 0f, 0f, false, emptyList())

                val root = JSONObject(goldenJson)
                val minCosine = root.optDouble("min_cosine_similarity", 0.999).toFloat()
                val samplesArr = root.optJSONArray("samples") ?: return@withLock GoldenParityReport(
                    0, 0, 0f, 0f, false, emptyList()
                )
                val results = ArrayList<GoldenVectorSampleResult>(samplesArr.length())
                for (i in 0 until samplesArr.length()) {
                    val item = samplesArr.getJSONObject(i)
                    val sampleId = item.optString("id", "sample_$i")
                    val imageRef = item.optString("image_asset", item.optString("image_path", ""))
                    val itemKey = item.optString("item_key", "")
                    val expArr = item.optJSONArray("expected_embedding")
                    val bitmap = imageLoader(imageRef)
                    if (bitmap == null || expArr == null) {
                        results.add(
                            GoldenVectorSampleResult(
                                sampleId = sampleId,
                                itemKey = itemKey,
                                cosineToExpected = 0f,
                                passed = false,
                                score = 0f,
                                verifiedMatch = false,
                                error = if (bitmap == null) "Missing sample image '$imageRef'" else "Missing expected_embedding"
                            )
                        )
                        continue
                    }
                    try {
                        val expectedVec = FloatArray(expArr.length()) { idx -> expArr.getDouble(idx).toFloat() }
                        val actualVec = runVisualEmbeddingLocked(ortSession, bitmap, cfg)
                        val cos = MobileClipScoring.cosineSimilarity(actualVec, expectedVec)
                        val scoreRes = if (itemKey.isNotBlank()) {
                            MobileClipScoring.scoreEmbedding(actualVec, itemKey, cfg, ThresholdProfile.BALANCED)
                        } else {
                            null
                        }
                        results.add(
                            GoldenVectorSampleResult(
                                sampleId = sampleId,
                                itemKey = itemKey,
                                cosineToExpected = cos,
                                passed = cos >= minCosine,
                                score = scoreRes?.score ?: 0f,
                                verifiedMatch = scoreRes?.passed ?: false
                            )
                        )
                    } finally {
                        runCatching { bitmap.recycle() }
                    }
                }
                val passedCount = results.count { it.passed }
                val minCos = results.minOfOrNull { it.cosineToExpected } ?: 0f
                val meanCos = if (results.isEmpty()) 0f else results.map { it.cosineToExpected }.average().toFloat()
                GoldenParityReport(
                    totalSamples = results.size,
                    passedSamples = passedCount,
                    minCosineSimilarity = minCos,
                    meanCosineSimilarity = meanCos,
                    allPassed = results.isNotEmpty() && passedCount == results.size,
                    results = results
                )
            } finally {
                if (pendingUnload.getAndSet(false)) {
                    unloadLocked()
                } else if (session != null) {
                    scheduleIdleUnloadLocked()
                }
            }
        }
    }

    private fun inspectAssetsStatus(): VerifierStatus {
        val configPath = "$assetDir/$configAssetName"
        if (!assetExists(configPath)) {
            cachedStatus = VerifierStatus.MODEL_MISSING
            cachedStatusDetail = "MobileCLIP2-S2 model not installed yet — drop files into assets/$assetDir/"
            return VerifierStatus.MODEL_MISSING
        }
        val cfg = runCatching { ensureConfigLoaded() }.getOrElse { err ->
            cachedStatus = VerifierStatus.CONFIG_INVALID
            cachedStatusDetail = "Invalid $configPath: ${err.message}"
            return VerifierStatus.CONFIG_INVALID
        }
        val modelPath = "$assetDir/${cfg.modelInfo.modelFilename}"
        if (!assetExists(modelPath)) {
            cachedStatus = VerifierStatus.MODEL_MISSING
            cachedStatusDetail = "MobileCLIP2-S2 ONNX missing ($modelPath) — drop exported files into assets/$assetDir/"
            return VerifierStatus.MODEL_MISSING
        }
        cachedStatus = VerifierStatus.READY
        cachedStatusDetail = "MobileCLIP2-S2 ready (${cfg.modelInfo.modelFilename}, ${cfg.classes.size} classes)"
        return VerifierStatus.READY
    }

    private fun assetExists(assetPath: String): Boolean =
        runCatching {
            context.assets.open(assetPath).use { true }
        }.getOrDefault(false)

    private fun ensureConfigLoaded(): MobileClipConfig {
        parsedConfig?.let { return it }
        val raw = context.assets.open("$assetDir/$configAssetName").bufferedReader().use { it.readText() }
        return MobileClipConfig.parseJson(raw).also { parsedConfig = it }
    }

    private fun ensureSessionLoadedLocked(config: MobileClipConfig): OrtSession? {
        session?.let { return it }
        val ortEnv = env ?: OrtEnvironment.getEnvironment().also { env = it }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            setCPUArenaAllocator(false)
            setMemoryPatternOptimization(true)
            runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
            runCatching { addConfigEntry("session.inter_op.allow_spinning", "0") }
            runCatching { addConfigEntry("session.set_denormal_as_zero", "1") }
        }
        return try {
            val modelFile = ensureAssetCopiedToCache(
                assetPath = "$assetDir/${config.modelInfo.modelFilename}",
                fileName = config.modelInfo.modelFilename
            )
            ortEnv.createSession(modelFile.absolutePath, opts).also { session = it }
        } catch (t: Throwable) {
            cachedStatus = VerifierStatus.LOAD_ERROR
            cachedStatusDetail = "Failed to load ONNX: ${t.javaClass.simpleName}: ${t.message}"
            Log.w(TAG, cachedStatusDetail, t)
            null
        } finally {
            runCatching { opts.close() }
        }
    }

    private fun ensureAssetCopiedToCache(assetPath: String, fileName: String): File {
        val dir = File(context.createDeviceProtectedStorageContext().cacheDir, "mobileclip2").apply { mkdirs() }
        val outFile = File(dir, fileName)
        if (outFile.exists() && outFile.length() > 0L) {
            return outFile
        }
        val tmpFile = File(dir, "$fileName.tmp")
        context.assets.open(assetPath).use { input ->
            tmpFile.outputStream().use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        }
        if (!tmpFile.renameTo(outFile)) {
            tmpFile.copyTo(outFile, overwrite = true)
            tmpFile.delete()
        }
        return outFile
    }

    private fun runVisualEmbeddingLocked(
        ortSession: OrtSession,
        srcBitmap: Bitmap,
        config: MobileClipConfig
    ): FloatArray {
        val ortEnv = env ?: OrtEnvironment.getEnvironment()
        val width = config.modelInfo.inputWidth
        val height = config.modelInfo.inputHeight
        val nchw = preprocessBitmapToNchw(srcBitmap, width, height, config)
        val shape = longArrayOf(1L, 3L, height.toLong(), width.toLong())
        val inputName = ortSession.inputNames.firstOrNull()
            ?: throw IllegalStateException("MobileCLIP2 ONNX session has no inputs")
        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(nchw), shape).use { tensor ->
            ortSession.run(mapOf(inputName to tensor)).use { result ->
                val rawVec = extractFloatVector(result[0].value)
                return if (config.modelInfo.l2Normalize) {
                    MobileClipScoring.l2Normalize(rawVec)
                } else {
                    rawVec
                }
            }
        }
    }

    private fun extractFloatVector(value: Any?): FloatArray {
        return when (value) {
            is FloatArray -> value
            is Array<*> -> extractFloatVector(value.firstOrNull())
            else -> throw IllegalStateException("Unexpected ONNX output tensor type: ${value?.javaClass?.name}")
        }
    }

    private fun preprocessBitmapToNchw(
        src: Bitmap,
        targetW: Int,
        targetH: Int,
        config: MobileClipConfig
    ): FloatArray {
        val canvasBitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(targetW * targetH)
        try {
            val canvas = Canvas(canvasBitmap)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
            when (config.preprocessing.resizeMode) {
                MobileClipResizeMode.CENTER_CROP -> {
                    val srcW = src.width.coerceAtLeast(1)
                    val srcH = src.height.coerceAtLeast(1)
                    val side = min(srcW, srcH)
                    val srcLeft = (srcW - side) / 2
                    val srcTop = (srcH - side) / 2
                    val srcRect = Rect(srcLeft, srcTop, srcLeft + side, srcTop + side)
                    val dstRect = Rect(0, 0, targetW, targetH)
                    canvas.drawBitmap(src, srcRect, dstRect, paint)
                }
                MobileClipResizeMode.LETTERBOX -> {
                    val pad = config.preprocessing.padValue.coerceIn(0, 255)
                    canvas.drawColor(Color.rgb(pad, pad, pad))
                    val scale = min(
                        targetW.toFloat() / src.width.coerceAtLeast(1),
                        targetH.toFloat() / src.height.coerceAtLeast(1)
                    )
                    val dstW = src.width * scale
                    val dstH = src.height * scale
                    val left = (targetW - dstW) / 2f
                    val top = (targetH - dstH) / 2f
                    canvas.drawBitmap(src, null, RectF(left, top, left + dstW, top + dstH), paint)
                }
                MobileClipResizeMode.STRETCH -> {
                    canvas.drawBitmap(src, null, Rect(0, 0, targetW, targetH), paint)
                }
            }
            canvasBitmap.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        } finally {
            canvasBitmap.recycle()
        }

        if (config.preprocessing.applyClahe) {
            applyMildContrastStretchInPlace(pixels)
        }

        return MobileClipScoring.normalizeRgbPixelsToNchw(
            argbPixels = pixels,
            width = targetW,
            height = targetH,
            mean = config.modelInfo.mean,
            std = config.modelInfo.std
        )
    }

    private fun applyMildContrastStretchInPlace(pixels: IntArray) {
        var minLum = 255
        var maxLum = 0
        for (px in pixels) {
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val lum = (r * 77 + g * 150 + b * 29) shr 8
            if (lum < minLum) minLum = lum
            if (lum > maxLum) maxLum = lum
        }
        val span = maxLum - minLum
        if (span < 16 || span >= 245) return
        val scale = 255f / span.toFloat()
        for (i in pixels.indices) {
            val px = pixels[i]
            val r = (((((px ushr 16) and 0xFF) - minLum) * scale)).toInt().coerceIn(0, 255)
            val g = (((((px ushr 8) and 0xFF) - minLum) * scale)).toInt().coerceIn(0, 255)
            val b = ((((px and 0xFF) - minLum) * scale)).toInt().coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun scheduleIdleUnloadLocked() {
        idleUnloadJob?.cancel()
        idleUnloadJob = idleScope.launch {
            delay(IDLE_UNLOAD_MS)
            mutex.withLock {
                if (session != null) {
                    Log.i(TAG, "Idle timeout (${IDLE_UNLOAD_MS / 1000}s) — unloading MobileCLIP2 ONNX session")
                    unloadLocked()
                }
            }
        }
    }

    private fun unloadLocked() {
        runCatching { session?.close() }
        session = null
    }

    override fun unload() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        if (mutex.tryLock()) {
            try {
                pendingUnload.set(false)
                unloadLocked()
            } finally {
                mutex.unlock()
            }
        } else {
            pendingUnload.set(true)
        }
    }

    companion object {
        private const val TAG = "MobileClipVerifier"
        const val DEFAULT_ASSET_DIR = "mobileclip2"
        const val DEFAULT_CONFIG_ASSET = "challenge_config.json"
        const val DEFAULT_GOLDEN_ASSET = "golden_test_vectors.json"
        private const val IDLE_UNLOAD_MS = 60_000L
    }
}
