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
import java.time.LocalDate

data class GuardianState(
    val blockedPackages: List<String>,
    val blockedDomains: List<String>,
    val youtubeGuardEnabled: Boolean,
    val reelsDailyLimit: Int,
    val reelsWatchedToday: Int,
    val reelsDayKey: String,
    val pausedUntilEpochSec: Long?,
    val youtubeBudgetJson: String
) {
    fun isPaused(nowEpochSec: Long): Boolean =
        pausedUntilEpochSec != null && nowEpochSec < pausedUntilEpochSec
}

class GuardianStateStore(private val context: Context) {
    private val keyFile = File(context.filesDir, "guardian.key")
    private val stateFile = File(context.filesDir, "guardian_state.json")

    private fun getOrCreateKeyHex(): String {
        if (keyFile.exists()) {
            val existing = keyFile.readText().trim()
            if (existing.length == 64) return existing
        }
        val key = hmacGenerateKeyHex()
        keyFile.writeText(key)
        return key
    }

    fun load(): GuardianState {
        val today = LocalDate.now().toString()
        if (!stateFile.exists()) {
            return defaultState(today)
        }
        return runCatching {
            val envelope = JSONObject(stateFile.readText())
            val payload = envelope.getString("payload")
            val tag = envelope.getString("hmac")
            val key = getOrCreateKeyHex()
            if (!hmacVerify(key, payload, tag)) {
                // Fail-closed: restore strict default state if tampered
                return@runCatching defaultState(today)
            }
            val obj = JSONObject(payload)
            val storedDay = obj.optString("reels_day_key", today)
            val watchedToday = if (storedDay == today) obj.optInt("reels_watched_today", 0) else 0
            GuardianState(
                blockedPackages = obj.optJSONArray("blocked_packages").toStringList(),
                blockedDomains = obj.optJSONArray("blocked_domains").toStringList(),
                youtubeGuardEnabled = obj.optBoolean("youtube_guard_enabled", true),
                reelsDailyLimit = obj.optInt("reels_daily_limit", 15).coerceAtLeast(0),
                reelsWatchedToday = watchedToday,
                reelsDayKey = today,
                pausedUntilEpochSec = if (obj.isNull("paused_until")) null else obj.optLong("paused_until"),
                youtubeBudgetJson = obj.optString("youtube_budget_json", ytBudgetDefaultJson())
            )
        }.getOrElse { defaultState(today) }
    }

    fun save(state: GuardianState) {
        val payloadObj = JSONObject().apply {
            put("blocked_packages", JSONArray(state.blockedPackages))
            put("blocked_domains", JSONArray(state.blockedDomains))
            put("youtube_guard_enabled", state.youtubeGuardEnabled)
            put("reels_daily_limit", state.reelsDailyLimit)
            put("reels_watched_today", state.reelsWatchedToday)
            put("reels_day_key", state.reelsDayKey)
            if (state.pausedUntilEpochSec != null) {
                put("paused_until", state.pausedUntilEpochSec)
            } else {
                put("paused_until", JSONObject.NULL)
            }
            put("youtube_budget_json", state.youtubeBudgetJson)
        }
        val payload = payloadObj.toString()
        val key = getOrCreateKeyHex()
        val tag = hmacSignHex(key, payload)
        val envelope = JSONObject().apply {
            put("payload", payload)
            put("hmac", tag)
        }
        stateFile.writeText(envelope.toString())
    }

    private fun defaultState(today: String): GuardianState {
        val def = JSONObject(defaultConfigJson())
        return GuardianState(
            blockedPackages = def.optJSONArray("blocked_packages").toStringList(),
            blockedDomains = def.optJSONArray("blocked_domains").toStringList(),
            youtubeGuardEnabled = def.optBoolean("youtube_guard_enabled", true),
            reelsDailyLimit = def.optInt("reels_daily_limit", 15),
            reelsWatchedToday = 0,
            reelsDayKey = today,
            pausedUntilEpochSec = null,
            youtubeBudgetJson = ytBudgetDefaultJson()
        )
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return List(length()) { i -> optString(i) }.filter { it.isNotBlank() }
    }
}
