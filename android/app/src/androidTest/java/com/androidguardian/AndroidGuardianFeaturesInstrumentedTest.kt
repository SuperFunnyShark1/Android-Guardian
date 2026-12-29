package com.androidguardian

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.androidguardian.data.ArtworkGalleryManager
import com.androidguardian.data.ArtworkGallerySelector
import com.androidguardian.data.GuardianRepository
import com.androidguardian.service.YouTubeAntiBypassDetector
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidGuardianFeaturesInstrumentedTest {

    @Test
    fun allCuratedV10AssetsLoadAndDecodeCleanly() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val assets = ctx.assets

        // 1. 338 quotes
        val challengesObj = JSONObject(assets.open("challenges.json").bufferedReader().use { it.readText() })
        val quotesArr = challengesObj.getJSONArray("quotes")
        assertEquals(338, quotesArr.length())

        // 2. 338 explanations
        val explanationsObj = JSONObject(assets.open("quote_explanations.json").bufferedReader().use { it.readText() })
        assertEquals(338, explanationsObj.length())

        // 3. 338 Ogg audio files present
        val audioManifestObj = JSONObject(assets.open("audio_manifest.json").bufferedReader().use { it.readText() })
        val clips = audioManifestObj.getJSONObject("clips")
        assertEquals(338, clips.length())
        for (i in 0 until quotesArr.length()) {
            val q = quotesArr.getJSONObject(i)
            val audioFile = q.getString("audio_file").substringAfterLast('/')
            assets.open("audio/$audioFile").use { stream ->
                assertTrue("audio $audioFile must be non-empty", stream.read() != -1)
            }
        }

        // 4. 20 WebP Western paintings present and decodable
        val artRaw = assets.open("artworks_manifest.json").bufferedReader().use { it.readText() }
        val artworks = ArtworkGallerySelector.parseManifestJson(artRaw)
        assertEquals(20, artworks.size)
        artworks.forEach { art ->
            val bytes = assets.open(art.file).use { it.readBytes() }
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            assertTrue("artwork ${art.id} width > 0", opts.outWidth > 0)
            assertTrue("artwork ${art.id} height > 0", opts.outHeight > 0)
        }
    }

    @Test
    fun artworkManagerYoutubeScanAndDevFastUninstallPrepWorkOnDevice() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext

        val gallery = ArtworkGalleryManager(ctx)
        val loaded = gallery.getOrLoad("test-session", 0, "bible")
        assertNotNull(loaded)
        assertFalse(loaded!!.bitmap.isRecycled)
        gallery.clear()

        val scan = YouTubeAntiBypassDetector.scanDevice(ctx, emptySet())
        assertFalse(scan.isAutoBlocked("com.google.android.youtube"))
        assertFalse(scan.isAutoBlocked(ctx.packageName))

        val repo = GuardianRepository.getInstance(ctx)
        assertTrue(repo.prepareFastDevUninstall())
        assertFalse(repo.state.value.setupCompleted)
    }
}
