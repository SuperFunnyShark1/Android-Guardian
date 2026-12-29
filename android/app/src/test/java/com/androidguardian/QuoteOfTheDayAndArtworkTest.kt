package com.androidguardian

import com.androidguardian.data.ArtworkEntry
import com.androidguardian.data.ArtworkGallerySelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuoteOfTheDayAndArtworkTest {

    @Test
    fun selectsDistinctArtworksAcrossMultiQuoteChallengeSession() {
        val entries = (0 until 20).map { idx ->
            ArtworkEntry(
                id = "art_$idx",
                title = "Painting $idx",
                artist = "Artist $idx",
                year = "1850",
                significance = "Significance $idx",
                categories = when (idx % 4) {
                    0 -> listOf("bible", "western_classic")
                    1 -> listOf("stoic")
                    2 -> listOf("dostoevsky")
                    else -> listOf("western_classic", "bible")
                },
                file = "artworks/art_$idx.webp",
                sha256 = ""
            )
        }

        val cats = listOf("bible", "stoic", "dostoevsky", "western_classic", "bible", "stoic", "western_classic")
        val seen = HashSet<String>()
        cats.forEachIndexed { idx, cat ->
            val a = ArtworkGallerySelector.selectArtworkForQuote(entries, "session-xyz", idx, cat)
            val b = ArtworkGallerySelector.selectArtworkForQuote(entries, "session-xyz", idx, cat)
            assertNotNull(a)
            assertEquals(a!!.id, b!!.id)
            seen.add(a.id)
        }
        assertTrue("expected high variety across 7 quotes, got ${seen.size}", seen.size >= 5)
    }

    @Test
    fun parsesArtworkManifestJson() {
        val raw = """
            {
              "schema_version": 1,
              "artworks": [
                {
                  "id": "wanderer_sea_of_fog",
                  "title": "Wanderer above the Sea of Fog",
                  "artist": "Caspar David Friedrich",
                  "year": "1818",
                  "significance": "Resolve",
                  "categories": ["stoic", "bible"],
                  "file": "artworks/wanderer_sea_of_fog.webp",
                  "sha256": "abc123"
                }
              ]
            }
        """.trimIndent()
        val parsed = ArtworkGallerySelector.parseManifestJson(raw)
        assertEquals(1, parsed.size)
        assertEquals("wanderer_sea_of_fog", parsed[0].id)
        assertTrue(parsed[0].categories.contains("stoic"))
    }
}
