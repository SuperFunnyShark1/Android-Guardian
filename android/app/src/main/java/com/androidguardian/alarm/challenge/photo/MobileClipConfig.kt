package com.androidguardian.alarm.challenge.photo

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

enum class MobileClipResizeMode {
    CENTER_CROP,
    LETTERBOX,
    STRETCH;

    companion object {
        fun fromRaw(raw: String?): MobileClipResizeMode = when (raw?.trim()?.lowercase()) {
            "letterbox", "pad" -> LETTERBOX
            "stretch", "resize" -> STRETCH
            else -> CENTER_CROP
        }
    }
}

enum class MobileClipScoringMode {
    MARGIN,
    COSINE,
    SOFTMAX,
    LINEAR_PROBE;

    companion object {
        fun fromRaw(raw: String?): MobileClipScoringMode = when (raw?.trim()?.lowercase()) {
            "cosine", "similarity" -> COSINE
            "softmax" -> SOFTMAX
            "linear_probe", "probe", "logistic" -> LINEAR_PROBE
            else -> MARGIN
        }
    }
}

data class MobileClipModelInfo(
    val modelFilename: String = DEFAULT_MODEL_FILENAME,
    val inputWidth: Int = 256,
    val inputHeight: Int = 256,
    val mean: FloatArray = floatArrayOf(0.0f, 0.0f, 0.0f),
    val std: FloatArray = floatArrayOf(1.0f, 1.0f, 1.0f),
    val outputDim: Int = 512,
    val l2Normalize: Boolean = true,
    val logitScale: Float = 100.0f
) {
    companion object {
        const val DEFAULT_MODEL_FILENAME = "mobileclip2_s2_visual.onnx"
    }
}

data class MobileClipPreprocessingConfig(
    val resizeMode: MobileClipResizeMode = MobileClipResizeMode.CENTER_CROP,
    val padValue: Int = 0,
    val applyClahe: Boolean = false
)

data class MobileClipScoringConfig(
    val mode: MobileClipScoringMode = MobileClipScoringMode.MARGIN,
    val balancedThreshold: Float = 0.05f,
    val highRecallThreshold: Float = 0.02f,
    val minPositiveCosine: Float = 0.18f
)

data class NamedPrototype(
    val name: String,
    val vector: FloatArray
)

data class ClassPrototypeConfig(
    val key: String,
    val label: String,
    val positivePrototypes: List<FloatArray>,
    val distractors: List<NamedPrototype> = emptyList(),
    val balancedThresholdOverride: Float? = null,
    val highRecallThresholdOverride: Float? = null,
    val minPositiveCosineOverride: Float? = null,
    val linearProbeWeights: FloatArray? = null,
    val linearProbeBias: Float = 0.0f
)

data class MobileClipConfig(
    val schemaVersion: Int = 1,
    val modelInfo: MobileClipModelInfo,
    val preprocessing: MobileClipPreprocessingConfig,
    val scoring: MobileClipScoringConfig,
    val sharedDistractors: List<NamedPrototype>,
    val classes: Map<String, ClassPrototypeConfig>
) {
    companion object {
        fun parseJson(raw: String): MobileClipConfig {
            val root = JSONObject(raw)
            val schemaVersion = root.optInt("schema_version", 1)

            val miObj = root.optJSONObject("model_info") ?: JSONObject()
            val inputShape = miObj.optJSONArray("input_shape")
            val inputH = inputShape?.optInt(2, 256)?.takeIf { it > 0 } ?: 256
            val inputW = inputShape?.optInt(3, 256)?.takeIf { it > 0 } ?: 256

            // IMPORTANT: Default mean=[0,0,0], std=[1,1,1] for MobileCLIP2-S2 (NOT OpenAI CLIP stats)
            val mean = parseFloatTriple(miObj.optJSONArray("mean"), floatArrayOf(0.0f, 0.0f, 0.0f))
            val std = parseFloatTriple(miObj.optJSONArray("std"), floatArrayOf(1.0f, 1.0f, 1.0f))
            for (i in 0..2) {
                require(std[i] > 0f) { "model_info.std[$i] must be > 0" }
            }

            val modelInfo = MobileClipModelInfo(
                modelFilename = miObj.optString("model_filename", MobileClipModelInfo.DEFAULT_MODEL_FILENAME)
                    .ifBlank { MobileClipModelInfo.DEFAULT_MODEL_FILENAME },
                inputWidth = inputW,
                inputHeight = inputH,
                mean = mean,
                std = std,
                outputDim = miObj.optInt("output_dim", 512).coerceAtLeast(1),
                l2Normalize = miObj.optBoolean("l2_normalize", true),
                logitScale = miObj.optDouble("logit_scale", 100.0).toFloat()
            )

            val prepObj = root.optJSONObject("preprocessing") ?: JSONObject()
            val preprocessing = MobileClipPreprocessingConfig(
                resizeMode = MobileClipResizeMode.fromRaw(prepObj.optString("resize_mode", "center_crop")),
                padValue = prepObj.optInt("pad_value", 0).coerceIn(0, 255),
                applyClahe = prepObj.optBoolean("apply_clahe", false)
            )

            val scoreObj = root.optJSONObject("scoring") ?: JSONObject()
            val scoring = MobileClipScoringConfig(
                mode = MobileClipScoringMode.fromRaw(scoreObj.optString("mode", "margin")),
                balancedThreshold = scoreObj.optDouble("balanced_threshold", 0.05).toFloat(),
                highRecallThreshold = scoreObj.optDouble("high_recall_threshold", 0.02).toFloat(),
                minPositiveCosine = scoreObj.optDouble("min_positive_cosine", 0.18).toFloat()
            )

            val sharedDistractors = parseNamedPrototypes(root.opt("shared_distractors"), modelInfo.outputDim)

            val classesObj = root.optJSONObject("classes") ?: JSONObject()
            val classes = LinkedHashMap<String, ClassPrototypeConfig>(classesObj.length())
            classesObj.keys().forEach { key ->
                val itemObj = classesObj.optJSONObject(key) ?: return@forEach
                val positives = ArrayList<FloatArray>()
                itemObj.optJSONArray("positive_prototypes")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        arr.optJSONArray(i)?.let { vArr ->
                            positives.add(parseEmbeddingArray(vArr, modelInfo.outputDim))
                        }
                    }
                }
                for (field in listOf("blended_prototype", "prototype", "text_embedding", "image_prototype")) {
                    itemObj.optJSONArray(field)?.let { vArr ->
                        positives.add(parseEmbeddingArray(vArr, modelInfo.outputDim))
                    }
                }

                val itemDistractors = parseNamedPrototypes(
                    itemObj.opt("distractors") ?: itemObj.opt("item_distractors"),
                    modelInfo.outputDim
                )
                val probeArr = itemObj.optJSONArray("linear_probe_weights")
                val probeWeights = probeArr?.let { parseEmbeddingArray(it, modelInfo.outputDim) }

                val normKey = key.trim().lowercase()
                classes[normKey] = ClassPrototypeConfig(
                    key = normKey,
                    label = itemObj.optString("label", PhotoChallengeCatalog.labelFor(normKey)),
                    positivePrototypes = positives,
                    distractors = itemDistractors,
                    balancedThresholdOverride = itemObj.optNullableFloat("balanced_threshold"),
                    highRecallThresholdOverride = itemObj.optNullableFloat("high_recall_threshold"),
                    minPositiveCosineOverride = itemObj.optNullableFloat("min_positive_cosine"),
                    linearProbeWeights = probeWeights,
                    linearProbeBias = itemObj.optDouble("linear_probe_bias", 0.0).toFloat()
                )
            }

            return MobileClipConfig(
                schemaVersion = schemaVersion,
                modelInfo = modelInfo,
                preprocessing = preprocessing,
                scoring = scoring,
                sharedDistractors = sharedDistractors,
                classes = classes
            )
        }

        private fun JSONObject.optNullableFloat(name: String): Float? =
            if (has(name) && !isNull(name)) optDouble(name).toFloat() else null

        private fun parseFloatTriple(arr: JSONArray?, fallback: FloatArray): FloatArray {
            if (arr == null || arr.length() < 3) return fallback.copyOf()
            return floatArrayOf(
                arr.optDouble(0, fallback[0].toDouble()).toFloat(),
                arr.optDouble(1, fallback[1].toDouble()).toFloat(),
                arr.optDouble(2, fallback[2].toDouble()).toFloat()
            )
        }

        private fun parseEmbeddingArray(arr: JSONArray, expectedDim: Int): FloatArray {
            require(arr.length() == expectedDim) {
                "Embedding length ${arr.length()} does not match expected output_dim=$expectedDim"
            }
            return FloatArray(expectedDim) { idx -> arr.getDouble(idx).toFloat() }
        }

        private fun parseNamedPrototypes(raw: Any?, expectedDim: Int): List<NamedPrototype> {
            val out = ArrayList<NamedPrototype>()
            when (raw) {
                is JSONArray -> {
                    for (i in 0 until raw.length()) {
                        val el = raw.opt(i)
                        when (el) {
                            is JSONObject -> {
                                val name = el.optString("name", "distractor_$i")
                                val vecArr = el.optJSONArray("embedding") ?: el.optJSONArray("prototype")
                                if (vecArr != null) {
                                    out.add(NamedPrototype(name, parseEmbeddingArray(vecArr, expectedDim)))
                                }
                            }
                            is JSONArray -> {
                                out.add(NamedPrototype("distractor_$i", parseEmbeddingArray(el, expectedDim)))
                            }
                        }
                    }
                }
                is JSONObject -> {
                    raw.keys().forEach { name ->
                        raw.optJSONArray(name)?.let { vecArr ->
                            out.add(NamedPrototype(name, parseEmbeddingArray(vecArr, expectedDim)))
                        }
                    }
                }
            }
            return out
        }
    }
}

object MobileClipScoring {

    fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vec) {
            sumSq += v.toDouble() * v.toDouble()
        }
        val norm = sqrt(sumSq).toFloat()
        if (norm <= 1e-12f || !norm.isFinite()) return vec.copyOf()
        return FloatArray(vec.size) { i -> vec[i] / norm }
    }

    fun dotProduct(a: FloatArray, b: FloatArray): Float {
        val n = minOf(a.size, b.size)
        var acc = 0.0
        for (i in 0 until n) {
            acc += a[i].toDouble() * b[i].toDouble()
        }
        return acc.toFloat()
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float =
        dotProduct(l2Normalize(a), l2Normalize(b))

    /**
     * Converts ARGB_8888 pixels of dimensions [width] x [height] into NCHW FloatArray `[1, 3, H, W]`
     * normalized with `(pixel/255f - mean) / std`.
     */
    fun normalizeRgbPixelsToNchw(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        mean: FloatArray,
        std: FloatArray
    ): FloatArray {
        val planeSize = width * height
        require(argbPixels.size >= planeSize) { "Expected >= $planeSize pixels, got ${argbPixels.size}" }
        val out = FloatArray(3 * planeSize)
        val meanR = mean[0]
        val meanG = mean[1]
        val meanB = mean[2]
        val stdR = std[0]
        val stdG = std[1]
        val stdB = std[2]

        for (i in 0 until planeSize) {
            val px = argbPixels[i]
            val r = ((px ushr 16) and 0xFF) / 255f
            val g = ((px ushr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            out[i] = (r - meanR) / stdR
            out[planeSize + i] = (g - meanG) / stdG
            out[2 * planeSize + i] = (b - meanB) / stdB
        }
        return out
    }

    fun scoreEmbedding(
        embedding: FloatArray,
        itemKey: String,
        config: MobileClipConfig,
        profile: ThresholdProfile
    ): PhotoVerificationResult {
        val normKey = itemKey.trim().lowercase()
        val classCfg = config.classes[normKey]
            ?: return PhotoVerificationResult(
                passed = false,
                itemKey = normKey,
                score = 0f,
                threshold = 1f,
                positiveCosine = 0f,
                maxDistractorCosine = 0f,
                reason = "Missing class config for '$normKey'",
                status = VerifierStatus.CONFIG_INVALID
            )
        if (classCfg.positivePrototypes.isEmpty()) {
            return PhotoVerificationResult(
                passed = false,
                itemKey = normKey,
                score = 0f,
                threshold = 1f,
                positiveCosine = 0f,
                maxDistractorCosine = 0f,
                reason = "No positive prototypes configured for '$normKey'",
                status = VerifierStatus.CONFIG_INVALID
            )
        }

        val emb = if (config.modelInfo.l2Normalize) l2Normalize(embedding) else embedding
        val positiveCosine = classCfg.positivePrototypes.maxOf { proto ->
            if (config.modelInfo.l2Normalize) cosineSimilarity(emb, proto) else dotProduct(emb, proto)
        }

        val distractorVecs = ArrayList<FloatArray>()
        config.sharedDistractors.forEach { distractorVecs.add(it.vector) }
        classCfg.distractors.forEach { distractorVecs.add(it.vector) }
        config.classes.forEach { (otherKey, otherCfg) ->
            if (otherKey != normKey) {
                otherCfg.positivePrototypes.firstOrNull()?.let { distractorVecs.add(it) }
            }
        }

        val distractorCosines = distractorVecs.map { dv ->
            if (config.modelInfo.l2Normalize) cosineSimilarity(emb, dv) else dotProduct(emb, dv)
        }
        val maxDistractorCosine = distractorCosines.maxOrNull() ?: 0f

        val threshold = when (profile) {
            ThresholdProfile.BALANCED ->
                classCfg.balancedThresholdOverride ?: config.scoring.balancedThreshold
            ThresholdProfile.HIGH_RECALL ->
                classCfg.highRecallThresholdOverride ?: config.scoring.highRecallThreshold
        }
        val minPos = classCfg.minPositiveCosineOverride ?: config.scoring.minPositiveCosine

        val score = when (config.scoring.mode) {
            MobileClipScoringMode.COSINE -> positiveCosine
            MobileClipScoringMode.MARGIN -> positiveCosine - maxDistractorCosine
            MobileClipScoringMode.SOFTMAX -> {
                val scale = config.modelInfo.logitScale.coerceAtLeast(1f)
                val posLogit = positiveCosine * scale
                val allLogits = ArrayList<Float>(1 + distractorCosines.size)
                allLogits.add(posLogit)
                distractorCosines.forEach { allLogits.add(it * scale) }
                val maxLogit = allLogits.max()
                var sumExp = 0.0
                for (l in allLogits) {
                    sumExp += exp((l - maxLogit).toDouble())
                }
                (exp((posLogit - maxLogit).toDouble()) / sumExp).toFloat()
            }
            MobileClipScoringMode.LINEAR_PROBE -> {
                val weights = classCfg.linearProbeWeights
                if (weights != null) {
                    val logit = dotProduct(emb, weights) + classCfg.linearProbeBias
                    (1.0 / (1.0 + exp(-logit.toDouble()))).toFloat()
                } else {
                    positiveCosine - maxDistractorCosine
                }
            }
        }

        val passed = score.isFinite() &&
            positiveCosine.isFinite() &&
            score >= threshold &&
            positiveCosine >= minPos

        val reason = if (passed) {
            "Verified ${classCfg.label} (score=${"%.3f".format(score)}, cos=${"%.3f".format(positiveCosine)})"
        } else {
            "Not verified (${classCfg.label}: score=${"%.3f".format(score)} < ${"%.3f".format(threshold)}, cos=${"%.3f".format(positiveCosine)}, dist=${"%.3f".format(maxDistractorCosine)})"
        }

        return PhotoVerificationResult(
            passed = passed,
            itemKey = normKey,
            score = score,
            threshold = threshold,
            positiveCosine = positiveCosine,
            maxDistractorCosine = maxDistractorCosine,
            reason = reason,
            status = VerifierStatus.READY
        )
    }

    fun sigmoidLogit(prob: Float): Float {
        val clamped = prob.coerceIn(1e-6f, 1f - 1e-6f)
        return ln((clamped / (1f - clamped)).toDouble()).toFloat()
    }
}
