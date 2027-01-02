package com.androidguardian.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

data class DetectedBypassApp(
    val packageName: String,
    val appLabel: String,
    val reason: String,
    val isObserveOnly: Boolean = false
)

data class YouTubeBypassScanResult(
    val autoBlockedPackages: Set<String> = emptySet(),
    val detectedEntries: List<DetectedBypassApp> = emptyList(),
    val observeAlerts: List<DetectedBypassApp> = emptyList()
) {
    private val autoBlockedLower: Set<String> =
        autoBlockedPackages.map { it.lowercase() }.toSet()

    fun isAutoBlocked(packageName: String?): Boolean {
        val clean = packageName?.trim()?.lowercase().orEmpty()
        return clean.isNotEmpty() && clean in autoBlockedLower
    }
}

data class InstalledAppSnapshot(
    val packageName: String,
    val appLabel: String,
    val isSystemApp: Boolean = false
)

/**
 * Six-layer adversarial YouTube alternative detector (Layers 1-3):
 * - Layer 1: Curated blocklist of patched clients, patchers, MicroG/GmsCore, FOSS front-ends, TV clones.
 * - Layer 2: Dynamic intent resolution (`ACTION_VIEW` for YouTube URLs minus general browsers).
 * - Layer 3: Two-tier heuristic tokens with safe shields for official YouTube, Play Services, browsers, and dev/media tools.
 */
object YouTubeAntiBypassDetector {
    const val OFFICIAL_YOUTUBE_PACKAGE = "com.google.android.youtube"

    val CURATED_YOUTUBE_BYPASS_PACKAGES: Set<String> = setOf(
        // Patched clients
        "app.revanced.android.youtube",
        "app.rvx.android.youtube",
        "app.morphe.android.youtube",
        "app.revanced.android.apps.youtube.music",
        "com.vanced.android.youtube",
        "com.biomes.vanced",
        // Patchers & MicroG / GmsCore
        "app.revanced.manager.flutter",
        "app.revanced.manager",
        "app.morphe.manager",
        "app.revanced.android.gms",
        "app.morphe.android.gms",
        "com.mgoogle.android.gms",
        // Open-source front-ends
        "org.schabi.newpipe",
        "org.schabi.newpipe.debug",
        "org.polymorphicshade.tubular",
        "infinityloop1309.newpipeenhanced",
        "com.github.libretube",
        "com.github.libretube.debug",
        "free.rm.skytube.oss",
        "free.rm.skytube.extra",
        "com.futo.platformplayer",
        "com.futo.platformplayer.playstore",
        "com.github.lamarios.clipious",
        "io.github.pipepipe",
        // Android TV & clones
        "org.smarttube.stable",
        "org.smarttube.beta",
        "com.teamsmart.videomanager.tv",
        "free.tube.premium.advanced.tuber",
        "by.green.tuber",
        "com.kapp.youtube.final",
        "vpa.videoplayer.smarttube"
    )

    val HIGH_CONFIDENCE_TOKENS: List<String> = listOf(
        "revanced",
        "rvx",
        "morphe",
        "vanced",
        "newpipe",
        "libretube",
        "pipepipe",
        "tubular",
        "skytube",
        "grayjay",
        "smarttube",
        "clipious",
        "invidious",
        "piped"
    )

    val AMBIGUOUS_OBSERVE_TOKENS: List<String> = listOf(
        "tuber"
    )

    val KNOWN_BROWSER_PACKAGES: Set<String> = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "org.mozilla.fenix",
        "org.mozilla.focus",
        "org.mozilla.klar",
        "com.sec.android.app.sbrowser",
        "com.sec.android.app.sbrowser.beta",
        "com.microsoft.emmx",
        "com.brave.browser",
        "com.brave.browser_beta",
        "com.brave.browser_nightly",
        "com.vivaldi.browser",
        "com.opera.browser",
        "com.opera.mini.native",
        "com.opera.gx",
        "com.kiwibrowser.browser",
        "com.duckduckgo.mobile.android",
        "us.spotco.fennec_dos",
        "io.github.forkmaintainers.iceraven",
        "org.cromite.cromite",
        "org.bromite.bromite",
        "com.naver.whale",
        "com.ecosia.android"
    )

    private val SAFE_SHIELD_EXACT_PACKAGES: Set<String> = setOf(
        OFFICIAL_YOUTUBE_PACKAGE,
        "com.google.android.apps.youtube.music",
        "com.google.android.apps.youtube.kids",
        "com.google.android.youtube.tv",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.android.vending",
        "com.androidguardian",
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.intentresolver",
        "com.google.android.apps.nexuslauncher",
        "com.sec.android.app.launcher",
        "org.videolan.vlc",
        "is.xyz.mpv"
    )

    private val SAFE_SYSTEM_PREFIXES: List<String> = listOf(
        "com.android.internal.",
        "com.android.providers.",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.android.server."
    )

    fun isSafeShieldedPackage(
        packageName: String,
        browserPackages: Set<String>,
        allowedPackages: Set<String>,
        isSystemApp: Boolean = false
    ): Boolean {
        return isShieldedLower(
            lower = packageName.trim().lowercase(),
            browsersLower = browserPackages.mapTo(HashSet()) { it.lowercase() },
            allowedLower = allowedPackages.mapTo(HashSet()) { it.lowercase() },
            isSystemApp = isSystemApp
        )
    }

    private fun isShieldedLower(
        lower: String,
        browsersLower: Set<String>,
        allowedLower: Set<String>,
        isSystemApp: Boolean
    ): Boolean {
        if (lower.isEmpty()) return true
        if (lower in SAFE_SHIELD_EXACT_PACKAGES) return true
        if (lower in browsersLower) return true
        if (lower in KNOWN_BROWSER_PACKAGES) return true
        if (lower in allowedLower) return true
        if (SAFE_SYSTEM_PREFIXES.any { lower.startsWith(it) }) return true
        if (isSystemApp && (lower.startsWith("com.android.") || lower.startsWith("com.google.android.") || lower.startsWith("com.samsung."))) {
            return true
        }
        return false
    }

    /**
     * Pure JVM-testable evaluation combining Layers 1, 2, and 3.
     */
    fun evaluateInstalledApps(
        installedApps: List<InstalledAppSnapshot>,
        youtubeIntentHandlers: Set<String>,
        browserPackages: Set<String>,
        allowedPackages: Set<String>
    ): YouTubeBypassScanResult {
        val allBrowsersLower = (KNOWN_BROWSER_PACKAGES + browserPackages.map { it.lowercase() }).toSet()
        val allowedLower = allowedPackages.map { it.lowercase() }.toSet()
        val ytHandlersLower = youtubeIntentHandlers.map { it.trim().lowercase() }.toSet()

        val autoBlocked = LinkedHashSet<String>()
        val detectedEntries = ArrayList<DetectedBypassApp>()
        val observeAlerts = ArrayList<DetectedBypassApp>()
        val seenLower = HashSet<String>()

        for (app in installedApps) {
            val pkg = app.packageName.trim()
            val pkgLower = pkg.lowercase()
            if (pkg.isEmpty() || !seenLower.add(pkgLower)) continue

            if (isShieldedLower(pkgLower, allBrowsersLower, allowedLower, app.isSystemApp)) {
                continue
            }

            val labelLower = app.appLabel.trim().lowercase()
            val inCurated = pkgLower in CURATED_YOUTUBE_BYPASS_PACKAGES
            val claimsYtIntent = pkgLower in ytHandlersLower
            val highToken = HIGH_CONFIDENCE_TOKENS.firstOrNull { tok ->
                pkgLower.contains(tok) || labelLower.contains(tok)
            }

            if (inCurated || claimsYtIntent || highToken != null) {
                val reason = when {
                    inCurated -> "Curated YouTube bypass blocklist"
                    claimsYtIntent -> "Claims YouTube URL intent (Layer 2)"
                    else -> "High-confidence heuristic ('$highToken')"
                }
                autoBlocked.add(pkg)
                detectedEntries.add(
                    DetectedBypassApp(
                        packageName = pkg,
                        appLabel = app.appLabel.ifBlank { pkg },
                        reason = reason,
                        isObserveOnly = false
                    )
                )
                continue
            }

            val observeToken = AMBIGUOUS_OBSERVE_TOKENS.firstOrNull { tok ->
                pkgLower.contains(tok) || labelLower.contains(tok)
            }
            if (observeToken != null) {
                observeAlerts.add(
                    DetectedBypassApp(
                        packageName = pkg,
                        appLabel = app.appLabel.ifBlank { pkg },
                        reason = "Observe alert ('$observeToken')",
                        isObserveOnly = true
                    )
                )
            }
        }

        // Also check any YouTube intent handler not returned in installedApps (e.g. partial visibility)
        for (handlerPkg in youtubeIntentHandlers) {
            val clean = handlerPkg.trim()
            val lower = clean.lowercase()
            if (clean.isEmpty() || !seenLower.add(lower)) continue
            if (isShieldedLower(lower, allBrowsersLower, allowedLower, false)) continue
            autoBlocked.add(clean)
            detectedEntries.add(
                DetectedBypassApp(
                    packageName = clean,
                    appLabel = clean,
                    reason = "Claims YouTube URL intent (Layer 2)",
                    isObserveOnly = false
                )
            )
        }

        return YouTubeBypassScanResult(
            autoBlockedPackages = autoBlocked,
            detectedEntries = detectedEntries,
            observeAlerts = observeAlerts
        )
    }

    @Volatile
    private var labelCache: Map<String, String> = emptyMap()

    fun scanDevice(context: Context, allowedPackages: Set<String>): YouTubeBypassScanResult {
        val pm = context.packageManager
        val browserHandlers = queryBrowserPackages(pm)
        val ytHandlers = queryYoutubeIntentPackages(pm)
        val browsersLower = browserHandlers.mapTo(HashSet()) { it.lowercase() }
        val allowedLower = allowedPackages.mapTo(HashSet()) { it.lowercase() }
        val locales = context.resources.configuration.locales.toLanguageTags()
        val nextLabels = HashMap<String, String>()

        val installed = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
        }.getOrDefault(emptyList()).map { ai ->
            val isSys = (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            // Reading a label opens that app's resources, which dominates the scan. Shielded apps never
            // use theirs, and other labels only change with an update (new sourceDir) or the language.
            val label = if (isShieldedLower(ai.packageName.trim().lowercase(), browsersLower, allowedLower, isSys)) {
                ai.packageName
            } else {
                val key = "${ai.packageName}|${ai.sourceDir}|$locales"
                (labelCache[key] ?: runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(ai.packageName))
                    .also { nextLabels[key] = it }
            }
            InstalledAppSnapshot(
                packageName = ai.packageName,
                appLabel = label,
                isSystemApp = isSys
            )
        }

        labelCache = nextLabels
        return evaluateInstalledApps(
            installedApps = installed,
            youtubeIntentHandlers = ytHandlers,
            browserPackages = browserHandlers,
            allowedPackages = allowedPackages
        )
    }

    private fun queryBrowserPackages(pm: PackageManager): Set<String> {
        val out = LinkedHashSet<String>()
        val intents = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
        )
        for (intent in intents) {
            queryIntentPackages(pm, intent).forEach { out.add(it) }
        }
        return out
    }

    private fun queryYoutubeIntentPackages(pm: PackageManager): Set<String> {
        val out = LinkedHashSet<String>()
        val intents = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ")),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://youtu.be/dQw4w9WgXcQ"))
        )
        for (intent in intents) {
            queryIntentPackages(pm, intent).forEach { out.add(it) }
        }
        return out
    }

    private fun queryIntentPackages(pm: PackageManager, intent: Intent): List<String> {
        val flags = PackageManager.MATCH_ALL
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, flags)
            }
        }.getOrDefault(emptyList())
        return resolved.mapNotNull { it.activityInfo?.packageName?.trim()?.takeIf { p -> p.isNotEmpty() } }
    }
}
