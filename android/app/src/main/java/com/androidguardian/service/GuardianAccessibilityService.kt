package com.androidguardian.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Browser
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.androidguardian.alarm.data.MorningFocusLockManager
import com.androidguardian.alarm.service.AlarmPowerMenuGuard
import com.androidguardian.alarm.ui.AlarmRingingActivity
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
    private val sharedReelPass = SharedReelPassPolicy()
    private val blockedPageExit = BlockedPageExitPolicy()
    private var lastTypedSearchClearedAtMs = 0L
    private var lastGoogleAppCheckMs = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val redirectingInstagramHome = AtomicBoolean(false)
    private var closingShieldView: View? = null
    private var bannerPillView: View? = null
    private var bannerPillTimeoutRunnable: Runnable? = null
    private var shieldTimeoutRunnable: Runnable? = null
    private var trailingInstagramInspectRunnable: Runnable? = null
    private var delayedClickInspectRunnable: Runnable? = null
    private var lastSettingsBlockToastMs: Long = 0L
    private var lastBypassBlockToastMs: Long = 0L
    private var lastSettingsWindowClass: String? = null
    private var lastInstagramInspectMs: Long = 0L
    private var lastInstagramRedirectMs: Long = 0L

    private var lastAllowedBrowserPkg: String? = null
    private var lastAllowedBrowserUrl: String? = null
    private var lastAllowedCheckedState: GuardianState? = null
    private var lastAllowedBrowserVideoId: String? = null
    private var lastAllowedMorningLockActive: Boolean = false
    private var lastAllowedPaused: Boolean = false
    private var lastBrowserHintUpdatedAtMs: Long = 0L
    private var lastYtTitleHintAtMs: Long = 0L
    private var lastPowerMenuBlockMs: Long = 0L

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

        val isBrowser = pkg in YouTubeAntiBypassDetector.KNOWN_BROWSER_PACKAGES || pkg in EXTRA_WEBVIEW_BROWSERS
        val isInstaller = pkg in PACKAGE_INSTALLER_PACKAGES
        val isSettings = pkg == SETTINGS_PACKAGE
        val isInstagram = pkg == selectors.packageName
        val isYoutube = pkg == YOUTUBE_PACKAGE
        val powerGuardActive = repository.isAlarmPowerOffGuardActive()

        if (pkg in SEARCH_APP_PACKAGES && checkAndBlockSearchApp(event, pkg)) return

        // This service sees every app's events. Scroll/content events from apps with no rules are by
        // far the most frequent, so drop them before reading any clock, lock or state.
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            !isSettings && !isInstagram && !isYoutube && !isBrowser && !isInstaller &&
            !(powerGuardActive && pkg in SYSTEM_POWER_MENU_PACKAGES)
        ) {
            return
        }

        val state = repository.state.value
        val nowMs = System.currentTimeMillis()
        val nowSec = repository.effectiveNowEpochSec()

        // Scoped Power-Menu Guard: active ONLY while a Guardian Alarm is ringing or challenged
        if (powerGuardActive && pkg in SYSTEM_POWER_MENU_PACKAGES) {
            if (checkAndBlockAlarmPowerMenu(event, pkg, nowMs)) return
        }

        val isPaused = state.isPaused(nowSec)
        val morningLockRemMs = if (isPaused) 0L else repository.morningFocusLockRemainingMs()
        val morningLockActive = morningLockRemMs > 0L

        if (isInstagram && redirectingInstagramHome.get()) return

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (!isInstagram) {
                sharedReelPass.onForegroundPackageChanged(pkg, selectors.packageName, nowMs)
            }
            if (morningLockActive && MorningFocusLockManager.isPackageBlockedByMorningLock(
                    packageName = pkg,
                    bypassAutoBlockedPackages = repository.youtubeBypassScan.value.autoBlockedPackages,
                    lockActive = true
                )
            ) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                showBlockedToast("Morning Focus Lock — ${formatMorningLockRemaining(morningLockRemMs)} left")
                return
            }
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
                if (checkAndBlockPackageInstaller(event, state, nowSec)) return
            } else if (isInstagram) {
                val windowRoot = findInstagramWindowRoot(event)
                if (isInstagramDirectMessageScreen(windowRoot)) {
                    sharedReelPass.onInstagramDirectMessageVisible(nowMs)
                }
                if (!isPaused && checkAndHandleInstagramReelsLimit(windowRoot, state, nowMs, nowSec)) return
                if (!checkAndBlockInstagramContent(event, state, nowMs, immediate = true)) {
                    scheduleInstagramRechecks(350L)
                }
            } else if (isYoutube) {
                lastYtTitleHintAtMs = nowMs
                extractYouTubeTitleHint(event.source ?: rootInActiveWindow)?.let { title ->
                    repository.updateForegroundYoutubeTitleHint(title, nowMs)
                }
            } else if (isBrowser) {
                inspectBrowserUrl(pkg, state, event.source ?: rootInActiveWindow, nowMs, nowSec, morningLockRemMs)
            }
            return
        }

        // Only the power-menu guard let an unrelated app get this far
        if (!isSettings && !isInstagram && !isYoutube && !isBrowser && !isInstaller) return

        if (morningLockActive && (isInstagram || isYoutube || repository.isPackageBlocked(pkg, nowSec))) {
            if (MorningFocusLockManager.isPackageBlockedByMorningLock(
                    packageName = pkg,
                    bypassAutoBlockedPackages = repository.youtubeBypassScan.value.autoBlockedPackages,
                    lockActive = true
                )
            ) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                showBlockedToast("Morning Focus Lock — ${formatMorningLockRemaining(morningLockRemMs)} left")
                return
            }
        }

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                if (isInstagram) {
                    checkAndBlockInstagramContent(event, state, nowMs, immediate = true)
                } else if (isBrowser) {
                    inspectBrowserUrl(pkg, state, rootInActiveWindow, nowMs, nowSec, morningLockRemMs)
                }
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                if (isInstagram) {
                    val windowRoot = findInstagramWindowRoot(event)
                    if (isInstagramDirectMessageScreen(windowRoot)) {
                        sharedReelPass.onInstagramDirectMessageVisible(nowMs)
                    }
                    if (checkClickedInstagramSearchRow(event, state, nowMs)) return
                    scheduleInstagramRechecks(220L, 650L)
                }
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (isSettings) {
                    if (state.isTamperGuardActive(nowSec) && checkAndBlockSettingsTamper(event)) return
                } else if (isInstaller && state.isTamperGuardActive(nowSec)) {
                    if (checkAndBlockPackageInstaller(event, state, nowSec)) return
                } else if (isInstagram) {
                    val windowRoot = findInstagramWindowRoot(event)
                    if (isInstagramDirectMessageScreen(windowRoot)) {
                        sharedReelPass.onInstagramDirectMessageVisible(nowMs)
                    }
                    // Each lookup below is an IPC into Instagram, so share the results within this event.
                    val rootInReels by lazy(LazyThreadSafetyMode.NONE) { isInReelsViewer(windowRoot, null) }
                    val inReels = isReelsContainerSource(event.source) || rootInReels
                    if (!inReels) {
                        sharedReelPass.onLeftReelsViewer()
                    }
                    if (!isPaused && checkAndHandleInstagramReelsLimit(windowRoot, state, nowMs, nowSec, rootInReels)) return
                    if (checkAndBlockInstagramContent(event, state, nowMs, immediate = false)) return
                    if (!isPaused && inReels) {
                        val viewId = event.source?.viewIdResourceName
                        val sig = extractReelSignature(event.source) ?: extractReelSignature(windowRoot)
                        val reelsTabSelected = isInstagramReelsTabSelected(windowRoot)
                        if (sharedReelPass.isScrollCoveredByPass(reelsTabSelected, sig, nowMs)) {
                            return
                        }
                        when (val d = reelsTracker.onScrollEvent(pkg, viewId, sig, nowMs)) {
                            is ReelsDecision.Counted -> {
                                repository.updateReelsWindow(d.countInWindow, d.windowStartedAtEpochSec)
                            }
                            is ReelsDecision.LimitExceeded -> {
                                repository.updateReelsWindow(
                                    d.countInWindow.coerceAtMost(GuardianStateStore.REELS_HARD_LIMIT),
                                    d.windowStartedAtEpochSec
                                )
                                redirectInstagramToHome(
                                    "Instagram Reels limit reached (${GuardianStateStore.REELS_HARD_LIMIT} / 6h)",
                                    popReels = true,
                                    nowMs = nowMs
                                )
                            }
                            ReelsDecision.Ignored -> Unit
                        }
                    }
                } else if (isYoutube) {
                    if (nowMs - lastYtTitleHintAtMs >= YT_TITLE_HINT_THROTTLE_MS) {
                        lastYtTitleHintAtMs = nowMs
                        extractYouTubeTitleHint(event.source ?: rootInActiveWindow)?.let { title ->
                            repository.updateForegroundYoutubeTitleHint(title, nowMs)
                        }
                    }
                } else if (isBrowser) {
                    inspectBrowserUrl(pkg, state, event.source ?: rootInActiveWindow, nowMs, nowSec, morningLockRemMs)
                }
            }
        }
    }

    private fun checkAndBlockAlarmPowerMenu(
        event: AccessibilityEvent,
        pkg: String,
        nowMs: Long
    ): Boolean {
        val texts = collectShallowSettingsTexts(event)
        val matched = AlarmPowerMenuGuard.isPowerMenuWindow(
            packageName = pkg,
            className = event.className?.toString(),
            visibleTexts = texts
        )
        if (!matched) return false

        performGlobalAction(GLOBAL_ACTION_BACK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        }
        val activeRt = repository.alarmSnapshot.value.activeRuntime
        if (activeRt != null && activeRt.isRingingOrChallenged()) {
            val restoreIntent = Intent(this, AlarmRingingActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                putExtra(AlarmRingingActivity.EXTRA_ALARM_ID, activeRt.alarmId)
                putExtra(AlarmRingingActivity.EXTRA_ALARM_INSTANCE_ID, activeRt.alarmInstanceId)
            }
            runCatching { startActivity(restoreIntent) }
        }
        if (nowMs - lastPowerMenuBlockMs >= 2_000L) {
            lastPowerMenuBlockMs = nowMs
            Toast.makeText(
                this,
                "Power menu blocked while Guardian Alarm is active.",
                Toast.LENGTH_SHORT
            ).show()
        }
        return true
    }

    private fun formatMorningLockRemaining(remMs: Long): String {
        val totalSecs = (remMs / 1000L).coerceAtLeast(0L)
        val mins = totalSecs / 60L
        val secs = totalSecs % 60L
        return "${mins}m ${secs}s"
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

    private fun checkAndBlockPackageInstaller(
        event: AccessibilityEvent,
        state: GuardianState,
        nowSec: Long
    ): Boolean {
        val texts = collectShallowSettingsTexts(event).map { it.lowercase() }
        val joined = texts.joinToString(" ")
        if (joined.contains("android guardian") && (joined.contains("uninstall") || joined.contains("remove"))) {
            performGlobalAction(GLOBAL_ACTION_HOME)
            showBlockedToast("Uninstall protected by Android Guardian")
            return true
        }
        if (state.youtubeGuardEnabled && !state.isPaused(nowSec)) {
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

    /** Home-screen search bars and the Google app, which search the web without a browser address bar. */
    private fun checkAndBlockSearchApp(event: AccessibilityEvent, pkg: String): Boolean {
        val typing = event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        val words = if (typing) {
            event.text.joinToString(" ")
        } else {
            val nowMs = SystemClock.elapsedRealtime()
            if (pkg != GOOGLE_APP_PACKAGE || nowMs - lastGoogleAppCheckMs < GOOGLE_APP_CHECK_INTERVAL_MS) return false
            lastGoogleAppCheckMs = nowMs
            runCatching {
                rootInActiveWindow?.findAccessibilityNodeInfosByViewId(GOOGLE_APP_RESULTS_QUERY_ID)
                    ?.firstOrNull()?.text?.toString()
            }.getOrNull() ?: return false
        }
        if (!InstagramViewerSearchBlocker.isBlockedSearch(words)) return false
        performGlobalAction(if (typing) GLOBAL_ACTION_HOME else GLOBAL_ACTION_BACK)
        showBlockedToast(BLOCKED_SEARCH_MESSAGE)
        return true
    }

    private fun inspectBrowserUrl(
        pkg: String,
        state: GuardianState,
        root: AccessibilityNodeInfo?,
        nowMs: Long,
        nowSec: Long,
        morningLockRemMs: Long
    ) {
        if (root == null) return
        val urlText = findBrowserUrlText(pkg, root) ?: return
        val isPaused = state.isPaused(nowSec)
        val morningLockActive = !isPaused && morningLockRemMs > 0L

        // Fast memoized exit while scrolling an already-verified allowed page
        if (pkg == lastAllowedBrowserPkg &&
            urlText == lastAllowedBrowserUrl &&
            hasSameBrowserRules(state, lastAllowedCheckedState) &&
            morningLockActive == lastAllowedMorningLockActive &&
            isPaused == lastAllowedPaused
        ) {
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

        // Post-wakeup Morning Focus Lock: block Instagram & YouTube URLs/proxies unconditionally for 30 min
        if (morningLockActive && (
                MorningFocusLockManager.isHostOrUrlBlockedByMorningLock(urlText, true) ||
                    runCatching { isYtProxyUrl(urlText) }.getOrDefault(false)
                )
        ) {
            leaveBlockedPage(pkg, urlLower, nowMs)
            showBlockedToast("Morning Focus Lock — ${formatMorningLockRemaining(morningLockRemMs)} left")
            return
        }

        // Block extension management pages during active tamper guard
        if (state.isTamperGuardActive(nowSec) && BLOCKED_BROWSER_INTERNAL_URLS.any { urlLower.startsWith(it) }) {
            leaveBlockedPage(pkg, urlLower, nowMs)
            showBlockedToast("Browser extensions protected by Android Guardian")
            return
        }

        // Layer 5: Immediate block for Invidious / Piped / downloader proxy URLs
        if (state.youtubeGuardEnabled && !isPaused && runCatching { isYtProxyUrl(urlText) }.getOrDefault(false)) {
            leaveBlockedPage(pkg, urlLower, nowMs)
            showBlockedToast("Blocked YouTube proxy/downloader site")
            return
        }

        // Enforce blocked domains, user URL paths, and hidden baseline URL paths
        val candidateHost = extractHostFromUrlText(urlLower)
        val matchedDomain = candidateHost?.let { host ->
            state.blockedDomains.firstOrNull { d ->
                runCatching { domainMatchesRule(host, d) }.getOrDefault(false)
            }
        }
        if (matchedDomain != null) {
            leaveBlockedPage(pkg, urlLower, nowMs)
            showBlockedToast(
                if (matchedDomain in state.hiddenDomains) "Site blocked by Android Guardian" else "Blocked domain: $candidateHost"
            )
            return
        }

        // Built-in adult-site rules: always on, like the CleanBrowsing DNS filter they back up
        if (candidateHost != null &&
            AdultSiteBlocker.evaluateHost(candidateHost, AdultSiteBlocker.index(this)) != null
        ) {
            leaveBlockedPage(pkg, urlLower, nowMs)
            showBlockedToast("Adult site blocked by Android Guardian")
            return
        }

        if (InstagramViewerSearchBlocker.isBlockedSearch(urlText)) {
            if (InstagramViewerSearchBlocker.searchQueryOf(urlText) != null) {
                leaveBlockedPage(pkg, urlLower, nowMs)
            } else {
                clearTypedSearch(pkg, nowMs)
            }
            showBlockedToast(BLOCKED_SEARCH_MESSAGE)
            return
        }

        val allUrlRules = if (state.blockedUrlPaths.isEmpty()) {
            hiddenDefaultUrlPaths
        } else {
            state.blockedUrlPaths + hiddenDefaultUrlPaths
        }
        if (allUrlRules.any { rule -> runCatching { urlMatchesPath(urlText, rule) }.getOrDefault(false) }) {
            leaveBlockedPage(pkg, urlLower, nowMs)
            showBlockedToast("Blocked URL path")
            return
        }

        val igBrowserHit = InstagramContentBlocker.evaluateBrowserInstagramUrl(
            urlText = urlText,
            blockedProfiles = state.instagramBlockedProfiles,
            blockedKeywords = state.instagramBlockedKeywords
        )
        if (igBrowserHit != null) {
            leaveBlockedPage(pkg, urlLower, nowMs)
            showBlockedToast(if (igBrowserHit.isHidden) "Blocked URL" else "Blocked Instagram content")
            return
        }

        val videoId = runCatching { extractYtVideoId(urlText) }.getOrNull()
        lastAllowedBrowserPkg = pkg
        lastAllowedBrowserUrl = urlText
        lastAllowedCheckedState = state
        lastAllowedBrowserVideoId = videoId
        lastAllowedMorningLockActive = morningLockActive
        lastAllowedPaused = isPaused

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

    private fun leaveBlockedPage(pkg: String, urlLower: String, nowMs: Long) {
        lastAllowedBrowserUrl = null
        val page = extractHostFromUrlText(urlLower) ?: urlLower
        when (blockedPageExit.onBlocked(pkg, page, nowMs)) {
            BlockedPageExit.WAIT -> return
            BlockedPageExit.REPLACE -> if (openSafeBrowserPage(pkg)) return
            BlockedPageExit.LEAVE -> Unit
        }
        if (!performGlobalAction(GLOBAL_ACTION_BACK)) {
            performGlobalAction(GLOBAL_ACTION_HOME)
        }
    }

    /** BACK would only close the keyboard while words are still being typed, so open a safe page instead. */
    private fun clearTypedSearch(pkg: String, nowMs: Long) {
        lastAllowedBrowserUrl = null
        if (nowMs - lastTypedSearchClearedAtMs in 0L until BlockedPageExitPolicy.REPLACE_SETTLE_MS) return
        lastTypedSearchClearedAtMs = nowMs
        if (!openSafeBrowserPage(pkg)) performGlobalAction(GLOBAL_ACTION_HOME)
    }

    private fun openSafeBrowserPage(pkg: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(SAFE_BROWSER_PAGE)).apply {
            setPackage(pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // Lets browsers reuse one tab for this app instead of adding a tab each time
            putExtra(Browser.EXTRA_APPLICATION_ID, packageName)
        }
        return runCatching { startActivity(intent) }
            .onFailure { Log.w(TAG, "Could not open a safe page in $pkg", it) }
            .isSuccess
    }

    /** Budget ticks and Reel counts replace the state object every second without touching any URL rule. */
    private fun hasSameBrowserRules(a: GuardianState, b: GuardianState?): Boolean =
        a === b || (
            b != null &&
                a.blockedDomains == b.blockedDomains &&
                a.blockedUrlPaths == b.blockedUrlPaths &&
                a.instagramBlockedKeywords == b.instagramBlockedKeywords &&
                a.instagramBlockedProfiles == b.instagramBlockedProfiles &&
                a.youtubeGuardEnabled == b.youtubeGuardEnabled &&
                a.setupCompleted == b.setupCompleted
            )

    private fun extractHostFromUrlText(urlLower: String): String? {
        if (urlLower.isEmpty() || urlLower.any { it.isWhitespace() }) return null
        val noScheme = urlLower.substringAfter("://", urlLower)
        val authority = noScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringAfterLast('@').substringBefore(':').trimEnd('.')
        return host.takeIf { it.contains('.') }
    }

    private fun findBrowserUrlText(pkg: String, root: AccessibilityNodeInfo): String? {
        // Most other browsers are Chromium builds that keep Chromium's own id
        val urlBarId = BROWSER_URL_BAR_ID_BY_PACKAGE[pkg] ?: "$pkg:id/url_bar"
        val nodes = runCatching { root.findAccessibilityNodeInfosByViewId(urlBarId) }.getOrNull()
        val text = nodes?.firstOrNull()?.text?.toString()?.trim()
        if (!text.isNullOrEmpty()) return text
        if (urlBarId.endsWith(MOZILLA_URL_VIEW_SUFFIX)) {
            findMozillaComposeUrlText(pkg, root)?.let { return it }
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

    /**
     * Current Firefox versions draw the toolbar with Compose: the address is the description of a
     * tagged node ("example.com/page. Search or enter address"), or the focused field while typing.
     */
    private fun findMozillaComposeUrlText(pkg: String, root: AccessibilityNodeInfo): String? {
        val focused = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        if (focused?.viewIdResourceName == MOZILLA_COMPOSE_TYPING_TAG) {
            return focused.text?.toString()?.trim()?.ifEmpty { null }
        }
        val toolbar = runCatching {
            root.findAccessibilityNodeInfosByViewId("$pkg:id/composable_toolbar")
        }.getOrNull()?.firstOrNull() ?: return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(toolbar)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_TOOLBAR_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.viewIdResourceName == MOZILLA_COMPOSE_URL_TAG) {
                return node.contentDescription?.toString()?.substringBefore(". ")?.trim()?.ifEmpty { null }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it) }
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
        val nowMs = System.currentTimeMillis()
        if (redirectingInstagramHome.get() || (nowMs - lastInstagramRedirectMs < INSTAGRAM_REDIRECT_COOLDOWN_MS)) return
        val windowRoot = findInstagramWindowRoot(null) ?: return
        if (!state.isPaused(nowSec) && checkAndHandleInstagramReelsLimit(windowRoot, state, nowMs, nowSec)) return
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

    private fun checkClickedInstagramSearchRow(
        event: AccessibilityEvent,
        state: GuardianState,
        nowMs: Long
    ): Boolean {
        if (redirectingInstagramHome.get() || (nowMs - lastInstagramRedirectMs < INSTAGRAM_REDIRECT_COOLDOWN_MS)) {
            return true
        }
        val src = event.source
        val directId = runCatching { src?.viewIdResourceName }.getOrNull()
        if (directId == "com.instagram.android:id/dismiss_button") return false

        var cursor: AccessibilityNodeInfo? = src
        var rowNode: AccessibilityNodeInfo? = null
        var hops = 0
        while (cursor != null && hops < 5) {
            val viewId = runCatching { cursor.viewIdResourceName }.getOrNull()
            if (viewId != null && viewId.startsWith("com.instagram.android:id/row_search_")) {
                rowNode = cursor
                break
            }
            cursor = runCatching { cursor.parent }.getOrNull()
            hops++
        }
        if (rowNode == null && src != null && directId.isNullOrEmpty()) {
            val rect = Rect()
            runCatching { src.getBoundsInScreen(rect) }
            val maxRowH = ((resources.displayMetrics.heightPixels.takeIf { it > 0 } ?: 2400) * 0.15f).toInt()
            if (rect.isEmpty || rect.height() <= maxRowH) {
                val queue = ArrayDeque<AccessibilityNodeInfo>()
                queue.add(src)
                var visited = 0
                while (queue.isNotEmpty() && visited < 20) {
                    val n = queue.removeFirst()
                    visited++
                    val vid = runCatching { n.viewIdResourceName }.getOrNull()
                    if (vid != null &&
                        (vid.startsWith("com.instagram.android:id/row_search_") ||
                            vid == "com.instagram.android:id/search_keyword_title")
                    ) {
                        rowNode = src
                        break
                    }
                    val count = runCatching { n.childCount }.getOrDefault(0).coerceAtMost(8)
                    for (i in 0 until count) {
                        runCatching { n.getChild(i) }.getOrNull()?.let { queue.addLast(it) }
                    }
                }
            }
        }
        val targetRow = rowNode ?: return false

        val rowTexts = LinkedHashSet<String>()
        collectSubtreeTexts(targetRow, rowTexts)
        event.text?.forEach { cs ->
            val s = cs?.toString()?.trim()
            if (!s.isNullOrEmpty() && s.length >= 2) rowTexts.add(s)
        }
        if (rowTexts.isEmpty()) return false

        for (txt in rowTexts) {
            val hit = InstagramContentBlocker.evaluateSearchInput(
                queryText = txt,
                blockedKeywords = state.instagramBlockedKeywords,
                blockedProfiles = state.instagramBlockedProfiles
            )
            if (hit != null) {
                triggerInstagramRedirect(hit, nowMs)
                return true
            }
        }
        val profileHit = InstagramContentBlocker.evaluateProfileScreen(
            candidateHandles = rowTexts.toList(),
            blockedProfiles = state.instagramBlockedProfiles,
            profileTexts = emptyList(),
            blockedKeywords = state.instagramBlockedKeywords
        )
        if (profileHit != null) {
            triggerInstagramRedirect(profileHit, nowMs)
            return true
        }
        return false
    }

    private fun checkAndHandleInstagramReelsLimit(
        windowRoot: AccessibilityNodeInfo?,
        state: GuardianState,
        nowMs: Long,
        nowSec: Long,
        inReelsViewer: Boolean = isInReelsViewer(windowRoot, null)
    ): Boolean {
        if (windowRoot == null) return false
        if (!inReelsViewer) return false
        val reelsTabSelected = isInstagramReelsTabSelected(windowRoot)
        val currentSig = extractReelSignature(windowRoot)
        // Allow watching a single shared Reel opened via external link (e.g. WhatsApp)
        // or from an Instagram Direct Message, even when the 22/6h Reels cap is reached.
        if (sharedReelPass.shouldAllowReelsViewer(reelsTabSelected, currentSig, nowMs)) {
            return false
        }
        if (!state.reelsStatusAt(nowSec).limitReached) return false
        if (redirectingInstagramHome.get() || (nowMs - lastInstagramRedirectMs < INSTAGRAM_REDIRECT_COOLDOWN_MS)) {
            return true
        }
        Log.i(
            TAG,
            "Instagram Reels limit reached (${GuardianStateStore.REELS_HARD_LIMIT}/6h); returning to Instagram Home"
        )
        redirectInstagramToHome(
            "Instagram Reels limit reached (${GuardianStateStore.REELS_HARD_LIMIT} / 6h)",
            popReels = true,
            nowMs = nowMs
        )
        return true
    }

    private fun isInstagramReelsTabSelected(windowRoot: AccessibilityNodeInfo?): Boolean {
        if (windowRoot == null) return false
        val reelsTab = findInstagramReelsTab(windowRoot) ?: return false
        return isInstagramTabSelected(reelsTab)
    }

    private fun isInstagramDirectMessageScreen(windowRoot: AccessibilityNodeInfo?): Boolean {
        if (windowRoot == null) return false
        for (dmId in INSTAGRAM_DM_VIEW_IDS) {
            val nodes = runCatching { windowRoot.findAccessibilityNodeInfosByViewId(dmId) }.getOrNull() ?: continue
            if (nodes.any { isVisibleOnScreen(it) }) return true
        }
        return false
    }

    private fun isReelsContainerSource(source: AccessibilityNodeInfo?): Boolean {
        val srcId = runCatching { source?.viewIdResourceName }.getOrNull()
        return source != null && srcId != null && srcId in selectors.containerViewIds && isVisibleOnScreen(source)
    }

    private fun isInReelsViewer(
        windowRoot: AccessibilityNodeInfo?,
        source: AccessibilityNodeInfo?
    ): Boolean {
        if (isReelsContainerSource(source)) return true
        if (windowRoot == null) return false

        val screenH = resources.displayMetrics.heightPixels.takeIf { it > 0 } ?: 2400
        val minContainerH = (screenH * 0.40f).toInt()
        val rect = Rect()
        for (containerId in selectors.containerViewIds) {
            val nodes = runCatching { windowRoot.findAccessibilityNodeInfosByViewId(containerId) }.getOrNull() ?: continue
            for (node in nodes) {
                if (!isVisibleOnScreen(node)) continue
                runCatching { node.getBoundsInScreen(rect) }
                if (rect.isEmpty || rect.height() >= minContainerH) {
                    return true
                }
            }
        }

        val reelsTab = findInstagramReelsTab(windowRoot)
        if (reelsTab != null && isInstagramTabSelected(reelsTab)) {
            return true
        }
        return false
    }

    private fun checkAndBlockInstagramContent(
        event: AccessibilityEvent,
        state: GuardianState,
        nowMs: Long,
        immediate: Boolean
    ): Boolean {
        val blockedKeywords = state.instagramBlockedKeywords
        val blockedProfiles = state.instagramBlockedProfiles

        if (redirectingInstagramHome.get() || (nowMs - lastInstagramRedirectMs < INSTAGRAM_REDIRECT_COOLDOWN_MS)) return true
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
                        triggerInstagramRedirect(hit, nowMs)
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
                if (!isVisibleOnScreen(node)) continue
                searchBarPresent = true
                extractNonHintEditText(node)?.let { searchQueries.add(it) }
            }
        }
        if (collectVisibleSearchInputs(windowRoot, searchQueries)) {
            searchBarPresent = true
        }
        for (query in searchQueries) {
            val hit = InstagramContentBlocker.evaluateSearchInput(query, blockedKeywords, blockedProfiles)
            if (hit != null) {
                triggerInstagramRedirect(hit, nowMs)
                return true
            }
        }

        // 3. Profile screen handle, display name, and bio/description check
        val profileContext = hasInstagramProfileContext(windowRoot, searchBarPresent)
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
            triggerInstagramRedirect(hit, nowMs)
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

    private fun hasInstagramProfileContext(
        root: AccessibilityNodeInfo,
        searchBarPresent: Boolean = false
    ): Boolean {
        val mainFeedBar = runCatching {
            root.findAccessibilityNodeInfosByViewId("com.instagram.android:id/main_feed_action_bar")
        }.getOrNull()
        if (mainFeedBar != null && mainFeedBar.any { isVisibleOnScreen(it) }) {
            return false
        }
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
            val viewId = runCatching { node.viewIdResourceName }.getOrNull().orEmpty()
            if (viewId.startsWith("com.instagram.android:id/row_search_") ||
                viewId.startsWith("com.instagram.android:id/row_feed_")
            ) {
                continue
            }
            runCatching { node.getBoundsInScreen(rect) }
            if (!rect.isEmpty && (rect.right <= 0 || rect.left >= screenW)) continue

            if (viewId.contains("profile_header", ignoreCase = true) ||
                viewId.contains("profile_bio", ignoreCase = true) ||
                viewId.contains("profile_user_info", ignoreCase = true)
            ) {
                return true
            }
            if (searchBarPresent) {
                val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(30)
                for (i in 0 until count) {
                    runCatching { node.getChild(i) }.getOrNull()?.let { queue.addLast(it) }
                }
                continue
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
                    viewId.startsWith("com.instagram.android:id/row_search_keyword_") ||
                    viewId.startsWith("com.instagram.android:id/row_feed_"))) ||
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

    private fun triggerInstagramRedirect(match: InstagramBlockMatch, nowMs: Long) {
        cancelScheduledInstagramInspects()
        if (match.isHidden) {
            Log.i(TAG, "Instagram block triggered: kind=${match.kind} (hidden rule)")
        } else {
            Log.i(TAG, "Instagram block triggered: kind=${match.kind} rule=${match.matchedRule}")
        }
        val reason = if (match.isHidden) {
            "Returned to Instagram Home"
        } else {
            when (match.kind) {
                InstagramMatchKind.SEARCH_KEYWORD ->
                    "Returned to Instagram Home — blocked search word (${match.matchedRule})"
                InstagramMatchKind.SEARCH_PROFILE,
                InstagramMatchKind.PROFILE_SCREEN ->
                    "Returned to Instagram Home — blocked profile (@${match.matchedRule})"
                InstagramMatchKind.PROFILE_DESCRIPTION ->
                    "Returned to Instagram Home"
            }
        }
        redirectInstagramToHome(reason, popReels = false, nowMs = nowMs)
    }

    private fun redirectInstagramToHome(
        bannerMessage: String,
        popReels: Boolean,
        nowMs: Long
    ) {
        if (!redirectingInstagramHome.compareAndSet(false, true)) return
        cancelScheduledInstagramInspects()
        lastInstagramRedirectMs = nowMs

        val finalized = AtomicBoolean(false)
        fun finalizeRedirect() {
            if (!finalized.compareAndSet(false, true)) return
            shieldTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            shieldTimeoutRunnable = null
            removeClosingShield()
            redirectingInstagramHome.set(false)
            lastInstagramRedirectMs = System.currentTimeMillis()
            Log.i(TAG, "Instagram redirect finalized (popReels=$popReels)")
            showTransientBannerPill(bannerMessage)
            showBlockedToast(bannerMessage)
        }

        mainHandler.post {
            showClosingShield("Returning to Instagram Home\u2026")
            val timeout = Runnable {
                Log.w(TAG, "Instagram redirect shield timeout reached; finalizing")
                finalizeRedirect()
            }
            shieldTimeoutRunnable = timeout
            mainHandler.postDelayed(timeout, REDIRECT_SHIELD_TIMEOUT_MS)
            stepNavigateInstagramHome(attempt = 0, popReels = popReels, finalizeRedirect = ::finalizeRedirect)
        }
    }

    private fun stepNavigateInstagramHome(
        attempt: Int,
        popReels: Boolean,
        finalizeRedirect: () -> Unit
    ) {
        val state = repository.state.value
        val windowRoot = findInstagramWindowRoot(null)
        val inInstagram = windowRoot != null

        var hasVisibleSearchInput = false
        var hasBlockedSearchText = false
        var inProfileScreen = false
        var hasBlockedProfile = false
        var inReelsViewer = false
        var homeTabNode: AccessibilityNodeInfo? = null
        var backButtonNode: AccessibilityNodeInfo? = null

        if (windowRoot != null) {
            val queries = LinkedHashSet<String>()
            for (searchId in INSTAGRAM_SEARCH_VIEW_IDS) {
                val nodes = runCatching { windowRoot.findAccessibilityNodeInfosByViewId(searchId) }.getOrNull() ?: continue
                for (node in nodes) {
                    if (!isVisibleOnScreen(node)) continue
                    hasVisibleSearchInput = true
                    extractNonHintEditText(node)?.let { queries.add(it) }
                }
            }
            if (collectVisibleSearchInputs(windowRoot, queries)) {
                hasVisibleSearchInput = true
            }
            for (q in queries) {
                if (InstagramContentBlocker.evaluateSearchInput(
                        q,
                        state.instagramBlockedKeywords,
                        state.instagramBlockedProfiles
                    ) != null
                ) {
                    hasBlockedSearchText = true
                    break
                }
            }
            if (hasBlockedSearchText) {
                clearVisibleSearchInputs(windowRoot)
            }

            inProfileScreen = hasInstagramProfileContext(windowRoot, hasVisibleSearchInput)
            if (inProfileScreen) {
                val handles = LinkedHashSet<String>()
                for (viewId in INSTAGRAM_PROFILE_HANDLE_VIEW_IDS) {
                    val nodes = runCatching { windowRoot.findAccessibilityNodeInfosByViewId(viewId) }.getOrNull() ?: continue
                    for (node in nodes) {
                        if (!isVisibleOnScreen(node)) continue
                        runCatching { node.text?.toString()?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { handles.add(it) }
                        runCatching { node.contentDescription?.toString()?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { handles.add(it) }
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
                if (handles.isEmpty()) {
                    collectFallbackProfileHandles(windowRoot, handles)
                }
                hasBlockedProfile = InstagramContentBlocker.evaluateProfileScreen(
                    candidateHandles = handles.toList(),
                    blockedProfiles = state.instagramBlockedProfiles,
                    profileTexts = profileTexts.toList(),
                    blockedKeywords = state.instagramBlockedKeywords
                ) != null
            }

            inReelsViewer = isInReelsViewer(windowRoot, null)
            homeTabNode = findInstagramHomeTab(windowRoot)
            backButtonNode = findInstagramBackButton(windowRoot)
        }

        val hasBlockedContent = hasBlockedSearchText || hasBlockedProfile
        val isHomeTabSelected = homeTabNode?.let { isInstagramTabSelected(it) } == true
        val snapshot = InstagramScreenSnapshot(
            inInstagram = inInstagram,
            hasBlockedContent = hasBlockedContent,
            hasVisibleSearchInput = hasVisibleSearchInput,
            hasBlockedSearchText = hasBlockedSearchText,
            inProfileScreen = inProfileScreen,
            inReelsViewer = inReelsViewer,
            hasHomeTab = homeTabNode != null,
            isHomeTabSelected = isHomeTabSelected,
            hasBackButton = backButtonNode != null,
            imeVisible = isImeWindowVisible()
        )

        val action = if (attempt >= MAX_REDIRECT_ATTEMPTS) {
            if (hasBlockedContent || (popReels && inReelsViewer)) {
                InstagramNavAction.FALLBACK_ANDROID_HOME
            } else {
                InstagramNavAction.DONE
            }
        } else {
            InstagramHomeNavHelper.decideNextHomeNavAction(snapshot, attempt, popReels)
        }

        Log.i(
            TAG,
            "Instagram home-nav attempt=$attempt action=$action inIg=$inInstagram " +
                "homeTab=${homeTabNode != null} homeSel=$isHomeTabSelected back=${backButtonNode != null} " +
                "search=$hasVisibleSearchInput profile=$inProfileScreen reels=$inReelsViewer"
        )

        when (action) {
            InstagramNavAction.DONE -> finalizeRedirect()
            InstagramNavAction.CLEAR_SEARCH -> {
                clearVisibleSearchInputs(windowRoot)
                mainHandler.postDelayed(
                    { stepNavigateInstagramHome(attempt + 1, popReels, finalizeRedirect) },
                    REDIRECT_STEP_DELAY_MS
                )
            }
            InstagramNavAction.CLICK_BACK -> {
                val clicked = backButtonNode != null && clickNodeOrTap(backButtonNode)
                if (!clicked) {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
                mainHandler.postDelayed(
                    { stepNavigateInstagramHome(attempt + 1, popReels, finalizeRedirect) },
                    REDIRECT_STEP_DELAY_MS
                )
            }
            InstagramNavAction.CLICK_HOME_TAB -> {
                val clicked = homeTabNode != null && clickNodeOrTap(homeTabNode)
                if (!clicked) {
                    launchInstagramMainFeed()
                }
                mainHandler.postDelayed(
                    { stepNavigateInstagramHome(attempt + 1, popReels, finalizeRedirect) },
                    if (clicked) REDIRECT_STEP_DELAY_MS else 280L
                )
            }
            InstagramNavAction.GLOBAL_BACK -> {
                performGlobalAction(GLOBAL_ACTION_BACK)
                mainHandler.postDelayed(
                    { stepNavigateInstagramHome(attempt + 1, popReels, finalizeRedirect) },
                    REDIRECT_STEP_DELAY_MS
                )
            }
            InstagramNavAction.LAUNCH_MAINFEED_INTENT -> {
                launchInstagramMainFeed()
                mainHandler.postDelayed(
                    { stepNavigateInstagramHome(attempt + 1, popReels, finalizeRedirect) },
                    280L
                )
            }
            InstagramNavAction.FALLBACK_ANDROID_HOME -> {
                performGlobalAction(GLOBAL_ACTION_HOME)
                finalizeRedirect()
            }
        }
    }

    private fun clearVisibleSearchInputs(windowRoot: AccessibilityNodeInfo?) {
        if (windowRoot == null) return
        val searchNodes = LinkedHashSet<AccessibilityNodeInfo>()
        for (searchId in INSTAGRAM_SEARCH_VIEW_IDS) {
            val nodes = runCatching { windowRoot.findAccessibilityNodeInfosByViewId(searchId) }.getOrNull() ?: continue
            for (node in nodes) {
                if (isVisibleOnScreen(node)) searchNodes.add(node)
            }
        }
        val screenW = resources.displayMetrics.widthPixels.takeIf { it > 0 } ?: 1080
        val screenH = resources.displayMetrics.heightPixels.takeIf { it > 0 } ?: 2400
        val maxSearchBottom = (screenH * 0.22f).toInt()
        val rect = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(windowRoot)
        var visited = 0
        var clearBtn: AccessibilityNodeInfo? = null
        while (queue.isNotEmpty() && visited < 150) {
            val node = queue.removeFirst()
            visited++
            if (!runCatching { node.isVisibleToUser }.getOrDefault(false)) continue
            runCatching { node.getBoundsInScreen(rect) }
            if (!rect.isEmpty) {
                if (rect.right <= 0 || rect.left >= screenW) continue
                if (rect.top > maxSearchBottom) continue
            }
            val viewId = runCatching { node.viewIdResourceName }.getOrNull()
            val cls = runCatching { node.className?.toString() }.getOrNull().orEmpty()
            val isEditable = runCatching { node.isEditable }.getOrDefault(false)
            if (viewId !in INSTAGRAM_NON_SEARCH_EDIT_IDS &&
                (viewId in INSTAGRAM_SEARCH_VIEW_IDS ||
                    (isEditable && cls.contains("EditText", ignoreCase = true)))
            ) {
                searchNodes.add(node)
            }
            if (clearBtn == null && runCatching { node.isClickable }.getOrDefault(false)) {
                val txt = runCatching { node.text?.toString() }.getOrNull()
                val desc = runCatching { node.contentDescription?.toString() }.getOrNull()
                if ((viewId != null && viewId.contains("clear", ignoreCase = true)) ||
                    InstagramHomeNavHelper.isClearSearchLabel(desc) ||
                    InstagramHomeNavHelper.isClearSearchLabel(txt)
                ) {
                    clearBtn = node
                }
            }
            val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(20)
            for (i in 0 until count) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.addLast(it) }
            }
        }

        var hadText = false
        for (editNode in searchNodes) {
            if (extractNonHintEditText(editNode) != null) {
                hadText = true
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                }
                runCatching { editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }
            }
        }
        if (hadText && clearBtn != null) {
            runCatching { clearBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
        }
    }

    private fun findInstagramHomeTab(windowRoot: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (tabId in INSTAGRAM_HOME_TAB_IDS) {
            val nodes = runCatching { windowRoot.findAccessibilityNodeInfosByViewId(tabId) }.getOrNull() ?: continue
            val visible = nodes.firstOrNull { isVisibleOnScreen(it) }
            if (visible != null) return visible
        }
        val screenW = resources.displayMetrics.widthPixels.takeIf { it > 0 } ?: 1080
        val screenH = resources.displayMetrics.heightPixels.takeIf { it > 0 } ?: 2400
        val bottomThreshold = (screenH * 0.85f).toInt()
        val rect = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(windowRoot)
        var visited = 0
        while (queue.isNotEmpty() && visited < 300) {
            val node = queue.removeFirst()
            visited++
            if (!runCatching { node.isVisibleToUser }.getOrDefault(false)) continue
            runCatching { node.getBoundsInScreen(rect) }
            if (!rect.isEmpty && (rect.right <= 0 || rect.left >= screenW)) continue
            if (rect.isEmpty || rect.top >= bottomThreshold) {
                val txt = runCatching { node.text?.toString() }.getOrNull()
                val desc = runCatching { node.contentDescription?.toString() }.getOrNull()
                if (InstagramHomeNavHelper.isHomeTabLabel(desc) ||
                    InstagramHomeNavHelper.isHomeTabLabel(txt)
                ) {
                    return clickableOrParent(node)
                }
            }
            val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(25)
            for (i in 0 until count) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.addLast(it) }
            }
        }
        return null
    }

    private fun findInstagramReelsTab(windowRoot: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (tabId in INSTAGRAM_REELS_TAB_IDS) {
            val nodes = runCatching { windowRoot.findAccessibilityNodeInfosByViewId(tabId) }.getOrNull() ?: continue
            val visible = nodes.firstOrNull { isVisibleOnScreen(it) }
            if (visible != null) return visible
        }
        val screenW = resources.displayMetrics.widthPixels.takeIf { it > 0 } ?: 1080
        val screenH = resources.displayMetrics.heightPixels.takeIf { it > 0 } ?: 2400
        val bottomThreshold = (screenH * 0.85f).toInt()
        val rect = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(windowRoot)
        var visited = 0
        while (queue.isNotEmpty() && visited < 300) {
            val node = queue.removeFirst()
            visited++
            if (!runCatching { node.isVisibleToUser }.getOrDefault(false)) continue
            runCatching { node.getBoundsInScreen(rect) }
            if (!rect.isEmpty && (rect.right <= 0 || rect.left >= screenW)) continue
            if (rect.isEmpty || rect.top >= bottomThreshold) {
                val txt = runCatching { node.text?.toString() }.getOrNull()
                val desc = runCatching { node.contentDescription?.toString() }.getOrNull()
                if (InstagramHomeNavHelper.isReelsTabLabel(desc) ||
                    InstagramHomeNavHelper.isReelsTabLabel(txt)
                ) {
                    return clickableOrParent(node)
                }
            }
            val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(25)
            for (i in 0 until count) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.addLast(it) }
            }
        }
        return null
    }

    private fun findInstagramBackButton(windowRoot: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (backId in INSTAGRAM_BACK_BUTTON_IDS) {
            val nodes = runCatching { windowRoot.findAccessibilityNodeInfosByViewId(backId) }.getOrNull() ?: continue
            val visible = nodes.firstOrNull { isVisibleOnScreen(it) }
            if (visible != null) return visible
        }
        val screenW = resources.displayMetrics.widthPixels.takeIf { it > 0 } ?: 1080
        val screenH = resources.displayMetrics.heightPixels.takeIf { it > 0 } ?: 2400
        val maxTop = (screenH * 0.18f).toInt()
        val maxLeft = (screenW * 0.25f).toInt()
        val rect = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(windowRoot)
        var visited = 0
        while (queue.isNotEmpty() && visited < 150) {
            val node = queue.removeFirst()
            visited++
            if (!runCatching { node.isVisibleToUser }.getOrDefault(false)) continue
            runCatching { node.getBoundsInScreen(rect) }
            if (!rect.isEmpty && (rect.right <= 0 || rect.left >= screenW)) continue
            if (rect.isEmpty || (rect.bottom <= maxTop && rect.left <= maxLeft)) {
                val txt = runCatching { node.text?.toString() }.getOrNull()
                val desc = runCatching { node.contentDescription?.toString() }.getOrNull()
                if (InstagramHomeNavHelper.isBackButtonLabel(desc) ||
                    InstagramHomeNavHelper.isBackButtonLabel(txt)
                ) {
                    return clickableOrParent(node)
                }
            }
            val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(20)
            for (i in 0 until count) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.addLast(it) }
            }
        }
        return null
    }

    private fun clickableOrParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        if (runCatching { node.isClickable }.getOrDefault(false)) return node
        var cursor: AccessibilityNodeInfo? = node
        repeat(2) {
            val parent = runCatching { cursor?.parent }.getOrNull() ?: return node
            if (runCatching { parent.isClickable }.getOrDefault(false)) return parent
            cursor = parent
        }
        return node
    }

    private fun isInstagramTabSelected(tabNode: AccessibilityNodeInfo): Boolean {
        if (runCatching { tabNode.isSelected }.getOrDefault(false)) return true
        val count = runCatching { tabNode.childCount }.getOrDefault(0).coerceAtMost(6)
        for (i in 0 until count) {
            val child = runCatching { tabNode.getChild(i) }.getOrNull() ?: continue
            if (runCatching { child.isSelected }.getOrDefault(false)) return true
            val grandCount = runCatching { child.childCount }.getOrDefault(0).coerceAtMost(4)
            for (j in 0 until grandCount) {
                val grand = runCatching { child.getChild(j) }.getOrNull() ?: continue
                if (runCatching { grand.isSelected }.getOrDefault(false)) return true
            }
        }
        return false
    }

    private fun isImeWindowVisible(): Boolean {
        val appWindows = runCatching { windows }.getOrDefault(emptyList())
        return appWindows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
    }

    private fun clickNodeOrTap(node: AccessibilityNodeInfo): Boolean {
        var cursor: AccessibilityNodeInfo? = node
        repeat(3) {
            val target = cursor ?: return@repeat
            if (runCatching { target.isClickable }.getOrDefault(false) &&
                runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
            ) {
                return true
            }
            cursor = runCatching { target.parent }.getOrNull()
        }
        if (runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
            return true
        }
        val rect = Rect()
        runCatching { node.getBoundsInScreen(rect) }
        if (rect.isEmpty || rect.width() <= 0 || rect.height() <= 0) return false

        val path = Path().apply {
            moveTo(rect.exactCenterX(), rect.exactCenterY())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 40L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return runCatching { dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }

    private fun launchInstagramMainFeed() {
        val mainFeedIntent = Intent(Intent.ACTION_VIEW, Uri.parse("instagram://mainfeed")).apply {
            setPackage(selectors.packageName)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        val launched = runCatching {
            startActivity(mainFeedIntent)
            true
        }.getOrDefault(false)
        if (launched) return

        val fallback = packageManager.getLaunchIntentForPackage(selectors.packageName)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        if (fallback != null) {
            runCatching { startActivity(fallback) }
        }
    }

    private fun showClosingShield(message: String) {
        if (closingShieldView != null) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#FF0B0D12"))
        }
        val label = TextView(this).apply {
            text = message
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

    private fun showTransientBannerPill(message: String) {
        mainHandler.post {
            bannerPillTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            bannerPillTimeoutRunnable = null
            removeBannerPill()

            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
            val density = resources.displayMetrics.density
            val hPad = (16f * density).toInt()
            val vPad = (10f * density).toInt()
            val pillBg = GradientDrawable().apply {
                setColor(Color.parseColor("#E6141821"))
                cornerRadius = 24f * density
                setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor("#66E0A458"))
            }
            val pill = TextView(this).apply {
                text = message
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                background = pillBg
                setPadding(hPad, vPad, hPad, vPad)
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = (88f * density).toInt()
            }
            runCatching {
                wm.addView(pill, params)
                bannerPillView = pill
                val hideTask = Runnable {
                    bannerPillTimeoutRunnable = null
                    removeBannerPill()
                }
                bannerPillTimeoutRunnable = hideTask
                mainHandler.postDelayed(hideTask, BANNER_PILL_DURATION_MS)
            }
        }
    }

    private fun removeBannerPill() {
        val view = bannerPillView ?: return
        bannerPillView = null
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        runCatching { wm.removeViewImmediate(view) }
    }

    private fun clearClosingState() {
        mainHandler.removeCallbacksAndMessages(null)
        shieldTimeoutRunnable = null
        bannerPillTimeoutRunnable = null
        trailingInstagramInspectRunnable = null
        delayedClickInspectRunnable = null
        removeClosingShield()
        removeBannerPill()
        redirectingInstagramHome.set(false)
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
        private const val SAFE_BROWSER_PAGE = "https://www.google.com/"
        private const val BLOCKED_SEARCH_MESSAGE = "Search blocked by Android Guardian"
        private const val MOZILLA_URL_VIEW_SUFFIX = ":id/mozac_browser_toolbar_url_view"
        private const val MOZILLA_COMPOSE_URL_TAG = "ADDRESSBAR_URL_BOX"
        private const val MOZILLA_COMPOSE_TYPING_TAG = "ADDRESSBAR_SEARCH_BOX"
        private const val MAX_TOOLBAR_NODES = 40
        private const val GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox"
        private const val GOOGLE_APP_RESULTS_QUERY_ID = "$GOOGLE_APP_PACKAGE:id/googleapp_srp_search_box_text"
        private const val GOOGLE_APP_CHECK_INTERVAL_MS = 300L

        private val SEARCH_APP_PACKAGES = setOf(
            GOOGLE_APP_PACKAGE,
            "com.google.android.apps.nexuslauncher",
            "com.sec.android.app.launcher",
            "com.samsung.android.app.galaxyfinder"
        )
        private const val YT_TITLE_HINT_THROTTLE_MS = 600L
        private const val INSTAGRAM_INSPECT_THROTTLE_MS = 250L
        private const val INSTAGRAM_REDIRECT_COOLDOWN_MS = 500L
        private const val REDIRECT_STEP_DELAY_MS = 180L
        private const val REDIRECT_SHIELD_TIMEOUT_MS = 2_200L
        private const val MAX_REDIRECT_ATTEMPTS = 6
        private const val BANNER_PILL_DURATION_MS = 1_400L

        private val HANDLE_LIKE_REGEX = Regex("^@?[A-Za-z0-9._]{2,40}$")

        private val INSTAGRAM_HOME_TAB_IDS = listOf(
            "com.instagram.android:id/feed_tab"
        )

        private val INSTAGRAM_REELS_TAB_IDS = listOf(
            "com.instagram.android:id/clips_tab"
        )

        private val INSTAGRAM_BACK_BUTTON_IDS = listOf(
            "com.instagram.android:id/action_bar_button_back",
            "com.instagram.android:id/search_back_button",
            "com.instagram.android:id/back_button"
        )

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

        private val INSTAGRAM_DM_VIEW_IDS = listOf(
            "com.instagram.android:id/row_thread_composer_edittext",
            "com.instagram.android:id/message_list",
            "com.instagram.android:id/direct_thread_header",
            "com.instagram.android:id/direct_thread_title",
            "com.instagram.android:id/thread_title",
            "com.instagram.android:id/direct_private_share_message_view",
            "com.instagram.android:id/row_inbox_container",
            "com.instagram.android:id/inbox_refreshable_thread_list_recyclerview"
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

        private val SYSTEM_POWER_MENU_PACKAGES = setOf(
            "com.android.systemui",
            "android",
            "com.samsung.android.globalactions"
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
            "org.mozilla.klar" to "org.mozilla.klar:id/mozac_browser_toolbar_url_view",
            "us.spotco.fennec_dos" to "us.spotco.fennec_dos:id/mozac_browser_toolbar_url_view",
            "com.naver.whale" to "com.naver.whale:id/url_bar",
            "com.ecosia.android" to "com.ecosia.android:id/url_bar",
            "io.github.forkmaintainers.iceraven" to "io.github.forkmaintainers.iceraven:id/mozac_browser_toolbar_url_view"
        )
    }
}
