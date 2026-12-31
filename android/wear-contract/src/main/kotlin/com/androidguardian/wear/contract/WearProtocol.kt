package com.androidguardian.wear.contract

/**
 * Shared Wear OS Data Layer protocol between Android Guardian phone (`:app`) and
 * Galaxy Watch 7 companion (`:wear`).
 *
 * Pure Kotlin (zero Android / org.json dependencies) so both modules and JVM tests
 * share identical paths, capability strings, and JSON payload codecs.
 */
object WearProtocol {
    const val CAPABILITY_WATCH_COMPANION = "guardian_watch_companion"

    // Phone -> Watch message paths
    const val PATH_ALARM_START = "/guardian/alarm/start"
    const val PATH_ALARM_STOP = "/guardian/alarm/stop"
    const val PATH_ALARM_SNOOZE = "/guardian/alarm/snooze"
    const val PATH_SLEEP_ARM = "/guardian/sleep/arm"
    const val PATH_SLEEP_DISARM = "/guardian/sleep/disarm"

    // Watch -> Phone message paths
    const val PATH_SLEEP_SAMPLE = "/guardian/sleep/sample"
    const val PATH_WATCH_SNOOZE_REQUEST = "/guardian/watch/snooze_request"
    const val PATH_WATCH_STATUS = "/guardian/watch/status"

    const val DEFAULT_SLEEP_WINDOW_MINUTES = 90
    const val DEFAULT_WATCH_VIBRATION_MAX_DURATION_MS = 5L * 60_000L
}

enum class WearAlarmType {
    DEFAULT,
    IMPORTANT;

    companion object {
        fun fromName(raw: String?): WearAlarmType =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

enum class WearSleepProxyState {
    DEEP_SLEEP_LIKELY,
    LIGHT_OR_REM_OR_AWAKE,
    OFF_BODY_OR_UNKNOWN;

    companion object {
        fun fromName(raw: String?): WearSleepProxyState =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: OFF_BODY_OR_UNKNOWN
    }
}

enum class WearSensorSourceKind {
    STANDARD_SENSORS,
    SAMSUNG_SENSOR_SDK;

    companion object {
        fun fromName(raw: String?): WearSensorSourceKind =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: STANDARD_SENSORS
    }
}

data class AlarmStartPayload(
    val alarmInstanceId: String,
    val type: WearAlarmType = WearAlarmType.DEFAULT,
    val startedAtEpochMs: Long,
    val maxDurationMs: Long = WearProtocol.DEFAULT_WATCH_VIBRATION_MAX_DURATION_MS,
    val label: String = "Guardian Alarm"
) {
    fun toJson(): String = WearJsonCodec.encodeObject(
        linkedMapOf(
            "alarmInstanceId" to alarmInstanceId,
            "type" to type.name,
            "startedAtEpochMs" to startedAtEpochMs,
            "maxDurationMs" to maxDurationMs,
            "label" to label
        )
    )

    fun toBytes(): ByteArray = toJson().toByteArray(Charsets.UTF_8)

    companion object {
        fun fromJson(raw: String): AlarmStartPayload? {
            val map = WearJsonCodec.decodeFlatObject(raw) ?: return null
            val id = map["alarmInstanceId"]?.toString()?.takeIf { it.isNotBlank() } ?: return null
            val started = (map["startedAtEpochMs"] as? Number)?.toLong() ?: 0L
            val maxDur = (map["maxDurationMs"] as? Number)?.toLong()
                ?: WearProtocol.DEFAULT_WATCH_VIBRATION_MAX_DURATION_MS
            val label = map["label"]?.toString()?.takeIf { it.isNotBlank() } ?: "Guardian Alarm"
            return AlarmStartPayload(
                alarmInstanceId = id,
                type = WearAlarmType.fromName(map["type"]?.toString()),
                startedAtEpochMs = started,
                maxDurationMs = maxDur.coerceIn(1_000L, 15L * 60_000L),
                label = label
            )
        }

        fun fromBytes(bytes: ByteArray): AlarmStartPayload? =
            fromJson(bytes.toString(Charsets.UTF_8))
    }
}

data class AlarmStopPayload(
    val alarmInstanceId: String
) {
    fun toJson(): String = WearJsonCodec.encodeObject(
        linkedMapOf("alarmInstanceId" to alarmInstanceId)
    )

    fun toBytes(): ByteArray = toJson().toByteArray(Charsets.UTF_8)

    companion object {
        fun fromJson(raw: String): AlarmStopPayload? {
            val map = WearJsonCodec.decodeFlatObject(raw) ?: return null
            val id = map["alarmInstanceId"]?.toString().orEmpty()
            return AlarmStopPayload(alarmInstanceId = id)
        }

        fun fromBytes(bytes: ByteArray): AlarmStopPayload? =
            fromJson(bytes.toString(Charsets.UTF_8))
    }
}

data class AlarmSnoozePayload(
    val alarmInstanceId: String,
    val snoozeUntilEpochMs: Long
) {
    fun toJson(): String = WearJsonCodec.encodeObject(
        linkedMapOf(
            "alarmInstanceId" to alarmInstanceId,
            "snoozeUntilEpochMs" to snoozeUntilEpochMs
        )
    )

    fun toBytes(): ByteArray = toJson().toByteArray(Charsets.UTF_8)

    companion object {
        fun fromJson(raw: String): AlarmSnoozePayload? {
            val map = WearJsonCodec.decodeFlatObject(raw) ?: return null
            val id = map["alarmInstanceId"]?.toString()?.takeIf { it.isNotBlank() } ?: return null
            val until = (map["snoozeUntilEpochMs"] as? Number)?.toLong() ?: 0L
            return AlarmSnoozePayload(alarmInstanceId = id, snoozeUntilEpochMs = until)
        }

        fun fromBytes(bytes: ByteArray): AlarmSnoozePayload? =
            fromJson(bytes.toString(Charsets.UTF_8))
    }
}

data class SleepArmPayload(
    val alarmInstanceId: String,
    val alarmTriggerEpochMs: Long,
    val windowMinutes: Int = WearProtocol.DEFAULT_SLEEP_WINDOW_MINUTES
) {
    fun toJson(): String = WearJsonCodec.encodeObject(
        linkedMapOf(
            "alarmInstanceId" to alarmInstanceId,
            "alarmTriggerEpochMs" to alarmTriggerEpochMs,
            "windowMinutes" to windowMinutes
        )
    )

    fun toBytes(): ByteArray = toJson().toByteArray(Charsets.UTF_8)

    companion object {
        fun fromJson(raw: String): SleepArmPayload? {
            val map = WearJsonCodec.decodeFlatObject(raw) ?: return null
            val id = map["alarmInstanceId"]?.toString()?.takeIf { it.isNotBlank() } ?: return null
            val trig = (map["alarmTriggerEpochMs"] as? Number)?.toLong() ?: return null
            val win = ((map["windowMinutes"] as? Number)?.toInt()
                ?: WearProtocol.DEFAULT_SLEEP_WINDOW_MINUTES).coerceIn(10, 240)
            return SleepArmPayload(
                alarmInstanceId = id,
                alarmTriggerEpochMs = trig,
                windowMinutes = win
            )
        }

        fun fromBytes(bytes: ByteArray): SleepArmPayload? =
            fromJson(bytes.toString(Charsets.UTF_8))
    }
}

data class SleepDisarmPayload(
    val alarmInstanceId: String
) {
    fun toJson(): String = WearJsonCodec.encodeObject(
        linkedMapOf("alarmInstanceId" to alarmInstanceId)
    )

    fun toBytes(): ByteArray = toJson().toByteArray(Charsets.UTF_8)

    companion object {
        fun fromJson(raw: String): SleepDisarmPayload? {
            val map = WearJsonCodec.decodeFlatObject(raw) ?: return null
            return SleepDisarmPayload(alarmInstanceId = map["alarmInstanceId"]?.toString().orEmpty())
        }

        fun fromBytes(bytes: ByteArray): SleepDisarmPayload? =
            fromJson(bytes.toString(Charsets.UTF_8))
    }
}

data class WearSleepSamplePayload(
    val timestampEpochMs: Long,
    val state: WearSleepProxyState,
    val motionVar: Double,
    val hrBpm: Double,
    val rmssdMs: Double? = null,
    val hrBaselineBpm: Double,
    val source: WearSensorSourceKind = WearSensorSourceKind.STANDARD_SENSORS
) {
    fun toJson(): String = WearJsonCodec.encodeObject(
        linkedMapOf(
            "timestampEpochMs" to timestampEpochMs,
            "state" to state.name,
            "motionVar" to sanitizeDouble(motionVar),
            "hrBpm" to sanitizeDouble(hrBpm),
            "rmssdMs" to rmssdMs?.let { sanitizeDouble(it) },
            "hrBaselineBpm" to sanitizeDouble(hrBaselineBpm),
            "source" to source.name
        )
    )

    fun toBytes(): ByteArray = toJson().toByteArray(Charsets.UTF_8)

    companion object {
        private fun sanitizeDouble(v: Double): Double = if (v.isFinite()) v else 0.0

        fun fromJson(raw: String): WearSleepSamplePayload? {
            val map = WearJsonCodec.decodeFlatObject(raw) ?: return null
            val ts = (map["timestampEpochMs"] as? Number)?.toLong() ?: return null
            val state = WearSleepProxyState.fromName(map["state"]?.toString())
            val motionVar = (map["motionVar"] as? Number)?.toDouble() ?: 0.0
            val hrBpm = (map["hrBpm"] as? Number)?.toDouble() ?: 0.0
            val rmssd = (map["rmssdMs"] as? Number)?.toDouble()
            val baseline = (map["hrBaselineBpm"] as? Number)?.toDouble() ?: 0.0
            val source = WearSensorSourceKind.fromName(map["source"]?.toString())
            return WearSleepSamplePayload(
                timestampEpochMs = ts,
                state = state,
                motionVar = motionVar,
                hrBpm = hrBpm,
                rmssdMs = rmssd,
                hrBaselineBpm = baseline,
                source = source
            )
        }

        fun fromBytes(bytes: ByteArray): WearSleepSamplePayload? =
            fromJson(bytes.toString(Charsets.UTF_8))
    }
}

data class WatchSnoozeRequestPayload(
    val alarmInstanceId: String
) {
    fun toJson(): String = WearJsonCodec.encodeObject(
        linkedMapOf("alarmInstanceId" to alarmInstanceId)
    )

    fun toBytes(): ByteArray = toJson().toByteArray(Charsets.UTF_8)

    companion object {
        fun fromJson(raw: String): WatchSnoozeRequestPayload? {
            val map = WearJsonCodec.decodeFlatObject(raw) ?: return null
            val id = map["alarmInstanceId"]?.toString()?.takeIf { it.isNotBlank() } ?: return null
            return WatchSnoozeRequestPayload(alarmInstanceId = id)
        }

        fun fromBytes(bytes: ByteArray): WatchSnoozeRequestPayload? =
            fromJson(bytes.toString(Charsets.UTF_8))
    }
}

data class WatchStatusPayload(
    val batteryPercent: Int,
    val sensorSource: WearSensorSourceKind = WearSensorSourceKind.STANDARD_SENSORS,
    val companionVersion: String,
    val lastSampleEpochMs: Long = 0L,
    val armedAlarmInstanceId: String? = null
) {
    fun toJson(): String = WearJsonCodec.encodeObject(
        linkedMapOf(
            "batteryPercent" to batteryPercent.coerceIn(-1, 100),
            "sensorSource" to sensorSource.name,
            "companionVersion" to companionVersion,
            "lastSampleEpochMs" to lastSampleEpochMs,
            "armedAlarmInstanceId" to armedAlarmInstanceId
        )
    )

    fun toBytes(): ByteArray = toJson().toByteArray(Charsets.UTF_8)

    companion object {
        fun fromJson(raw: String): WatchStatusPayload? {
            val map = WearJsonCodec.decodeFlatObject(raw) ?: return null
            val battery = (map["batteryPercent"] as? Number)?.toInt() ?: -1
            val source = WearSensorSourceKind.fromName(map["sensorSource"]?.toString())
            val version = map["companionVersion"]?.toString().orEmpty()
            val lastSample = (map["lastSampleEpochMs"] as? Number)?.toLong() ?: 0L
            val armed = map["armedAlarmInstanceId"]?.toString()?.takeIf { it.isNotBlank() }
            return WatchStatusPayload(
                batteryPercent = battery,
                sensorSource = source,
                companionVersion = version,
                lastSampleEpochMs = lastSample,
                armedAlarmInstanceId = armed
            )
        }

        fun fromBytes(bytes: ByteArray): WatchStatusPayload? =
            fromJson(bytes.toString(Charsets.UTF_8))
    }
}

/**
 * Minimal deterministic flat JSON object codec (strings, numbers, booleans, nulls)
 * with zero external runtime dependencies.
 */
internal object WearJsonCodec {
    fun encodeObject(fields: Map<String, Any?>): String {
        val sb = StringBuilder()
        sb.append('{')
        var first = true
        for ((k, v) in fields) {
            if (!first) sb.append(',')
            first = false
            appendQuoted(sb, k)
            sb.append(':')
            when (v) {
                null -> sb.append("null")
                is Boolean -> sb.append(if (v) "true" else "false")
                is Int, is Long -> sb.append(v.toString())
                is Double -> sb.append(if (v.isFinite()) v.toString() else "0.0")
                is Float -> sb.append(if (v.isFinite()) v.toString() else "0.0")
                else -> appendQuoted(sb, v.toString())
            }
        }
        sb.append('}')
        return sb.toString()
    }

    private fun appendQuoted(sb: StringBuilder, text: String) {
        sb.append('"')
        for (ch in text) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    fun decodeFlatObject(raw: String): Map<String, Any?>? {
        val parser = Parser(raw)
        return parser.parseObject()
    }

    private class Parser(private val s: String) {
        private var pos = 0

        fun parseObject(): Map<String, Any?>? {
            skipWs()
            if (pos >= s.length || s[pos] != '{') return null
            pos++
            val result = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return result
            }
            while (pos < s.length) {
                skipWs()
                val key = parseString() ?: return null
                skipWs()
                if (pos >= s.length || s[pos] != ':') return null
                pos++
                skipWs()
                val value = parsePrimitive() ?: if (wasNull) null else return null
                result[key] = value
                skipWs()
                if (pos < s.length && s[pos] == ',') {
                    pos++
                    continue
                }
                if (pos < s.length && s[pos] == '}') {
                    pos++
                    return result
                }
                return null
            }
            return null
        }

        private var wasNull = false

        private fun parsePrimitive(): Any? {
            wasNull = false
            if (pos >= s.length) return null
            return when (s[pos]) {
                '"' -> parseString()
                't' -> if (s.startsWith("true", pos)) { pos += 4; true } else null
                'f' -> if (s.startsWith("false", pos)) { pos += 5; false } else null
                'n' -> if (s.startsWith("null", pos)) { pos += 4; wasNull = true; null } else null
                else -> parseNumber()
            }
        }

        private fun parseString(): String? {
            if (pos >= s.length || s[pos] != '"') return null
            pos++
            val sb = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) return null
                        when (val esc = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) return null
                                val code = s.substring(pos, pos + 4).toIntOrNull(16) ?: return null
                                pos += 4
                                sb.append(code.toChar())
                            }
                            else -> return null
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            return null
        }

        private fun parseNumber(): Number? {
            val start = pos
            if (pos < s.length && (s[pos] == '-' || s[pos] == '+')) pos++
            while (pos < s.length && s[pos].isDigit()) pos++
            var isFloat = false
            if (pos < s.length && s[pos] == '.') {
                isFloat = true
                pos++
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '-' || s[pos] == '+')) pos++
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            if (pos == start) return null
            val token = s.substring(start, pos)
            return if (isFloat) token.toDoubleOrNull() else token.toLongOrNull()
        }

        private fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }
    }
}
