package com.androidguardian.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.security.MessageDigest

data class ArtworkEntry(
    val id: String,
    val title: String,
    val artist: String,
    val year: String,
    val significance: String,
    val categories: List<String>,
    val file: String,
    val sha256: String
)

data class LoadedArtwork(
    val entry: ArtworkEntry,
    val bitmap: Bitmap
)

/**
 * Pure JVM-testable selector matching Desktop Guardian v1.0 (`artwork_gallery.rs`).
 */
object ArtworkGallerySelector {
    private fun stableHash(s: String): Long {
        var h = -0x340d631b7bdddcdbL // 14695981039346656037 unsigned FNV-1a offset
        for (b in s.toByteArray(Charsets.UTF_8)) {
            h = h xor (b.toLong() and 0xFFL)
            h *= 1099511628211L
        }
        return h
    }

    private fun nonNegMod(value: Long, mod: Int): Int {
        if (mod <= 0) return 0
        val r = (value % mod.toLong()).toInt()
        return if (r < 0) r + mod else r
    }

    fun selectArtworkForQuote(
        entries: List<ArtworkEntry>,
        sessionId: String,
        quoteIndex: Int,
        categorySlug: String
    ): ArtworkEntry? {
        if (entries.isEmpty()) return null
        val n = entries.size
        val seed = stableHash(sessionId)
        val used = ArrayList<Int>(quoteIndex.coerceAtMost(n))
        var chosen: Int? = null
        val normalizedCat = categorySlug.trim().lowercase().replace(" ", "_")

        for (idx in 0..quoteIndex) {
            val candidateOrder: List<Int> = if (idx == quoteIndex) {
                val matching = (0 until n).filter { i ->
                    entries[i].categories.any { it.equals(normalizedCat, ignoreCase = true) }
                }.toMutableList()
                val rest = (0 until n).filter { i ->
                    entries[i].categories.none { it.equals(normalizedCat, ignoreCase = true) }
                }.toMutableList()
                if (matching.isNotEmpty()) {
                    val rot = nonNegMod(seed + idx * 3L, matching.size)
                    java.util.Collections.rotate(matching, -rot)
                }
                if (rest.isNotEmpty()) {
                    val rot = nonNegMod(seed + idx * 5L, rest.size)
                    java.util.Collections.rotate(rest, -rot)
                }
                matching + rest
            } else {
                val start = nonNegMod(seed + idx * 5L, n)
                (0 until n).map { k -> (start + k) % n }
            }

            val pick = candidateOrder.firstOrNull { it !in used }
                ?: nonNegMod(seed + idx.toLong(), n)
            if (used.size < n) used.add(pick)
            chosen = pick
        }
        return chosen?.let { entries[it] }
    }

    fun parseManifestJson(rawJson: String): List<ArtworkEntry> {
        val obj = JSONObject(rawJson)
        val arr = obj.optJSONArray("artworks") ?: return emptyList()
        return List(arr.length()) { i ->
            val item = arr.getJSONObject(i)
            val catsArr = item.optJSONArray("categories")
            val cats = if (catsArr != null) {
                List(catsArr.length()) { j -> catsArr.optString(j) }.filter { it.isNotBlank() }
            } else {
                emptyList()
            }
            ArtworkEntry(
                id = item.optString("id"),
                title = item.optString("title"),
                artist = item.optString("artist"),
                year = item.optString("year"),
                significance = item.optString("significance"),
                categories = cats,
                file = item.optString("file"),
                sha256 = item.optString("sha256")
            )
        }.filter { it.id.isNotBlank() && it.file.isNotBlank() }
    }
}

/**
 * Loads at most one decoded WebP painting at a time to keep idle/active PSS minimal.
 */
class ArtworkGalleryManager(private val appContext: Context) {
    private val lock = Any()
    private var manifestLoaded = false
    private var entries: List<ArtworkEntry> = emptyList()
    private var activeKey: String? = null
    private var activeArtwork: LoadedArtwork? = null

    private fun ensureLoaded() {
        if (manifestLoaded) return
        manifestLoaded = true
        val raw = runCatching {
            appContext.assets.open("artworks_manifest.json").bufferedReader().use { it.readText() }
        }.getOrNull() ?: return
        entries = runCatching { ArtworkGallerySelector.parseManifestJson(raw) }.getOrDefault(emptyList())
    }

    fun getOrLoad(sessionId: String, quoteIndex: Int, categorySlug: String): LoadedArtwork? =
        synchronized(lock) {
            ensureLoaded()
            if (entries.isEmpty()) return@synchronized null

            val key = "$sessionId:$quoteIndex:$categorySlug"
            if (activeKey == key && activeArtwork?.bitmap?.isRecycled == false) {
                return@synchronized activeArtwork
            }

            clearLocked()
            activeKey = key

            val entry = ArtworkGallerySelector.selectArtworkForQuote(
                entries = entries,
                sessionId = sessionId,
                quoteIndex = quoteIndex,
                categorySlug = categorySlug
            ) ?: return@synchronized null

            val assetPath = entry.file.trimStart('/')
            if (assetPath.contains("..")) return@synchronized null

            val bytes = runCatching {
                appContext.assets.open(assetPath).use { it.readBytes() }
            }.getOrNull() ?: return@synchronized null

            if (entry.sha256.isNotBlank()) {
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                val hex = sha256Hex(digest)
                if (!hex.equals(entry.sha256.trim(), ignoreCase = true)) {
                    return@synchronized null
                }
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            var sampleSize = 1
            while (maxDim / sampleSize > MAX_ARTWORK_DIM_PX) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                ?: return@synchronized null

            val loaded = LoadedArtwork(entry = entry, bitmap = bmp)
            activeArtwork = loaded
            loaded
        }

    fun clear() {
        synchronized(lock) {
            clearLocked()
        }
    }

    private fun clearLocked() {
        activeKey = null
        val prev = activeArtwork
        activeArtwork = null
        runCatching { prev?.bitmap?.recycle() }
    }

    companion object {
        private const val MAX_ARTWORK_DIM_PX = 900
        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        private fun sha256Hex(bytes: ByteArray): String {
            val out = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                out[i * 2] = HEX_CHARS[v ushr 4]
                out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
            }
            return String(out)
        }
    }
}
