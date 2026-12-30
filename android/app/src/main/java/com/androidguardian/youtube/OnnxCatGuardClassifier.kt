package com.androidguardian.youtube

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.util.JsonReader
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
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.exp
import kotlin.math.min

data class OnnxInferenceResult(
    val block: Boolean,
    val probability: Float,
    val textLogit: Float?,
    val visualLogit: Float?,
    val reason: String,
    val failSafeTriggered: Boolean = false
)

/**
 * Lazy ONNX Runtime Mobile classifier for CatGuard (`text_encoder.onnx` + `thumbnail_cnn.onnx`).
 *
 * - Runs exclusively on Dispatchers.Default with 1–2 intra-op threads, 1 inter-op thread,
 *   no CPU arena pre-allocation, and spinning disabled to keep idle PSS & CPU near zero.
 * - Loads `thumbnail_cnn.onnx` only when a thumbnail Bitmap is provided.
 * - Parses `tokenizer.json` via streaming `JsonReader` to avoid full DOM heap spikes.
 * - Copies assets to cacheDir/models/ once so ORT can mmap from file path without duplicating heap.
 * - Unloads native sessions automatically after 90s idle or on `unload()` without UAF races.
 * - Fail-safe ALLOW on any model load, IR/opset, or inference error.
 */
class OnnxCatGuardClassifier(
    private val context: Context,
    private val textModelAsset: String = DEFAULT_TEXT_MODEL_ASSET,
    private val visModelAsset: String = DEFAULT_VIS_MODEL_ASSET,
    private val tokenizerAsset: String = DEFAULT_TOKENIZER_ASSET
) {
    private val mutex = Mutex()
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val pendingUnload = AtomicBoolean(false)

    @Volatile
    private var idleUnloadJob: Job? = null

    private var env: OrtEnvironment? = null
    private var textSession: OrtSession? = null
    private var visSession: OrtSession? = null
    private var vocab: Map<String, Int>? = null
    private var clsId: Int = 101
    private var sepId: Int = 102
    private var unkId: Int = 100
    private var padId: Int = 0
    private var lastLoadError: String? = null

    suspend fun classify(
        title: String,
        description: String,
        thumbnail: Bitmap? = null,
        decisionThreshold: Float = DEFAULT_DECISION_THRESHOLD
    ): OnnxInferenceResult = withContext(Dispatchers.Default) {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        mutex.withLock {
            try {
                runCatching {
                    val textReady = ensureTextLoadedLocked()
                    val visReady = if (thumbnail != null) ensureVisLoadedLocked() else false

                    val textLogit = if (textReady) {
                        textSession?.let { session ->
                            val tokens = tokenize(buildInputText(title, description), MAX_SEQ_LEN)
                            runTextInference(session, tokens)
                        }
                    } else {
                        null
                    }

                    val visLogit = if (thumbnail != null && visReady) {
                        visSession?.let { session ->
                            runThumbnailInference(session, thumbnail)
                        }
                    } else {
                        null
                    }

                    if (textLogit == null && visLogit == null) {
                        val msg = lastLoadError ?: "No ONNX sessions available"
                        return@runCatching OnnxInferenceResult(
                            block = false,
                            probability = 0f,
                            textLogit = null,
                            visualLogit = null,
                            reason = "OnnxFailSafeAllow: $msg",
                            failSafeTriggered = true
                        )
                    }

                    val fusedLogit = when {
                        textLogit != null && visLogit != null ->
                            W_VIS * visLogit + W_TEXT * textLogit + B_BOTH
                        textLogit != null ->
                            W_TEXT_ONLY * textLogit + B_TEXT_ONLY
                        else ->
                            W_VIS_ONLY * (visLogit ?: 0f) + B_VIS_ONLY
                    }
                    val prob = sigmoid(fusedLogit)
                    if (!prob.isFinite()) {
                        throw IllegalStateException("Non-finite probability from ONNX logit=$fusedLogit")
                    }
                    val block = prob >= decisionThreshold
                    val modality = when {
                        textLogit != null && visLogit != null -> "text+vis"
                        textLogit != null -> "text_only"
                        else -> "vis_only"
                    }
                    OnnxInferenceResult(
                        block = block,
                        probability = prob,
                        textLogit = textLogit,
                        visualLogit = visLogit,
                        reason = "OnnxModel($modality, p=${"%.3f".format(prob)})",
                        failSafeTriggered = false
                    )
                }.getOrElse { error ->
                    Log.w(TAG, "ONNX inference failed; fail-safe ALLOW triggered", error)
                    OnnxInferenceResult(
                        block = false,
                        probability = 0f,
                        textLogit = null,
                        visualLogit = null,
                        reason = "OnnxFailSafeAllow: ${error.javaClass.simpleName}: ${error.message}",
                        failSafeTriggered = true
                    )
                }
            } finally {
                if (pendingUnload.getAndSet(false)) {
                    unloadLocked()
                } else if (textSession != null || visSession != null) {
                    scheduleIdleUnloadLocked()
                }
            }
        }
    }

    private fun createSessionOptions(): OrtSession.SessionOptions =
        OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            setCPUArenaAllocator(false)
            setMemoryPatternOptimization(true)
            runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
            runCatching { addConfigEntry("session.inter_op.allow_spinning", "0") }
            runCatching { addConfigEntry("session.set_denormal_as_zero", "1") }
        }

    private fun ensureTextLoadedLocked(): Boolean {
        if (textSession != null) return true
        val ortEnv = env ?: OrtEnvironment.getEnvironment().also { env = it }
        val opts = createSessionOptions()
        return try {
            if (vocab == null) {
                loadTokenizerVocab()
            }
            val textFile = ensureAssetCopiedToCache(textModelAsset)
            textSession = ortEnv.createSession(textFile.absolutePath, opts)
            lastLoadError = null
            true
        } catch (t: Throwable) {
            lastLoadError = "${t.javaClass.simpleName}: ${t.message}"
            Log.w(TAG, "Failed to load text ONNX model: $lastLoadError", t)
            false
        } finally {
            runCatching { opts.close() }
        }
    }

    private fun ensureVisLoadedLocked(): Boolean {
        if (visSession != null) return true
        val ortEnv = env ?: OrtEnvironment.getEnvironment().also { env = it }
        val opts = createSessionOptions()
        return try {
            val visFile = ensureAssetCopiedToCache(visModelAsset)
            visSession = ortEnv.createSession(visFile.absolutePath, opts)
            true
        } catch (t: Throwable) {
            lastLoadError = lastLoadError ?: "${t.javaClass.simpleName}: ${t.message}"
            Log.w(TAG, "Failed to load visual ONNX model: ${t.message}", t)
            false
        } finally {
            runCatching { opts.close() }
        }
    }

    private fun ensureAssetCopiedToCache(assetPath: String): File {
        val modelsDir = File(context.cacheDir, "models").apply { mkdirs() }
        val fileName = assetPath.substringAfterLast('/')
        val outFile = File(modelsDir, fileName)
        if (outFile.exists() && outFile.length() > 0L) {
            return outFile
        }
        val tmpFile = File(modelsDir, "$fileName.tmp")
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

    private fun loadTokenizerVocab() {
        val map = HashMap<String, Int>(32_768)
        JsonReader(
            java.io.BufferedReader(
                java.io.InputStreamReader(context.assets.open(tokenizerAsset), Charsets.UTF_8),
                16 * 1024
            )
        ).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                if (reader.nextName() == "model") {
                    reader.beginObject()
                    while (reader.hasNext()) {
                        if (reader.nextName() == "vocab") {
                            reader.beginObject()
                            while (reader.hasNext()) {
                                map[reader.nextName()] = reader.nextInt()
                            }
                            reader.endObject()
                            break
                        } else {
                            reader.skipValue()
                        }
                    }
                    break
                } else {
                    reader.skipValue()
                }
            }
        }
        vocab = map
        clsId = map["[CLS]"] ?: 101
        sepId = map["[SEP]"] ?: 102
        unkId = map["[UNK]"] ?: 100
        padId = map["[PAD]"] ?: 0
    }

    private fun runTextInference(session: OrtSession, tokens: TokenizedIds): Float {
        val ortEnv = env ?: OrtEnvironment.getEnvironment()
        val shape = longArrayOf(1L, tokens.inputIds.size.toLong())
        val inputs = HashMap<String, OnnxTensor>(3)
        try {
            val inputNames = session.inputNames
            if ("input_ids" in inputNames) {
                inputs["input_ids"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokens.inputIds), shape)
            }
            if ("attention_mask" in inputNames) {
                inputs["attention_mask"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokens.attentionMask), shape)
            }
            if ("token_type_ids" in inputNames) {
                inputs["token_type_ids"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(tokens.tokenTypeIds), shape)
            }
            session.run(inputs).use { result ->
                return extractFirstFloatLogit(result[0].value)
            }
        } finally {
            inputs.values.forEach { runCatching { it.close() } }
        }
    }

    private fun runThumbnailInference(session: OrtSession, bitmap: Bitmap): Float {
        val ortEnv = env ?: OrtEnvironment.getEnvironment()
        val nchw = preprocessLetterboxNchw(bitmap, IMAGE_SIZE)
        val shape = longArrayOf(1L, 3L, IMAGE_SIZE.toLong(), IMAGE_SIZE.toLong())
        val inputName = session.inputNames.firstOrNull()
            ?: throw IllegalStateException("Thumbnail ONNX session has no input names")
        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(nchw), shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                return extractFirstFloatLogit(result[0].value)
            }
        }
    }

    private fun extractFirstFloatLogit(value: Any?): Float {
        return when (value) {
            is FloatArray -> value.firstOrNull()
            is Array<*> -> extractFirstFloatLogit(value.firstOrNull())
            is Float -> value
            is Double -> value.toFloat()
            else -> null
        } ?: throw IllegalStateException("Unexpected ONNX output tensor type: ${value?.javaClass?.name}")
    }

    private fun buildInputText(title: String, description: String): String {
        val cleanTitle = title.trim()
        val firstTwoSentences = description
            .trim()
            .split(SENTENCE_SPLIT_REGEX)
            .take(2)
            .joinToString(" ")
            .trim()
        return if (firstTwoSentences.isNotEmpty()) "$cleanTitle. $firstTwoSentences" else cleanTitle
    }

    private data class TokenizedIds(
        val inputIds: LongArray,
        val attentionMask: LongArray,
        val tokenTypeIds: LongArray
    )

    private fun tokenize(text: String, maxLen: Int): TokenizedIds {
        val map = vocab ?: emptyMap()
        val ids = ArrayList<Int>(maxLen)
        ids.add(clsId)

        val words = text.lowercase()
            .replace(NON_ALNUM_REGEX, " ")
            .split(WHITESPACE_REGEX)
            .filter { it.isNotBlank() }

        for (word in words) {
            if (ids.size >= maxLen - 1) break
            var start = 0
            while (start < word.length && ids.size < maxLen - 1) {
                var end = word.length
                var matched: Int? = null
                while (start < end) {
                    val piece = if (start == 0) word.substring(start, end) else "##${word.substring(start, end)}"
                    val found = map[piece]
                    if (found != null) {
                        matched = found
                        break
                    }
                    end -= 1
                }
                if (matched == null) {
                    ids.add(unkId)
                    break
                } else {
                    ids.add(matched)
                    start = end
                }
            }
        }
        ids.add(sepId)

        val inputIds = LongArray(maxLen) { padId.toLong() }
        val attentionMask = LongArray(maxLen) { 0L }
        val tokenTypeIds = LongArray(maxLen) { 0L }
        val count = min(ids.size, maxLen)
        for (i in 0 until count) {
            inputIds[i] = ids[i].toLong()
            attentionMask[i] = 1L
        }
        return TokenizedIds(inputIds, attentionMask, tokenTypeIds)
    }

    private fun preprocessLetterboxNchw(src: Bitmap, size: Int): FloatArray {
        val canvasBitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(size * size)
        try {
            val canvas = Canvas(canvasBitmap)
            canvas.drawColor(Color.rgb(128, 128, 128))
            val scale = min(size.toFloat() / src.width.coerceAtLeast(1), size.toFloat() / src.height.coerceAtLeast(1))
            val dstW = src.width * scale
            val dstH = src.height * scale
            val left = (size - dstW) / 2f
            val top = (size - dstH) / 2f
            canvas.drawBitmap(src, null, RectF(left, top, left + dstW, top + dstH), null)
            canvasBitmap.getPixels(pixels, 0, size, 0, 0, size, size)
        } finally {
            canvasBitmap.recycle()
        }

        val planeSize = size * size
        val out = FloatArray(3 * planeSize)
        for (i in 0 until planeSize) {
            val px = pixels[i]
            val r = ((px shr 16) and 0xFF) / 255f
            val g = ((px shr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            out[i] = (r - MEAN_R) / STD_R
            out[planeSize + i] = (g - MEAN_G) / STD_G
            out[2 * planeSize + i] = (b - MEAN_B) / STD_B
        }
        return out
    }

    private fun sigmoid(x: Float): Float = (1.0 / (1.0 + exp(-x.toDouble()))).toFloat()

    private fun scheduleIdleUnloadLocked() {
        idleUnloadJob?.cancel()
        idleUnloadJob = idleScope.launch {
            delay(IDLE_UNLOAD_MS)
            mutex.withLock {
                if (textSession != null || visSession != null || vocab != null) {
                    Log.i(TAG, "Idle timeout (${IDLE_UNLOAD_MS / 1000}s) — unloading ONNX sessions")
                    unloadLocked()
                }
            }
        }
    }

    private fun unloadLocked() {
        runCatching { textSession?.close() }
        runCatching { visSession?.close() }
        textSession = null
        visSession = null
        vocab = null
        lastLoadError = null
    }

    /** Safely requests release of native ORT sessions and buffers without blocking the caller or racing inference. */
    fun unload() {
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
        private const val TAG = "OnnxCatGuardClassifier"
        const val DEFAULT_TEXT_MODEL_ASSET = "models/text_encoder.onnx"
        const val DEFAULT_VIS_MODEL_ASSET = "models/thumbnail_cnn.onnx"
        const val DEFAULT_TOKENIZER_ASSET = "tokenizer.json"
        const val DEFAULT_DECISION_THRESHOLD = 0.60f
        private const val MAX_SEQ_LEN = 128
        private const val IMAGE_SIZE = 224
        private const val IDLE_UNLOAD_MS = 90_000L

        private val SENTENCE_SPLIT_REGEX = Regex("(?<=[.!?])\\s+")
        private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}\\s]")
        private val WHITESPACE_REGEX = Regex("\\s+")

        // Late-logit fusion weights from assets/bundle.json
        private const val W_VIS = 0.34480607f
        private const val W_TEXT = 0.9526761f
        private const val B_BOTH = 0.29263833f
        private const val W_TEXT_ONLY = 1.0287316f
        private const val B_TEXT_ONLY = 0.27126923f
        private const val W_VIS_ONLY = 0.7117156f
        private const val B_VIS_ONLY = -0.18274662f

        private const val MEAN_R = 0.485f
        private const val MEAN_G = 0.456f
        private const val MEAN_B = 0.406f
        private const val STD_R = 0.229f
        private const val STD_G = 0.224f
        private const val STD_B = 0.225f
    }
}
