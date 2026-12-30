package com.androidguardian.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.androidguardian.data.BrowserYoutubeHint
import com.androidguardian.data.GuardianRepository
import com.androidguardian.data.GuardianState
import com.androidguardian.data.GuardianStateStore
import uniffi.guardian_bridge.domainMatchesRule
import uniffi.guardian_bridge.extractYtVideoId
import uniffi.guardian_bridge.hiddenDefaultUrlPathsList
import uniffi.guardian_bridge.isYtProxyUrl
import uniffi.guardian_bridge.urlMatchesPath
import java.util.concurrent.atomic.AtomicBoolean

class GuardianAccessibilityService : AccessibilityService() {
    private lateinit var repository: GuardianRepository
    private lateinit var selectors: ReelsSelectors
    private lateinit var reelsTracker: ReelsScrollTracker
    private val mainHandler = Handler(Looper.getMainLooper())
    private val closingInstagram = AtomicBoolean(false)
    private var closingShieldView: View? = null
    private var shieldTimeoutRunnable: Runnable? = null
    private var trailingInstagramInspectRunnable: Runnable? = null
    private var delayedClickInspectRunnable: Runnable? = null
    private var lastSettingsBlockToastMs: Long = 0L
    private var lastBypassBlockToastMs: Long = 0L
    private var lastSettingsWindowClass: String? = null
    private var lastInstagramInspectMs: Long = 0L
    private var lastInstagramCloseMs: Long = 0L

    private var lastAllowedBrowserPkg: String? = null
    private var lastAllowedBrowserUrl: String? = null
    private var lastAllowedCheckedState: GuardianState? = null
    private var lastAllowedBrowserVideoId: String? = null
    private var lastBrowserHintUpdatedAtMs: Long = 0L
    private var lastYtTitleHintAtMs: Long = 0L

    private val hiddenDefaultUrlPaths: List<String> by lazy {
        runCatching { hiddenDefaultUrlPathsList() }.getOrDefault(emptyList())
    }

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
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clearClosingState()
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
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearClosingState()
        if (::repository.isInitialized) {
            repository.setAccessibilityConnected(false)
        }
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

        if (isInstagram && closingInstagram.get()) return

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
            } else if (isInstagram) {
                if (!checkAndBlockInstagramContent(event, state, nowMs, immediate = true)) {
                    scheduleInstagramRechecks(350L)
                }
            } else if (isYoutube) {
                lastYtTitleHintAtMs = nowMs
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
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                if (isInstagram) {
                    checkAndBlockInstagramContent(event, state, nowMs, immediate = true)
                }
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                if (isInstagram) {
                    scheduleInstagramRechecks(320L, 850L)
                }
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (isSettings) {
                    if (state.isTamperGuardActive(nowSec) && checkAndBlockSettingsTamper(event)) return
                } else if (isInstaller && state.isTamperGuardActive(nowSec)) {
                    if (checkAndBlockPackageInstaller(event, state)) return
                } else if (isInstagram) {
                    if (checkAndBlockInstagramContent(event, state, nowMs, immediate = false)) return
                    val viewId = event.source?.viewIdResourceName
                    val sig = extractReelSignature(event.source)
                    when (val d = reelsTracker.onScrollEvent(pkg, viewId, sig, nowMs)) {
                        is ReelsDecision.Counted -> {
                            repository.updateReelsWindow(d.countInWindow, d.windowStartedAtEpochSec)
                        }
                        is ReelsDecision.LimitExceeded -> {
                            repository.updateReelsWindow(d.countInWindow, d.windowStartedAtEpochSec)
                            closeInstagramCompletely(
                                "Instagram Reels limit reached (${GuardianStateStore.REELS_HARD_LIMIT} / 6h).",
                                nowMs
                            )
                        }
                        ReelsDecision.Ignored -> Unit
                    }
                } else if (isYoutube) {
                    if (nowMs - lastYtTitleHintAtMs >= YT_TITLE_HINT_THROTTLE_MS) {
                        lastYtTitleHintAtMs = nowMs
                        extractYouTubeTitleHint(event.source ?: rootInActiveWindow)?.let { title ->
                            repository.updateForegroundYoutubeTitleHint(title, nowMs)
                        }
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
        val urlText = findBrowserUrlText(pkg, root) ?: return

        // Fast memoized exit while scrolling an already-verified allowed page
        if (pkg == lastAllowedBrowserPkg && urlText == lastAllowedBrowserUrl && state === lastAllowedCheckedState) {
            val cachedVid = lastAllowedBrowserVideoId
            if (cachedVid != null && (nowMs - lastBrowserHintUpdatedAtMs) >= 10_000L) {
                lastBrowserHintUpdatedAtMs = nowMs
                repository.updateBrowserYoutubeHint(
                    BrowserYoutubeHint(
                        packageName = pkg,
                        videoId = cachedVid,
                        title = null,
                        updatedAtMs = nowMs
                    )
                )
            }
            return
        }

        val urlLower = urlText.trim().lowercase()

        // Block extension management pages during active tamper guard
        if (state.isTamperGuardActive(nowSec) && BLOCKED_BROWSER_INTERNAL_URLS.any { urlLower.startsWith(it) }) {
            lastAllowedBrowserUrl = null
            if (!performGlobalAction(GLOBAL_ACTION_BACK)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            showBlockedToast("Browser extensions protected by Android Guardian")
            return
        }

        // Layer 5: Immediate block for Invidious / Piped / downloader proxy URLs
        if (state.youtubeGuardEnabled && runCatching { isYtProxyUrl(urlText) }.getOrDefault(false)) {
            lastAllowedBrowserUrl = null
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
            lastAllowedBrowserUrl = null
            if (!performGlobalAction(GLOBAL_ACTION_BACK)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            showBlockedToast("Blocked domain: $candidateHost")
            return
        }

        val allUrlRules = if (state.blockedUrlPaths.isEmpty()) {
            hiddenDefaultUrlPaths
        } else {
            state.blockedUrlPaths + hiddenDefaultUrlPaths
        }
        if (allUrlRules.any { rule -> runCatching { urlMatchesPath(urlText, rule) }.getOrDefault(false) }) {
            lastAllowedBrowserUrl = null
            if (!performGlobalAction(GLOBAL_ACTION_BACK)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            showBlockedToast("Blocked URL path")
            return
        }

        val videoId = runCatching { extractYtVideoId(urlText) }.getOrNull()
        lastAllowedBrowserPkg = pkg
        lastAllowedBrowserUrl = urlText
        lastAllowedCheckedState = state
        lastAllowedBrowserVideoId = videoId

        if (videoId != null) {
            lastBrowserHintUpdatedAtMs = nowMs
            repository.updateBrowserYoutubeHint(
                BrowserYoutubeHint(
                    packageName = pkg,
                    videoId = videoId,
                    title = null,
                    updatedAtMs = nowMs
                )
            )
        }
    }

    private fun extractHostFromUrlText(urlLower: String): String? {
        if (urlLower.isEmpty() || urlLower.any { it.isWhitespace() }) return null
        val noScheme = urlLower.substringAfter("://", urlLower)
        val authority = noScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringAfterLast('@').substringBefore(':').trimEnd('.')
        return host.takeIf { it.contains('.') }
    }

    private fun findBrowserUrlText(pkg: String, root: AccessibilityNodeInfo): String? {
        val knownUrlBarId = BROWSER_URL_BAR_ID_BY_PACKAGE[pkg]
        if (knownUrlBarId != null) {
            val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(knownUrlBarId) }.getOrNull()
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

    private fun scheduleTrailingInstagramInspect(delayMs: Long) {
        trailingInstagramInspectRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            trailingInstagramInspectRunnable = null
            inspectCurrentInstagramWindow()
        }
        trailingInstagramInspectRunnable = r
        mainHandler.postDelayed(r, delayMs.coerceAtLeast(40L))
    }

    private fun scheduleInstagramRechecks(firstDelayMs: Long, secondDelayMs: Long? = null) {
        trailingInstagramInspectRunnable?.let { mainHandler.removeCallbacks(it) }
        val first = Runnable {
            trailingInstagramInspectRunnable = null
            inspectCurrentInstagramWindow()
        }
        trailingInstagramInspectRunnable = first
        mainHandler.postDelayed(first, firstDelayMs)

        if (secondDelayMs != null) {
            delayedClickInspectRunnable?.let { mainHandler.removeCallbacks(it) }
            val second = Runnable {
                delayedClickInspectRunnable = null
                inspectCurrentInstagramWindow()
            }
            delayedClickInspectRunnable = second
            mainHandler.postDelayed(second, secondDelayMs)
        }
    }

    private fun cancelScheduledInstagramInspects() {
        trailingInstagramInspectRunnable?.let { mainHandler.removeCallbacks(it) }
        trailingInstagramInspectRunnable = null
        delayedClickInspectRunnable?.let { mainHandler.removeCallbacks(it) }
        delayedClickInspectRunnable = null
    }

    private fun inspectCurrentInstagramWindow() {
        if (!::repository.isInitialized) return
        val state = repository.state.value
        val nowSec = repository.effectiveNowEpochSec()
        if (state.isPaused(nowSec)) return
        val nowMs = System.currentTimeMillis()
        if (closingInstagram.get() || (nowMs - lastInstagramCloseMs < INSTAGRAM_CLOSE_COOLDOWN_MS)) return
        val windowRoot = findInstagramWindowRoot(null) ?: return
        lastInstagramInspectMs = nowMs
        inspectInstagramWindowRoot(windowRoot, state, nowMs)
    }

    private fun findInstagramWindowRoot(event: AccessibilityEvent?): AccessibilityNodeInfo? {
        val active = runCatching { rootInActiveWindow }.getOrNull()
        if (active != null && runCatching { active.packageName?.toString() }.getOrNull() == selectors.packageName) {
            return active
        }
        val appWindows = runCatching { windows }.getOrDefault(emptyList())
        var fallbackWinRoot: AccessibilityNodeInfo? = null
        for (win in appWindows) {
            val type = win.type
            if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
                type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
            ) {
                continue
            }
            if (type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = runCatching { win.root }.getOrNull() ?: continue
            if (runCatching { root.packageName?.toString() }.getOrNull() == selectors.packageName) {
                if (win.isFocused || win.isActive) return root
                if (fallbackWinRoot == null) fallbackWinRoot = root
            }
        }
        if (fallbackWinRoot != null) return fallbackWinRoot

        var cursor = event?.source
        var hops = 0
        while (cursor != null && hops < 32) {
            val parent = runCatching { cursor.parent }.getOrNull()
            if (parent == null) {
                val pkg = runCatching { cursor.packageName?.toString() }.getOrNull()
                return if (pkg == selectors.packageName) cursor else null
            }
            cursor = parent
            hops++
        }
        return null
    }

    private fun checkAndBlockInstagramContent(
        event: AccessibilityEvent,
        state: GuardianState,
        nowMs: Long,
        immediate: Boolean
    ): Boolean {
        val blockedKeywords = state.instagramBlockedKeywords
        val blockedProfiles = state.instagramBlockedProfiles

        if (closingInstagram.get() || (nowMs - lastInstagramCloseMs < INSTAGRAM_CLOSE_COOLDOWN_MS)) return true
        if (!immediate && (nowMs - lastInstagramInspectMs) < INSTAGRAM_INSPECT_THROTTLE_MS) {
            val remaining = (INSTAGRAM_INSPECT_THROTTLE_MS - (nowMs - lastInstagramInspectMs) + 40L)
                .coerceAtLeast(40L)
            scheduleTrailingInstagramInspect(remaining)
            return false
        }
        lastInstagramInspectMs = nowMs

        // 1. Live EditText search event check
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            val source = event.source
            val srcId = runCatching { source?.viewIdResourceName }.getOrNull()
            val evtCls = event.className?.toString()
            val srcCls = runCatching { source?.className?.toString() }.getOrNull()
            val screenH = resources.displayMetrics.heightPixels.takeIf { it > 0 } ?: 2400
            val srcInTopSearchBand = if (source != null) {
                val rect = Rect()
                runCatching { source.getBoundsInScreen(rect) }
                !rect.isEmpty && rect.bottom <= (screenH * 0.22f).toInt()
            } else {
                false
            }
            val srcHintMatches = runCatching { source?.hintText?.toString() }.getOrNull()?.let { hint ->
                hint.contains("search", ignoreCase = true) ||
                    hint.contains("buscar", ignoreCase = true) ||
                    hint.contains("meta ai", ignoreCase = true)
            } == true
            val isEditableNotComposer = source != null &&
                runCatching { source.isEditable }.getOrDefault(false) &&
                srcId !in INSTAGRAM_NON_SEARCH_EDIT_IDS

            val isSearchInput = srcId in INSTAGRAM_SEARCH_VIEW_IDS ||
                (srcId != null && srcId.contains("search", ignoreCase = true) && srcId !in INSTAGRAM_NON_SEARCH_EDIT_IDS) ||
                evtCls?.contains("SearchEditText", ignoreCase = true) == true ||
                (isEditableNotComposer && (
                    srcHintMatches ||
                        srcCls?.contains("SearchEditText", ignoreCase = true) == true ||
                        srcInTopSearchBand
                    )) ||
                (source == null && evtCls?.contains("search", ignoreCase = true) == true)

            if (isSearchInput) {
                val candidates = LinkedHashSet<String>()
                extractNonHintEditText(source)?.let { candidates.add(it) }
                val evtQuery = event.text?.joinToString(" ")?.trim()
                if (!evtQuery.isNullOrBlank() && !isSearchPlaceholder(evtQuery)) {
                    candidates.add(evtQuery)
                }
                for (query in candidates) {
                    val hit = InstagramContentBlocker.evaluateSearchInput(query, blockedKeywords, blockedProfiles)
                    if (hit != null) {
                        triggerInstagramClose(hit, nowMs)
                        return true
                    }
                }
            }
        }

        val windowRoot = findInstagramWindowRoot(event) ?: return false
        return inspectInstagramWindowRoot(windowRoot, state, nowMs)
    }

    private fun inspectInstagramWindowRoot(
        windowRoot: AccessibilityNodeInfo,
        state: GuardianState,
        nowMs: Long
    ): Boolean {
        val blockedKeywords = state.instagramBlockedKeywords
        val blockedProfiles = state.instagramBlockedProfiles

        // 2. Visible search bar query check across Search / SERP / Reels-tab / Accounts-tab
        var searchBarPresent = false
        val searchQueries = LinkedHashSet<String>()
        for (searchId in INSTAGRAM_SEARCH_VIEW_IDS) {
            val nodes = runCatching { windowRoot.findAccessibilityNodeInfosByViewId(searchId) }.getOrNull() ?: continue
            for (node in nodes) {
                if (isVisibleOnScreen(node)) {
                    searchBarPresent = true
                }
                extractNonHintEditText(node)?.let { searchQueries.add(it) }
            }
        }
        if (collectVisibleSearchInputs(windowRoot, searchQueries)) {
            searchBarPresent = true
        }
        for (query in searchQueries) {
            val hit = InstagramContentBlocker.evaluateSearchInput(query, blockedKeywords, blockedProfiles)
            if (hit != null) {
                triggerInstagramClose(hit, nowMs)
                return true
            }
        }

        // 3. Profile screen handle, display name, and bio/description check
        // Never scan search typeahead rows as a profile when a search bar is visible on screen.
        if (searchBarPresent) return false
        val profileContext = hasInstagramProfileContext(windowRoot)
        if (!profileContext) return false

        val candidateHandles = LinkedHashSet<String>()
        for (viewId in INSTAGRAM_PROFILE_HANDLE_VIEW_IDS) {
            val nodes = runCatching { windowRoot.findAccessibilityNodeInfosByViewId(viewId) }.getOrNull() ?: continue
            for (node in nodes) {
                if (!isVisibleOnScreen(node)) continue
                val txt = runCatching { node.text?.toString()?.trim() }.getOrNull()
                if (!txt.isNullOrEmpty()) candidateHandles.add(txt)
                val desc = runCatching { node.contentDescription?.toString()?.trim() }.getOrNull()
                if (!desc.isNullOrEmpty()) candidateHandles.add(desc)
            }
        }

        val profileTexts = LinkedHashSet<String>()
        for (bioId in INSTAGRAM_PROFILE_BIO_VIEW_IDS) {
            val nodes = runCatching { windowRoot.findAccessibilityNodeInfosByViewId(bioId) }.getOrNull() ?: continue
            for (node in nodes) {
                if (!isVisibleOnScreen(node)) continue
                collectSubtreeTexts(node, profileTexts)
            }
        }
        collectProfileHeaderTexts(windowRoot, profileTexts)
        if (candidateHandles.isEmpty()) {
            collectFallbackProfileHandles(windowRoot, candidateHandles)
        }

        val hit = InstagramContentBlocker.evaluateProfileScreen(
            candidateHandles = candidateHandles.toList(),
            blockedProfiles = blockedProfiles,
            profileTexts = profileTexts.toList(),
            blockedKeywords = blockedKeywords
        )
        if (hit != null) {
            triggerInstagramClose(hit, nowMs)
            return true
        }

        return false
    }

    private fun isSearchPlaceholder(raw: String): Boolean {
        val lower = raw.trim().lowercase()
        return lower == "search" ||
            lower == "buscar" ||
            lower == "ask meta ai or search" ||
            lower == "search with meta ai" ||
            lower == "preguntar a meta ai o buscar"
    }

    private fun extractNonHintEditText(node: AccessibilityNodeInfo?): String? {
        if (node == null) return null
        val txt = runCatching { node.text?.toString()?.trim() }.getOrNull() ?: return null
        if (txt.isEmpty()) return null
        if (isSearchPlaceholder(txt)) return null
        val showingHint = runCatching { node.isShowingHintText }.getOrDefault(false)
        if (showingHint) {
            val hint = runCatching { node.hintText?.toString()?.trim() }.getOrNull()
            if (hint.isNullOrEmpty() || txt.equals(hint, ignoreCase = true)) {
                return null
            }
        }
        return txt
    }

    private fun isVisibleOnScreen(node: AccessibilityNodeInfo): Boolean {
        if (!runCatching { node.isVisibleToUser }.getOrDefault(false)) return false
        val screenW = resources.displayMetrics.widthPixels.takeIf { it > 0 } ?: 1080
        val rect = Rect()
        runCatching { node.getBoundsInScreen(rect) }
        if (!rect.isEmpty && (rect.right <= 0 || rect.left >= screenW)) return false
        return true
    }

    private fun collectVisibleSearchInputs(
        root: AccessibilityNodeInfo,
        outQueries: MutableSet<String>
    ): Boolean {
        val screenW = resources.displayMetrics.widthPixels.takeIf { it > 0 } ?: 1080
        val screenH = resources.displayMetrics.heightPixels.takeIf { it > 0 } ?: 2400
        val maxSearchBottom = (screenH * 0.22f).toInt()
        val rect = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        var foundVisibleSearch = false
        while (queue.isNotEmpty() && visited < 120) {
            val node = queue.removeFirst()
            visited++
            if (!runCatching { node.isVisibleToUser }.getOrDefault(false)) continue
            runCatching { node.getBoundsInScreen(rect) }
            if (!rect.isEmpty) {
                if (rect.right <= 0 || rect.left >= screenW) continue
                if (rect.top > maxSearchBottom) continue
            }
            val viewId = runCatching { node.viewIdResourceName }.getOrNull()
            if (viewId !in INSTAGRAM_NON_SEARCH_EDIT_IDS) {
                val cls = runCatching { node.className?.toString() }.getOrNull().orEmpty()
                val isExplicitSearchNode = viewId in INSTAGRAM_SEARCH_VIEW_IDS ||
                    (viewId != null && viewId.contains("search", ignoreCase = true) &&
                        (runCatching { node.isEditable }.getOrDefault(false) || cls.contains("EditText", ignoreCase = true))) ||
                    cls.contains("SearchEditText", ignoreCase = true)
                val isSearchNode = isExplicitSearchNode ||
                    (runCatching { node.isEditable }.getOrDefault(false) && cls.contains("EditText", ignoreCase = true))
                if (isExplicitSearchNode) {
                    foundVisibleSearch = true
                }
                if (isSearchNode) {
                    extractNonHintEditText(node)?.let { outQueries.add(it) }
                }
            }
            val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(20)
            for (i in 0 until count) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.addLast(it) }
            }
        }
        return foundVisibleSearch
    }

    private fun collectSubtreeTexts(
        root: AccessibilityNodeInfo,
        out: MutableSet<String>
    ) {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 40 && out.size < 120) {
            val node = queue.removeFirst()
            visited++
            if (!runCatching { node.isVisibleToUser }.getOrDefault(false)) continue
            val txt = runCatching { node.text?.toString()?.trim() }.getOrNull()
            if (!txt.isNullOrEmpty() && txt.length >= 2) out.add(txt)
            val desc = runCatching { node.contentDescription?.toString()?.trim() }.getOrNull()
            if (!desc.isNullOrEmpty() && desc.length >= 2) out.add(desc)
            val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(20)
            for (i in 0 until count) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.addLast(it) }
            }
        }
    }

    private fun hasInstagramProfileContext(root: AccessibilityNodeInfo): Boolean {
        for (markerId in INSTAGRAM_PROFILE_CONTEXT_VIEW_IDS) {
            val found = runCatching { root.findAccessibilityNodeInfosByViewId(markerId) }.getOrNull()
            if (found != null && found.any { isVisibleOnScreen(it) }) return true
        }
        val screenW = resources.displayMetrics.widthPixels.takeIf { it > 0 } ?: 1080
        val rect = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        var hasFollowers = false
        var hasFollowing = false
        var hasPosts = false
        var hasFollowButton = false
        var hasMessageButton = false
        var hasActionBarTitle = false
        while (queue.isNotEmpty() && visited < 350) {
            val node = queue.removeFirst()
            visited++
            if (!runCatching { node.isVisibleToUser }.getOrDefault(false)) continue
            runCatching { node.getBoundsInScreen(rect) }
            if (!rect.isEmpty && (rect.right <= 0 || rect.left >= screenW)) continue

            val viewId = runCatching { node.viewIdResourceName }.getOrNull().orEmpty()
            if (viewId.contains("profile_header", ignoreCase = true) ||
                viewId.contains("profile_bio", ignoreCase = true) ||
                viewId.contains("profile_user_info", ignoreCase = true)
            ) {
                return true
            }
            if (viewId in INSTAGRAM_TOOLBAR_GENERIC_IDS) hasActionBarTitle = true

            val txt = runCatching { node.text?.toString() }.getOrNull().orEmpty()
            val desc = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty()
            val combined = "$txt $desc".trim().lowercase()
            if (combined.isNotEmpty()) {
                if (combined.contains("followers") || combined.contains("seguidores")) hasFollowers = true
                if (combined.contains("following") || combined.contains("seguidos") || combined.contains("siguiendo")) hasFollowing = true
                if (combined.contains("posts") || combined.contains("publicaciones")) hasPosts = true
                if (combined == "follow" || combined == "seguir" || combined.startsWith("follow ")) hasFollowButton = true
                if (combined == "message" || combined == "mensaje") hasMessageButton = true
            }
            if ((hasFollowers && (hasFollowing || hasPosts)) ||
                (hasFollowing && hasPosts) ||
                (hasFollowButton && hasMessageButton && hasActionBarTitle)
            ) {
                return true
            }
            val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(30)
            for (i in 0 until count) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.addLast(it) }
            }
        }
        return false
    }

    private fun collectProfileHeaderTexts(
        root: AccessibilityNodeInfo,
        out: MutableSet<String>
    ) {
        val screenW = resources.displayMetrics.widthPixels.takeIf { it > 0 } ?: 1080
        val screenH = resources.displayMetrics.heightPixels.takeIf { it > 0 } ?: 2400
        val maxBottom = (screenH * 0.82f).toInt()
        val rect = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 400 && out.size < 120) {
            val node = queue.removeFirst()
            visited++
            if (!runCatching { node.isVisibleToUser }.getOrDefault(false)) continue
            val viewId = runCatching { node.viewIdResourceName }.getOrNull()
            val cls = runCatching { node.className?.toString() }.getOrNull()
            if (viewId == "com.instagram.android:id/profile_tabs_container" ||
                viewId == "com.instagram.android:id/profile_viewpager" ||
                viewId == "com.instagram.android:id/tab_bar" ||
                (viewId != null && (viewId.startsWith("com.instagram.android:id/row_search_user_") ||
                    viewId.startsWith("com.instagram.android:id/row_search_keyword_"))) ||
                cls == "android.widget.GridView"
            ) {
                continue
            }
            runCatching { node.getBoundsInScreen(rect) }
            if (!rect.isEmpty && (rect.right <= 0 || rect.left >= screenW)) continue
            if (!rect.isEmpty && rect.top > maxBottom) continue

            val txt = runCatching { node.text?.toString()?.trim() }.getOrNull()
            if (!txt.isNullOrEmpty() && txt.length >= 2) out.add(txt)
            val desc = runCatching { node.contentDescription?.toString()?.trim() }.getOrNull()
            if (!desc.isNullOrEmpty() && desc.length >= 2) out.add(desc)

            val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(30)
            for (i in 0 until count) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.addLast(it) }
            }
        }
    }

    private fun collectFallbackProfileHandles(
        root: AccessibilityNodeInfo,
        out: MutableSet<String>
    ) {
        val screenW = resources.displayMetrics.widthPixels.takeIf { it > 0 } ?: 1080
        val screenH = resources.displayMetrics.heightPixels.takeIf { it > 0 } ?: 2400
        val maxHandleBottom = (screenH * 0.35f).toInt()
        val rect = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 220 && out.size < 20) {
            val node = queue.removeFirst()
            visited++
            if (!runCatching { node.isVisibleToUser }.getOrDefault(false)) continue
            val viewId = runCatching { node.viewIdResourceName }.getOrNull()
            val cls = runCatching { node.className?.toString() }.getOrNull()
            if (viewId == "com.instagram.android:id/profile_tabs_container" ||
                viewId == "com.instagram.android:id/tab_bar" ||
                (viewId != null && viewId.startsWith("com.instagram.android:id/row_search_")) ||
                cls == "android.widget.GridView"
            ) {
                continue
            }
            runCatching { node.getBoundsInScreen(rect) }
            if (!rect.isEmpty && (rect.right <= 0 || rect.left >= screenW)) continue
            if (rect.isEmpty || rect.top <= maxHandleBottom) {
                val txt = runCatching { node.text?.toString()?.trim() }.getOrNull()
                if (!txt.isNullOrEmpty() && HANDLE_LIKE_REGEX.matches(txt)) {
                    out.add(txt)
                }
            }
            val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(30)
            for (i in 0 until count) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.addLast(it) }
            }
        }
    }

    private fun triggerInstagramClose(match: InstagramBlockMatch, nowMs: Long) {
        cancelScheduledInstagramInspects()
        if (match.isHidden) {
            Log.i(TAG, "Instagram block triggered: kind=${match.kind} (hidden rule)")
        } else {
            Log.i(TAG, "Instagram block triggered: kind=${match.kind} rule=${match.matchedRule}")
        }
        val reason = if (match.isHidden) {
            "Instagram closed by Android Guardian"
        } else {
            when (match.kind) {
                InstagramMatchKind.SEARCH_KEYWORD -> "Instagram closed — blocked search word (${match.matchedRule})"
                InstagramMatchKind.SEARCH_PROFILE,
                InstagramMatchKind.PROFILE_SCREEN -> "Instagram closed — blocked profile (@${match.matchedRule})"
                InstagramMatchKind.PROFILE_DESCRIPTION -> "Instagram closed by Android Guardian"
            }
        }
        closeInstagramCompletely(reason, nowMs)
    }

    private fun closeInstagramCompletely(toastMessage: String, nowMs: Long) {
        if (!closingInstagram.compareAndSet(false, true)) return
        cancelScheduledInstagramInspects()
        lastInstagramCloseMs = nowMs

        val finalized = AtomicBoolean(false)
        fun finalizeClose() {
            if (!finalized.compareAndSet(false, true)) return
            shieldTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            shieldTimeoutRunnable = null
            removeClosingShield()
            performGlobalAction(GLOBAL_ACTION_HOME)
            killInstagramProcess()
            mainHandler.postDelayed({ killInstagramProcess() }, 500L)
            closingInstagram.set(false)
            lastInstagramCloseMs = System.currentTimeMillis()
            Log.i(TAG, "Instagram close finalized (Home + background process kill)")
            showBlockedToast(toastMessage)
        }

        mainHandler.post {
            showClosingShield()
            val timeout = Runnable {
                Log.w(TAG, "Instagram closing shield timeout reached; finalizing close")
                finalizeClose()
            }
            shieldTimeoutRunnable = timeout
            mainHandler.postDelayed(timeout, CLOSING_SHIELD_TIMEOUT_MS)
            performGlobalAction(GLOBAL_ACTION_RECENTS)
            mainHandler.postDelayed(
                { attemptDismissInstagramFromRecents(attempt = 0, swipeAttempt = 0, finalizeClose = ::finalizeClose) },
                RECENTS_INITIAL_DELAY_MS
            )
        }
    }

    private fun attemptDismissInstagramFromRecents(
        attempt: Int,
        swipeAttempt: Int,
        finalizeClose: () -> Unit
    ) {
        val targetMatch = findInstagramCardInRecents()
        if (targetMatch != null) {
            val (cardNode, labelNode) = targetMatch
            val actionPair = findPerTaskDismissAction(cardNode) ?: findPerTaskDismissAction(labelNode)
            if (actionPair != null) {
                val (ownerNode, dismissAction) = actionPair
                if (runCatching { ownerNode.performAction(dismissAction.id) }.getOrDefault(false)) {
                    Log.i(TAG, "Recents dismissal via ACTION_DISMISS on attempt=$attempt")
                    mainHandler.postDelayed({
                        if (findInstagramCardInRecents() == null) {
                            mainHandler.postDelayed({ finalizeClose() }, 80L)
                        } else {
                            val swipe = computeSwipeForCard(cardNode)
                            Log.i(TAG, "ACTION_DISMISS left card visible; falling back to upward swipe")
                            dispatchUpwardSwipe(swipe) {
                                mainHandler.postDelayed({ finalizeClose() }, 240L)
                            }
                        }
                    }, 220L)
                    return
                }
            }

            val swipe = computeSwipeForCard(cardNode)
            Log.i(TAG, "Recents dismissal via upward swipe (attempt=$attempt swipeAttempt=$swipeAttempt)")
            dispatchUpwardSwipe(swipe) {
                mainHandler.postDelayed({
                    if (swipeAttempt == 0 && findInstagramCardInRecents() != null) {
                        Log.i(TAG, "Instagram card still in Recents after swipe; retrying without shield overlay")
                        removeClosingShield()
                        val retrySwipe = computeSwipeForCard(findInstagramCardInRecents()?.first ?: cardNode)
                        dispatchUpwardSwipe(retrySwipe) {
                            mainHandler.postDelayed({ finalizeClose() }, 260L)
                        }
                    } else {
                        finalizeClose()
                    }
                }, 260L)
            }
            return
        }

        if (attempt < 4) {
            mainHandler.postDelayed(
                { attemptDismissInstagramFromRecents(attempt + 1, swipeAttempt, finalizeClose) },
                RECENTS_RETRY_DELAY_MS
            )
            return
        }

        val activePkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        if (activePkg != null && activePkg != selectors.packageName) {
            val dm = resources.displayMetrics
            val screenW = dm.widthPixels.takeIf { it > 0 } ?: 1080
            val screenH = dm.heightPixels.takeIf { it > 0 } ?: 2400
            val fallbackSwipe = RecentsTaskHelper.SwipeLine(
                startX = screenW * 0.50f,
                startY = screenH * 0.60f,
                endX = screenW * 0.50f,
                endY = screenH * 0.06f
            )
            Log.i(TAG, "Recents card not matched by label; dispatching fallback upward swipe")
            dispatchUpwardSwipe(fallbackSwipe) {
                mainHandler.postDelayed({ finalizeClose() }, 240L)
            }
        } else {
            Log.i(TAG, "Recents not active; finalizing Instagram close directly")
            finalizeClose()
        }
    }

    private fun findInstagramCardInRecents(): Pair<AccessibilityNodeInfo, AccessibilityNodeInfo>? {
        val roots = LinkedHashSet<AccessibilityNodeInfo>()
        runCatching { windows }.getOrDefault(emptyList()).forEach { win ->
            if (win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) return@forEach
            val root = win.root ?: return@forEach
            val pkg = root.packageName?.toString()
            if (pkg != selectors.packageName && pkg != packageName && pkg != "android") {
                roots.add(root)
            }
        }
        runCatching { rootInActiveWindow }.getOrNull()?.let { activeRoot ->
            val pkg = activeRoot.packageName?.toString()
            if (pkg != selectors.packageName && pkg != packageName && pkg != "android") {
                roots.add(activeRoot)
            }
        }

        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.takeIf { it > 0 } ?: 1080
        val screenH = dm.heightPixels.takeIf { it > 0 } ?: 2400
        val rect = Rect()

        for (root in roots) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 200) {
                val node = queue.removeFirst()
                visited++
                val textLabel = node.text?.toString()
                val descLabel = node.contentDescription?.toString()
                val matched = RecentsTaskHelper.isTargetAppRecentsLabel(textLabel) ||
                    RecentsTaskHelper.isTargetAppRecentsLabel(descLabel)
                if (matched) {
                    var bestCard = node
                    var cursor: AccessibilityNodeInfo? = node
                    for (depth in 0..4) {
                        val candidate = cursor ?: break
                        candidate.getBoundsInScreen(rect)
                        val resId = candidate.viewIdResourceName?.lowercase().orEmpty()
                        val w = rect.width()
                        val h = rect.height()
                        val isCardId = resId.contains("task_view") ||
                            resId.contains("snapshot") ||
                            resId.contains("task_content") ||
                            resId.contains("task_card")
                        val isCardSized = w >= (screenW * 0.35f) &&
                            w < (screenW * 0.96f) &&
                            h >= (screenH * 0.30f) &&
                            h < (screenH * 0.92f)
                        if ((isCardId && h < (screenH * 0.92f)) || isCardSized) {
                            bestCard = candidate
                        }
                        cursor = candidate.parent
                    }
                    return bestCard to node
                }
                val childCount = node.childCount.coerceAtMost(20)
                for (i in 0 until childCount) {
                    node.getChild(i)?.let { queue.addLast(it) }
                }
            }
        }
        return null
    }

    private fun findPerTaskDismissAction(
        node: AccessibilityNodeInfo
    ): Pair<AccessibilityNodeInfo, AccessibilityNodeInfo.AccessibilityAction>? {
        val ownMatch = findDismissActionInList(node)
        if (ownMatch != null) return node to ownMatch
        val childCount = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(8)
        for (i in 0 until childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val childMatch = findDismissActionInList(child)
            if (childMatch != null) return child to childMatch
        }
        return null
    }

    private fun findDismissActionInList(
        node: AccessibilityNodeInfo
    ): AccessibilityNodeInfo.AccessibilityAction? {
        for (action in node.actionList) {
            if (action.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS.id) {
                return action
            }
            if (RecentsTaskHelper.isPerTaskDismissActionLabel(action.label?.toString())) {
                return action
            }
        }
        return null
    }

    private fun computeSwipeForCard(cardNode: AccessibilityNodeInfo): RecentsTaskHelper.SwipeLine {
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.takeIf { it > 0 } ?: 1080
        val screenH = dm.heightPixels.takeIf { it > 0 } ?: 2400
        val rect = Rect()
        cardNode.getBoundsInScreen(rect)
        if (rect.isEmpty || rect.height() < 100) {
            return RecentsTaskHelper.SwipeLine(
                startX = screenW * 0.50f,
                startY = screenH * 0.60f,
                endX = screenW * 0.50f,
                endY = screenH * 0.06f
            )
        }
        return RecentsTaskHelper.computeUpwardDismissSwipe(
            cardLeft = rect.left,
            cardTop = rect.top,
            cardRight = rect.right,
            cardBottom = rect.bottom,
            screenWidth = screenW,
            screenHeight = screenH
        )
    }

    private fun dispatchUpwardSwipe(
        swipe: RecentsTaskHelper.SwipeLine,
        onFinished: () -> Unit
    ) {
        val path = Path().apply {
            moveTo(swipe.startX, swipe.startY)
            lineTo(swipe.endX, swipe.endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 160L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        onFinished()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        onFinished()
                    }
                },
                mainHandler
            )
        }.getOrDefault(false)
        if (!dispatched) {
            onFinished()
        }
    }

    private fun killInstagramProcess() {
        runCatching {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            am?.killBackgroundProcesses(selectors.packageName)
        }
    }

    private fun showClosingShield() {
        if (closingShieldView != null) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#FF0B0D12"))
        }
        val label = TextView(this).apply {
            text = "Closing Instagram\u2026"
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
        }
        container.addView(
            label,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        runCatching {
            wm.addView(container, params)
            closingShieldView = container
        }
    }

    private fun removeClosingShield() {
        val view = closingShieldView ?: return
        closingShieldView = null
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        runCatching { wm.removeViewImmediate(view) }
    }

    private fun clearClosingState() {
        mainHandler.removeCallbacksAndMessages(null)
        shieldTimeoutRunnable = null
        trailingInstagramInspectRunnable = null
        delayedClickInspectRunnable = null
        removeClosingShield()
        closingInstagram.set(false)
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
        private const val TAG = "GuardianA11y"
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        private const val SETTINGS_PACKAGE = "com.android.settings"
        private const val YT_TITLE_HINT_THROTTLE_MS = 600L
        private const val INSTAGRAM_INSPECT_THROTTLE_MS = 250L
        private const val INSTAGRAM_CLOSE_COOLDOWN_MS = 1_500L
        private const val RECENTS_INITIAL_DELAY_MS = 450L
        private const val RECENTS_RETRY_DELAY_MS = 220L
        private const val CLOSING_SHIELD_TIMEOUT_MS = 3_400L

        private val HANDLE_LIKE_REGEX = Regex("^@?[A-Za-z0-9._]{2,40}$")

        private val INSTAGRAM_SEARCH_VIEW_IDS = setOf(
            "com.instagram.android:id/action_bar_search_edit_text",
            "com.instagram.android:id/search_edit_text",
            "com.instagram.android:id/meta_ai_search_edit_text",
            "com.instagram.android:id/search_box"
        )

        private val INSTAGRAM_NON_SEARCH_EDIT_IDS = setOf(
            "com.instagram.android:id/row_thread_composer_edittext",
            "com.instagram.android:id/layout_comment_thread_edittext",
            "com.instagram.android:id/caption_edit_text"
        )

        private val INSTAGRAM_TOOLBAR_GENERIC_IDS = setOf(
            "com.instagram.android:id/action_bar_title",
            "com.instagram.android:id/action_bar_large_title",
            "com.instagram.android:id/action_bar_large_title_auto_size"
        )

        private val INSTAGRAM_PROFILE_HANDLE_VIEW_IDS = listOf(
            "com.instagram.android:id/row_profile_header_username",
            "com.instagram.android:id/action_bar_title",
            "com.instagram.android:id/action_bar_large_title",
            "com.instagram.android:id/action_bar_large_title_auto_size",
            "com.instagram.android:id/profile_header_full_name_above_vanity",
            "com.instagram.android:id/profile_header_full_name"
        )

        private val INSTAGRAM_PROFILE_BIO_VIEW_IDS = listOf(
            "com.instagram.android:id/profile_header_full_name_above_vanity",
            "com.instagram.android:id/profile_header_full_name",
            "com.instagram.android:id/profile_user_info_compose_view",
            "com.instagram.android:id/profile_header_bio_text",
            "com.instagram.android:id/profile_header_bio",
            "com.instagram.android:id/row_profile_header_bio_text",
            "com.instagram.android:id/row_profile_header_textview_bio",
            "com.instagram.android:id/bio_text",
            "com.instagram.android:id/profile_header_business_category",
            "com.instagram.android:id/profile_header_website",
            "com.instagram.android:id/profile_links_view",
            "com.instagram.android:id/profile_header_pronouns"
        )

        private val INSTAGRAM_PROFILE_CONTEXT_VIEW_IDS = listOf(
            "com.instagram.android:id/profile_action_bar",
            "com.instagram.android:id/profile_header_container",
            "com.instagram.android:id/profile_header_fixed_list",
            "com.instagram.android:id/row_profile_header",
            "com.instagram.android:id/profile_user_info_compose_view",
            "com.instagram.android:id/profile_header_actions_top_row",
            "com.instagram.android:id/profile_header_user_action_follow_button",
            "com.instagram.android:id/profile_tabs_container",
            "com.instagram.android:id/row_profile_header_imageview",
            "com.instagram.android:id/profile_header_follow_button",
            "com.instagram.android:id/row_profile_header_textview_followers_count",
            "com.instagram.android:id/row_profile_header_textview_following_count",
            "com.instagram.android:id/row_profile_header_textview_post_count",
            "com.instagram.android:id/profile_header_familiar_followers_label",
            "com.instagram.android:id/profile_header_familiar_following_label",
            "com.instagram.android:id/profile_header_familiar_post_count_label",
            "com.instagram.android:id/profile_header_bio_text",
            "com.instagram.android:id/profile_header_bio",
            "com.instagram.android:id/profile_header_full_name",
            "com.instagram.android:id/profile_header_full_name_above_vanity",
            "com.instagram.android:id/row_profile_header_username"
        )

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

        private val BROWSER_URL_BAR_ID_BY_PACKAGE = mapOf(
            "com.android.chrome" to "com.android.chrome:id/url_bar",
            "com.chrome.beta" to "com.chrome.beta:id/url_bar",
            "com.chrome.dev" to "com.chrome.dev:id/url_bar",
            "com.chrome.canary" to "com.chrome.canary:id/url_bar",
            "com.brave.browser" to "com.brave.browser:id/url_bar",
            "com.brave.browser_beta" to "com.brave.browser_beta:id/url_bar",
            "com.brave.browser_nightly" to "com.brave.browser_nightly:id/url_bar",
            "com.microsoft.emmx" to "com.microsoft.emmx:id/url_bar",
            "com.vivaldi.browser" to "com.vivaldi.browser:id/url_bar",
            "com.opera.browser" to "com.opera.browser:id/url_field",
            "com.opera.gx" to "com.opera.gx:id/url_field",
            "com.kiwibrowser.browser" to "com.kiwibrowser.browser:id/url_bar",
            "org.cromite.cromite" to "org.cromite.cromite:id/url_bar",
            "org.bromite.bromite" to "org.bromite.bromite:id/url_bar",
            "com.duckduckgo.mobile.android" to "com.duckduckgo.mobile.android:id/omnibarTextInput",
            "com.sec.android.app.sbrowser" to "com.sec.android.app.sbrowser:id/location_bar_edit_text",
            "com.sec.android.app.sbrowser.beta" to "com.sec.android.app.sbrowser.beta:id/location_bar_edit_text",
            "org.mozilla.firefox" to "org.mozilla.firefox:id/mozac_browser_toolbar_url_view",
            "org.mozilla.firefox_beta" to "org.mozilla.firefox_beta:id/mozac_browser_toolbar_url_view",
            "org.mozilla.fenix" to "org.mozilla.fenix:id/mozac_browser_toolbar_url_view",
            "org.mozilla.focus" to "org.mozilla.focus:id/mozac_browser_toolbar_url_view",
            "io.github.forkmaintainers.iceraven" to "io.github.forkmaintainers.iceraven:id/mozac_browser_toolbar_url_view"
        )
    }
}
