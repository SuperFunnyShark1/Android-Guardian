package com.androidguardian.alarm.sleep

import android.content.Context
import com.androidguardian.BuildConfig
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.wear.contract.WatchStatusPayload
import com.androidguardian.wear.contract.WearSensorSourceKind
import com.androidguardian.wear.contract.WearSleepProxyState
import com.androidguardian.wear.contract.WearSleepSamplePayload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

data class WearCompanionSnapshot(
    val lastSample: WearSleepSamplePayload? = null,
    val lastStatus: WatchStatusPayload? = null,
    val lastStatusReceivedAtEpochMs: Long = 0L,
    val companionInstalled: Boolean = false,
    val companionReachable: Boolean = false,
    val companionNodeName: String? = null
)

/**
 * Direct-Boot-safe HMAC-SHA256 persisted store for live Wear OS Galaxy Watch 7 companion
 * samples and status payloads so [WearCompanionSleepProvider] and [SmartWakeCoordinator]
 * work seamlessly across alarms, Doze, and restarts.
 */
class WearCompanionStore(context: Context) {
    private val deContext: Context = context.createDeviceProtectedStorageContext()
    private val keyFile = File(deContext.filesDir, "guardian_wear_de.key")
    private val stateFile = File(deContext.filesDir, "guardian_wear_de_state.json")

    fun load(): WearCompanionSnapshot = synchronized(FILE_LOCK) {
        val loaded = loadLocked()
        _liveState.value = loaded
        loaded
    }

    fun recordSleepSample(sample: WearSleepSamplePayload): WearCompanionSnapshot =
        mutate { cur ->
            cur.copy(
                lastSample = sample,
                companionInstalled = true,
                companionReachable = true
            )
        }

    fun recordWatchStatus(
        status: WatchStatusPayload,
        receivedAtEpochMs: Long = System.currentTimeMillis(),
        nodeName: String? = null
    ): WearCompanionSnapshot = mutate { cur ->
        cur.copy(
            lastStatus = status,
            lastStatusReceivedAtEpochMs = receivedAtEpochMs,
            companionInstalled = true,
            companionReachable = true,
            companionNodeName = nodeName ?: cur.companionNodeName
        )
    }

    fun updateCapabilityStatus(
        installed: Boolean,
        reachable: Boolean,
        nodeName: String?
    ): WearCompanionSnapshot = mutate { cur ->
        cur.copy(
            companionInstalled = installed,
            companionReachable = reachable,
            companionNodeName = nodeName ?: cur.companionNodeName
        )
    }

    fun recordDebugFakeSample(
        state: WearSleepProxyState,
        nowEpochMs: Long = System.currentTimeMillis()
    ): WearCompanionSnapshot {
        if (!BuildConfig.DEBUG) return load()
        val sample = WearSleepSamplePayload(
            timestampEpochMs = nowEpochMs - 15_000L,
            state = state,
            motionVar = if (state == WearSleepProxyState.DEEP_SLEEP_LIKELY) 0.004 else 0.08,
            hrBpm = if (state == WearSleepProxyState.DEEP_SLEEP_LIKELY) 52.0 else 68.0,
            rmssdMs = if (state == WearSleepProxyState.DEEP_SLEEP_LIKELY) 62.0 else 28.0,
            hrBaselineBpm = 60.0,
            source = WearSensorSourceKind.STANDARD_SENSORS
        )
        return recordSleepSample(sample)
    }

    fun clear() = mutate { WearCompanionSnapshot() }

    private fun mutate(transform: (WearCompanionSnapshot) -> WearCompanionSnapshot): WearCompanionSnapshot =
        synchronized(FILE_LOCK) {
            val updated = transform(loadLocked())
            saveLocked(updated)
            _liveState.value = updated
            updated
        }

    private fun loadLocked(): WearCompanionSnapshot {
        if (!stateFile.exists()) return WearCompanionSnapshot()
        return runCatching {
            val envelope = JSONObject(stateFile.readText())
            val payload = envelope.getString("payload")
            val tagHex = envelope.getString("hmac")
            val key = getOrCreateKeyBytesLocked()
            if (!DirectBootAlarmStore.verifyHmacHex(key, payload.toByteArray(Charsets.UTF_8), tagHex)) {
                return@runCatching WearCompanionSnapshot()
            }
            decodeSnapshot(payload)
        }.getOrElse { WearCompanionSnapshot() }
    }

    private fun saveLocked(snapshot: WearCompanionSnapshot) {
        val payload = encodeSnapshot(snapshot)
        val key = getOrCreateKeyBytesLocked()
        val tag = DirectBootAlarmStore.computeHmacHex(key, payload.toByteArray(Charsets.UTF_8))
        val envelope = JSONObject().apply {
            put("payload", payload)
            put("hmac", tag)
        }
        atomicWriteText(stateFile, envelope.toString())
    }

    private fun getOrCreateKeyBytesLocked(): ByteArray {
        cachedKeyBytes?.let { return it }
        if (keyFile.exists()) {
            val parsed = hexToBytesOrNull(keyFile.readText().trim())
            if (parsed != null && parsed.size == 32) {
                cachedKeyBytes = parsed
                return parsed
            }
        }
        val key = ByteArray(32)
        SecureRandom().nextBytes(key)
        atomicWriteText(keyFile, bytesToHex(key))
        cachedKeyBytes = key
        return key
    }

    private fun atomicWriteText(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(
            target.parentFile,
            "${target.name}.${Thread.currentThread().id}.${System.nanoTime()}.tmp"
        )
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
            }
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    companion object {
        private val FILE_LOCK = Any()
        private var cachedKeyBytes: ByteArray? = null
        private val _liveState = MutableStateFlow(WearCompanionSnapshot())
        val liveState: StateFlow<WearCompanionSnapshot> = _liveState.asStateFlow()

        internal fun encodeSnapshot(snap: WearCompanionSnapshot): String = JSONObject().apply {
            put("lastSampleJson", snap.lastSample?.toJson() ?: JSONObject.NULL)
            put("lastStatusJson", snap.lastStatus?.toJson() ?: JSONObject.NULL)
            put("lastStatusReceivedAtEpochMs", snap.lastStatusReceivedAtEpochMs)
            put("companionInstalled", snap.companionInstalled)
            put("companionReachable", snap.companionReachable)
            put("companionNodeName", snap.companionNodeName ?: JSONObject.NULL)
        }.toString()

        internal fun decodeSnapshot(raw: String): WearCompanionSnapshot {
            val obj = JSONObject(raw)
            val sampleJson = obj.optString("lastSampleJson").takeIf { it.isNotBlank() && it != "null" }
            val statusJson = obj.optString("lastStatusJson").takeIf { it.isNotBlank() && it != "null" }
            val nodeName = obj.optString("companionNodeName").takeIf { it.isNotBlank() && it != "null" }
            return WearCompanionSnapshot(
                lastSample = sampleJson?.let { WearSleepSamplePayload.fromJson(it) },
                lastStatus = statusJson?.let { WatchStatusPayload.fromJson(it) },
                lastStatusReceivedAtEpochMs = obj.optLong("lastStatusReceivedAtEpochMs", 0L),
                companionInstalled = obj.optBoolean("companionInstalled", false),
                companionReachable = obj.optBoolean("companionReachable", false),
                companionNodeName = nodeName
            )
        }

        private fun bytesToHex(bytes: ByteArray): String =
            bytes.joinToString("") { "%02x".format(it) }

        private fun hexToBytesOrNull(hex: String): ByteArray? {
            if (hex.length % 2 != 0) return null
            return runCatching {
                ByteArray(hex.length / 2) { i ->
                    hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                }
            }.getOrNull()
        }
    }
}
