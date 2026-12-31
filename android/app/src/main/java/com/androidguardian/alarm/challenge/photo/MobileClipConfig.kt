package com.androidguardian.alarm.challenge.photo

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

enum class MobileClipResizeMode {
    TTA_3CROP_LB_CENTER_ZOOM,
    TTA_2CROP_LB_CENTER,
    CENTER_CROP,
    LETTERBOX,
    STRETCH;

    companion object {
        fun fromRaw(raw: String?): MobileClipResizeMode = when (raw?.trim()?.lowercase()) {
            "tta_3crop_lb_center_zoom" -> TTA_3CROP_LB_CENTER_ZOOM
            "tta_2crop_lb_center" -> TTA_2CROP_LB_CENTER
            "letterbox_256", "letterbox", "pad" -> LETTERBOX
            "squash_256", "squash", "stretch", "resize" -> STRETCH
            else -> CENTER_CROP
        }
    }
}

enum class MobileClipEmbeddingMode {
    TEXT_ONLY,
    HYBRID_PROTOTYPE;

    companion object {
        fun fromRaw(raw: String?): MobileClipEmbeddingMode = when (raw?.trim()?.lowercase()) {
            "hybrid_prototype", "hybrid" -> HYBRID_PROTOTYPE
            else -> TEXT_ONLY
        }
    }
}

enum class MobileClipScoringMode {
    MARGIN_PLUS_1_0_COS,
    MARGIN_PLUS_0_5_COS,
    MARGIN,
    MARGIN_DISTRACTOR,
    COSINE,
    SOFTMAX,
    SOFTMAX_TARGET_DIST,
    SOFTMAX_ALL12_DIST,
    LINEAR_PROBE,
    GATED_COS_AND_MARGIN,
    GATED_MARGIN_PLUS_0_5_COS,
    GATED_MARGIN_PLUS_1_0_COS;

    companion object {
        fun fromRaw(raw: String?): MobileClipScoringMode = when (raw?.trim()?.lowercase()) {
            "margin_plus_1.0cos", "margin_plus_1_0_cos" -> MARGIN_PLUS_1_0_COS
            "margin_plus_0.5cos", "margin_plus_0_5_cos" -> MARGIN_PLUS_0_5_COS
            "margin", "margin_all_others" -> MARGIN
            "margin_distractor" -> MARGIN_DISTRACTOR
            "cosine", "raw_cosine", "similarity" -> COSINE
            "softmax_target_dist" -> SOFTMAX_TARGET_DIST
            "softmax_all12_dist" -> SOFTMAX_ALL12_DIST
            "softmax" -> SOFTMAX
            "linear_probe", "probe", "logistic" -> LINEAR_PROBE
            "gated_cos_and_margin" -> GATED_COS_AND_MARGIN
            "gated_margin_plus_0.5cos" -> GATED_MARGIN_PLUS_0_5_COS
            "gated_margin_plus_1.0cos" -> GATED_MARGIN_PLUS_1_0_COS
            else -> MARGIN
        }
    }
}

data class MobileClipModelInfo(
    val modelFilename: String = DEFAULT_MODEL_FILENAME,
    val inputName: String = "image",
    val outputName: String = "image_features",
    val inputWidth: Int = 256,
    val inputHeight: Int = 256,
    val mean: FloatArray = floatArrayOf(0.0f, 0.0f, 0.0f),
    val std: FloatArray = floatArrayOf(1.0f, 1.0f, 1.0f),
    val outputDim: Int = 512,
    val l2Normalize: Boolean = true,
    val logitScale: Float = 55.869911f
) {
    companion object {
        const val DEFAULT_MODEL_FILENAME = "mobileclip2_s2_visual_int8_dynamic.onnx"
    }
}

data class MobileClipPreprocessingConfig(
    val resizeMode: MobileClipResizeMode = MobileClipResizeMode.CENTER_CROP,
    val padValue: Int? = null,
    val applyClahe: Boolean = false,
    val applyExifTranspose: Boolean = true,
    val classicalCvFilter: String = "raw",
    val targetSize: Int = 256,
    val numViews: Int = 1,
    val ttaAggregation: String = "mean_then_l2_normalize"
)

data class MobileClipScoringConfig(
    val mode: MobileClipScoringMode = MobileClipScoringMode.MARGIN,
    val embeddingMode: MobileClipEmbeddingMode = MobileClipEmbeddingMode.TEXT_ONLY,
    val hybridAlpha: Float = 0.5f,
    val balancedThreshold: Float = 0.05f,
    val highRecallThreshold: Float = 0.02f,
    val minPositiveCosine: Float = 0.18f
)

data class NamedPrototype(
    val name: String,
    val vector: FloatArray
)

data class ThresholdPair(
    val balanced: Float,
    val highRecall: Float,
    val rawCosineGate: Float = 0.0f
)

data class ClassPrototypeConfig(
    val key: String,
    val label: String,
    val textEmbedding: FloatArray? = null,
    val hybridPrototypeEmbedding: FloatArray? = null,
    val imagePrototypeEmbedding: FloatArray? = null,
    val legacyPositivePrototypes: List<FloatArray> = emptyList(),
    val distractors: List<NamedPrototype> = emptyList(),
    val textThresholds: ThresholdPair? = null,
    val hybridThresholds: ThresholdPair? = null,
    val balancedThresholdOverride: Float? = null,
    val highRecallThresholdOverride: Float? = null,
    val minPositiveCosineOverride: Float? = null,
    val linearProbeWeights: FloatArray? = null,
    val linearProbeBias: Float = 0.0f,
    val linearProbeRecommended: Boolean = false
) {
    val positivePrototypes: List<FloatArray>
        get() = activePrototypes(MobileClipEmbeddingMode.TEXT_ONLY)

    fun activePrototypes(mode: MobileClipEmbeddingMode): List<FloatArray> = when (mode) {
        MobileClipEmbeddingMode.TEXT_ONLY ->
            textEmbedding?.let { listOf(it) }
                ?: legacyPositivePrototypes.ifEmpty {
                    listOfNotNull(hybridPrototypeEmbedding, imagePrototypeEmbedding)
                }

        MobileClipEmbeddingMode.HYBRID_PROTOTYPE ->
            hybridPrototypeEmbedding?.let { listOf(it) }
                ?: textEmbedding?.let { listOf(it) }
                ?: legacyPositivePrototypes.ifEmpty { listOfNotNull(imagePrototypeEmbedding) }
    }

    fun primaryPrototype(mode: MobileClipEmbeddingMode): FloatArray? =
        activePrototypes(mode).firstOrNull()

    fun thresholdsFor(mode: MobileClipEmbeddingMode): ThresholdPair? = when (mode) {
        MobileClipEmbeddingMode.TEXT_ONLY -> textThresholds
        MobileClipEmbeddingMode.HYBRID_PROTOTYPE -> hybridThresholds ?: textThresholds
    }
}

data class MobileClipConfig(
    val schemaVersion: Int = 1,
    val schemaVersionRaw: String = "1",
    val modelInfo: MobileClipModelInfo,
    val preprocessing: MobileClipPreprocessingConfig,
    val scoring: MobileClipScoringConfig,
    val sharedDistractors: List<NamedPrototype>,
    val classes: Map<String, ClassPrototypeConfig>
) {
    companion object {
        fun parseJson(raw: String): MobileClipConfig {
            val root = JSONObject(raw)
            val schemaVersionRaw = root.opt("schema_version")?.toString()?.trim()?.ifBlank { "1" } ?: "1"
            val schemaVersion = schemaVersionRaw.substringBefore('.').toIntOrNull() ?: 1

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

            val modelFilename = miObj.optString("recommended_onnx_file", "").trim()
                .ifBlank { miObj.optString("model_filename", "").trim() }
                .ifBlank { MobileClipModelInfo.DEFAULT_MODEL_FILENAME }

            val outputDim = when {
                miObj.has("embed_dim") -> miObj.optInt("embed_dim", 512)
                miObj.has("output_dim") -> miObj.optInt("output_dim", 512)
                else -> 512
            }.coerceAtLeast(1)

            val modelInfo = MobileClipModelInfo(
                modelFilename = modelFilename,
                inputName = miObj.optString("input_name", "image").ifBlank { "image" },
                outputName = miObj.optString("output_name", "image_features").ifBlank { "image_features" },
                inputWidth = inputW,
                inputHeight = inputH,
                mean = mean,
                std = std,
                outputDim = outputDim,
                l2Normalize = miObj.optBoolean("l2_normalize", true),
                logitScale = miObj.optDouble("logit_scale", 55.869911).toFloat()
            )

            val prepObj = root.optJSONObject("preprocessing") ?: JSONObject()
            val ttaObj = root.optJSONObject("tta")
            val rawFraming = ttaObj?.optString("mode", "")?.takeIf { it.isNotBlank() }
                ?: prepObj.optString("framing_mode", "").takeIf { it.isNotBlank() }
                ?: prepObj.optString("resize_mode", "center_crop")
            val resizeMode = MobileClipResizeMode.fromRaw(rawFraming)
            val padValue = if (prepObj.has("pad_value") && !prepObj.isNull("pad_value")) {
                prepObj.optInt("pad_value").coerceIn(0, 255)
            } else {
                null
            }
            val classicalFilter = prepObj.optString("classical_cv_filter", "raw").ifBlank { "raw" }
            val defaultViews = when (resizeMode) {
                MobileClipResizeMode.TTA_3CROP_LB_CENTER_ZOOM -> 3
                MobileClipResizeMode.TTA_2CROP_LB_CENTER -> 2
                else -> 1
            }
            val preprocessing = MobileClipPreprocessingConfig(
                resizeMode = resizeMode,
                padValue = padValue,
                applyClahe = prepObj.optBoolean("apply_clahe", false) ||
                    classicalFilter.startsWith("clahe", ignoreCase = true),
                applyExifTranspose = prepObj.optBoolean("apply_exif_transpose", true),
                classicalCvFilter = classicalFilter,
                targetSize = prepObj.optInt("target_size", inputW).coerceAtLeast(1),
                numViews = ttaObj?.optInt("num_views", defaultViews)?.coerceAtLeast(1) ?: defaultViews,
                ttaAggregation = ttaObj?.optString("aggregation", "mean_then_l2_normalize")
                    ?.ifBlank { "mean_then_l2_normalize" }
                    ?: "mean_then_l2_normalize"
            )

            val scoreObj = root.optJSONObject("scoring") ?: JSONObject()
            val scoringRuleRaw = scoreObj.optString("scoring_rule", "").trim()
            val hasScoringRule = scoringRuleRaw.isNotEmpty()
            val rawMode = scoringRuleRaw.ifEmpty { scoreObj.optString("mode", "margin") }
            val defaultMinPos = if (hasScoringRule) 0.0 else 0.18
            val scoring = MobileClipScoringConfig(
                mode = MobileClipScoringMode.fromRaw(rawMode),
                embeddingMode = MobileClipEmbeddingMode.fromRaw(
                    scoreObj.optString("default_embedding_mode", "text_only")
                ),
                hybridAlpha = scoreObj.optDouble("hybrid_alpha", 0.5).toFloat(),
                balancedThreshold = scoreObj.optDouble("balanced_threshold", 0.05).toFloat(),
                highRecallThreshold = scoreObj.optDouble("high_recall_threshold", 0.02).toFloat(),
                minPositiveCosine = scoreObj.optDouble("min_positive_cosine", defaultMinPos).toFloat()
            )

            val sharedDistractors = parseNamedPrototypes(
                raw = root.opt("shared_distractors"),
                expectedDim = modelInfo.outputDim,
                defaultPrefix = "shared_distractor"
            )

            val classes = LinkedHashMap<String, ClassPrototypeConfig>()
            when (val rawClasses = root.opt("classes")) {
                is JSONArray -> {
                    for (i in 0 until rawClasses.length()) {
                        val itemObj = rawClasses.optJSONObject(i) ?: continue
                        val parsed = parseClassObject(
                            fallbackKey = itemObj.optString("key", "class_$i"),
                            itemObj = itemObj,
                            expectedDim = modelInfo.outputDim
                        )
                        classes[parsed.key] = parsed
                    }
                }
                is JSONObject -> {
                    rawClasses.keys().forEach { key ->
                        val itemObj = rawClasses.optJSONObject(key) ?: return@forEach
                        val parsed = parseClassObject(
                            fallbackKey = key,
                            itemObj = itemObj,
                            expectedDim = modelInfo.outputDim
                        )
                        classes[parsed.key] = parsed
                    }
                }
            }

            return MobileClipConfig(
                schemaVersion = schemaVersion,
                schemaVersionRaw = schemaVersionRaw,
                modelInfo = modelInfo,
                preprocessing = preprocessing,
                scoring = scoring,
                sharedDistractors = sharedDistractors,
                classes = classes
            )
        }

        private fun parseClassObject(
            fallbackKey: String,
            itemObj: JSONObject,
            expectedDim: Int
        ): ClassPrototypeConfig {
            val normKey = itemObj.optString("key", fallbackKey).trim().lowercase()
            val label = itemObj.optString("display_name", "").trim()
                .ifBlank { itemObj.optString("label", "").trim() }
                .ifBlank { PhotoChallengeCatalog.labelFor(normKey) }

            val textEmbedding = itemObj.optJSONArray("text_embedding")?.let {
                parseEmbeddingArray(it, expectedDim)
            }
            val hybridEmbedding = itemObj.optJSONArray("hybrid_prototype_embedding")?.let {
                parseEmbeddingArray(it, expectedDim)
            }
            val imageEmbedding = (
                itemObj.optJSONArray("image_prototype_embedding")
                    ?: itemObj.optJSONArray("image_prototype")
                )?.let { parseEmbeddingArray(it, expectedDim) }

            val legacyPositives = ArrayList<FloatArray>()
            itemObj.optJSONArray("positive_prototypes")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONArray(i)?.let { vArr ->
                        legacyPositives.add(parseEmbeddingArray(vArr, expectedDim))
                    }
                }
            }
            for (field in listOf("blended_prototype", "prototype")) {
                itemObj.optJSONArray(field)?.let { vArr ->
                    legacyPositives.add(parseEmbeddingArray(vArr, expectedDim))
                }
            }

            val itemDistractors = parseItemDistractors(itemObj, expectedDim)

            val thresholdsObj = itemObj.optJSONObject("thresholds")
            val textThresholds = thresholdsObj?.optJSONObject("text_only")?.let { parseThresholdPair(it) }
            val hybridThresholds = thresholdsObj?.optJSONObject("hybrid_prototype")?.let { parseThresholdPair(it) }

            val lpObj = itemObj.optJSONObject("linear_probe")
            val probeWeights = (lpObj?.optJSONArray("weights") ?: itemObj.optJSONArray("linear_probe_weights"))
                ?.let { parseEmbeddingArray(it, expectedDim) }
            val probeBias = if (lpObj != null) {
                lpObj.optDouble("bias", 0.0).toFloat()
            } else {
                itemObj.optDouble("linear_probe_bias", 0.0).toFloat()
            }
            val probeRecommended = lpObj?.optBoolean("recommended", false) ?: false

            return ClassPrototypeConfig(
                key = normKey,
                label = label,
                textEmbedding = textEmbedding,
                hybridPrototypeEmbedding = hybridEmbedding,
                imagePrototypeEmbedding = imageEmbedding,
                legacyPositivePrototypes = legacyPositives,
                distractors = itemDistractors,
                textThresholds = textThresholds,
                hybridThresholds = hybridThresholds,
                balancedThresholdOverride = itemObj.optNullableFloat("balanced_threshold"),
                highRecallThresholdOverride = itemObj.optNullableFloat("high_recall_threshold"),
                minPositiveCosineOverride = itemObj.optNullableFloat("min_positive_cosine"),
                linearProbeWeights = probeWeights,
                linearProbeBias = probeBias,
                linearProbeRecommended = probeRecommended
            )
        }

        private fun parseItemDistractors(itemObj: JSONObject, expectedDim: Int): List<NamedPrototype> {
            val embArr = itemObj.optJSONArray("item_distractor_embeddings")
            if (embArr != null) {
                val promptArr = itemObj.optJSONArray("item_distractor_prompts")
                val out = ArrayList<NamedPrototype>(embArr.length())
                for (i in 0 until embArr.length()) {
                    val vec = embArr.optJSONArray(i) ?: continue
                    val name = promptArr?.optString(i, "item_distractor_$i")
                        ?.ifBlank { "item_distractor_$i" }
                        ?: "item_distractor_$i"
                    out.add(NamedPrototype(name, parseEmbeddingArray(vec, expectedDim)))
                }
                return out
            }
            return parseNamedPrototypes(
                raw = itemObj.opt("distractors") ?: itemObj.opt("item_distractors"),
                expectedDim = expectedDim,
                defaultPrefix = "distractor"
            )
        }

        private fun parseThresholdPair(obj: JSONObject): ThresholdPair? {
            if (!obj.has("balanced") && !obj.has("high_recall")) return null
            val bal = obj.optDouble("balanced", 0.0).toFloat()
            val hr = obj.optDouble("high_recall", bal.toDouble()).toFloat()
            val gate = obj.optDouble("raw_cosine_gate", 0.0).toFloat()
            return ThresholdPair(balanced = bal, highRecall = hr, rawCosineGate = gate)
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

        private fun parseNamedPrototypes(
            raw: Any?,
            expectedDim: Int,
            defaultPrefix: String = "distractor"
        ): List<NamedPrototype> {
            val out = ArrayList<NamedPrototype>()
            when (raw) {
                is JSONArray -> {
                    for (i in 0 until raw.length()) {
                        when (val el = raw.opt(i)) {
                            is JSONObject -> {
                                val name = el.optString("name", "${defaultPrefix}_$i")
                                val vecArr = el.optJSONArray("embedding") ?: el.optJSONArray("prototype")
                                if (vecArr != null) {
                                    out.add(NamedPrototype(name, parseEmbeddingArray(vecArr, expectedDim)))
                                }
                            }
                            is JSONArray -> {
                                out.add(NamedPrototype("${defaultPrefix}_$i", parseEmbeddingArray(el, expectedDim)))
                            }
                        }
                    }
                }
                is JSONObject -> {
                    val embArr = raw.optJSONArray("embeddings")
                    if (embArr != null) {
                        val promptArr = raw.optJSONArray("prompts")
                        for (i in 0 until embArr.length()) {
                            val vec = embArr.optJSONArray(i) ?: continue
                            val name = promptArr?.optString(i, "${defaultPrefix}_$i")
                                ?.ifBlank { "${defaultPrefix}_$i" }
                                ?: "${defaultPrefix}_$i"
                            out.add(NamedPrototype(name, parseEmbeddingArray(vec, expectedDim)))
                        }
                    } else {
                        raw.keys().forEach { name ->
                            raw.optJSONArray(name)?.let { vecArr ->
                                out.add(NamedPrototype(name, parseEmbeddingArray(vecArr, expectedDim)))
                            }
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
        profile: ThresholdProfile,
        embeddingMode: MobileClipEmbeddingMode = config.scoring.embeddingMode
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
        val posPrototypes = classCfg.activePrototypes(embeddingMode)
        if (posPrototypes.isEmpty()) {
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

        val l2 = config.modelInfo.l2Normalize
        val emb = if (l2) l2Normalize(embedding) else embedding
        fun sim(proto: FloatArray): Float = if (l2) cosineSimilarity(emb, proto) else dotProduct(emb, proto)

        val positiveCosine = posPrototypes.maxOf(::sim)
        val sharedCosines = config.sharedDistractors.map { sim(it.vector) }
        val itemCosines = classCfg.distractors.map { sim(it.vector) }
        val otherClassCosines = config.classes.entries.mapNotNull { (otherKey, otherCfg) ->
            if (otherKey == normKey) null else otherCfg.primaryPrototype(embeddingMode)?.let(::sim)
        }

        val sharedMax = sharedCosines.maxOrNull() ?: Float.NEGATIVE_INFINITY
        val itemMax = itemCosines.maxOrNull() ?: Float.NEGATIVE_INFINITY
        val otherClassMax = otherClassCosines.maxOrNull() ?: Float.NEGATIVE_INFINITY
        val rawBestOther = maxOf(otherClassMax, sharedMax, itemMax)
        val bestOther = if (rawBestOther.isFinite()) rawBestOther else 0f
        val distractorOnlyMax = maxOf(sharedMax, itemMax).let { if (it.isFinite()) it else 0f }
        val margin = positiveCosine - bestOther

        val modeThresholds = classCfg.thresholdsFor(embeddingMode)
        val threshold = when (profile) {
            ThresholdProfile.BALANCED ->
                classCfg.balancedThresholdOverride
                    ?: modeThresholds?.balanced
                    ?: config.scoring.balancedThreshold
            ThresholdProfile.HIGH_RECALL ->
                classCfg.highRecallThresholdOverride
                    ?: modeThresholds?.highRecall
                    ?: config.scoring.highRecallThreshold
        }
        val minPos = classCfg.minPositiveCosineOverride
            ?: modeThresholds?.rawCosineGate
            ?: config.scoring.minPositiveCosine

        val score = when (config.scoring.mode) {
            MobileClipScoringMode.MARGIN_PLUS_1_0_COS -> margin + 1.0f * positiveCosine
            MobileClipScoringMode.MARGIN_PLUS_0_5_COS -> margin + 0.5f * positiveCosine
            MobileClipScoringMode.MARGIN -> margin
            MobileClipScoringMode.MARGIN_DISTRACTOR -> positiveCosine - distractorOnlyMax
            MobileClipScoringMode.COSINE -> positiveCosine
            MobileClipScoringMode.GATED_COS_AND_MARGIN ->
                if (positiveCosine >= minPos) margin else -2.0f + positiveCosine
            MobileClipScoringMode.GATED_MARGIN_PLUS_0_5_COS ->
                if (positiveCosine >= minPos) margin + 0.5f * positiveCosine else -2.0f + positiveCosine
            MobileClipScoringMode.GATED_MARGIN_PLUS_1_0_COS ->
                if (positiveCosine >= minPos) margin + 1.0f * positiveCosine else -2.0f + positiveCosine
            MobileClipScoringMode.SOFTMAX ->
                computeSoftmaxProbability(
                    targetCos = positiveCosine,
                    competitorCosines = sharedCosines + itemCosines + otherClassCosines,
                    logitScale = config.modelInfo.logitScale
                )
            MobileClipScoringMode.SOFTMAX_TARGET_DIST ->
                computeSoftmaxProbability(
                    targetCos = positiveCosine,
                    competitorCosines = sharedCosines + itemCosines,
                    logitScale = config.modelInfo.logitScale
                )
            MobileClipScoringMode.SOFTMAX_ALL12_DIST ->
                computeSoftmaxProbability(
                    targetCos = positiveCosine,
                    competitorCosines = otherClassCosines + sharedCosines,
                    logitScale = config.modelInfo.logitScale
                )
            MobileClipScoringMode.LINEAR_PROBE -> {
                val weights = classCfg.linearProbeWeights
                if (weights != null) {
                    val logit = dotProduct(emb, weights) + classCfg.linearProbeBias
                    (1.0 / (1.0 + exp(-logit.toDouble()))).toFloat()
                } else {
                    margin
                }
            }
        }

        val passed = score.isFinite() &&
            positiveCosine.isFinite() &&
            score >= threshold &&
            (minPos <= 0f || positiveCosine >= minPos)

        val reason = if (passed) {
            "Verified ${classCfg.label} (score=${"%.3f".format(score)}, cos=${"%.3f".format(positiveCosine)})"
        } else {
            "Not verified (${classCfg.label}: score=${"%.3f".format(score)} < ${"%.3f".format(threshold)}, cos=${"%.3f".format(positiveCosine)}, dist=${"%.3f".format(bestOther)})"
        }

        return PhotoVerificationResult(
            passed = passed,
            itemKey = normKey,
            score = score,
            threshold = threshold,
            positiveCosine = positiveCosine,
            maxDistractorCosine = bestOther,
            reason = reason,
            status = VerifierStatus.READY
        )
    }

    private fun computeSoftmaxProbability(
        targetCos: Float,
        competitorCosines: List<Float>,
        logitScale: Float
    ): Float {
        val scale = logitScale.coerceAtLeast(1f)
        val posLogit = targetCos * scale
        var maxLogit = posLogit
        for (c in competitorCosines) {
            val l = c * scale
            if (l > maxLogit) maxLogit = l
        }
        var sumExp = exp((posLogit - maxLogit).toDouble())
        for (c in competitorCosines) {
            sumExp += exp(((c * scale) - maxLogit).toDouble())
        }
        return (exp((posLogit - maxLogit).toDouble()) / sumExp).toFloat()
    }

    fun sigmoidLogit(prob: Float): Float {
        val clamped = prob.coerceIn(1e-6f, 1f - 1e-6f)
        return ln((clamped / (1f - clamped)).toDouble()).toFloat()
    }
}
