package com.androidguardian.data

import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.os.PowerManager
import android.provider.Settings
import com.androidguardian.service.DeviceOwnerManager
import com.androidguardian.service.DeviceOwnerStatus
import com.androidguardian.service.GuardianAccessibilityService
import com.androidguardian.service.GuardianNotificationListenerService
import com.androidguardian.youtube.InnerTubeClient
import com.androidguardian.youtube.MlKitCatGuardPipeline
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import uniffi.guardian_bridge.BudgetUpdateDto
import uniffi.guardian_bridge.ytBudgetRecordWatch
import java.io.File
import java.util.concurrent.Executors

data class EvalLogEntry(
    val videoId: String,
    val title: String,
    val channelName: String = "",
    val block: Boolean,
    val reason: String,
    val score: Float,
    val timestampEpochSec: Long,
    val source: String = "YouTube"
)

data class ActiveYoutubePlayback(
    val videoKey: String,
    val videoId: String?,
    val title: String,
    val channelName: String,
    val isPlaying: Boolean,
    val isClassifying: Boolean,
    val block: Boolean?,
    val probability: Float?,
    val reason: String?,
    val countsTowardTimer: Boolean,
    val updatedAtEpochSec: Long
)

data class BrowserYoutubeHint(
    val packageName: String,
    val videoId: String?,
    val title: String?,
    val updatedAtMs: Long
)

/**
 * Process-wide singleton repository shared across MainActivity/ViewModel,
 * GuardianAccessibilityService, and GuardianNotificationListenerService.
 */
class GuardianRepository private constructor(private val appContext: Context) {
    private val store = GuardianStateStore(appContext)
    private val stateLock = Any()
    private val historyLock = Any()
    private val historyFile = File(appContext.filesDir, "eval_history.json")

    private val deviceOwnerManager = DeviceOwnerManager(appContext)
    private val policyExecutor = Executors.newSingleThreadExecutor()

    init {
        deviceOwnerManager.setPrivateDnsRetryCallback {
            syncDeviceOwnerEnforcementAsync()
        }
    }

    private val _state = MutableStateFlow(store.load())
    val state: StateFlow<GuardianState> = _state.asStateFlow()

    private val _deviceOwnerStatus = MutableStateFlow(deviceOwnerManager.readStatus(_state.value))
    val deviceOwnerStatus: StateFlow<DeviceOwnerStatus> = _deviceOwnerStatus.asStateFlow()

    private val _evalHistory = MutableStateFlow(loadEvalHistory())
    val evalHistory: StateFlow<List<EvalLogEntry>> = _evalHistory.asStateFlow()

    private val _activePlayback = MutableStateFlow<ActiveYoutubePlayback?>(null)
    val activePlayback: StateFlow<ActiveYoutubePlayback?> = _activePlayback.asStateFlow()

    private val _notificationListenerConnected = MutableStateFlow(false)
    val notificationListenerConnected: StateFlow<Boolean> = _notificationListenerConnected.asStateFlow()

    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    @Volatile
    private var browserHint: BrowserYoutubeHint? = null

    @Volatile
    private var foregroundYtTitleHint: Pair<String, Long>? = null

    val catGuardPipeline: MlKitCatGuardPipeline by lazy {
        MlKitCatGuardPipeline(appContext)
    }

    val innerTubeClient: InnerTubeClient by lazy {
        InnerTubeClient()
    }

    fun trimMemory() {
        catGuardPipeline.trimMemory()
    }

    fun refreshFromDisk() {
        synchronized(stateLock) {
            _state.value = store.load()
        }
        synchronized(historyLock) {
            _evalHistory.value = loadEvalHistory()
        }
        refreshDeviceOwnerStatus()
    }

    fun refreshDeviceOwnerStatus(): DeviceOwnerStatus {
        val status = deviceOwnerManager.readStatus(_state.value)
        _deviceOwnerStatus.value = status
        return status
    }

    fun syncDeviceOwnerEnforcement(nowEpochSec: Long = System.currentTimeMillis() / 1000L): DeviceOwnerStatus {
        val current = synchronized(stateLock) { _state.value }
        val status = deviceOwnerManager.applyEnforcement(current, nowEpochSec)
        _deviceOwnerStatus.value = status
        return status
    }

    fun syncDeviceOwnerEnforcementAsync(
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
        onComplete: ((DeviceOwnerStatus) -> Unit)? = null
    ) {
        policyExecutor.execute {
            val status = syncDeviceOwnerEnforcement(nowEpochSec)
            onComplete?.invoke(status)
        }
    }

    fun releaseDeviceOwnerAfterChallenge(): Boolean {
        val packages = synchronized(stateLock) { _state.value.blockedPackages }
        val released = deviceOwnerManager.releaseDeviceOwnerAfterChallenge(packages)
        refreshDeviceOwnerStatus()
        return released
    }

    fun mutateState(transform: (GuardianState) -> GuardianState): GuardianState {
        var policyChanged = false
        val next = synchronized(stateLock) {
            val current = store.load()
            val updated = transform(current).let {
                it.copy(blockedPackages = GuardianStateStore.enforcePermanentPackages(it.blockedPackages))
            }
            policyChanged =
                current.blockedPackages != updated.blockedPackages ||
                current.blockedDomains != updated.blockedDomains ||
                current.pausedUntilEpochSec != updated.pausedUntilEpochSec ||
                current.privateDnsFilterMode != updated.privateDnsFilterMode ||
                current.productionLockdownDebugging != updated.productionLockdownDebugging ||
                current.productionLockdownFactoryReset != updated.productionLockdownFactoryReset ||
                current.setupCompleted != updated.setupCompleted
            store.save(updated)
            _state.value = updated
            updated
        }
        if (policyChanged) {
            syncDeviceOwnerEnforcementAsync()
        }
        return next
    }

    fun recordYoutubeWatchSecs(deltaSecs: Long, nowSec: Long): BudgetUpdateDto? {
        if (deltaSecs <= 0L) return null
        synchronized(stateLock) {
            val current = store.load()
            var budgetJson = current.youtubeBudgetJson
            var remaining = deltaSecs
            var lastUpdate: BudgetUpdateDto? = null
            while (remaining > 0L) {
                val chunk = remaining.coerceAtMost(MAX_RUST_WATCH_CHUNK_SECS)
                val updated = runCatching {
                    ytBudgetRecordWatch(budgetJson, chunk.toULong(), nowSec.toULong())
                }.getOrNull() ?: break
                budgetJson = updated.updatedBudgetJson
                lastUpdate = updated
                remaining -= chunk
            }
            if (lastUpdate != null) {
                val next = current.copy(youtubeBudgetJson = budgetJson)
                store.save(next)
                _state.value = next
            }
            return lastUpdate
        }
    }

    fun updateReelsWindow(countInWindow: Int, windowStartedAtEpochSec: Long?) {
        mutateState { current ->
            current.copy(
                reelsWatchedInWindow = countInWindow.coerceAtLeast(0),
                reelsWindowStartedAtEpochSec = windowStartedAtEpochSec
            )
        }
    }

    fun recordEval(entry: EvalLogEntry) {
        synchronized(historyLock) {
            val updated = (listOf(entry) + _evalHistory.value).take(MAX_EVAL_HISTORY)
            _evalHistory.value = updated
            saveEvalHistory(updated)
        }
    }

    fun setActivePlayback(playback: ActiveYoutubePlayback?) {
        _activePlayback.value = playback
    }

    fun setNotificationListenerConnected(connected: Boolean) {
        _notificationListenerConnected.value = connected
    }

    fun setAccessibilityConnected(connected: Boolean) {
        _accessibilityConnected.value = connected
    }

    fun updateBrowserYoutubeHint(hint: BrowserYoutubeHint?) {
        browserHint = hint
    }

    fun latestBrowserYoutubeHint(): BrowserYoutubeHint? = browserHint

    fun updateForegroundYoutubeTitleHint(title: String?, updatedAtMs: Long) {
        val clean = title?.trim()?.takeIf { it.isNotEmpty() } ?: return
        foregroundYtTitleHint = clean to updatedAtMs
    }

    fun latestForegroundYoutubeTitleHint(): Pair<String, Long>? = foregroundYtTitleHint

    private fun loadEvalHistory(): List<EvalLogEntry> {
        if (!historyFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(historyFile.readText())
            List(arr.length()) { idx ->
                val obj = arr.getJSONObject(idx)
                EvalLogEntry(
                    videoId = obj.optString("video_id", ""),
                    title = obj.optString("title", ""),
                    channelName = obj.optString("channel_name", ""),
                    block = obj.optBoolean("block", false),
                    reason = obj.optString("reason", ""),
                    score = obj.optDouble("score", 0.0).toFloat(),
                    timestampEpochSec = obj.optLong("timestamp_epoch_sec", 0L),
                    source = obj.optString("source", "YouTube")
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun saveEvalHistory(entries: List<EvalLogEntry>) {
        runCatching {
            val arr = JSONArray()
            entries.forEach { e ->
                arr.put(
                    JSONObject().apply {
                        put("video_id", e.videoId)
                        put("title", e.title)
                        put("channel_name", e.channelName)
                        put("block", e.block)
                        put("reason", e.reason)
                        put("score", e.score.toDouble())
                        put("timestamp_epoch_sec", e.timestampEpochSec)
                        put("source", e.source)
                    }
                )
            }
            val tmp = File(historyFile.parentFile, "${historyFile.name}.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(historyFile)) {
                tmp.copyTo(historyFile, overwrite = true)
                tmp.delete()
            }
        }
    }

    companion object {
        private const val MAX_EVAL_HISTORY = 50
        private const val MAX_RUST_WATCH_CHUNK_SECS = 60L

        @Volatile
        private var instance: GuardianRepository? = null

        fun getInstance(context: Context): GuardianRepository =
            instance ?: synchronized(this) {
                instance ?: GuardianRepository(context.applicationContext).also { instance = it }
            }

        fun isNotificationListenerEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val target = ComponentName(context, GuardianNotificationListenerService::class.java)
            return flat.split(':').any { entry ->
                ComponentName.unflattenFromString(entry)?.let { it == target } == true ||
                    entry.contains(target.className)
            }
        }

        fun isAccessibilityServiceEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val target = ComponentName(context, GuardianAccessibilityService::class.java)
            return flat.split(':').any { entry ->
                ComponentName.unflattenFromString(entry)?.let { it == target } == true ||
                    entry.contains(target.className)
            }
        }

        fun isBatteryOptimizationIgnored(context: Context): Boolean =
            runCatching {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                pm?.isIgnoringBatteryOptimizations(context.packageName) == true
            }.getOrDefault(false)

        fun readSystemPrivateDns(context: Context): Pair<String?, String?> {
            val mode = runCatching {
                Settings.Global.getString(context.contentResolver, "private_dns_mode")?.trim()
            }.getOrNull()
            val specifier = runCatching {
                Settings.Global.getString(context.contentResolver, "private_dns_specifier")?.trim()
            }.getOrNull()
            if (!specifier.isNullOrBlank()) {
                return mode to specifier
            }
            val linkHost = runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val lp = cm?.getLinkProperties(cm.activeNetwork)
                lp?.privateDnsServerName?.trim()?.takeIf { it.isNotEmpty() }
            }.getOrNull()
            if (!linkHost.isNullOrBlank()) {
                return (mode?.takeIf { it.isNotBlank() } ?: "hostname") to linkHost
            }
            return mode to specifier
        }
    }
}
