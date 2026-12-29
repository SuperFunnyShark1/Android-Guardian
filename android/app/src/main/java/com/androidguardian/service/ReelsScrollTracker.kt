package com.androidguardian.service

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
    data class Counted(val countToday: Int, val limit: Int) : ReelsDecision
    data class LimitExceeded(val countToday: Int, val limit: Int) : ReelsDecision
}

/**
 * Pure JVM testable state machine for Instagram Reels scroll debouncing and unique Reel counting.
 */
class ReelsScrollTracker(
    private val selectors: ReelsSelectors,
    initialCount: Int = 0
) {
    private val seenSignatures = LinkedHashSet<String>()
    private var lastScrollAtMs: Long = Long.MIN_VALUE
    var countToday: Int = initialCount
        private set

    fun onScrollEvent(
        packageName: String,
        viewId: String?,
        reelSignature: String?,
        nowMs: Long,
        dailyLimit: Int
    ): ReelsDecision {
        if (packageName != selectors.packageName) return ReelsDecision.Ignored

        val isKnownView = viewId != null && (
            viewId in selectors.containerViewIds ||
                viewId in selectors.itemViewIds ||
                viewId in selectors.authorViewIds
            )
        if (!isKnownView) return ReelsDecision.Ignored

        if (lastScrollAtMs != Long.MIN_VALUE && (nowMs - lastScrollAtMs) < selectors.scrollDebounceMs) {
            return ReelsDecision.Ignored
        }
        lastScrollAtMs = nowMs

        val sig = reelSignature?.trim()?.takeIf { it.isNotEmpty() } ?: return ReelsDecision.Ignored
        if (!seenSignatures.add(sig)) {
            return ReelsDecision.Ignored
        }
        if (seenSignatures.size > 500) {
            val iter = seenSignatures.iterator()
            if (iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }

        countToday += 1
        return if (countToday > dailyLimit) {
            ReelsDecision.LimitExceeded(countToday, dailyLimit)
        } else {
            ReelsDecision.Counted(countToday, dailyLimit)
        }
    }
}
