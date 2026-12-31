package com.androidguardian

import com.androidguardian.alarm.challenge.photo.MobileClipConfig
import com.androidguardian.alarm.challenge.photo.MobileClipResizeMode
import com.androidguardian.alarm.challenge.photo.MobileClipScoring
import com.androidguardian.alarm.challenge.photo.MobileClipScoringMode
import com.androidguardian.alarm.challenge.photo.ThresholdProfile
import com.androidguardian.alarm.challenge.photo.VerifierStatus
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileClipConfigAndScoringTest {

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
}
