package com.androidguardian

import com.androidguardian.youtube.InnerTubeClient
import org.junit.Assert.assertEquals
import org.junit.Test

class InnerTubeParserTest {

    @Test
    fun parsesPlayerJsonAndOembedFallback() {
        val playerJson = """
            {
              "videoDetails": {
                "videoId": "dQw4w9WgXcQ",
                "title": "Sample Pasta Recipe",
                "shortDescription": "Easy Italian pasta recipe.",
                "channelId": "UC123456",
                "author": "Chef Channel",
                "lengthSeconds": "345"
              }
            }
        """.trimIndent()
        val meta = InnerTubeClient.parsePlayerJson("fallback123", playerJson)
        assertEquals("dQw4w9WgXcQ", meta.videoId)
        assertEquals("Sample Pasta Recipe", meta.title)
        assertEquals("UC123456", meta.channelId)
        assertEquals(345L, meta.durationSec)

        val oembedJson = """
            {
              "title": "Fallback Title",
              "author_name": "Fallback Author"
            }
        """.trimIndent()
        val oembed = InnerTubeClient.parseOembedJson("abcdefghijk", oembedJson)
        assertEquals("abcdefghijk", oembed.videoId)
        assertEquals("Fallback Title", oembed.title)
        assertEquals("Fallback Author", oembed.channelName)
    }
}
