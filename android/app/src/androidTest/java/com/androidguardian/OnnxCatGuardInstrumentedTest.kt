package com.androidguardian

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.androidguardian.youtube.CatGuardVerdictCache
import com.androidguardian.youtube.OnnxCatGuardClassifier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.guardian_bridge.CatGuardVerdictDto

@RunWith(AndroidJUnit4::class)
class OnnxCatGuardInstrumentedTest {

    @Test
    fun sqliteVerdictCacheRoundTripAndExpiry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cache = CatGuardVerdictCache(context, ttlSeconds = 60L)
        val id = "test_vid_sqlite_01"
        val now = 1_700_000_000L

        cache.put(
            videoId = id,
            verdict = CatGuardVerdictDto(
                block = true,
                score = 0.87f,
                reason = "OnnxModel(text_only, p=0.870)",
                matchedRule = null,
                detectedLanguage = "en",
                wasTranslated = false
            ),
            nowSec = now
        )

        val fresh = cache.get(id, nowSec = now + 30L)
        assertNotNull(fresh)
        assertTrue(fresh!!.block)
        assertEquals(0.87f, fresh.score, 0.001f)

        val expired = cache.get(id, nowSec = now + 61L)
        assertNull(expired)
        cache.close()
    }

    @Test
    fun onnxClassifierRunsTextAndThumbnailInferenceOrLogsCompatibility() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val classifier = OnnxCatGuardClassifier(context)

        val bitmap = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(64, 128, 192))
        }
        val result = classifier.classify(
            title = "Linear Algebra Lecture 1: Vectors and Matrices",
            description = "University mathematics course covering vector spaces and eigenvalues.",
            thumbnail = bitmap,
            decisionThreshold = 0.60f
        )
        bitmap.recycle()
        classifier.unload()

        Log.i(
            "OnnxCatGuardTest",
            "ONNX result: block=${result.block} p=${result.probability} " +
                "textLogit=${result.textLogit} visLogit=${result.visualLogit} " +
                "failSafe=${result.failSafeTriggered} reason=${result.reason}"
        )

        assertTrue("Probability must be finite", result.probability.isFinite())
        assertTrue("Probability must be in [0, 1]", result.probability in 0f..1f)
        if (result.failSafeTriggered) {
            assertFalse("Fail-safe must ALLOW", result.block)
        }
    }

    @Test
    fun onnxMissingModelTriggersFailSafeAllow() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val classifier = OnnxCatGuardClassifier(
            context = context,
            textModelAsset = "models/does_not_exist.onnx",
            visModelAsset = "models/does_not_exist_vis.onnx"
        )
        val result = classifier.classify(
            title = "Any video",
            description = "Missing model must fail safe to ALLOW."
        )
        classifier.unload()

        assertTrue("Fail-safe should trigger on missing model", result.failSafeTriggered)
        assertFalse("Fail-safe must ALLOW", result.block)
        assertTrue(result.reason.startsWith("OnnxFailSafeAllow:"))
    }
}
