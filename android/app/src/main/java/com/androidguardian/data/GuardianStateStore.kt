package com.androidguardian.data

import android.content.Context
import com.androidguardian.ui.theme.AppThemePreference
import org.json.JSONArray
import org.json.JSONObject
import uniffi.guardian_bridge.defaultConfigJson
import uniffi.guardian_bridge.hmacGenerateKeyHex
import uniffi.guardian_bridge.hmacSignHex
import uniffi.guardian_bridge.hmacVerify
import uniffi.guardian_bridge.ytBudgetDefaultJson
import java.io.File

enum class PrivateDnsFilterMode(val id: String, val host: String, val label: String) {
    ADULT("adult", "adult-filter-dns.cleanbrowsing.org", "Adult Filter");

    companion object {
        fun fromId(@Suppress("UNUSED_PARAMETER") raw: String?): PrivateDnsFilterMode = ADULT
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
    val setupCompleted: Boolean = false,
    val qotdCommittedDayNum: Long? = null,
    val themePreference: AppThemePreference = AppThemePreference.AUTO,
    val themeEffectsSoundEnabled: Boolean = true,
    val instagramBlockedKeywords: List<String> = emptyList(),
    val instagramBlockedProfiles: List<String> = emptyList(),
    val defaultRemovablePackagesSeeded: Boolean = true,
    val alarmStateMirrorJson: String? = null,
    val postWakeupBlockUntilEpochMs: Long? = null,
    /** Entries of [blockedDomains] the user chose to hide forever: still enforced, never listed or removable. */
    val hiddenDomains: List<String> = emptyList()
) {
    val visibleBlockedDomains: List<String>
        get() = blockedDomains.filterNot { it in hiddenDomains }

    fun withBlockedDomain(domain: String, hideForever: Boolean): GuardianState = copy(
        blockedDomains = (blockedDomains + domain).distinct(),
        hiddenDomains = if (hideForever) (hiddenDomains + domain).distinct() else hiddenDomains
    )

    fun withoutBlockedDomain(domain: String): GuardianState = copy(
        blockedDomains = blockedDomains.filterNot { it.equals(domain, ignoreCase = true) && it !in hiddenDomains }
    )

    fun isPaused(nowEpochSec: Long): Boolean =
        pausedUntilEpochSec != null && nowEpochSec < pausedUntilEpochSec

    fun isTamperGuardActive(@Suppress("UNUSED_PARAMETER") nowEpochSec: Long): Boolean =
        setupCompleted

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
    private var cachedKeyHex: String? = null

    private fun getOrCreateKeyHexLocked(): String {
        cachedKeyHex?.let { return it }
        if (keyFile.exists()) {
            val existing = keyFile.readText().trim()
            if (existing.length == 64) {
                cachedKeyHex = existing
                return existing
            }
        }
        val key = hmacGenerateKeyHex()
        atomicWriteText(keyFile, key)
        cachedKeyHex = key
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
            val alreadySeeded = obj.optBoolean("default_removable_packages_seeded", false)
            val enforcedPackages = if (alreadySeeded) {
                enforcePermanentPackages(loadedPackages)
            } else {
                enforcePermanentPackages(loadedPackages + DEFAULT_REMOVABLE_BLOCKED_PACKAGES)
            }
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
            val loaded = GuardianState(
                blockedPackages = enforcedPackages,
                blockedDomains = obj.optJSONArray("blocked_domains").toStringList(),
                hiddenDomains = obj.optJSONArray("hidden_domains").toStringList(),
                blockedUrlPaths = obj.optJSONArray("blocked_url_paths").toStringList(),
                allowedBypassPackages = obj.optJSONArray("allowed_bypass_packages").toStringList(),
                youtubeGuardEnabled = obj.optBoolean("youtube_guard_enabled", true),
                reelsWatchedInWindow = watchedInWindow,
                reelsWindowStartedAtEpochSec = windowStarted,
                pausedUntilEpochSec = if (obj.isNull("paused_until")) null else obj.optLong("paused_until"),
                youtubeBudgetJson = obj.optString("youtube_budget_json", ytBudgetDefaultJson()),
                privateDnsFilterMode = PrivateDnsFilterMode.fromId(obj.optString("private_dns_mode", "adult")),
                setupCompleted = obj.optBoolean("setup_completed", false),
                qotdCommittedDayNum = if (obj.isNull("qotd_committed_day_num") || !obj.has("qotd_committed_day_num")) null else obj.optLong("qotd_committed_day_num"),
                themePreference = AppThemePreference.fromId(obj.optString("theme_preference", AppThemePreference.AUTO.id)),
                themeEffectsSoundEnabled = obj.optBoolean("theme_effects_sound_enabled", true),
                instagramBlockedKeywords = obj.optJSONArray("instagram_blocked_keywords").toStringList(),
                instagramBlockedProfiles = obj.optJSONArray("instagram_blocked_profiles").toStringList(),
                defaultRemovablePackagesSeeded = true,
                alarmStateMirrorJson = if (obj.isNull("alarm_state_mirror_json") || !obj.has("alarm_state_mirror_json")) {
                    null
                } else {
                    obj.optString("alarm_state_mirror_json").takeIf { it.isNotBlank() }
                },
                postWakeupBlockUntilEpochMs = if (obj.isNull("post_wakeup_block_until_epoch_ms") || !obj.has("post_wakeup_block_until_epoch_ms")) {
                    null
                } else {
                    obj.optLong("post_wakeup_block_until_epoch_ms")
                }
            )
            if (!alreadySeeded) {
                saveLocked(loaded)
            }
            loaded
        }.getOrElse { defaultState() }
    }

    fun save(state: GuardianState) = synchronized(lock) {
        saveLocked(state)
    }

    private fun saveLocked(state: GuardianState) {
        val enforcedState = state.copy(
            blockedPackages = enforcePermanentPackages(state.blockedPackages)
        )
        val payloadObj = JSONObject().apply {
            put("blocked_packages", JSONArray(enforcedState.blockedPackages))
            put("blocked_domains", JSONArray(enforcedState.blockedDomains))
            put("hidden_domains", JSONArray(enforcedState.hiddenDomains))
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
            put("setup_completed", enforcedState.setupCompleted)
            if (enforcedState.qotdCommittedDayNum != null) {
                put("qotd_committed_day_num", enforcedState.qotdCommittedDayNum)
            } else {
                put("qotd_committed_day_num", JSONObject.NULL)
            }
            put("theme_preference", enforcedState.themePreference.id)
            put("theme_effects_sound_enabled", enforcedState.themeEffectsSoundEnabled)
            put("instagram_blocked_keywords", JSONArray(enforcedState.instagramBlockedKeywords))
            put("instagram_blocked_profiles", JSONArray(enforcedState.instagramBlockedProfiles))
            put("default_removable_packages_seeded", enforcedState.defaultRemovablePackagesSeeded)
            if (enforcedState.alarmStateMirrorJson != null) {
                put("alarm_state_mirror_json", enforcedState.alarmStateMirrorJson)
            } else {
                put("alarm_state_mirror_json", JSONObject.NULL)
            }
            if (enforcedState.postWakeupBlockUntilEpochMs != null) {
                put("post_wakeup_block_until_epoch_ms", enforcedState.postWakeupBlockUntilEpochMs)
            } else {
                put("post_wakeup_block_until_epoch_ms", JSONObject.NULL)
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
            blockedPackages = initialBlockedPackages(defaultPkgs),
            blockedDomains = def.optJSONArray("blocked_domains").toStringList(),
            blockedUrlPaths = emptyList(),
            allowedBypassPackages = emptyList(),
            youtubeGuardEnabled = def.optBoolean("youtube_guard_enabled", true),
            reelsWatchedInWindow = 0,
            reelsWindowStartedAtEpochSec = null,
            pausedUntilEpochSec = null,
            youtubeBudgetJson = ytBudgetDefaultJson(),
            privateDnsFilterMode = PrivateDnsFilterMode.ADULT,
            setupCompleted = false,
            qotdCommittedDayNum = null,
            themePreference = AppThemePreference.AUTO,
            themeEffectsSoundEnabled = true,
            instagramBlockedKeywords = emptyList(),
            instagramBlockedProfiles = emptyList(),
            defaultRemovablePackagesSeeded = true
        )
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return List(length()) { i -> optString(i) }.filter { it.isNotBlank() }
    }

    companion object {
        const val REELS_HARD_LIMIT = 22
        const val REELS_WINDOW_SECS = 6L * 3600L

        val PERMANENT_BLOCKED_PACKAGES: List<String> = listOf(
            "com.zhiliaoapp.musically",        // TikTok (Global)
            "com.ss.android.ugc.trill",        // TikTok (Asia)
            "com.twitter.android",             // X / Twitter
            "com.reddit.frontpage",            // Reddit
            "com.ninegag.android.app",         // 9GAG
            "com.patreon.android",             // Patreon
            "com.tumblr",                      // Tumblr
            "xyz.blueskyweb.app",              // Bluesky
            "jp.pxv.android",                  // Pixiv
            "com.deviantart.android.damobile", // DeviantArt
            "com.imgur.mobile",                // Imgur
            "mobi.ifunny",                     // iFunny
            "com.vkontakte.android",           // VK
            "com.fetlife"                      // FetLife
        )

        val DEFAULT_REMOVABLE_BLOCKED_PACKAGES: List<String> = listOf(
            "org.telegram.messenger"           // Telegram (blocked by default, removable via 5-quote challenge)
        )

        fun enforcePermanentPackages(packages: List<String>): List<String> =
            (PERMANENT_BLOCKED_PACKAGES + packages.map { it.trim().lowercase() }.filter { it.isNotBlank() }).distinct()

        fun initialBlockedPackages(extraPackages: List<String> = emptyList()): List<String> =
            enforcePermanentPackages(DEFAULT_REMOVABLE_BLOCKED_PACKAGES + extraPackages)
    }
}
