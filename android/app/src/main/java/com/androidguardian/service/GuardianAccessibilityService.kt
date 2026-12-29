package com.androidguardian.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.androidguardian.data.GuardianStateStore

class GuardianAccessibilityService : AccessibilityService() {
    private lateinit var store: GuardianStateStore
    private lateinit var selectors: ReelsSelectors
    private lateinit var reelsTracker: ReelsScrollTracker

    override fun onServiceConnected() {
        super.onServiceConnected()
        store = GuardianStateStore(this)
        val rawSelectors = runCatching {
            assets.open("reels_selectors.json").bufferedReader().use { it.readText() }
        }.getOrDefault("{}")
        selectors = runCatching { ReelsSelectors.fromJson(rawSelectors) }.getOrDefault(ReelsSelectors())
        reelsTracker = ReelsScrollTracker(selectors, initialCount = store.load().reelsWatchedToday)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        val state = store.load()
        val nowSec = System.currentTimeMillis() / 1000L

        if (state.isPaused(nowSec)) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (state.blockedPackages.contains(pkg)) {
                    performGlobalAction(GLOBAL_ACTION_HOME)
                    Toast.makeText(this, "Blocked by Android Guardian", Toast.LENGTH_SHORT).show()
                }
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (pkg == selectors.packageName) {
                    val viewId = event.source?.viewIdResourceName
                    val sig = extractReelSignature(event.source)
                    when (val d = reelsTracker.onScrollEvent(pkg, viewId, sig, System.currentTimeMillis(), state.reelsDailyLimit)) {
                        is ReelsDecision.Counted -> {
                            store.save(state.copy(reelsWatchedToday = d.countToday))
                        }
                        is ReelsDecision.LimitExceeded -> {
                            store.save(state.copy(reelsWatchedToday = d.countToday))
                            performGlobalAction(GLOBAL_ACTION_BACK)
                            Toast.makeText(
                                this,
                                "Daily Instagram Reels limit reached (${d.limit}).",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        ReelsDecision.Ignored -> Unit
                    }
                }
            }
        }
    }

    override fun onInterrupt() = Unit

    private fun extractReelSignature(root: AccessibilityNodeInfo?): String? {
        if (root == null) return null
        val parts = mutableListOf<String>()
        for (authorId in selectors.authorViewIds) {
            val nodes = root.findAccessibilityNodeInfosByViewId(authorId)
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
}
