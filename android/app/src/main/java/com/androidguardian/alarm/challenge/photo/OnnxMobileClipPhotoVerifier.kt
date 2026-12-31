package com.androidguardian.alarm.challenge.photo

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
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
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Plug-in MobileCLIP2-S2 ONNX Runtime Mobile verifier.
 *
 * Looks in `assets/mobileclip2/` for:
 * - `challenge_config.json`
 * - `mobileclip2_s2_visual_int8_dynamic.onnx` (or `model_info.recommended_onnx_file`)
 *
 * Memory & runtime hygiene:
 * - Lazy session creation on `Dispatchers.Default`
 * - CPU arena allocator disabled, 2 intra-op / 1 inter-op threads, spinning off
 * - Stream-copies `.onnx` (64 KB buffer; never reads model into JVM `ByteArray`) to
 *   Device-Protected `filesDir/mobileclip2/` guarded by filename, byte size, APK update timestamp,
 *   and SHA-256 sidecar, then passes file path directly to `OrtEnvironment.createSession(path, opts)`
 * - 60-second idle auto-unload + immediate `unload()` on alarm dismissal or `onTrimMemory`
 * - Returns `MODEL_MISSING` cleanly with zero crashes if files are absent
 */
class OnnxMobileClipPhotoVerifier(
    private val context: Context,
    private val assetDir: String = DEFAULT_ASSET_DIR,
    private val configAssetName: String = DEFAULT_CONFIG_ASSET,
    private val intraOpThreads: Int = 2,
    private val embeddingModeOverride: MobileClipEmbeddingMode? = null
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
                val embMode = embeddingModeOverride ?: cfg.scoring.embeddingMode
                MobileClipScoring.scoreEmbedding(embedding, itemKey, cfg, thresholdProfile, embMode)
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
        minCosineOverride: Float?,
        imageLoader: suspend (String) -> Bitmap?
    ): GoldenParityReport = withContext(Dispatchers.Default) {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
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
                val defaultMinCos = if (cfg.modelInfo.modelFilename.contains("int8", ignoreCase = true)) {
                    0.998
                } else {
                    0.999
                }
                val minCosine = minCosineOverride
                    ?: root.optDouble("min_cosine_similarity", defaultMinCos).toFloat()
                val embMode = embeddingModeOverride ?: cfg.scoring.embeddingMode

                val vectorsArr = root.optJSONArray("vectors")
                val samplesArr = root.optJSONArray("samples")
                val itemsArr = vectorsArr ?: samplesArr
                    ?: return@withLock GoldenParityReport(0, 0, 0f, 0f, false, emptyList())
                val isVectorsSchema = vectorsArr != null

                val results = ArrayList<GoldenVectorSampleResult>(itemsArr.length())
                for (i in 0 until itemsArr.length()) {
                    val item = itemsArr.getJSONObject(i)
                    val sampleId = if (isVectorsSchema) {
                        item.optString("difficulty_tag", "")
                            .ifBlank { item.optString("filename", "vector_$i") }
                    } else {
                        item.optString("id", "sample_$i")
                    }
                    val imageRef = if (isVectorsSchema) {
                        item.optString("filename", "").ifBlank { item.optString("rel_path", "") }
                    } else {
                        item.optString("image_asset", item.optString("image_path", ""))
                    }
                    val itemKey = if (isVectorsSchema) {
                        item.optString("class_key", "")
                    } else {
                        item.optString("item_key", "")
                    }
                    val expArr = if (isVectorsSchema) {
                        item.optJSONArray("onnx_fp32_embedding_512d")
                    } else {
                        item.optJSONArray("expected_embedding")
                    }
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
                                error = if (bitmap == null) {
                                    "Missing sample image '$imageRef'"
                                } else {
                                    "Missing expected embedding"
                                },
                                balancedMatchesExpected = false,
                                highRecallMatchesExpected = false
                            )
                        )
                        continue
                    }
                    try {
                        val expectedVec = FloatArray(expArr.length()) { idx -> expArr.getDouble(idx).toFloat() }
                        val t0Ns = System.nanoTime()
                        val actualVec = runVisualEmbeddingLocked(ortSession, bitmap, cfg)
                        val elapsedMs = ((System.nanoTime() - t0Ns) / 1_000_000L).coerceAtLeast(0L)
                        val cos = MobileClipScoring.cosineSimilarity(actualVec, expectedVec)
                        val scoreRes = if (itemKey.isNotBlank()) {
                            MobileClipScoring.scoreEmbedding(actualVec, itemKey, cfg, ThresholdProfile.BALANCED, embMode)
                        } else {
                            null
                        }

                        val expectedBalObj = item.optJSONObject("expected_pass_balanced")
                        val balMatch = if (expectedBalObj != null) {
                            checkThresholdMapMatch(actualVec, cfg, ThresholdProfile.BALANCED, embMode, expectedBalObj)
                        } else {
                            true
                        }
                        val expectedHrObj = item.optJSONObject("expected_pass_high_recall")
                        val hrMatch = if (expectedHrObj != null) {
                            checkThresholdMapMatch(actualVec, cfg, ThresholdProfile.HIGH_RECALL, embMode, expectedHrObj)
                        } else {
                            true
                        }

                        results.add(
                            GoldenVectorSampleResult(
                                sampleId = sampleId,
                                itemKey = itemKey,
                                cosineToExpected = cos,
                                passed = cos >= minCosine && balMatch && hrMatch,
                                score = scoreRes?.score ?: 0f,
                                verifiedMatch = scoreRes?.passed ?: false,
                                balancedMatchesExpected = balMatch,
                                highRecallMatchesExpected = hrMatch,
                                inferenceMs = elapsedMs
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

    private fun checkThresholdMapMatch(
        actualVec: FloatArray,
        cfg: MobileClipConfig,
        profile: ThresholdProfile,
        embMode: MobileClipEmbeddingMode,
        expectedObj: JSONObject
    ): Boolean {
        val keys = expectedObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val expectedPass = expectedObj.getBoolean(k)
            val actualPass = MobileClipScoring.scoreEmbedding(actualVec, k, cfg, profile, embMode).passed
            if (actualPass != expectedPass) {
                Log.w(
                    TAG,
                    "Golden parity mismatch for key='$k' profile=$profile: expected=$expectedPass actual=$actualPass"
                )
                return false
            }
        }
        return true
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
            setIntraOpNumThreads(intraOpThreads.coerceAtLeast(1))
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setCPUArenaAllocator(false)
            setMemoryPatternOptimization(true)
            runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
            runCatching { addConfigEntry("session.inter_op.allow_spinning", "0") }
            runCatching { addConfigEntry("session.set_denormal_as_zero", "1") }
        }
        return try {
            val modelFile = ensureAssetCopiedToFilesDir(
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

    private fun ensureAssetCopiedToFilesDir(assetPath: String, fileName: String): File {
        val deCtx = context.createDeviceProtectedStorageContext()
        // Remove any legacy cacheDir copy from older builds so model lives once in filesDir
        runCatching { File(deCtx.cacheDir, "mobileclip2").deleteRecursively() }

        val dir = File(deCtx.filesDir, "mobileclip2").apply { mkdirs() }
        val outFile = File(dir, fileName)
        val metaFile = File(dir, "$fileName.meta")

        // Prune stale model/meta files when switching ONNX variants
        dir.listFiles()?.forEach { child ->
            if (child.name != fileName && child.name != "$fileName.meta") {
                runCatching { child.delete() }
            }
        }

        val expectedSize = runCatching {
            context.assets.openFd(assetPath).use { it.length }
        }.getOrNull()?.takeIf { it > 0L }

        val apkUpdateTime = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)

        if (isExtractedModelValid(outFile, metaFile, fileName, apkUpdateTime, expectedSize)) {
            return outFile
        }

        val tmpFile = File(dir, "$fileName.tmp")
        runCatching { tmpFile.delete() }
        val digest = MessageDigest.getInstance("SHA-256")
        var totalWritten = 0L
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        context.assets.open(assetPath).use { input ->
            tmpFile.outputStream().use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    totalWritten += read
                }
                output.fd.sync()
            }
        }
        if (totalWritten <= 0L || (expectedSize != null && totalWritten != expectedSize)) {
            runCatching { tmpFile.delete() }
            throw IllegalStateException(
                "Asset copy size mismatch for $assetPath: wrote=$totalWritten expected=$expectedSize"
            )
        }
        val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
        if (!tmpFile.renameTo(outFile)) {
            tmpFile.copyTo(outFile, overwrite = true)
            tmpFile.delete()
        }
        metaFile.writeText("$fileName|$apkUpdateTime|$totalWritten|$shaHex")
        return outFile
    }

    private fun isExtractedModelValid(
        outFile: File,
        metaFile: File,
        fileName: String,
        apkUpdateTime: Long,
        expectedSize: Long?
    ): Boolean {
        if (!outFile.exists() || !metaFile.exists()) return false
        val actualSize = outFile.length()
        if (actualSize <= 0L) return false
        if (expectedSize != null && actualSize != expectedSize) return false

        val parts = runCatching { metaFile.readText().trim().split('|') }.getOrNull() ?: return false
        if (parts.size != 4) return false
        val metaName = parts[0]
        val metaUpdateTime = parts[1].toLongOrNull() ?: return false
        val metaSize = parts[2].toLongOrNull() ?: return false
        val metaSha = parts[3]

        if (metaName != fileName || metaUpdateTime != apkUpdateTime || metaSize != actualSize || metaSha.length != 64) {
            return false
        }
        val diskSha = runCatching { computeFileSha256(outFile) }.getOrNull() ?: return false
        return diskSha == metaSha
    }

    private fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun runVisualEmbeddingLocked(
        ortSession: OrtSession,
        srcBitmap: Bitmap,
        config: MobileClipConfig
    ): FloatArray {
        val ortEnv = env ?: OrtEnvironment.getEnvironment()
        val inputName = config.modelInfo.inputName.takeIf { it in ortSession.inputNames }
            ?: ortSession.inputNames.firstOrNull()
            ?: throw IllegalStateException("MobileCLIP2 ONNX session has no inputs")

        val srcArgb = bitmapToArgbImage(srcBitmap)
        val views = MobileClipImageOps.buildViewsForFraming(srcArgb, config)
        val outDim = config.modelInfo.outputDim
        val accum = FloatArray(outDim)
        val numViews = views.size.coerceAtLeast(1)

        for (view in views) {
            if (config.preprocessing.applyClahe) {
                applyMildContrastStretchInPlace(view.pixels)
            }
            val nchw = MobileClipScoring.normalizeRgbPixelsToNchw(
                argbPixels = view.pixels,
                width = view.width,
                height = view.height,
                mean = config.modelInfo.mean,
                std = config.modelInfo.std
            )
            val shape = longArrayOf(1L, 3L, view.height.toLong(), view.width.toLong())
            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(nchw), shape).use { tensor ->
                ortSession.run(mapOf(inputName to tensor)).use { result ->
                    val rawVec = extractFloatVector(result[0].value)
                    val normVec = if (config.modelInfo.l2Normalize) {
                        MobileClipScoring.l2Normalize(rawVec)
                    } else {
                        rawVec
                    }
                    val n = minOf(outDim, normVec.size)
                    for (i in 0 until n) {
                        accum[i] += normVec[i] / numViews.toFloat()
                    }
                }
            }
        }

        return if (config.modelInfo.l2Normalize) {
            MobileClipScoring.l2Normalize(accum)
        } else {
            accum
        }
    }

    private fun bitmapToArgbImage(srcBitmap: Bitmap): ArgbImage {
        val needsSoftwareCopy = srcBitmap.config != Bitmap.Config.ARGB_8888 ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && srcBitmap.config == Bitmap.Config.HARDWARE)
        val readable = if (needsSoftwareCopy) {
            srcBitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            srcBitmap
        }
        try {
            val w = readable.width.coerceAtLeast(1)
            val h = readable.height.coerceAtLeast(1)
            val pixels = IntArray(w * h)
            readable.getPixels(pixels, 0, w, 0, 0, w, h)
            return ArgbImage(w, h, pixels)
        } finally {
            if (readable !== srcBitmap) {
                runCatching { readable.recycle() }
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
        private const val COPY_BUFFER_BYTES = 64 * 1024
    }
}
