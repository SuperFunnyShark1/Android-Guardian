package com.androidguardian.data

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import com.androidguardian.BuildConfig
import com.androidguardian.alarm.challenge.photo.OnnxMobileClipPhotoVerifier
import com.androidguardian.alarm.data.AlarmLockPolicy
import com.androidguardian.alarm.data.AlarmMutationCheck
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.data.MorningFocusLockManager
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmStoreJson
import com.androidguardian.alarm.model.AlarmStoreSnapshot
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.DebugFakeSleepMode
import com.androidguardian.alarm.model.GuardianAlarm
import com.androidguardian.alarm.model.SimonSaysConfig
import com.androidguardian.alarm.scheduler.AlarmNotificationHelper
import com.androidguardian.alarm.scheduler.AlarmScheduler
import com.androidguardian.alarm.service.AlarmRingingService
import com.androidguardian.alarm.sleep.GalaxyWatchDetector
import com.androidguardian.alarm.sleep.HealthConnectSleepStageProvider
import com.androidguardian.service.DeviceOwnerManager
import com.androidguardian.service.DeviceOwnerStatus
import com.androidguardian.service.GuardianAccessibilityService
import com.androidguardian.service.GuardianDnsVpnService
import com.androidguardian.service.GuardianNotificationListenerService
import com.androidguardian.service.NetClockGuard
import com.androidguardian.service.YouTubeAntiBypassDetector
import com.androidguardian.service.YouTubeBypassScanResult
import com.androidguardian.youtube.InnerTubeClient
import com.androidguardian.youtube.MlKitCatGuardPipeline
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import uniffi.guardian_bridge.BudgetUpdateDto
import uniffi.guardian_bridge.hiddenDefaultUrlPathsList
import uniffi.guardian_bridge.youtubeProxyDomains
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
    private val policyExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "GuardianPolicyWorker").apply { isDaemon = true }
    }
    private val netClockGuard = NetClockGuard()

    private val _state = MutableStateFlow(store.load())
    val state: StateFlow<GuardianState> = _state.asStateFlow()

    private val _deviceOwnerStatus = MutableStateFlow(deviceOwnerManager.readStatus(_state.value))
    val deviceOwnerStatus: StateFlow<DeviceOwnerStatus> = _deviceOwnerStatus.asStateFlow()

    private val _youtubeBypassScan = MutableStateFlow(YouTubeBypassScanResult())
    val youtubeBypassScan: StateFlow<YouTubeBypassScanResult> = _youtubeBypassScan.asStateFlow()

    private val _vpnActive = MutableStateFlow(false)
    val vpnActive: StateFlow<Boolean> = _vpnActive.asStateFlow()

    private val _vpnRevoked = MutableStateFlow(false)
    val vpnRevoked: StateFlow<Boolean> = _vpnRevoked.asStateFlow()

    private val _clockTamperDetected = MutableStateFlow(false)
    val clockTamperDetected: StateFlow<Boolean> = _clockTamperDetected.asStateFlow()

    private val _evalHistory = MutableStateFlow(loadEvalHistory())
    val evalHistory: StateFlow<List<EvalLogEntry>> = _evalHistory.asStateFlow()

    private val _activePlayback = MutableStateFlow<ActiveYoutubePlayback?>(null)
    val activePlayback: StateFlow<ActiveYoutubePlayback?> = _activePlayback.asStateFlow()

    private val _notificationListenerConnected = MutableStateFlow(false)
    val notificationListenerConnected: StateFlow<Boolean> = _notificationListenerConnected.asStateFlow()

    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    val directBootAlarmStore: DirectBootAlarmStore = DirectBootAlarmStore(appContext)
    private val _alarmSnapshot = MutableStateFlow(directBootAlarmStore.load())
    val alarmSnapshot: StateFlow<AlarmStoreSnapshot> = _alarmSnapshot.asStateFlow()

    val watchDetector: GalaxyWatchDetector by lazy {
        GalaxyWatchDetector(appContext)
    }

    val sleepStageProvider: HealthConnectSleepStageProvider by lazy {
        HealthConnectSleepStageProvider(appContext, watchDetector)
    }

    val alarmPhotoVerifier: OnnxMobileClipPhotoVerifier by lazy {
        OnnxMobileClipPhotoVerifier(appContext)
    }

    init {
        netClockGuard.seedFromSystem(
            wallClockSec = System.currentTimeMillis() / 1000L,
            elapsedRealtimeMs = SystemClock.elapsedRealtime()
        )
        deviceOwnerManager.setPrivateDnsRetryCallback {
            syncDeviceOwnerEnforcementAsync()
        }
        policyExecutor.execute {
            refreshYoutubeBypassScan()
        }
    }

    /** Watch time held in memory but not yet written; guarded by [stateLock]. */
    private var budgetSavePending = false
    private var lastStateSaveElapsedMs = 0L

    private fun saveStateLocked(state: GuardianState) {
        store.save(state)
        budgetSavePending = false
        lastStateSaveElapsedMs = SystemClock.elapsedRealtime()
    }

    private fun flushPendingBudget() {
        synchronized(stateLock) {
            if (budgetSavePending) saveStateLocked(_state.value)
        }
    }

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

    val artworkGallery: ArtworkGalleryManager by lazy {
        ArtworkGalleryManager(appContext)
    }

    fun trimMemory() {
        catGuardPipeline.trimMemory()
        artworkGallery.clear()
        alarmPhotoVerifier.unload()
    }

    fun effectiveNowEpochMs(): Long {
        val wallMs = System.currentTimeMillis()
        val effSec = effectiveNowEpochSec()
        return if (kotlin.math.abs(wallMs / 1000L - effSec) <= 2L) wallMs else effSec * 1000L
    }

    fun morningFocusLockRemainingMs(nowEpochMs: Long = effectiveNowEpochMs()): Long {
        val snap = _alarmSnapshot.value
        val bootCount = DirectBootAlarmStore.readBootCount(appContext)
        val deRem = MorningFocusLockManager.remainingMs(
            lockState = snap.morningFocusLock,
            effectiveNowEpochMs = nowEpochMs,
            nowElapsedMs = SystemClock.elapsedRealtime(),
            currentBootCount = bootCount
        )
        val ceMirrorRem = (_state.value.postWakeupBlockUntilEpochMs?.let { it - nowEpochMs } ?: 0L)
            .coerceAtLeast(0L)
        return maxOf(deRem, ceMirrorRem)
    }

    fun isAlarmPowerOffGuardActive(): Boolean {
        val rt = _alarmSnapshot.value.activeRuntime
        return rt != null && rt.isRingingOrChallenged()
    }

    fun enterAlarmLockTask(activity: Activity): Boolean =
        deviceOwnerManager.enterAlarmLockTask(activity, _state.value.setupCompleted)

    fun exitAlarmLockTask(activity: Activity?) {
        deviceOwnerManager.exitAlarmLockTask(activity)
    }

    fun refreshAlarmStateFromDisk() {
        val snap = directBootAlarmStore.load()
        _alarmSnapshot.value = snap
        mirrorAlarmSnapshotToCeStoreLocked(snap)
    }

    private fun mirrorAlarmSnapshotToCeStoreLocked(snap: AlarmStoreSnapshot) {
        val nowMs = effectiveNowEpochMs()
        val bootCount = DirectBootAlarmStore.readBootCount(appContext)
        val lockRem = MorningFocusLockManager.remainingMs(
            lockState = snap.morningFocusLock,
            effectiveNowEpochMs = nowMs,
            nowElapsedMs = SystemClock.elapsedRealtime(),
            currentBootCount = bootCount
        )
        val effectiveLockUntil = if (lockRem > 0L) snap.morningFocusLock?.activeUntilEpochMs else null
        val jsonMirror = AlarmStoreJson.encodeSnapshot(snap)
        synchronized(stateLock) {
            val cur = _state.value
            if (cur.alarmStateMirrorJson != jsonMirror || cur.postWakeupBlockUntilEpochMs != effectiveLockUntil) {
                val updated = cur.copy(
                    alarmStateMirrorJson = jsonMirror,
                    postWakeupBlockUntilEpochMs = effectiveLockUntil
                )
                saveStateLocked(updated)
                _state.value = updated
            }
        }
    }

    fun upsertAlarm(alarm: GuardianAlarm): AlarmMutationCheck {
        val nowMs = effectiveNowEpochMs()
        val wallMs = System.currentTimeMillis()
        val elapsedMs = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(appContext)
        val curSnap = directBootAlarmStore.load()
        val existing = curSnap.alarms.firstOrNull { it.id == alarm.id }
        if (existing != null) {
            val check = AlarmLockPolicy.canMutateAlarm(
                existing = existing,
                proposed = alarm,
                activeRuntime = curSnap.activeRuntime,
                effectiveNowEpochMs = nowMs,
                rawWallClockMs = wallMs,
                elapsedRealtimeMs = elapsedMs,
                currentBootCount = bootCount,
                monotonicAnchorEpochMs = curSnap.monotonicAnchorEpochMs,
                monotonicAnchorElapsedMs = curSnap.monotonicAnchorElapsedMs,
                monotonicAnchorBootCount = curSnap.monotonicAnchorBootCount
            )
            if (check is AlarmMutationCheck.Denied) return check
        }

        val normalizedTrigger = if (alarm.enabled) {
            AlarmLockPolicy.computeNextTriggerEpochMs(
                hour = alarm.hour,
                minute = alarm.minute,
                repeatDays = alarm.repeatDays,
                nowEpochMs = nowMs
            )
        } else {
            null
        }
        val toSave = alarm.copy(
            simonSaysConfig = alarm.simonSaysConfig.validated(),
            nextTriggerEpochMs = normalizedTrigger,
            dismissedOccurrenceTriggerMs = null,
            createdAtEpochMs = if (alarm.createdAtEpochMs > 0L) alarm.createdAtEpochMs else nowMs,
            updatedAtEpochMs = nowMs
        )

        directBootAlarmStore.mutate { cur ->
            val nextList = if (cur.alarms.any { it.id == toSave.id }) {
                cur.alarms.map { if (it.id == toSave.id) toSave else it }
            } else {
                cur.alarms + toSave
            }
            cur.copy(alarms = nextList.sortedWith(compareBy({ it.hour }, { it.minute }, { it.label })))
        }
        val rescheduled = AlarmScheduler.rescheduleAll(appContext, directBootAlarmStore, nowMs)
        _alarmSnapshot.value = rescheduled
        mirrorAlarmSnapshotToCeStoreLocked(rescheduled)
        return AlarmMutationCheck.Allowed
    }

    fun toggleAlarmEnabled(alarmId: String, enabled: Boolean): AlarmMutationCheck {
        val nowMs = effectiveNowEpochMs()
        val wallMs = System.currentTimeMillis()
        val elapsedMs = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(appContext)
        val curSnap = directBootAlarmStore.load()
        val existing = curSnap.alarms.firstOrNull { it.id == alarmId }
            ?: return AlarmMutationCheck.Denied("Alarm not found")
        val proposed = existing.copy(enabled = enabled)
        val check = AlarmLockPolicy.canMutateAlarm(
            existing = existing,
            proposed = proposed,
            activeRuntime = curSnap.activeRuntime,
            effectiveNowEpochMs = nowMs,
            rawWallClockMs = wallMs,
            elapsedRealtimeMs = elapsedMs,
            currentBootCount = bootCount,
            monotonicAnchorEpochMs = curSnap.monotonicAnchorEpochMs,
            monotonicAnchorElapsedMs = curSnap.monotonicAnchorElapsedMs,
            monotonicAnchorBootCount = curSnap.monotonicAnchorBootCount
        )
        if (check is AlarmMutationCheck.Denied) return check

        val triggerMs = if (enabled) {
            AlarmLockPolicy.computeNextTriggerEpochMs(existing.hour, existing.minute, existing.repeatDays, nowMs)
        } else {
            null
        }
        directBootAlarmStore.mutate { cur ->
            cur.copy(
                alarms = cur.alarms.map {
                    if (it.id == alarmId) {
                        it.copy(
                            enabled = enabled,
                            nextTriggerEpochMs = triggerMs,
                            dismissedOccurrenceTriggerMs = null,
                            updatedAtEpochMs = nowMs
                        )
                    } else {
                        it
                    }
                }
            )
        }
        val rescheduled = AlarmScheduler.rescheduleAll(appContext, directBootAlarmStore, nowMs)
        _alarmSnapshot.value = rescheduled
        mirrorAlarmSnapshotToCeStoreLocked(rescheduled)
        return AlarmMutationCheck.Allowed
    }

    fun deleteAlarm(alarmId: String): AlarmMutationCheck {
        val nowMs = effectiveNowEpochMs()
        val wallMs = System.currentTimeMillis()
        val elapsedMs = SystemClock.elapsedRealtime()
        val bootCount = DirectBootAlarmStore.readBootCount(appContext)
        val curSnap = directBootAlarmStore.load()
        val existing = curSnap.alarms.firstOrNull { it.id == alarmId }
            ?: return AlarmMutationCheck.Denied("Alarm not found")
        val check = AlarmLockPolicy.canMutateAlarm(
            existing = existing,
            proposed = null,
            activeRuntime = curSnap.activeRuntime,
            effectiveNowEpochMs = nowMs,
            rawWallClockMs = wallMs,
            elapsedRealtimeMs = elapsedMs,
            currentBootCount = bootCount,
            monotonicAnchorEpochMs = curSnap.monotonicAnchorEpochMs,
            monotonicAnchorElapsedMs = curSnap.monotonicAnchorElapsedMs,
            monotonicAnchorBootCount = curSnap.monotonicAnchorBootCount
        )
        if (check is AlarmMutationCheck.Denied) return check

        directBootAlarmStore.mutate { cur ->
            cur.copy(alarms = cur.alarms.filterNot { it.id == alarmId })
        }
        val rescheduled = AlarmScheduler.rescheduleAll(appContext, directBootAlarmStore, nowMs)
        _alarmSnapshot.value = rescheduled
        mirrorAlarmSnapshotToCeStoreLocked(rescheduled)
        return AlarmMutationCheck.Allowed
    }

    fun setDebugFakeSleepMode(mode: DebugFakeSleepMode) {
        if (!BuildConfig.DEBUG) return
        val next = directBootAlarmStore.mutate { cur ->
            cur.copy(debugFakeSleepMode = mode, debugFakeSleepCalls = 0)
        }
        _alarmSnapshot.value = next
    }

    fun triggerDebugTestAlarm(type: AlarmType = AlarmType.DEFAULT, delayMs: Long = 0L) {
        if (!BuildConfig.DEBUG) return
        val nowMs = System.currentTimeMillis()
        val nowZdt = java.time.Instant.ofEpochMilli(nowMs + delayMs)
            .atZone(java.time.ZoneId.systemDefault())
        val testAlarmId = "dev_test_alarm"
        val testAlarm = GuardianAlarm(
            id = testAlarmId,
            label = if (type == AlarmType.IMPORTANT) "Dev Golden Alarm" else "Dev Test Alarm",
            hour = nowZdt.hour,
            minute = nowZdt.minute,
            repeatDays = emptySet(),
            enabled = true,
            type = type,
            simonSaysConfig = SimonSaysConfig.defaultFor(type),
            requiredPhotoItemKeys = GuardianAlarm.defaultPhotoItemsFor(type),
            createdAtEpochMs = nowMs,
            updatedAtEpochMs = nowMs,
            nextTriggerEpochMs = nowMs + delayMs
        )
        directBootAlarmStore.mutate { cur ->
            val updated = cur.alarms.filterNot { it.id == testAlarmId } + testAlarm
            cur.copy(alarms = updated, debugFakeSleepCalls = 0)
        }
        if (delayMs <= 0L) {
            val triggerIntent = android.content.Intent(appContext, com.androidguardian.alarm.scheduler.AlarmTriggerReceiver::class.java).apply {
                action = com.androidguardian.alarm.scheduler.AlarmTriggerReceiver.ACTION_ALARM_FIRE
                putExtra(com.androidguardian.alarm.scheduler.AlarmTriggerReceiver.EXTRA_ALARM_ID, testAlarmId)
                putExtra(com.androidguardian.alarm.scheduler.AlarmTriggerReceiver.EXTRA_SCHEDULED_TRIGGER_MS, nowMs)
            }
            appContext.sendBroadcast(triggerIntent)
        } else {
            val am = appContext.getSystemService(Context.ALARM_SERVICE) as? android.app.AlarmManager
            val pi = android.app.PendingIntent.getBroadcast(
                appContext,
                "dev_test_fire".hashCode(),
                android.content.Intent(appContext, com.androidguardian.alarm.scheduler.AlarmTriggerReceiver::class.java).apply {
                    action = com.androidguardian.alarm.scheduler.AlarmTriggerReceiver.ACTION_ALARM_FIRE
                    putExtra(com.androidguardian.alarm.scheduler.AlarmTriggerReceiver.EXTRA_ALARM_ID, testAlarmId)
                    putExtra(com.androidguardian.alarm.scheduler.AlarmTriggerReceiver.EXTRA_SCHEDULED_TRIGGER_MS, nowMs + delayMs)
                },
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            am?.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, nowMs + delayMs, pi)
        }
        refreshAlarmStateFromDisk()
    }

    fun triggerDebugWakeUpCheckNow() {
        if (!BuildConfig.DEBUG) return
        AlarmRingingService.startWakeUpCheck(
            context = appContext,
            alarmId = "dev_test_alarm",
            alarmLabel = "Dev Still-Awake Check"
        )
        refreshAlarmStateFromDisk()
    }

    fun resetDebugAlarmLocksAndState() {
        if (!BuildConfig.DEBUG) return
        AlarmRingingService.sendCommand(appContext, AlarmRingingService.ACTION_FORCE_STOP_DEV)
        val cleared = directBootAlarmStore.mutate { cur ->
            cur.copy(
                activeRuntime = null,
                morningFocusLock = null,
                pendingWakeUpCheck = null,
                debugFakeSleepCalls = 0
            )
        }
        _alarmSnapshot.value = cleared
        mirrorAlarmSnapshotToCeStoreLocked(cleared)
        AlarmNotificationHelper.cancelAlarmStatusNotifications(appContext)
        AlarmNotificationHelper.cancelMorningFocusNotification(appContext)
        AlarmScheduler.rescheduleAll(appContext, directBootAlarmStore, System.currentTimeMillis())
        syncDeviceOwnerEnforcementAsync()
    }

    fun clearMorningFocusLockIfExpired() {
        val snap = directBootAlarmStore.load()
        if (snap.morningFocusLock == null && _state.value.postWakeupBlockUntilEpochMs == null) return
        if (morningFocusLockRemainingMs() > 0L) return
        val next = directBootAlarmStore.mutate { cur -> cur.copy(morningFocusLock = null) }
        _alarmSnapshot.value = next
        mirrorAlarmSnapshotToCeStoreLocked(next)
        AlarmNotificationHelper.cancelMorningFocusNotification(appContext)
        syncDeviceOwnerEnforcementAsync()
    }

    fun effectiveNowEpochSec(): Long {
        val effective = netClockGuard.effectiveNowSec(
            wallClockSec = System.currentTimeMillis() / 1000L,
            elapsedRealtimeMs = SystemClock.elapsedRealtime()
        )
        if (_clockTamperDetected.value != netClockGuard.clockTamperDetected) {
            _clockTamperDetected.value = netClockGuard.clockTamperDetected
        }
        return effective
    }

    fun syncNetClockAsync() {
        policyExecutor.execute {
            val netSec = NetClockGuard.fetchHttpsDateEpochSec() ?: return@execute
            netClockGuard.updateNetAnchor(netSec, SystemClock.elapsedRealtime())
            _clockTamperDetected.value = false
        }
    }

    fun runBackground(task: () -> Unit) {
        policyExecutor.execute(task)
    }

    fun refreshYoutubeBypassScan(): YouTubeBypassScanResult {
        val allowed = synchronized(stateLock) { _state.value.allowedBypassPackages }
        lastScannedAllowed = allowed
        val scan = YouTubeAntiBypassDetector.scanDevice(appContext, allowed.toSet())
        _youtubeBypassScan.value = scan
        return scan
    }

    fun refreshYoutubeBypassScanAsync(syncDeviceOwnerAfter: Boolean = false) {
        policyExecutor.execute {
            refreshYoutubeBypassScan()
            if (syncDeviceOwnerAfter) {
                syncDeviceOwnerEnforcement()
            }
        }
    }

    fun isPackageBlocked(pkg: String, nowSec: Long): Boolean {
        val cur = _state.value
        val clean = pkg.trim()
        if (clean.isEmpty()) return false
        if (cur.blockedPackages.any { it.equals(clean, ignoreCase = true) }) return true
        if (cur.youtubeGuardEnabled && !cur.isPaused(nowSec) && _youtubeBypassScan.value.isAutoBlocked(clean)) return true
        return false
    }

    fun setVpnActive(active: Boolean) {
        _vpnActive.value = active
    }

    fun setVpnRevoked(revoked: Boolean) {
        _vpnRevoked.value = revoked
    }

    fun refreshFromDisk() {
        synchronized(stateLock) {
            flushPendingBudget()
            _state.value = store.load()
        }
        synchronized(historyLock) {
            _evalHistory.value = loadEvalHistory()
        }
        refreshAlarmStateFromDisk()
        refreshDeviceOwnerStatus()
    }

    fun refreshDeviceOwnerStatus(): DeviceOwnerStatus {
        val status = deviceOwnerManager.readStatus(_state.value)
        _deviceOwnerStatus.value = status
        return status
    }

    fun syncDeviceOwnerEnforcement(nowEpochSec: Long = effectiveNowEpochSec()): DeviceOwnerStatus {
        val current = synchronized(stateLock) { _state.value }
        val proxies = runCatching { youtubeProxyDomains() }.getOrDefault(emptyList())
        val hiddenPaths = runCatching { hiddenDefaultUrlPathsList() }.getOrDefault(emptyList())
        val extraBypass = _youtubeBypassScan.value.autoBlockedPackages
        val isPaused = current.isPaused(nowEpochSec)
        val rawMorningLockActive = morningFocusLockRemainingMs(nowEpochSec * 1000L) > 0L
        val effectiveMorningLockActive = rawMorningLockActive && !isPaused
        val extraMorningPkgs = if (effectiveMorningLockActive) {
            MorningFocusLockManager.MORNING_LOCK_PACKAGES
        } else {
            emptySet()
        }
        val effectiveExtraBypass = if (current.youtubeGuardEnabled && !isPaused) {
            extraBypass
        } else {
            emptySet()
        }
        val unsuspendMorningPkgs = if (!effectiveMorningLockActive) {
            MorningFocusLockManager.computePackagesToUnsuspendOnExpiry(
                lockState = _alarmSnapshot.value.morningFocusLock,
                permanentlyBlockedPackages = current.blockedPackages,
                bypassAutoBlockedPackages = effectiveExtraBypass
            )
        } else {
            emptySet()
        }
        val status = deviceOwnerManager.applyEnforcement(
            state = current,
            nowEpochSec = nowEpochSec,
            extraBlockedPackages = extraBypass,
            youtubeProxyDomains = proxies,
            hiddenDefaultUrlPaths = hiddenPaths,
            morningFocusLockActive = rawMorningLockActive,
            extraMorningLockPackages = extraMorningPkgs,
            unsuspendMorningLockPackages = unsuspendMorningPkgs
        )
        _deviceOwnerStatus.value = status
        return status
    }

    fun syncDeviceOwnerEnforcementAsync(
        nowEpochSec: Long = effectiveNowEpochSec(),
        onComplete: ((DeviceOwnerStatus) -> Unit)? = null
    ) {
        policyExecutor.execute {
            val status = syncDeviceOwnerEnforcement(nowEpochSec)
            onComplete?.invoke(status)
        }
    }

    fun releaseDeviceOwnerAfterChallenge(): Boolean {
        val packages = synchronized(stateLock) { _state.value.blockedPackages } +
            _youtubeBypassScan.value.autoBlockedPackages
        val released = deviceOwnerManager.releaseDeviceOwnerAfterChallenge(packages)
        refreshDeviceOwnerStatus()
        return released
    }

    /**
     * Disarms protection cleanly in both debug and release builds once the user completes the
     * authorized Uninstall challenge (3 photos + 6 quotes, or 9 if photos skipped).
     */
    fun prepareAuthorizedUninstallAfterChallenge(): Boolean {
        val packages = synchronized(stateLock) { _state.value.blockedPackages } +
            _youtubeBypassScan.value.autoBlockedPackages +
            MorningFocusLockManager.MORNING_LOCK_PACKAGES
        runCatching { appContext.stopService(Intent(appContext, AlarmRingingService::class.java)) }
        AlarmScheduler.cancelAllAlarms(appContext)
        val clearedSnap = directBootAlarmStore.mutate { cur ->
            cur.copy(activeRuntime = null, morningFocusLock = null, pendingWakeUpCheck = null)
        }
        _alarmSnapshot.value = clearedSnap
        AlarmNotificationHelper.cancelAlarmStatusNotifications(appContext)
        AlarmNotificationHelper.cancelMorningFocusNotification(appContext)
        GuardianDnsVpnService.stopIfRunning(appContext)
        _vpnActive.value = false
        val released = deviceOwnerManager.releaseAllAfterAuthorizedChallenge(packages)
        mutateState {
            it.copy(
                setupCompleted = false,
                postWakeupBlockUntilEpochMs = null,
                alarmStateMirrorJson = null
            )
        }
        refreshDeviceOwnerStatus()
        return released
    }

    // TODO: remove before final release — development & testing fast uninstall helper
    fun prepareFastDevUninstall(): Boolean {
        if (!BuildConfig.DEBUG) return false
        val packages = synchronized(stateLock) { _state.value.blockedPackages } +
            _youtubeBypassScan.value.autoBlockedPackages +
            MorningFocusLockManager.MORNING_LOCK_PACKAGES
        AlarmRingingService.sendCommand(appContext, AlarmRingingService.ACTION_FORCE_STOP_DEV)
        val clearedSnap = directBootAlarmStore.mutate { cur ->
            cur.copy(activeRuntime = null, morningFocusLock = null, pendingWakeUpCheck = null, debugFakeSleepCalls = 0)
        }
        _alarmSnapshot.value = clearedSnap
        AlarmNotificationHelper.cancelAlarmStatusNotifications(appContext)
        AlarmNotificationHelper.cancelMorningFocusNotification(appContext)
        GuardianDnsVpnService.stopIfRunning(appContext)
        _vpnActive.value = false
        val released = deviceOwnerManager.releaseAllForFastDevUninstall(packages)
        val pauseUntil = effectiveNowEpochSec() + 3600L
        mutateState {
            it.copy(
                setupCompleted = false,
                pausedUntilEpochSec = pauseUntil,
                postWakeupBlockUntilEpochMs = null,
                alarmStateMirrorJson = null
            )
        }
        refreshDeviceOwnerStatus()
        return released
    }

    fun mutateState(transform: (GuardianState) -> GuardianState): GuardianState {
        var policyChanged = false
        val next = synchronized(stateLock) {
            val current = _state.value
            val updated = transform(current).let {
                it.copy(blockedPackages = GuardianStateStore.enforcePermanentPackages(it.blockedPackages))
            }
            policyChanged =
                current.blockedPackages != updated.blockedPackages ||
                current.blockedDomains != updated.blockedDomains ||
                current.blockedUrlPaths != updated.blockedUrlPaths ||
                current.allowedBypassPackages != updated.allowedBypassPackages ||
                current.youtubeGuardEnabled != updated.youtubeGuardEnabled ||
                current.pausedUntilEpochSec != updated.pausedUntilEpochSec ||
                current.privateDnsFilterMode != updated.privateDnsFilterMode ||
                current.setupCompleted != updated.setupCompleted
            saveStateLocked(updated)
            _state.value = updated
            updated
        }
        if (currentAllowedChanged(updatedAllowed = next.allowedBypassPackages)) {
            refreshYoutubeBypassScan()
        }
        if (policyChanged) {
            syncDeviceOwnerEnforcementAsync()
        }
        return next
    }

    @Volatile
    private var lastScannedAllowed: List<String> = emptyList()

    private fun currentAllowedChanged(updatedAllowed: List<String>): Boolean {
        if (updatedAllowed == lastScannedAllowed) return false
        lastScannedAllowed = updatedAllowed
        return true
    }

    fun recordYoutubeWatchSecs(deltaSecs: Long, nowSec: Long): BudgetUpdateDto? {
        if (deltaSecs <= 0L) return null
        synchronized(stateLock) {
            val current = _state.value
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
                _state.value = next
                // This runs every second of counted playback. Signing and rewriting the whole state file
                // that often is wasteful, so batch it; pausing, stopping or hitting the cap saves at once.
                budgetSavePending = true
                if (lastUpdate.status.blockingActive ||
                    SystemClock.elapsedRealtime() - lastStateSaveElapsedMs >= BUDGET_SAVE_INTERVAL_MS
                ) {
                    saveStateLocked(next)
                }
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
            val updated = mergeEvalHistory(_evalHistory.value, entry, MAX_EVAL_HISTORY)
            _evalHistory.value = updated
            saveEvalHistory(updated)
        }
    }

    fun setActivePlayback(playback: ActiveYoutubePlayback?) {
        _activePlayback.value = playback
        if (playback?.isPlaying != true) flushPendingBudget()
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
            val raw = List(arr.length()) { idx ->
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
            val deduped = deduplicateEvalHistory(raw, MAX_EVAL_HISTORY)
            if (deduped.size < raw.size) {
                saveEvalHistory(deduped)
            }
            deduped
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
        private const val BUDGET_SAVE_INTERVAL_MS = 5_000L
        private val WHITESPACE_REGEX = Regex("\\s+")
        private const val MAX_RUST_WATCH_CHUNK_SECS = 60L
        private const val EVAL_DEDUP_WINDOW_SECS = 120L

        internal fun normalizeEvalTitle(title: String?): String =
            title?.trim()?.replace(WHITESPACE_REGEX, " ")?.lowercase().orEmpty()

        private fun isRealYoutubeVideoId(id: String): Boolean =
            id.length == 11 && id.all { it.isLetterOrDigit() || it == '_' || it == '-' }

        private fun isSameEvalEntry(a: EvalLogEntry, b: EvalLogEntry): Boolean {
            val dt = kotlin.math.abs(a.timestampEpochSec - b.timestampEpochSec)
            if (a.source.equals("Manual", ignoreCase = true) || b.source.equals("Manual", ignoreCase = true)) {
                return a.source.equals(b.source, ignoreCase = true) &&
                    dt <= 2L &&
                    a.videoId.equals(b.videoId, ignoreCase = true) &&
                    normalizeEvalTitle(a.title) == normalizeEvalTitle(b.title)
            }
            if (dt > EVAL_DEDUP_WINDOW_SECS) return false
            if (a.videoId.isNotBlank() && a.videoId.equals(b.videoId, ignoreCase = true)) return true
            val titleA = normalizeEvalTitle(a.title)
            val titleB = normalizeEvalTitle(b.title)
            return titleA.isNotEmpty() && titleA == titleB
        }

        private fun evalDetailRank(entry: EvalLogEntry): Int {
            var rank = 0
            if (entry.reason.contains("text+vis", ignoreCase = true)) rank += 4
            if (isRealYoutubeVideoId(entry.videoId)) rank += 2
            if (entry.channelName.isNotBlank()) rank += 1
            return rank
        }

        private fun preferEvalEntry(first: EvalLogEntry, second: EvalLogEntry): EvalLogEntry {
            val primary = if (evalDetailRank(second) >= evalDetailRank(first)) second else first
            val fallback = if (primary === second) first else second
            return primary.copy(
                videoId = if (isRealYoutubeVideoId(primary.videoId)) {
                    primary.videoId
                } else {
                    fallback.videoId.ifBlank { primary.videoId }
                },
                title = if (primary.title.length >= fallback.title.length) primary.title else fallback.title,
                channelName = primary.channelName.ifBlank { fallback.channelName },
                timestampEpochSec = maxOf(first.timestampEpochSec, second.timestampEpochSec)
            )
        }

        fun mergeEvalHistory(
            existing: List<EvalLogEntry>,
            incoming: EvalLogEntry,
            maxEntries: Int = MAX_EVAL_HISTORY
        ): List<EvalLogEntry> {
            var merged = incoming
            val kept = ArrayList<EvalLogEntry>(existing.size)
            for (entry in existing) {
                if (isSameEvalEntry(entry, merged)) {
                    merged = preferEvalEntry(entry, merged)
                } else {
                    kept.add(entry)
                }
            }
            return (listOf(merged) + kept).take(maxEntries)
        }

        fun deduplicateEvalHistory(
            entries: List<EvalLogEntry>,
            maxEntries: Int = MAX_EVAL_HISTORY
        ): List<EvalLogEntry> {
            var acc = emptyList<EvalLogEntry>()
            for (entry in entries.asReversed()) {
                acc = mergeEvalHistory(acc, entry, maxEntries)
            }
            return acc
        }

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
