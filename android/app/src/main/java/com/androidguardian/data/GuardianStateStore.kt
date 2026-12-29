package com.androidguardian.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import uniffi.guardian_bridge.defaultConfigJson
import uniffi.guardian_bridge.hmacGenerateKeyHex
import uniffi.guardian_bridge.hmacSignHex
import uniffi.guardian_bridge.hmacVerify
import uniffi.guardian_bridge.ytBudgetDefaultJson
import java.io.File

enum class PrivateDnsFilterMode(val id: String, val host: String, val label: String) {
    ADULT("adult", "adult-filter-dns.cleanbrowsing.org", "Adult Filter"),
    FAMILY("family", "family-filter-dns.cleanbrowsing.org", "Family Filter");

    companion object {
        fun fromId(raw: String?): PrivateDnsFilterMode =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: ADULT
    }
}

data class ReelsWindowStatus(
    val used: Int,
    val limit: Int,
    val windowStartedAtEpochSec: Long?,
    val resetsAtEpochSec: Long?,
    val limitReached: Boolean
)

data class GuardianState(
    val blockedPackages: List<String>,
    val blockedDomains: List<String>,
    val blockedUrlPaths: List<String> = emptyList(),
    val allowedBypassPackages: List<String> = emptyList(),
    val youtubeGuardEnabled: Boolean,
    val reelsWatchedInWindow: Int,
    val reelsWindowStartedAtEpochSec: Long?,
    val pausedUntilEpochSec: Long?,
    val youtubeBudgetJson: String,
    val privateDnsFilterMode: PrivateDnsFilterMode = PrivateDnsFilterMode.ADULT,
    val productionLockdownDebugging: Boolean = false,
    val productionLockdownFactoryReset: Boolean = false,
    val setupCompleted: Boolean = false,
    val qotdCommittedDayNum: Long? = null
) {
    fun isPaused(nowEpochSec: Long): Boolean =
        pausedUntilEpochSec != null && nowEpochSec < pausedUntilEpochSec

    fun isTamperGuardActive(nowEpochSec: Long): Boolean =
        setupCompleted && !isPaused(nowEpochSec)

    fun reelsStatusAt(nowEpochSec: Long): ReelsWindowStatus {
        val start = reelsWindowStartedAtEpochSec
        val windowActive = start != null &&
            nowEpochSec >= start &&
            (nowEpochSec - start) < GuardianStateStore.REELS_WINDOW_SECS
        val used = if (windowActive) reelsWatchedInWindow.coerceAtLeast(0) else 0
        val effectiveStart = if (windowActive) start else null
        val resetsAt = effectiveStart?.let { it + GuardianStateStore.REELS_WINDOW_SECS }
        return ReelsWindowStatus(
            used = used,
            limit = GuardianStateStore.REELS_HARD_LIMIT,
            windowStartedAtEpochSec = effectiveStart,
            resetsAtEpochSec = resetsAt,
            limitReached = used >= GuardianStateStore.REELS_HARD_LIMIT
        )
    }

    fun recordReelWatched(nowEpochSec: Long): GuardianState {
        val current = reelsStatusAt(nowEpochSec)
        return if (current.windowStartedAtEpochSec == null) {
            copy(
                reelsWatchedInWindow = 1,
                reelsWindowStartedAtEpochSec = nowEpochSec
            )
        } else {
            copy(
                reelsWatchedInWindow = current.used + 1,
                reelsWindowStartedAtEpochSec = current.windowStartedAtEpochSec
            )
        }
    }
}

class GuardianStateStore(private val context: Context) {
    private val lock = Any()
    private val keyFile = File(context.filesDir, "guardian.key")
    private val stateFile = File(context.filesDir, "guardian_state.json")

    private fun getOrCreateKeyHexLocked(): String {
        if (keyFile.exists()) {
            val existing = keyFile.readText().trim()
            if (existing.length == 64) return existing
        }
        val key = hmacGenerateKeyHex()
        atomicWriteText(keyFile, key)
        return key
    }

    fun load(): GuardianState = synchronized(lock) {
        if (!stateFile.exists()) {
            return@synchronized defaultState()
        }
        return@synchronized runCatching {
            val envelope = JSONObject(stateFile.readText())
            val payload = envelope.getString("payload")
            val tag = envelope.getString("hmac")
            val key = getOrCreateKeyHexLocked()
            if (!hmacVerify(key, payload, tag)) {
                // Fail-closed: restore strict default state if tampered
                return@runCatching defaultState()
            }
            val obj = JSONObject(payload)
            val loadedPackages = obj.optJSONArray("blocked_packages").toStringList()
            val enforcedPackages = enforcePermanentPackages(loadedPackages)
            val windowStarted = if (obj.isNull("reels_window_started_at") || !obj.has("reels_window_started_at")) {
                null
            } else {
                obj.optLong("reels_window_started_at")
            }
            val watchedInWindow = if (windowStarted != null) {
                obj.optInt("reels_watched_in_window", 0).coerceAtLeast(0)
            } else {
                0
            }
            GuardianState(
                blockedPackages = enforcedPackages,
                blockedDomains = obj.optJSONArray("blocked_domains").toStringList(),
                blockedUrlPaths = obj.optJSONArray("blocked_url_paths").toStringList(),
                allowedBypassPackages = obj.optJSONArray("allowed_bypass_packages").toStringList(),
                youtubeGuardEnabled = obj.optBoolean("youtube_guard_enabled", true),
                reelsWatchedInWindow = watchedInWindow,
                reelsWindowStartedAtEpochSec = windowStarted,
                pausedUntilEpochSec = if (obj.isNull("paused_until")) null else obj.optLong("paused_until"),
                youtubeBudgetJson = obj.optString("youtube_budget_json", ytBudgetDefaultJson()),
                privateDnsFilterMode = PrivateDnsFilterMode.fromId(obj.optString("private_dns_mode", "adult")),
                productionLockdownDebugging = obj.optBoolean("production_lockdown_debugging", false),
                productionLockdownFactoryReset = obj.optBoolean("production_lockdown_factory_reset", false),
                setupCompleted = obj.optBoolean("setup_completed", false),
                qotdCommittedDayNum = if (obj.isNull("qotd_committed_day_num") || !obj.has("qotd_committed_day_num")) null else obj.optLong("qotd_committed_day_num")
            )
        }.getOrElse { defaultState() }
    }

    fun save(state: GuardianState) = synchronized(lock) {
        val enforcedState = state.copy(
            blockedPackages = enforcePermanentPackages(state.blockedPackages)
        )
        val payloadObj = JSONObject().apply {
            put("blocked_packages", JSONArray(enforcedState.blockedPackages))
            put("blocked_domains", JSONArray(enforcedState.blockedDomains))
            put("blocked_url_paths", JSONArray(enforcedState.blockedUrlPaths))
            put("allowed_bypass_packages", JSONArray(enforcedState.allowedBypassPackages))
            put("youtube_guard_enabled", enforcedState.youtubeGuardEnabled)
            put("reels_watched_in_window", enforcedState.reelsWatchedInWindow.coerceAtLeast(0))
            if (enforcedState.reelsWindowStartedAtEpochSec != null) {
                put("reels_window_started_at", enforcedState.reelsWindowStartedAtEpochSec)
            } else {
                put("reels_window_started_at", JSONObject.NULL)
            }
            if (enforcedState.pausedUntilEpochSec != null) {
                put("paused_until", enforcedState.pausedUntilEpochSec)
            } else {
                put("paused_until", JSONObject.NULL)
            }
            put("youtube_budget_json", enforcedState.youtubeBudgetJson)
            put("private_dns_mode", enforcedState.privateDnsFilterMode.id)
            put("production_lockdown_debugging", enforcedState.productionLockdownDebugging)
            put("production_lockdown_factory_reset", enforcedState.productionLockdownFactoryReset)
            put("setup_completed", enforcedState.setupCompleted)
            if (enforcedState.qotdCommittedDayNum != null) {
                put("qotd_committed_day_num", enforcedState.qotdCommittedDayNum)
            } else {
                put("qotd_committed_day_num", JSONObject.NULL)
            }
        }
        val payload = payloadObj.toString()
        val key = getOrCreateKeyHexLocked()
        val tag = hmacSignHex(key, payload)
        val envelope = JSONObject().apply {
            put("payload", payload)
            put("hmac", tag)
        }
        atomicWriteText(stateFile, envelope.toString())
    }

    private fun atomicWriteText(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun defaultState(): GuardianState {
        val def = JSONObject(defaultConfigJson())
        val defaultPkgs = def.optJSONArray("blocked_packages").toStringList()
        return GuardianState(
            blockedPackages = enforcePermanentPackages(defaultPkgs),
            blockedDomains = def.optJSONArray("blocked_domains").toStringList(),
            blockedUrlPaths = emptyList(),
            allowedBypassPackages = emptyList(),
            youtubeGuardEnabled = def.optBoolean("youtube_guard_enabled", true),
            reelsWatchedInWindow = 0,
            reelsWindowStartedAtEpochSec = null,
            pausedUntilEpochSec = null,
            youtubeBudgetJson = ytBudgetDefaultJson(),
            privateDnsFilterMode = PrivateDnsFilterMode.ADULT,
            productionLockdownDebugging = false,
            productionLockdownFactoryReset = false,
            setupCompleted = false,
            qotdCommittedDayNum = null
        )
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return List(length()) { i -> optString(i) }.filter { it.isNotBlank() }
    }

    companion object {
        const val REELS_HARD_LIMIT = 15
        const val REELS_WINDOW_SECS = 6L * 3600L

        val PERMANENT_BLOCKED_PACKAGES: List<String> = listOf(
            "com.zhiliaoapp.musically", // TikTok (Global)
            "com.ss.android.ugc.trill", // TikTok (Asia)
            "com.twitter.android",      // X / Twitter
            "com.reddit.frontpage"      // Reddit
        )

        fun enforcePermanentPackages(packages: List<String>): List<String> =
            (PERMANENT_BLOCKED_PACKAGES + packages.map { it.trim().lowercase() }.filter { it.isNotBlank() }).distinct()
    }
}
