package com.androidguardian.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.androidguardian.data.BrowserYoutubeHint
import com.androidguardian.data.GuardianRepository
import com.androidguardian.data.GuardianState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import uniffi.guardian_bridge.domainMatchesRule
import uniffi.guardian_bridge.extractYtVideoId
import uniffi.guardian_bridge.hiddenDefaultUrlPathsList
import uniffi.guardian_bridge.isYtProxyUrl
import uniffi.guardian_bridge.urlMatchesPath

class GuardianAccessibilityService : AccessibilityService() {
    private lateinit var repository: GuardianRepository
    private lateinit var selectors: ReelsSelectors
    private lateinit var reelsTracker: ReelsScrollTracker
    private var serviceScope: CoroutineScope? = null
    private var lastSettingsBlockToastMs: Long = 0L
    private var lastBypassBlockToastMs: Long = 0L
    private var lastSettingsWindowClass: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        repository = GuardianRepository.getInstance(applicationContext)
        repository.setAccessibilityConnected(true)

        val rawSelectors = runCatching {
            assets.open("reels_selectors.json").bufferedReader().use { it.readText() }
        }.getOrDefault("{}")
        selectors = runCatching { ReelsSelectors.fromJson(rawSelectors) }.getOrDefault(ReelsSelectors())

        val initialState = repository.state.value
        val nowSec = repository.effectiveNowEpochSec()
        val reelsStatus = initialState.reelsStatusAt(nowSec)
        reelsTracker = ReelsScrollTracker(
            selectors = selectors,
            initialCount = reelsStatus.used,
            initialWindowStartedAtEpochSec = reelsStatus.windowStartedAtEpochSec
        )

        // Monitor all packages dynamically so sideloaded/randomized YouTube alternatives
        // (ReVanced, NewPipe, LibreTube, Grayjay, etc.) are caught immediately.
        serviceInfo?.let { info ->
            info.packageNames = null
            runCatching { serviceInfo = info }
        }

        serviceScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        serviceScope = scope
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (::repository.isInitialized) {
            repository.setAccessibilityConnected(false)
            val state = repository.state.value
            val nowSec = repository.effectiveNowEpochSec()
            if (state.isTamperGuardActive(nowSec)) {
                AccessibilitySelfHealer.attemptSelfHeal(
                    context = applicationContext,
                    state = state,
                    nowEpochSec = nowSec,
                    forceWhenDisconnected = true
                )
            }
        }
        serviceScope?.cancel()
        serviceScope = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (::repository.isInitialized) {
            repository.setAccessibilityConnected(false)
        }
        serviceScope?.cancel()
        serviceScope = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !::repository.isInitialized) return
        val pkg = event.packageName?.toString() ?: return
        val state = repository.state.value
        val nowMs = System.currentTimeMillis()
        val nowSec = repository.effectiveNowEpochSec()

        if (state.isPaused(nowSec)) return

        val isBrowser = pkg in YouTubeAntiBypassDetector.KNOWN_BROWSER_PACKAGES || pkg in EXTRA_WEBVIEW_BROWSERS
        val isInstaller = pkg in PACKAGE_INSTALLER_PACKAGES
        val isSettings = pkg == SETTINGS_PACKAGE
        val isInstagram = pkg == selectors.packageName
        val isYoutube = pkg == YOUTUBE_PACKAGE

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (repository.isPackageBlocked(pkg, nowSec)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                showBlockedToast("Blocked by Android Guardian")
                return
            }
            if (isSettings) {
                event.className?.toString()?.takeIf { it.isNotBlank() }?.let {
                    lastSettingsWindowClass = it
                }
                if (state.isTamperGuardActive(nowSec) && checkAndBlockSettingsTamper(event)) return
            } else if (isInstaller && state.isTamperGuardActive(nowSec)) {
                if (checkAndBlockPackageInstaller(event, state)) return
            } else if (isYoutube) {
                extractYouTubeTitleHint(event.source ?: rootInActiveWindow)?.let { title ->
                    repository.updateForegroundYoutubeTitleHint(title, nowMs)
                }
            } else if (isBrowser) {
                inspectBrowserUrl(pkg, state, event.source ?: rootInActiveWindow, nowMs, nowSec)
            }
            return
        }

        // Fast O(1) exit for scrolled/content events on unrelated apps
        if (!isSettings && !isInstagram && !isYoutube && !isBrowser && !isInstaller) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (isSettings) {
                    if (state.isTamperGuardActive(nowSec) && checkAndBlockSettingsTamper(event)) return
                } else if (isInstaller && state.isTamperGuardActive(nowSec)) {
                    if (checkAndBlockPackageInstaller(event, state)) return
                } else if (isInstagram) {
                    val viewId = event.source?.viewIdResourceName
                    val sig = extractReelSignature(event.source)
                    when (val d = reelsTracker.onScrollEvent(pkg, viewId, sig, nowMs)) {
                        is ReelsDecision.Counted -> {
                            repository.updateReelsWindow(d.countInWindow, d.windowStartedAtEpochSec)
                        }
                        is ReelsDecision.LimitExceeded -> {
                            repository.updateReelsWindow(d.countInWindow, d.windowStartedAtEpochSec)
                            performGlobalAction(GLOBAL_ACTION_BACK)
                            Toast.makeText(
                                this,
                                "Instagram Reels limit reached (15 / 6h).",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        ReelsDecision.Ignored -> Unit
                    }
                } else if (isYoutube) {
                    extractYouTubeTitleHint(event.source ?: rootInActiveWindow)?.let { title ->
                        repository.updateForegroundYoutubeTitleHint(title, nowMs)
                    }
                } else if (isBrowser) {
                    inspectBrowserUrl(pkg, state, event.source ?: rootInActiveWindow, nowMs, nowSec)
                }
            }
        }
    }

    override fun onInterrupt() = Unit

    private fun checkAndBlockSettingsTamper(event: AccessibilityEvent): Boolean {
        val texts = collectShallowSettingsTexts(event)
        val effectiveClass = if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.className?.toString()
        } else {
            lastSettingsWindowClass ?: event.className?.toString()
        }
        val reason = AccessibilitySelfHealer.isRestrictedSettingsScreen(
            className = effectiveClass,
            visibleTexts = texts
        ) ?: return false

        performGlobalAction(GLOBAL_ACTION_HOME)
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastSettingsBlockToastMs >= 2_000L) {
            lastSettingsBlockToastMs = nowMs
            Toast.makeText(
                this,
                "Protected ($reason) — pause via Challenge to modify Settings.",
                Toast.LENGTH_SHORT
            ).show()
        }
        return true
    }

    private fun collectShallowSettingsTexts(event: AccessibilityEvent): List<String> {
        val out = ArrayList<String>(120)
        event.text?.forEach { t ->
            val s = t?.toString()?.trim().orEmpty()
            if (s.isNotEmpty()) out.add(s)
        }
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return out
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 120 && out.size < 120) {
            val node = queue.removeFirst()
            visited++
            val txt = node.text?.toString()?.trim()
            if (!txt.isNullOrEmpty()) out.add(txt)
            val desc = node.contentDescription?.toString()?.trim()
            if (!desc.isNullOrEmpty()) out.add(desc)
            val childCount = node.childCount.coerceAtMost(12)
            for (i in 0 until childCount) {
                node.getChild(i)?.let { queue.addLast(it) }
            }
        }
        return out
    }

    private fun extractYouTubeTitleHint(root: AccessibilityNodeInfo?): String? {
        if (root == null) return null
        for (viewId in YOUTUBE_TITLE_VIEW_IDS) {
            val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(viewId) }.getOrNull()
            val text = nodes?.firstOrNull()?.text?.toString()?.trim()
            if (!text.isNullOrEmpty()) return text
        }
        return null
    }

    private fun showBlockedToast(message: String) {
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastBypassBlockToastMs >= 2_000L) {
            lastBypassBlockToastMs = nowMs
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun checkAndBlockPackageInstaller(event: AccessibilityEvent, state: GuardianState): Boolean {
        val texts = collectShallowSettingsTexts(event).map { it.lowercase() }
        val joined = texts.joinToString(" ")
        if (joined.contains("android guardian") && (joined.contains("uninstall") || joined.contains("remove"))) {
            performGlobalAction(GLOBAL_ACTION_HOME)
            showBlockedToast("Uninstall protected by Android Guardian")
            return true
        }
        if (state.youtubeGuardEnabled) {
            val matchedToken = YouTubeAntiBypassDetector.HIGH_CONFIDENCE_TOKENS.firstOrNull { tok ->
                joined.contains(tok)
            } ?: listOf("microg", "gmscore").firstOrNull { joined.contains(it) }
            if (matchedToken != null) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                showBlockedToast("Blocked YouTube bypass installer ($matchedToken)")
                return true
            }
        }
        return false
    }

    private fun inspectBrowserUrl(
        pkg: String,
        state: GuardianState,
        root: AccessibilityNodeInfo?,
        nowMs: Long,
        nowSec: Long
    ) {
        if (root == null) return
        val urlText = findBrowserUrlText(root) ?: return
        val urlLower = urlText.trim().lowercase()

        // Block extension management pages during active tamper guard
        if (state.isTamperGuardActive(nowSec) && BLOCKED_BROWSER_INTERNAL_URLS.any { urlLower.startsWith(it) }) {
            if (!performGlobalAction(GLOBAL_ACTION_BACK)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            showBlockedToast("Browser extensions protected by Android Guardian")
            return
        }

        // Layer 5: Immediate block for Invidious / Piped / downloader proxy URLs
        if (state.youtubeGuardEnabled && runCatching { isYtProxyUrl(urlText) }.getOrDefault(false)) {
            if (!performGlobalAction(GLOBAL_ACTION_BACK)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            showBlockedToast("Blocked YouTube proxy/downloader site")
            return
        }

        // Enforce blocked domains, user URL paths, and hidden baseline URL paths
        val candidateHost = extractHostFromUrlText(urlLower)
        if (candidateHost != null && state.blockedDomains.any { d ->
                runCatching { domainMatchesRule(candidateHost, d) }.getOrDefault(false)
            }
        ) {
            if (!performGlobalAction(GLOBAL_ACTION_BACK)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            showBlockedToast("Blocked domain: $candidateHost")
            return
        }

        val allUrlRules = state.blockedUrlPaths + runCatching { hiddenDefaultUrlPathsList() }.getOrDefault(emptyList())
        if (allUrlRules.any { rule -> runCatching { urlMatchesPath(urlText, rule) }.getOrDefault(false) }) {
            if (!performGlobalAction(GLOBAL_ACTION_BACK)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            showBlockedToast("Blocked URL path")
            return
        }

        val videoId = runCatching { extractYtVideoId(urlText) }.getOrNull() ?: return
        repository.updateBrowserYoutubeHint(
            BrowserYoutubeHint(
                packageName = pkg,
                videoId = videoId,
                title = null,
                updatedAtMs = nowMs
            )
        )
    }

    private fun extractHostFromUrlText(urlLower: String): String? {
        if (urlLower.isEmpty() || urlLower.any { it.isWhitespace() }) return null
        val noScheme = urlLower.substringAfter("://", urlLower)
        val authority = noScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringAfterLast('@').substringBefore(':').trimEnd('.')
        return host.takeIf { it.contains('.') }
    }

    private fun findBrowserUrlText(root: AccessibilityNodeInfo): String? {
        for (urlBarId in BROWSER_URL_BAR_IDS) {
            val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(urlBarId) }.getOrNull()
            val text = nodes?.firstOrNull()?.text?.toString()?.trim()
            if (!text.isNullOrEmpty()) return text
        }
        val directText = root.text?.toString()?.trim()
        if (!directText.isNullOrEmpty() && (
                directText.contains("youtube.com", ignoreCase = true) ||
                    directText.contains("youtu.be", ignoreCase = true) ||
                    runCatching { isYtProxyUrl(directText) }.getOrDefault(false)
                )
        ) {
            return directText
        }
        return null
    }

    private fun extractReelSignature(root: AccessibilityNodeInfo?): String? {
        if (root == null) return null
        val parts = mutableListOf<String>()
        for (authorId in selectors.authorViewIds) {
            val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(authorId) }.getOrNull()
            val txt = nodes?.firstOrNull()?.text?.toString()?.trim()
            if (!txt.isNullOrEmpty()) {
                parts.add(txt)
                break
            }
        }
        val desc = root.contentDescription?.toString()?.trim()
        if (!desc.isNullOrEmpty()) parts.add(desc.take(40))
        return if (parts.isEmpty()) null else parts.joinToString("|")
    }

    companion object {
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        private const val SETTINGS_PACKAGE = "com.android.settings"

        private val EXTRA_WEBVIEW_BROWSERS = setOf(
            "org.lineageos.jelly",
            "com.hsv.freeadblockerbrowser"
        )

        private val PACKAGE_INSTALLER_PACKAGES = setOf(
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.samsung.android.packageinstaller"
        )

        private val BLOCKED_BROWSER_INTERNAL_URLS = listOf(
            "about:addons",
            "about:config",
            "chrome://extensions",
            "edge://extensions",
            "brave://extensions",
            "kiwi://extensions"
        )

        private val YOUTUBE_TITLE_VIEW_IDS = listOf(
            "com.google.android.youtube:id/title",
            "com.google.android.youtube:id/player_video_title_view",
            "com.google.android.youtube:id/video_title"
        )

        private val BROWSER_URL_BAR_IDS = listOf(
            "com.android.chrome:id/url_bar",
            "com.chrome.beta:id/url_bar",
            "com.chrome.dev:id/url_bar",
            "com.chrome.canary:id/url_bar",
            "com.brave.browser:id/url_bar",
            "com.brave.browser_beta:id/url_bar",
            "com.brave.browser_nightly:id/url_bar",
            "com.microsoft.emmx:id/url_bar",
            "com.vivaldi.browser:id/url_bar",
            "com.opera.browser:id/url_field",
            "com.opera.gx:id/url_field",
            "com.kiwibrowser.browser:id/url_bar",
            "org.cromite.cromite:id/url_bar",
            "org.bromite.bromite:id/url_bar",
            "com.duckduckgo.mobile.android:id/omnibarTextInput",
            "com.sec.android.app.sbrowser:id/location_bar_edit_text",
            "com.sec.android.app.sbrowser.beta:id/location_bar_edit_text",
            "org.mozilla.firefox:id/mozac_browser_toolbar_url_view",
            "org.mozilla.firefox_beta:id/mozac_browser_toolbar_url_view",
            "org.mozilla.fenix:id/mozac_browser_toolbar_url_view",
            "org.mozilla.focus:id/mozac_browser_toolbar_url_view",
            "io.github.forkmaintainers.iceraven:id/mozac_browser_toolbar_url_view"
        )
    }
}
