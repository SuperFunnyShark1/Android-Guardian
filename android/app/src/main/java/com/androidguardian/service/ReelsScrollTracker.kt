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
 * unique Reel counting within a fixed 15-Reels / 6-hour rolling window.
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
