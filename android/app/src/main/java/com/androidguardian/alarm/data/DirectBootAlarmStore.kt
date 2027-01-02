package com.androidguardian.alarm.data

import android.content.Context
import android.provider.Settings
import com.androidguardian.alarm.model.AlarmStoreJson
import com.androidguardian.alarm.model.AlarmStoreSnapshot
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Direct-Boot-safe HMAC-SHA256 persisted alarm store in Device Encrypted (DE) storage.
 *
 * Works before first user unlock (during LOCKED_BOOT_COMPLETED) without loading native libraries
 * or touching Credential Encrypted (CE) storage.
 */
class DirectBootAlarmStore(context: Context) {
    private val deContext: Context = context.createDeviceProtectedStorageContext()
    private val keyFile = File(deContext.filesDir, "guardian_alarm_de.key")
    private val stateFile = File(deContext.filesDir, "guardian_alarm_de_state.json")
    private var cachedKeyBytes: ByteArray? = null

    fun load(): AlarmStoreSnapshot = synchronized(FILE_LOCK) {
        if (!stateFile.exists()) {
            return@synchronized AlarmStoreSnapshot()
        }
        return@synchronized runCatching {
            val envelope = JSONObject(stateFile.readText())
            val payload = envelope.getString("payload")
            val tagHex = envelope.getString("hmac")
            val key = getOrCreateKeyBytesLocked()
            if (!verifyHmacHex(key, payload.toByteArray(Charsets.UTF_8), tagHex)) {
                AlarmStoreSnapshot()
            } else {
                AlarmStoreJson.decodeSnapshot(payload)
            }
        }.getOrElse { AlarmStoreSnapshot() }
    }

    fun save(snapshot: AlarmStoreSnapshot) = synchronized(FILE_LOCK) {
        saveLocked(snapshot)
    }

    fun mutate(transform: (AlarmStoreSnapshot) -> AlarmStoreSnapshot): AlarmStoreSnapshot =
        synchronized(FILE_LOCK) {
            val current = load()
            val updated = transform(current)
            saveLocked(updated)
            updated
        }

    fun lastLoadWasTamperedOrCorrupt(): Boolean = synchronized(FILE_LOCK) {
        if (!stateFile.exists()) return@synchronized false
        runCatching {
            val envelope = JSONObject(stateFile.readText())
            val payload = envelope.getString("payload")
            val tagHex = envelope.getString("hmac")
            val key = getOrCreateKeyBytesLocked()
            !verifyHmacHex(key, payload.toByteArray(Charsets.UTF_8), tagHex)
        }.getOrDefault(true)
    }

    private fun saveLocked(snapshot: AlarmStoreSnapshot) {
        val payload = AlarmStoreJson.encodeSnapshot(snapshot)
        val key = getOrCreateKeyBytesLocked()
        val tag = computeHmacHex(key, payload.toByteArray(Charsets.UTF_8))
        val envelope = JSONObject().apply {
            put("payload", payload)
            put("hmac", tag)
        }
        atomicWriteText(stateFile, envelope.toString())
    }

    private fun getOrCreateKeyBytesLocked(): ByteArray {
        cachedKeyBytes?.let { return it }
        if (keyFile.exists()) {
            val rawHex = keyFile.readText().trim()
            val parsed = hexToBytesOrNull(rawHex)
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

        @Volatile
        private var cachedBootCount = 0L

        /** Cannot change while this process lives, and is read on every accessibility event and DNS query. */
        fun readBootCount(context: Context): Long {
            cachedBootCount.takeIf { it > 0L }?.let { return it }
            return runCatching {
                Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0).toLong()
            }.getOrDefault(0L).also { cachedBootCount = it }
        }

        internal fun computeHmacHex(key: ByteArray, data: ByteArray): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return bytesToHex(mac.doFinal(data))
        }

        internal fun verifyHmacHex(key: ByteArray, data: ByteArray, tagHex: String): Boolean {
            val expected = hexToBytesOrNull(computeHmacHex(key, data)) ?: return false
            val actual = hexToBytesOrNull(tagHex.trim()) ?: return false
            return MessageDigest.isEqual(expected, actual)
        }

        private const val HEX_DIGITS = "0123456789abcdef"

        private fun bytesToHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                append(HEX_DIGITS[v ushr 4])
                append(HEX_DIGITS[v and 0x0F])
            }
        }

        private fun hexToBytesOrNull(hex: String): ByteArray? {
            val clean = hex.trim()
            if (clean.length % 2 != 0 || clean.isEmpty()) return null
            return runCatching {
                ByteArray(clean.length / 2) { i ->
                    clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                }
            }.getOrNull()
        }
    }
}
