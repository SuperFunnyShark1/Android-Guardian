package com.androidguardian.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.androidguardian.data.BrowserYoutubeHint
import com.androidguardian.data.GuardianRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import uniffi.guardian_bridge.extractYtVideoId

class GuardianAccessibilityService : AccessibilityService() {
    private lateinit var repository: GuardianRepository
    private lateinit var selectors: ReelsSelectors
    private lateinit var reelsTracker: ReelsScrollTracker
    private var serviceScope: CoroutineScope? = null
    private var lastScopedPackages: Set<String> = emptySet()
    private var lastSettingsBlockToastMs: Long = 0L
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
        val nowSec = System.currentTimeMillis() / 1000L
        val reelsStatus = initialState.reelsStatusAt(nowSec)
        reelsTracker = ReelsScrollTracker(
            selectors = selectors,
            initialCount = reelsStatus.used,
            initialWindowStartedAtEpochSec = reelsStatus.windowStartedAtEpochSec
        )

        updateScopedPackages(initialState.blockedPackages)

        serviceScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        serviceScope = scope
        scope.launch {
            repository.state.collect { state ->
                updateScopedPackages(state.blockedPackages)
            }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (::repository.isInitialized) {
            repository.setAccessibilityConnected(false)
            val state = repository.state.value
            val nowSec = System.currentTimeMillis() / 1000L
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

    private fun updateScopedPackages(blockedPackages: List<String>) {
        val merged = (BASE_SCOPED_PACKAGES + blockedPackages).distinct()
        val mergedSet = merged.toSet()
        if (mergedSet == lastScopedPackages) return
        val info = serviceInfo ?: return
        info.packageNames = merged.toTypedArray()
        runCatching { serviceInfo = info }
        lastScopedPackages = mergedSet
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !::repository.isInitialized) return
        val pkg = event.packageName?.toString() ?: return
        val state = repository.state.value
        val nowMs = System.currentTimeMillis()
        val nowSec = nowMs / 1000L

        if (state.isPaused(nowSec)) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (state.blockedPackages.contains(pkg)) {
                    performGlobalAction(GLOBAL_ACTION_HOME)
                    Toast.makeText(this, "Blocked by Android Guardian", Toast.LENGTH_SHORT).show()
                    return
                }
                if (pkg == SETTINGS_PACKAGE) {
                    event.className?.toString()?.takeIf { it.isNotBlank() }?.let {
                        lastSettingsWindowClass = it
                    }
                    if (state.isTamperGuardActive(nowSec) && checkAndBlockSettingsTamper(event)) return
                } else if (pkg == YOUTUBE_PACKAGE) {
                    extractYouTubeTitleHint(event.source ?: rootInActiveWindow)?.let { title ->
                        repository.updateForegroundYoutubeTitleHint(title, nowMs)
                    }
                } else if (pkg in BROWSER_PACKAGES) {
                    inspectBrowserUrl(pkg, event.source ?: rootInActiveWindow, nowMs)
                }
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (pkg == SETTINGS_PACKAGE) {
                    if (state.isTamperGuardActive(nowSec) && checkAndBlockSettingsTamper(event)) return
                } else if (pkg == selectors.packageName) {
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
                } else if (pkg == YOUTUBE_PACKAGE) {
                    extractYouTubeTitleHint(event.source ?: rootInActiveWindow)?.let { title ->
                        repository.updateForegroundYoutubeTitleHint(title, nowMs)
                    }
                } else if (pkg in BROWSER_PACKAGES) {
                    inspectBrowserUrl(pkg, event.source ?: rootInActiveWindow, nowMs)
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

    private fun inspectBrowserUrl(pkg: String, root: AccessibilityNodeInfo?, nowMs: Long) {
        if (root == null) return
        val urlText = findBrowserUrlText(root) ?: return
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

    private fun findBrowserUrlText(root: AccessibilityNodeInfo): String? {
        for (urlBarId in BROWSER_URL_BAR_IDS) {
            val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(urlBarId) }.getOrNull()
            val text = nodes?.firstOrNull()?.text?.toString()?.trim()
            if (!text.isNullOrEmpty()) return text
        }
        val directText = root.text?.toString()?.trim()
        if (!directText.isNullOrEmpty() && (directText.contains("youtube.com", ignoreCase = true) || directText.contains("youtu.be", ignoreCase = true))) {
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

        private val BROWSER_PACKAGES = setOf(
            "com.android.chrome",
            "org.mozilla.firefox",
            "com.sec.android.app.sbrowser",
            "com.microsoft.emmx",
            "com.brave.browser"
        )

        private val BASE_SCOPED_PACKAGES = listOf(
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "com.twitter.android",
            "com.reddit.frontpage",
            "com.instagram.android",
            "com.google.android.youtube",
            "com.android.chrome",
            "org.mozilla.firefox",
            "com.sec.android.app.sbrowser",
            "com.microsoft.emmx",
            "com.brave.browser",
            "com.android.settings"
        )

        private val YOUTUBE_TITLE_VIEW_IDS = listOf(
            "com.google.android.youtube:id/title",
            "com.google.android.youtube:id/player_video_title_view",
            "com.google.android.youtube:id/video_title"
        )

        private val BROWSER_URL_BAR_IDS = listOf(
            "com.android.chrome:id/url_bar",
            "com.brave.browser:id/url_bar",
            "com.microsoft.emmx:id/url_bar",
            "com.sec.android.app.sbrowser:id/location_bar_edit_text",
            "org.mozilla.firefox:id/mozac_browser_toolbar_url_view"
        )
    }
}
