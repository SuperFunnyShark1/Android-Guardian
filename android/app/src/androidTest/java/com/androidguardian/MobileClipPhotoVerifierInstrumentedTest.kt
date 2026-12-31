package com.androidguardian

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.androidguardian.alarm.challenge.photo.ExifBitmapHelper
import com.androidguardian.alarm.challenge.photo.OnnxMobileClipPhotoVerifier
import com.androidguardian.alarm.challenge.photo.ThresholdProfile
import com.androidguardian.alarm.challenge.photo.VerifierStatus
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.model.ActiveAlarmRuntime
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmStoreSnapshot
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.SimonSaysConfig
import com.androidguardian.alarm.ui.AlarmRingingActivity
import com.androidguardian.data.GuardianRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
class MobileClipPhotoVerifierInstrumentedTest {

    @After
    fun cleanupAlarmState() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        DirectBootAlarmStore(ctx).save(AlarmStoreSnapshot())
        runCatching { GuardianRepository.getInstance(ctx).alarmPhotoVerifier.unload() }
    }

    @Test
    fun mobileClipModelReadyAndFilesDirSha256Guard() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val deCtx = ctx.createDeviceProtectedStorageContext()
        val verifier = OnnxMobileClipPhotoVerifier(ctx)

        assertEquals(VerifierStatus.READY, verifier.status())
        assertEquals(12, verifier.availableItems().size)

        val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(120, 140, 160))
        }
        try {
            val res1 = verifier.verify(bmp, "toothbrush", ThresholdProfile.BALANCED)
            assertEquals(VerifierStatus.READY, res1.status)
            assertTrue("Score must be finite", res1.score.isFinite())

            val filesModel = File(deCtx.filesDir, "mobileclip2/mobileclip2_s2_visual_int8_dynamic.onnx")
            val filesMeta = File(deCtx.filesDir, "mobileclip2/mobileclip2_s2_visual_int8_dynamic.onnx.meta")
            val legacyCacheDir = File(deCtx.cacheDir, "mobileclip2")

            assertTrue("Extracted ONNX must exist in filesDir", filesModel.exists() && filesModel.length() > 100_000_000L)
            assertTrue("SHA256 metadata sidecar must exist", filesMeta.exists())
            assertFalse("Legacy cacheDir/mobileclip2 must be removed", legacyCacheDir.exists())

            val mtimeAfterFirstLoad = filesModel.lastModified()
            verifier.unload()

            // Second load must reuse verified filesDir model without re-copying
            val res2 = verifier.verify(bmp, "toothbrush", ThresholdProfile.BALANCED)
            assertEquals(VerifierStatus.READY, res2.status)
            assertEquals(res1.score, res2.score, 1e-5f)
            assertEquals(mtimeAfterFirstLoad, filesModel.lastModified())
        } finally {
            verifier.unload()
            bmp.recycle()
        }
    }

    @Test
    fun exifOrientation3And6AndRotationHelperDoNotDoubleRotate() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val src = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(src)
        val paint = Paint()
        paint.color = Color.RED
        canvas.drawRect(0f, 0f, 100f, 50f, paint) // Top-Left = RED
        paint.color = Color.GREEN
        canvas.drawRect(100f, 0f, 200f, 50f, paint) // Top-Right = GREEN
        paint.color = Color.BLUE
        canvas.drawRect(0f, 50f, 100f, 100f, paint) // Bottom-Left = BLUE
        paint.color = Color.YELLOW
        canvas.drawRect(100f, 50f, 200f, 100f, paint) // Bottom-Right = YELLOW

        val f6 = File(ctx.cacheDir, "test_exif6.jpg")
        val f3 = File(ctx.cacheDir, "test_exif3.jpg")
        try {
            f6.outputStream().use { src.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            f3.outputStream().use { src.compress(Bitmap.CompressFormat.JPEG, 95, it) }

            ExifInterface(f6.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            ExifInterface(f3.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_180.toString())
                saveAttributes()
            }

            // Orientation 6 (90° CW): 200x100 -> 100x200
            // TL(RED)->TR, TR(GREEN)->BR, BL(BLUE)->TL, BR(YELLOW)->BL
            val d6 = ExifBitmapHelper.decodeAndRotateFile(f6)!!
            try {
                assertEquals(100, d6.width)
                assertEquals(200, d6.height)
                assertDominantBlue(d6.getPixel(25, 25))
                assertDominantRed(d6.getPixel(75, 25))
                assertDominantYellow(d6.getPixel(25, 150))
                assertDominantGreen(d6.getPixel(75, 150))
            } finally {
                d6.recycle()
            }

            // Orientation 3 (180°): 200x100 -> 200x100
            // TL(RED)->BR, TR(GREEN)->BL, BL(BLUE)->TR, BR(YELLOW)->TL
            val d3 = ExifBitmapHelper.decodeAndRotateFile(f3)!!
            try {
                assertEquals(200, d3.width)
                assertEquals(100, d3.height)
                assertDominantYellow(d3.getPixel(25, 25))
                assertDominantBlue(d3.getPixel(175, 25))
                assertDominantGreen(d3.getPixel(25, 75))
                assertDominantRed(d3.getPixel(175, 75))
            } finally {
                d3.recycle()
            }

            // Also verify byte-buffer decode + rotateByDegrees (0/90/180/270)
            val bytes = ByteArrayOutputStream().use { out ->
                src.compress(Bitmap.CompressFormat.JPEG, 95, out)
                out.toByteArray()
            }
            val b0 = ExifBitmapHelper.decodeAndRotateBytes(bytes)!!
            assertEquals(200, b0.width)
            assertEquals(100, b0.height)
            val b90 = ExifBitmapHelper.rotateByDegrees(b0, 90)
            assertEquals(100, b90.width)
            assertEquals(200, b90.height)
            assertDominantRed(b90.getPixel(75, 25))
            b90.recycle()
        } finally {
            runCatching { f6.delete() }
            runCatching { f3.delete() }
            src.recycle()
        }
    }

    @Test
    fun goldenTestVectorsParityAndLatencyOnDevice() = runBlocking {
        val targetCtx = InstrumentationRegistry.getInstrumentation().targetContext
        val testCtx = InstrumentationRegistry.getInstrumentation().context
        val verifier = OnnxMobileClipPhotoVerifier(targetCtx)
        assertEquals(VerifierStatus.READY, verifier.status())

        val goldenJson = targetCtx.assets.open(OnnxMobileClipPhotoVerifier.DEFAULT_ASSET_DIR + "/" + OnnxMobileClipPhotoVerifier.DEFAULT_GOLDEN_ASSET)
            .bufferedReader()
            .use { it.readText() }

        val pyCosByFilename = HashMap<String, Float>()
        val vectors = JSONObject(goldenJson).getJSONArray("vectors")
        for (i in 0 until vectors.length()) {
            val v = vectors.getJSONObject(i)
            pyCosByFilename[v.getString("filename")] = v.optDouble("recommended_onnx_cos_vs_fp32", 0.0).toFloat()
        }

        val report = verifier.runGoldenVectorCheck(
            goldenJson = goldenJson,
            minCosineOverride = 0.998f
        ) { imageRef ->
            val assetPath = "mobileclip2/golden/$imageRef"
            val tmpFile = File(targetCtx.cacheDir, "golden_decode_$imageRef")
            try {
                testCtx.assets.open(assetPath).use { input ->
                    tmpFile.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                ExifBitmapHelper.decodeAndRotateFile(tmpFile, maxDim = 1024)
            } finally {
                runCatching { tmpFile.delete() }
            }
        }
        verifier.unload()

        Log.i(
            TAG,
            "ABIs=${Build.SUPPORTED_ABIS.joinToString()} samples=${report.totalSamples} " +
                "passed=${report.passedSamples} minCos=${"%.6f".format(report.minCosineSimilarity)} " +
                "meanCos=${"%.6f".format(report.meanCosineSimilarity)} allPassed=${report.allPassed}"
        )
        for (r in report.results) {
            val matchedFilename = (0 until vectors.length())
                .map { vectors.getJSONObject(it) }
                .firstOrNull { it.optString("difficulty_tag") == r.sampleId }
                ?.optString("filename")
            val pyCos = matchedFilename?.let { pyCosByFilename[it] } ?: 0f
            val delta = r.cosineToExpected - pyCos
            Log.i(
                TAG,
                "Vector[${r.sampleId}] item=${r.itemKey} cosVsFp32=${"%.6f".format(r.cosineToExpected)} " +
                    "pyInt8Cos=${"%.6f".format(pyCos)} delta=${"%+.6f".format(delta)} " +
                    "score=${"%.4f".format(r.score)} verified=${r.verifiedMatch} " +
                    "balMatch=${r.balancedMatchesExpected} hrMatch=${r.highRecallMatchesExpected} " +
                    "latencyMs=${r.inferenceMs} err=${r.error}"
            )
        }

        assertEquals(3, report.totalSamples)
        assertTrue("Expected all golden vectors to pass parity & thresholds: ${report.results}", report.allPassed)
        assertTrue("Expected minCosineSimilarity >= 0.998, got ${report.minCosineSimilarity}", report.minCosineSimilarity >= 0.998f)
        for (r in report.results) {
            assertTrue("Sample ${r.sampleId} failed: ${r.error}", r.passed)
            assertTrue("Sample ${r.sampleId} target class should verify", r.verifiedMatch)
            assertTrue("Sample ${r.sampleId} balanced thresholds mismatch", r.balancedMatchesExpected)
            assertTrue("Sample ${r.sampleId} high-recall thresholds mismatch", r.highRecallMatchesExpected)
        }
    }

    @Test
    fun alarmRingingPhotoChallengeUiReadyAndCapturesEndToEnd() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val targetCtx = instr.targetContext
        val uiAuto = instr.uiAutomation
        uiAuto.grantRuntimePermission(targetCtx.packageName, Manifest.permission.CAMERA)

        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val store = DirectBootAlarmStore(targetCtx)
        store.save(
            AlarmStoreSnapshot(
                activeRuntime = ActiveAlarmRuntime(
                    alarmId = "smoke_photo_1",
                    alarmInstanceId = "smoke_photo_1:$nowMs",
                    alarmLabel = "MobileCLIP Smoke",
                    alarmType = AlarmType.DEFAULT,
                    scheduledTriggerEpochMs = nowMs,
                    phase = AlarmRuntimePhase.IN_CHALLENGE_PHOTO,
                    lastInteractionEpochMs = nowMs,
                    lastInteractionElapsedMs = nowElapsed,
                    challengeDeadlineEpochMs = nowMs + AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS,
                    challengeDeadlineElapsedMs = nowElapsed + AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS,
                    simonConfig = SimonSaysConfig.defaultFor(AlarmType.DEFAULT),
                    resolvedPhotoItemKeys = listOf("toothbrush"),
                    bootCount = DirectBootAlarmStore.readBootCount(targetCtx)
                )
            )
        )

        val intent = Intent(targetCtx, AlarmRingingActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(AlarmRingingActivity.EXTRA_ALARM_ID, "smoke_photo_1")
            putExtra(AlarmRingingActivity.EXTRA_ALARM_INSTANCE_ID, "smoke_photo_1:$nowMs")
        }
        val activity = instr.startActivitySync(intent)
        try {
            val captureBtn = waitForAccessibilityNode(uiAuto, 10_000L) { node ->
                node.text?.toString() == "Capture Photo"
            }
            assertNotNull("Expected Capture Photo button on AlarmRingingActivity", captureBtn)

            val root = uiAuto.rootInActiveWindow
            assertNotNull("Active accessibility window must be present", root)
            val allText = collectAllTextAndDesc(root!!)
            assertTrue(
                "Photo challenge header missing in UI tree: $allText",
                allText.any { it.contains("Photo Verification") }
            )
            assertFalse(
                "AlarmRingingActivity must NOT show MODEL_MISSING backup UI: $allText",
                allText.any { it.contains("not installed", ignoreCase = true) || it.contains("Backup Harder Simon") }
            )

            val guideNode = findDescendant(root) {
                it.contentDescription?.toString() == "Square photo framing guide"
            }
            assertNotNull("Square CameraX guide box must be present", guideNode)
            val guideBounds = Rect().also { guideNode!!.getBoundsInScreen(it) }
            assertTrue(
                "CameraX guide box must be a visible 1:1 square, got $guideBounds",
                guideBounds.width() > 200 && kotlin.math.abs(guideBounds.width() - guideBounds.height()) <= 4
            )
            Log.i(TAG, "AlarmRingingActivity UI READY verified: guideBounds=$guideBounds")

            // Wait for CameraX ImageCapture to bind (`enabled = imageCapture != null`) before capturing
            val clickableCapture = waitForAccessibilityNode(uiAuto, 12_000L) { node ->
                node.isClickable && node.isEnabled &&
                    findDescendant(node) { it.text?.toString() == "Capture Photo" } != null
            }
            assertNotNull("Capture Photo button must become enabled after CameraX binds", clickableCapture)
            assertTrue("Click Capture Photo failed", clickableCapture!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            val clickableVerify = waitForAccessibilityNode(uiAuto, 12_000L) { node ->
                node.isClickable && node.isEnabled &&
                    findDescendant(node) { it.text?.toString() == "Verify Photo" } != null
            }
            assertNotNull("Expected enabled Verify Photo button after CameraX capture", clickableVerify)
            assertTrue("Click Verify Photo failed", clickableVerify!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            val feedbackNode = waitForAccessibilityNode(uiAuto, 12_000L) { node ->
                val t = node.text?.toString().orEmpty()
                t.startsWith("Not verified") || t.startsWith("Verified ") || t.startsWith("Item verified")
            }
            assertNotNull("Expected real ONNX verification feedback text after Verify Photo", feedbackNode)
            Log.i(TAG, "AlarmRingingActivity E2E Verify Photo feedback: ${feedbackNode!!.text}")
        } finally {
            DirectBootAlarmStore(targetCtx).save(AlarmStoreSnapshot())
            activity.finish()
            instr.waitForIdleSync()
        }
    }

    private fun waitForAccessibilityNode(
        uiAuto: android.app.UiAutomation,
        timeoutMs: Long,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val root = uiAuto.rootInActiveWindow
            if (root != null) {
                val match = findDescendant(root, predicate)
                if (match != null) return match
            }
            SystemClock.sleep(200L)
        }
        return null
    }

    private fun findDescendant(
        node: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = findDescendant(child, predicate)
            if (match != null) return match
        }
        return null
    }

    private fun findClickableNodeOrAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = node
        while (cur != null) {
            if (cur.isClickable) return cur
            cur = cur.parent
        }
        return null
    }

    private fun collectAllTextAndDesc(node: AccessibilityNodeInfo, out: MutableList<String> = mutableListOf()): List<String> {
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { collectAllTextAndDesc(it, out) }
        }
        return out
    }

    private fun assertDominantRed(px: Int) {
        val r = Color.red(px)
        val g = Color.green(px)
        val b = Color.blue(px)
        assertTrue("Expected RED pixel, got ($r,$g,$b)", r > 180 && g < 80 && b < 80)
    }

    private fun assertDominantGreen(px: Int) {
        val r = Color.red(px)
        val g = Color.green(px)
        val b = Color.blue(px)
        assertTrue("Expected GREEN pixel, got ($r,$g,$b)", g > 180 && r < 80 && b < 80)
    }

    private fun assertDominantBlue(px: Int) {
        val r = Color.red(px)
        val g = Color.green(px)
        val b = Color.blue(px)
        assertTrue("Expected BLUE pixel, got ($r,$g,$b)", b > 180 && r < 80 && g < 80)
    }

    private fun assertDominantYellow(px: Int) {
        val r = Color.red(px)
        val g = Color.green(px)
        val b = Color.blue(px)
        assertTrue("Expected YELLOW pixel, got ($r,$g,$b)", r > 180 && g > 180 && b < 80)
    }

    companion object {
        private const val TAG = "MobileClipParityTest"
    }
}
