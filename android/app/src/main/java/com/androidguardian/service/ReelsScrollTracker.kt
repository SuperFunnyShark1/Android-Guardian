package com.androidguardian.service

import com.androidguardian.data.GuardianStateStore
import org.json.JSONObject

data class ReelsSelectors(
    val packageName: String = "com.instagram.android",
    val containerViewIds: Set<String> = emptySet(),
    val itemViewIds: Set<String> = emptySet(),
    val authorViewIds: Set<String> = emptySet(),
    val scrollDebounceMs: Long = 300L
) {
    companion object {
        fun fromJson(rawJson: String): ReelsSelectors {
            val obj = JSONObject(rawJson)
            fun readSet(key: String): Set<String> {
                val arr = obj.optJSONArray(key) ?: return emptySet()
                return (0 until arr.length()).mapNotNull { i ->
                    arr.optString(i).takeIf { it.isNotBlank() }
                }.toSet()
            }
            return ReelsSelectors(
                packageName = obj.optString("package_name", "com.instagram.android"),
                containerViewIds = readSet("reels_container_view_ids"),
                itemViewIds = readSet("reel_item_view_ids"),
                authorViewIds = readSet("author_view_ids"),
                scrollDebounceMs = obj.optLong("scroll_debounce_ms", 300L).coerceIn(100L, 1500L)
            )
        }
    }
}

sealed interface ReelsDecision {
    data object Ignored : ReelsDecision
    data class Counted(
        val countInWindow: Int,
        val limit: Int,
        val windowStartedAtEpochSec: Long
    ) : ReelsDecision

    data class LimitExceeded(
        val countInWindow: Int,
        val limit: Int,
        val windowStartedAtEpochSec: Long
    ) : ReelsDecision
}

/**
 * Pure JVM testable state machine for Instagram Reels scroll debouncing and
 * unique Reel counting within a fixed 40-Reels / 6-hour rolling window.
 */
class ReelsScrollTracker(
    private val selectors: ReelsSelectors,
    initialCount: Int = 0,
    initialWindowStartedAtEpochSec: Long? = null,
    private val limit: Int = GuardianStateStore.REELS_HARD_LIMIT,
    private val windowSecs: Long = GuardianStateStore.REELS_WINDOW_SECS
) {
    private val seenSignatures = LinkedHashSet<String>()
    private var lastScrollAtMs: Long = Long.MIN_VALUE

    var countInWindow: Int = initialCount.coerceAtLeast(0)
        private set

    var windowStartedAtEpochSec: Long? = initialWindowStartedAtEpochSec
        private set

    fun onScrollEvent(
        packageName: String,
        viewId: String?,
        reelSignature: String?,
        nowMs: Long
    ): ReelsDecision {
        if (packageName != selectors.packageName) return ReelsDecision.Ignored

        val isKnownView = viewId != null && (
            viewId in selectors.containerViewIds ||
                viewId in selectors.itemViewIds ||
                viewId in selectors.authorViewIds
            )
        if (!isKnownView) return ReelsDecision.Ignored

        val nowSec = nowMs / 1000L
        val started = windowStartedAtEpochSec
        if (started != null && (nowSec < started || (nowSec - started) >= windowSecs)) {
            windowStartedAtEpochSec = null
            countInWindow = 0
            seenSignatures.clear()
        }

        if (lastScrollAtMs != Long.MIN_VALUE && (nowMs - lastScrollAtMs) < selectors.scrollDebounceMs) {
            return ReelsDecision.Ignored
        }

        val sig = reelSignature?.trim()?.takeIf { it.isNotEmpty() } ?: return ReelsDecision.Ignored
        if (!seenSignatures.add(sig)) {
            return ReelsDecision.Ignored
        }
        lastScrollAtMs = nowMs
        if (seenSignatures.size > 500) {
            val iter = seenSignatures.iterator()
            if (iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }

        val effectiveStart = windowStartedAtEpochSec ?: nowSec.also { windowStartedAtEpochSec = it }
        countInWindow += 1
        return if (countInWindow > limit) {
            ReelsDecision.LimitExceeded(countInWindow, limit, effectiveStart)
        } else {
            ReelsDecision.Counted(countInWindow, limit, effectiveStart)
        }
    }
}

/**
 * Pure JVM-testable single-Reel pass for Instagram Reels opened via an external
 * link (e.g., WhatsApp / Messages / browser) or from an Instagram Direct Message.
 *
 * Allows watching the single shared Reel even when the 40/6h Reels cap is reached,
 * and immediately expires the pass if the user swipes to a different Reel, taps
 * the main Reels tab, or leaves the Reels viewer.
 */
class SharedReelPassPolicy(
    private val entryWindowMs: Long = DEFAULT_ENTRY_WINDOW_MS
) {
    private var lastExternalAppAtMs: Long = Long.MIN_VALUE
    private var lastInstagramDmAtMs: Long = Long.MIN_VALUE
    private var passActive: Boolean = false
    private var passGrantedAtMs: Long = Long.MIN_VALUE
    private var allowedSignature: String? = null

    fun onForegroundPackageChanged(packageName: String, instagramPackage: String, nowMs: Long) {
        if (packageName == instagramPackage) return
        // Exiting Instagram clears any previously active pass
        clearPass()
        if (!isIgnoredTransitionPackage(packageName)) {
            lastExternalAppAtMs = nowMs
        }
    }

    fun onInstagramDirectMessageVisible(nowMs: Long) {
        lastInstagramDmAtMs = nowMs
        if (passActive) {
            clearPass()
        }
    }

    fun onLeftReelsViewer() {
        clearPass()
    }

    /**
     * Called when Instagram's Reels viewer is visible. Returns true if the current
     * Reel is covered by an active single-Reel shared pass (link or DM).
     */
    fun shouldAllowReelsViewer(
        isReelsTabSelected: Boolean,
        currentSignature: String?,
        nowMs: Long
    ): Boolean {
        // Selecting the bottom Reels tab is never a shared single-Reel link/DM
        if (isReelsTabSelected) {
            clearPass()
            return false
        }

        val normSig = currentSignature?.trim()?.takeIf { it.isNotEmpty() }

        if (!passActive) {
            val fromExternal = lastExternalAppAtMs != Long.MIN_VALUE &&
                nowMs >= lastExternalAppAtMs &&
                (nowMs - lastExternalAppAtMs) <= entryWindowMs
            val fromDm = lastInstagramDmAtMs != Long.MIN_VALUE &&
                nowMs >= lastInstagramDmAtMs &&
                (nowMs - lastInstagramDmAtMs) <= entryWindowMs
            if (fromExternal || fromDm) {
                passActive = true
                passGrantedAtMs = nowMs
                allowedSignature = normSig
                // Consume entry triggers so re-entering later requires a fresh link/DM
                lastExternalAppAtMs = Long.MIN_VALUE
                lastInstagramDmAtMs = Long.MIN_VALUE
                return true
            }
            return false
        }

        // Pass is active: bind to the first observed Reel signature
        if (allowedSignature == null && normSig != null) {
            allowedSignature = normSig
            return true
        }
        if (normSig != null && allowedSignature != null && normSig != allowedSignature) {
            // User swiped to a different Reel — revoke pass so normal limit applies
            clearPass()
            return false
        }
        return true
    }

    /**
     * Called on scroll events inside Reels. Returns true if this event is still on
     * the single shared Reel (so it should not be counted or blocked); returns false
     * as soon as the user scrolls to a different Reel.
     */
    fun isScrollCoveredByPass(
        isReelsTabSelected: Boolean,
        reelSignature: String?,
        nowMs: Long
    ): Boolean {
        if (isReelsTabSelected) {
            clearPass()
            return false
        }
        if (!passActive) {
            // Check if pass can be initialized from a fresh external/DM transition
            return shouldAllowReelsViewer(isReelsTabSelected = false, currentSignature = reelSignature, nowMs = nowMs)
        }
        val normSig = reelSignature?.trim()?.takeIf { it.isNotEmpty() }
        if (allowedSignature == null && normSig != null) {
            allowedSignature = normSig
            return true
        }
        if (normSig != null && allowedSignature != null && normSig != allowedSignature) {
            clearPass()
            return false
        }
        // If user scrolls after initial settle without signature match, allow only while signature stays same
        return normSig == null && (nowMs - passGrantedAtMs) <= INITIAL_SETTLE_GRACE_MS
    }

    fun isPassActive(): Boolean = passActive

    private fun clearPass() {
        passActive = false
        passGrantedAtMs = Long.MIN_VALUE
        allowedSignature = null
    }

    companion object {
        const val DEFAULT_ENTRY_WINDOW_MS = 8_000L
        private const val INITIAL_SETTLE_GRACE_MS = 2_500L

        fun isIgnoredTransitionPackage(pkg: String): Boolean {
            val lower = pkg.lowercase()
            return lower == "com.androidguardian" ||
                lower == "com.android.systemui" ||
                lower == "android" ||
                lower.contains("launcher") ||
                lower.contains("trebuchet") ||
                lower == "com.sec.android.app.launcher" ||
                lower == "com.google.android.apps.nexuslauncher" ||
                lower.contains("inputmethod") ||
                lower.contains("keyboard") ||
                lower == "com.samsung.android.honeyboard"
        }
    }
}
