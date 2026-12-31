package com.androidguardian

import com.androidguardian.alarm.challenge.photo.ArgbImage
import com.androidguardian.alarm.challenge.photo.MobileClipConfig
import com.androidguardian.alarm.challenge.photo.MobileClipEmbeddingMode
import com.androidguardian.alarm.challenge.photo.MobileClipImageOps
import com.androidguardian.alarm.challenge.photo.MobileClipResizeMode
import com.androidguardian.alarm.challenge.photo.MobileClipScoring
import com.androidguardian.alarm.challenge.photo.MobileClipScoringMode
import com.androidguardian.alarm.challenge.photo.ThresholdProfile
import com.androidguardian.alarm.challenge.photo.VerifierStatus
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MobileClipConfigAndScoringTest {

    private fun resolveMainAsset(relativePath: String): File {
        val candidates = listOf(
            File("src/main/assets/$relativePath"),
            File("app/src/main/assets/$relativePath"),
            File("android/app/src/main/assets/$relativePath")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate asset '$relativePath' from cwd=${File(".").absolutePath}")
    }

    private fun sampleConfigJson(scoringMode: String = "margin"): String = """
        {
          "schema_version": 1,
          "model_info": {
            "model_filename": "mobileclip2_s2_visual.onnx",
            "input_shape": [1, 3, 256, 256],
            "mean": [0.0, 0.0, 0.0],
            "std": [1.0, 1.0, 1.0],
            "output_dim": 4,
            "l2_normalize": true,
            "logit_scale": 100.0
          },
          "preprocessing": {
            "resize_mode": "center_crop",
            "pad_value": 0,
            "apply_clahe": false
          },
          "scoring": {
            "mode": "$scoringMode",
            "balanced_threshold": 0.15,
            "high_recall_threshold": 0.05,
            "min_positive_cosine": 0.50
          },
          "shared_distractors": [
            {"name": "blank_wall", "embedding": [0.0, 0.0, 1.0, 0.0]}
          ],
          "classes": {
            "toothbrush": {
              "label": "Toothbrush",
              "blended_prototype": [1.0, 0.0, 0.0, 0.0],
              "distractors": [
                {"name": "pen", "embedding": [0.7, 0.714, 0.0, 0.0]}
              ]
            },
            "bible": {
              "label": "Bible",
              "blended_prototype": [0.0, 1.0, 0.0, 0.0]
            }
          }
        }
    """.trimIndent()

    @Test
    fun parsesChallengeConfigWithoutHardcodingOpenAiClipStats() {
        val cfg = MobileClipConfig.parseJson(sampleConfigJson())
        assertEquals("mobileclip2_s2_visual.onnx", cfg.modelInfo.modelFilename)
        assertEquals(256, cfg.modelInfo.inputWidth)
        assertEquals(256, cfg.modelInfo.inputHeight)
        assertEquals(4, cfg.modelInfo.outputDim)
        assertArrayEquals(floatArrayOf(0.0f, 0.0f, 0.0f), cfg.modelInfo.mean, 1e-6f)
        assertArrayEquals(floatArrayOf(1.0f, 1.0f, 1.0f), cfg.modelInfo.std, 1e-6f)
        assertEquals(MobileClipResizeMode.CENTER_CROP, cfg.preprocessing.resizeMode)
        assertEquals(MobileClipScoringMode.MARGIN, cfg.scoring.mode)
        assertEquals(1, cfg.sharedDistractors.size)
        assertEquals(2, cfg.classes.size)

        // Default stats when omitted must also stay [0,0,0] / [1,1,1]
        val minimalCfg = MobileClipConfig.parseJson("""{"model_info": {"output_dim": 4}}""")
        assertArrayEquals(floatArrayOf(0.0f, 0.0f, 0.0f), minimalCfg.modelInfo.mean, 1e-6f)
        assertArrayEquals(floatArrayOf(1.0f, 1.0f, 1.0f), minimalCfg.modelInfo.std, 1e-6f)
    }

    @Test
    fun normalizesRgbPixelsToNchwWithConfiguredMeanAndStd() {
        // 1x1 pixel RGB = (255, 128, 0)
        val pixels = intArrayOf((0xFF shl 24) or (255 shl 16) or (128 shl 8) or 0)
        val nchwDefault = MobileClipScoring.normalizeRgbPixelsToNchw(
            argbPixels = pixels,
            width = 1,
            height = 1,
            mean = floatArrayOf(0.0f, 0.0f, 0.0f),
            std = floatArrayOf(1.0f, 1.0f, 1.0f)
        )
        assertEquals(1.0f, nchwDefault[0], 1e-5f)
        assertEquals(128f / 255f, nchwDefault[1], 1e-5f)
        assertEquals(0.0f, nchwDefault[2], 1e-5f)
    }

    @Test
    fun scoresMarginAndSoftmaxAccuratelyAgainstDistractors() {
        val marginCfg = MobileClipConfig.parseJson(sampleConfigJson("margin"))
        val strongMatch = floatArrayOf(0.98f, 0.05f, 0.05f, 0.0f)
        val passRes = MobileClipScoring.scoreEmbedding(strongMatch, "toothbrush", marginCfg, ThresholdProfile.BALANCED)
        assertEquals(VerifierStatus.READY, passRes.status)
        assertTrue(passRes.passed)
        assertTrue(passRes.positiveCosine > 0.9f)
        assertTrue(passRes.score > 0.15f)

        // Blank wall distractor fails
        val wallVec = floatArrayOf(0.1f, 0.0f, 0.99f, 0.0f)
        val failRes = MobileClipScoring.scoreEmbedding(wallVec, "toothbrush", marginCfg, ThresholdProfile.BALANCED)
        assertFalse(failRes.passed)

        // Softmax scoring passes strongly aligned vector
        val softmaxCfg = MobileClipConfig.parseJson(sampleConfigJson("softmax"))
        val softPass = MobileClipScoring.scoreEmbedding(strongMatch, "toothbrush", softmaxCfg, ThresholdProfile.BALANCED)
        assertTrue(softPass.passed)
        assertTrue(softPass.score > 0.9f)
    }

    @Test
    fun scoresMarginPlus1CosAndTextOnlyVsHybridPrototypes() {
        val v1Json = """
            {
              "schema_version": "1.0.0",
              "model_info": {
                "recommended_onnx_file": "mobileclip2_s2_visual_int8_dynamic.onnx",
                "input_name": "image",
                "output_name": "image_features",
                "input_shape": [1, 3, 256, 256],
                "mean": [0.0, 0.0, 0.0],
                "std": [1.0, 1.0, 1.0],
                "embed_dim": 4,
                "l2_normalize": true,
                "logit_scale": 55.869911
              },
              "preprocessing": {
                "apply_exif_transpose": true,
                "classical_cv_filter": "raw",
                "framing_mode": "tta_3crop_lb_center_zoom",
                "resize_interpolation": "bilinear",
                "target_size": 256
              },
              "tta": {
                "mode": "tta_3crop_lb_center_zoom",
                "num_views": 3,
                "aggregation": "mean_then_l2_normalize"
              },
              "scoring": {
                "default_embedding_mode": "text_only",
                "alternative_embedding_mode": "hybrid_prototype",
                "hybrid_alpha": 0.5,
                "scoring_rule": "margin_plus_1.0cos"
              },
              "shared_distractors": {
                "prompts": ["blank wall"],
                "embeddings": [[0.0, 0.0, 1.0, 0.0]]
              },
              "classes": [
                {
                  "index": 0,
                  "key": "soap_dispenser",
                  "display_name": "Soap Dispenser",
                  "text_embedding": [1.0, 0.0, 0.0, 0.0],
                  "hybrid_prototype_embedding": [0.6, 0.8, 0.0, 0.0],
                  "item_distractor_prompts": ["empty sink"],
                  "item_distractor_embeddings": [[0.0, 0.0, 0.0, 1.0]],
                  "thresholds": {
                    "text_only": {"balanced": 0.90, "high_recall": 0.70, "raw_cosine_gate": 0.0},
                    "hybrid_prototype": {"balanced": 1.10, "high_recall": 1.00, "raw_cosine_gate": 0.0}
                  }
                },
                {
                  "index": 1,
                  "key": "toothbrush",
                  "display_name": "Toothbrush",
                  "text_embedding": [0.0, 1.0, 0.0, 0.0],
                  "hybrid_prototype_embedding": [0.0, 1.0, 0.0, 0.0],
                  "item_distractor_prompts": ["pen"],
                  "item_distractor_embeddings": [[0.0, 0.0, 0.0, 1.0]],
                  "thresholds": {
                    "text_only": {"balanced": 0.50, "high_recall": 0.40, "raw_cosine_gate": 0.0},
                    "hybrid_prototype": {"balanced": 0.50, "high_recall": 0.40, "raw_cosine_gate": 0.0}
                  }
                }
              ]
            }
        """.trimIndent()

        val cfg = MobileClipConfig.parseJson(v1Json)
        assertEquals(MobileClipResizeMode.TTA_3CROP_LB_CENTER_ZOOM, cfg.preprocessing.resizeMode)
        assertEquals(3, cfg.preprocessing.numViews)
        assertEquals(null, cfg.preprocessing.padValue)
        assertFalse(cfg.preprocessing.applyClahe)
        assertEquals(MobileClipScoringMode.MARGIN_PLUS_1_0_COS, cfg.scoring.mode)
        assertEquals(MobileClipEmbeddingMode.TEXT_ONLY, cfg.scoring.embeddingMode)

        // Probe vector: [0.8, 0.6, 0.0, 0.0] (unit length)
        // text_only: raw_c = 0.8, best_other = 0.6 -> margin = 0.2 -> score = 0.2 + 0.8 = 1.0 >= 0.90 (PASS)
        val emb = floatArrayOf(0.8f, 0.6f, 0.0f, 0.0f)
        val textRes = MobileClipScoring.scoreEmbedding(emb, "soap_dispenser", cfg, ThresholdProfile.BALANCED)
        assertEquals(0.8f, textRes.positiveCosine, 1e-5f)
        assertEquals(0.6f, textRes.maxDistractorCosine, 1e-5f)
        assertEquals(1.0f, textRes.score, 1e-5f)
        assertTrue(textRes.passed)

        // Borderline probe [0.7, 0.5, 0.509902, 0.0]:
        // raw_c = 0.7, best_other = 0.509902 -> margin = 0.190098 -> score = 0.890098
        // Fails BALANCED (0.90) but passes HIGH_RECALL (0.70)
        val borderline = floatArrayOf(0.7f, 0.5f, 0.509902f, 0.0f)
        assertFalse(
            MobileClipScoring.scoreEmbedding(borderline, "soap_dispenser", cfg, ThresholdProfile.BALANCED).passed
        )
        assertTrue(
            MobileClipScoring.scoreEmbedding(borderline, "soap_dispenser", cfg, ThresholdProfile.HIGH_RECALL).passed
        )

        // Hybrid mode on emb [0.8, 0.6, 0, 0]:
        // soap_dispenser hybrid=[0.6, 0.8, 0, 0] -> raw_c = 0.96, toothbrush hybrid=[0,1,0,0] -> best_other = 0.6
        // margin = 0.36 -> score = 0.36 + 0.96 = 1.32 >= 1.10 (PASS)
        val hybRes = MobileClipScoring.scoreEmbedding(
            emb,
            "soap_dispenser",
            cfg,
            ThresholdProfile.BALANCED,
            MobileClipEmbeddingMode.HYBRID_PROTOTYPE
        )
        assertEquals(0.96f, hybRes.positiveCosine, 1e-5f)
        assertEquals(1.32f, hybRes.score, 1e-5f)
        assertTrue(hybRes.passed)
    }

    @Test
    fun parsesRealExportedChallengeConfigAndMatchesGoldenScores() {
        val cfgFile = resolveMainAsset("mobileclip2/challenge_config.json")
        val cfg = MobileClipConfig.parseJson(cfgFile.readText())

        assertEquals("1.0.0", cfg.schemaVersionRaw)
        assertEquals(1, cfg.schemaVersion)
        assertEquals("mobileclip2_s2_visual_int8_dynamic.onnx", cfg.modelInfo.modelFilename)
        assertEquals("image", cfg.modelInfo.inputName)
        assertEquals("image_features", cfg.modelInfo.outputName)
        assertEquals(256, cfg.modelInfo.inputWidth)
        assertEquals(256, cfg.modelInfo.inputHeight)
        assertEquals(512, cfg.modelInfo.outputDim)
        assertArrayEquals(floatArrayOf(0.0f, 0.0f, 0.0f), cfg.modelInfo.mean, 1e-6f)
        assertArrayEquals(floatArrayOf(1.0f, 1.0f, 1.0f), cfg.modelInfo.std, 1e-6f)
        assertEquals(55.869911f, cfg.modelInfo.logitScale, 1e-4f)
        assertTrue(cfg.modelInfo.l2Normalize)

        assertTrue(cfg.preprocessing.applyExifTranspose)
        assertEquals("raw", cfg.preprocessing.classicalCvFilter)
        assertEquals(MobileClipResizeMode.TTA_3CROP_LB_CENTER_ZOOM, cfg.preprocessing.resizeMode)
        assertEquals(3, cfg.preprocessing.numViews)
        assertEquals(null, cfg.preprocessing.padValue)
        assertFalse(cfg.preprocessing.applyClahe)

        assertEquals(MobileClipScoringMode.MARGIN_PLUS_1_0_COS, cfg.scoring.mode)
        assertEquals(MobileClipEmbeddingMode.TEXT_ONLY, cfg.scoring.embeddingMode)
        assertEquals(0.5f, cfg.scoring.hybridAlpha, 1e-6f)
        assertEquals(7, cfg.sharedDistractors.size)
        assertEquals(12, cfg.classes.size)

        val expectedKeys = listOf(
            "bible", "coffee_machine", "cross", "electric_kettle",
            "golden_coin", "kettlebell", "microwave", "painting",
            "me_shirtless", "soap_dispenser", "static_bicycle", "toothbrush"
        )
        expectedKeys.forEach { key ->
            val cls = cfg.classes[key]
            assertNotNull("Missing class $key", cls)
            assertEquals(1, cls!!.activePrototypes(MobileClipEmbeddingMode.TEXT_ONLY).size)
            assertEquals(1, cls.activePrototypes(MobileClipEmbeddingMode.HYBRID_PROTOTYPE).size)
            assertTrue(cls.distractors.size >= 4)
            assertNotNull(cls.textThresholds)
            assertNotNull(cls.hybridThresholds)
        }
        val soap = cfg.classes["soap_dispenser"]!!
        assertEquals(0.252821f, soap.textThresholds!!.balanced, 1e-5f)
        assertEquals(0.196413f, soap.textThresholds!!.highRecall, 1e-5f)
        assertEquals(0.596657f, soap.hybridThresholds!!.balanced, 1e-5f)
        assertFalse(cfg.classes["bible"]!!.linearProbeRecommended)
        assertEquals(512, cfg.classes["bible"]!!.linearProbeWeights?.size)

        val goldenFile = resolveMainAsset("mobileclip2/golden_test_vectors.json")
        val goldenRoot = JSONObject(goldenFile.readText())
        val vectors = goldenRoot.getJSONArray("vectors")
        assertEquals(3, vectors.length())

        for (i in 0 until vectors.length()) {
            val vecObj = vectors.getJSONObject(i)
            val embJson = vecObj.getJSONArray("onnx_fp32_embedding_512d")
            val emb = FloatArray(embJson.length()) { idx -> embJson.getDouble(idx).toFloat() }

            val expBal = vecObj.getJSONObject("expected_pass_balanced")
            val expHr = vecObj.getJSONObject("expected_pass_high_recall")
            for (k in expectedKeys) {
                val resBal = MobileClipScoring.scoreEmbedding(emb, k, cfg, ThresholdProfile.BALANCED)
                val resHr = MobileClipScoring.scoreEmbedding(emb, k, cfg, ThresholdProfile.HIGH_RECALL)
                assertEquals("Balanced mismatch for ${vecObj.getString("filename")} on $k", expBal.getBoolean(k), resBal.passed)
                assertEquals("HighRecall mismatch for ${vecObj.getString("filename")} on $k", expHr.getBoolean(k), resHr.passed)
            }

            val top1 = vecObj.getJSONArray("top3_classes").getJSONObject(0)
            val topRes = MobileClipScoring.scoreEmbedding(emb, top1.getString("class_key"), cfg, ThresholdProfile.BALANCED)
            assertEquals(top1.getDouble("score").toFloat(), topRes.score, 2e-4f)
            assertEquals(top1.getDouble("raw_cosine").toFloat(), topRes.positiveCosine, 2e-4f)
        }
    }

    @Test
    fun buildsExactTta3CropAndSingleCropViewsWithoutAliasing() {
        val cfgFile = resolveMainAsset("mobileclip2/challenge_config.json")
        val baseCfg = MobileClipConfig.parseJson(cfgFile.readText())

        // Asymmetric 400x300 landscape image with colored halves: top=(40, 120, 200), bottom=(20, 80, 160)
        val w = 400
        val h = 300
        val topColor = (0xFF shl 24) or (40 shl 16) or (120 shl 8) or 200
        val botColor = (0xFF shl 24) or (20 shl 16) or (80 shl 8) or 160
        val pixels = IntArray(w * h) { idx ->
            val y = idx / w
            if (y < h / 2) topColor else botColor
        }
        val src = ArgbImage(w, h, pixels)

        val ttaViews = MobileClipImageOps.buildViewsForFraming(src, baseCfg)
        assertEquals(3, ttaViews.size)
        ttaViews.forEach { v ->
            assertEquals(256, v.width)
            assertEquals(256, v.height)
        }

        // View 0 (letterbox): 400x300 -> 256x192 centered vertically (top 32 rows are mean RGB padding = (30, 100, 180))
        val lbView = ttaViews[0]
        val padPx = lbView.pixels[0]
        assertEquals(30, (padPx ushr 16) and 0xFF)
        assertEquals(100, (padPx ushr 8) and 0xFF)
        assertEquals(180, padPx and 0xFF)

        // Single-view fallback modes from config
        val squashCfg = baseCfg.copy(
            preprocessing = baseCfg.preprocessing.copy(resizeMode = MobileClipResizeMode.STRETCH)
        )
        assertEquals(1, MobileClipImageOps.buildViewsForFraming(src, squashCfg).size)

        val letterboxCfg = baseCfg.copy(
            preprocessing = baseCfg.preprocessing.copy(resizeMode = MobileClipResizeMode.LETTERBOX)
        )
        assertEquals(1, MobileClipImageOps.buildViewsForFraming(src, letterboxCfg).size)

        val centerCfg = baseCfg.copy(
            preprocessing = baseCfg.preprocessing.copy(resizeMode = MobileClipResizeMode.CENTER_CROP)
        )
        assertEquals(1, MobileClipImageOps.buildViewsForFraming(src, centerCfg).size)

        // Downscaling a uniform solid image 800x600 -> 256x192 preserves exact RGB with zero aliasing
        val solidColor = (0xFF shl 24) or (42 shl 16) or (137 shl 8) or 211
        val solid = ArgbImage(800, 600, IntArray(800 * 600) { solidColor })
        val down = MobileClipImageOps.resampleBilinearAntiAliased(solid, 256, 192)
        for (px in down.pixels) {
            assertEquals(solidColor, px)
        }
    }
}
