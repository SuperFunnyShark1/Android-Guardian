package com.androidguardian

import com.androidguardian.service.InstalledAppSnapshot
import com.androidguardian.service.YouTubeAntiBypassDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeAntiBypassDetectorTest {

    @Test
    fun detectsCuratedDynamicAndHeuristicBypassAppsWhileProtectingSafeApps() {
        val installed = listOf(
            // Safe shields that must NEVER be blocked
            InstalledAppSnapshot("com.google.android.youtube", "YouTube", isSystemApp = true),
            InstalledAppSnapshot("com.google.android.gms", "Google Play services", isSystemApp = true),
            InstalledAppSnapshot("com.android.chrome", "Chrome", isSystemApp = true),
            InstalledAppSnapshot("com.androidguardian", "Android Guardian", isSystemApp = false),
            InstalledAppSnapshot("org.videolan.vlc", "VLC", isSystemApp = false),
            // Layer 1 curated (mixed casing test for InfinityLoop1309)
            InstalledAppSnapshot("app.revanced.android.youtube", "YouTube ReVanced", isSystemApp = false),
            InstalledAppSnapshot("InfinityLoop1309.NewPipeEnhanced", "PipePipe", isSystemApp = false),
            InstalledAppSnapshot("app.revanced.android.gms", "Vanced microG", isSystemApp = false),
            // Layer 2 randomized custom package ID claiming YouTube URL intent
            InstalledAppSnapshot("com.custom.rand9876.ytplayer", "Video Player", isSystemApp = false),
            // Layer 3 high-confidence heuristic
            InstalledAppSnapshot("org.example.customapp", "My Grayjay Client", isSystemApp = false),
            // Layer 3 observe-only tier ('tuber')
            InstalledAppSnapshot("com.city.london", "London Tuber Map", isSystemApp = false),
            // Allowlisted by user
            InstalledAppSnapshot("com.user.allowed.client", "LibreTube Dev", isSystemApp = false)
        )

        val result = YouTubeAntiBypassDetector.evaluateInstalledApps(
            installedApps = installed,
            youtubeIntentHandlers = setOf(
                "com.google.android.youtube",
                "com.android.chrome",
                "com.custom.rand9876.ytplayer"
            ),
            browserPackages = setOf("com.android.chrome"),
            allowedPackages = setOf("com.user.allowed.client")
        )

        assertTrue(result.isAutoBlocked("app.revanced.android.youtube"))
        assertTrue(result.isAutoBlocked("infinityloop1309.newpipeenhanced"))
        assertTrue(result.isAutoBlocked("app.revanced.android.gms"))
        assertTrue(result.isAutoBlocked("com.custom.rand9876.ytplayer"))
        assertTrue(result.isAutoBlocked("org.example.customapp"))

        // Safe apps & allowlisted app never blocked
        assertFalse(result.isAutoBlocked("com.google.android.youtube"))
        assertFalse(result.isAutoBlocked("com.google.android.gms"))
        assertFalse(result.isAutoBlocked("com.android.chrome"))
        assertFalse(result.isAutoBlocked("com.androidguardian"))
        assertFalse(result.isAutoBlocked("org.videolan.vlc"))
        assertFalse(result.isAutoBlocked("com.user.allowed.client"))

        // Observe-only 'tuber' emits alert without auto-blocking
        assertFalse(result.isAutoBlocked("com.city.london"))
        assertEquals(1, result.observeAlerts.size)
        assertEquals("com.city.london", result.observeAlerts[0].packageName)
    }
}
