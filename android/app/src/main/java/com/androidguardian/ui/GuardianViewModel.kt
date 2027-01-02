package com.androidguardian.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.androidguardian.BuildConfig
import com.androidguardian.alarm.challenge.photo.PhotoChallengeCatalog
import com.androidguardian.alarm.challenge.photo.PhotoVerificationResult
import com.androidguardian.alarm.challenge.photo.ThresholdProfile
import com.androidguardian.alarm.challenge.photo.VerifierStatus
import com.androidguardian.alarm.data.AlarmMutationCheck
import com.androidguardian.alarm.model.AlarmStoreSnapshot
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.DebugFakeSleepMode
import com.androidguardian.alarm.model.GuardianAlarm
import com.androidguardian.alarm.model.SimonSaysConfig
import com.androidguardian.alarm.scheduler.AlarmNotificationHelper
import com.androidguardian.alarm.scheduler.AlarmScheduler
import com.androidguardian.alarm.sleep.WatchStatus
import com.androidguardian.alarm.sleep.WearCompanionClient
import com.androidguardian.alarm.sleep.WearCompanionStore
import com.androidguardian.wear.contract.WearSleepProxyState
import com.androidguardian.challenge.ChallengeSessionExpiry
import com.androidguardian.challenge.ExternalProof
import com.androidguardian.challenge.HmacStubExternalProofVerifier
import com.androidguardian.challenge.ProofVerificationResult
import com.androidguardian.data.ActiveYoutubePlayback
import com.androidguardian.data.EvalLogEntry
import com.androidguardian.data.GuardianRepository
import com.androidguardian.data.GuardianState
import com.androidguardian.data.LoadedArtwork
import com.androidguardian.service.DeviceOwnerPolicy
import com.androidguardian.service.DeviceOwnerStatus
import com.androidguardian.service.GuardianDnsVpnService
import com.androidguardian.service.InstagramContentBlocker
import com.androidguardian.service.SetupStepCheck
import com.androidguardian.service.SetupWizardVerifier
import com.androidguardian.service.YouTubeBypassScanResult
import com.androidguardian.ui.theme.AppThemePreference
import com.androidguardian.youtube.FetchedVideoMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uniffi.guardian_bridge.BudgetStatusDto
import uniffi.guardian_bridge.challengeAdvanceJson
import uniffi.guardian_bridge.challengeDevSkipEnabled
import uniffi.guardian_bridge.challengeInactivityTimeoutSecs
import uniffi.guardian_bridge.challengeStartExactQuoteSessionJson
import uniffi.guardian_bridge.challengeStartSessionJson
import uniffi.guardian_bridge.extractYtVideoId
import uniffi.guardian_bridge.hmacGenerateKeyHex
import uniffi.guardian_bridge.isHiddenDefaultUrlPathStr
import uniffi.guardian_bridge.isValidYtVideoId
import uniffi.guardian_bridge.normalizeDomainStr
import uniffi.guardian_bridge.normalizeUrlPathStr
import uniffi.guardian_bridge.qotdQuoteJson
import uniffi.guardian_bridge.verifySpokenQuoteJson
import uniffi.guardian_bridge.ytBudgetActivateOverride
import uniffi.guardian_bridge.ytBudgetStatus
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

data class QuoteOfTheDayState(
    val index: Int,
    val totalQuotes: Int,
    val dayNum: Long,
    val formattedDate: String,
    val quoteId: String,
    val categorySlug: String,
    val categoryLabel: String,
    val text: String,
    val attribution: String,
    val explanation: String,
    val audioFile: String?
)

data class ActiveChallengeState(
    val sessionId: String,
    val actionLabel: String,
    val actionKind: String,
    val targetValue: String,
    val currentQuoteIndex: Int,
    val totalQuotes: Int,
    val quoteId: String,
    val quoteText: String,
    val quoteAttribution: String,
    val quoteCategory: String,
    val quoteCategorySlug: String,
    val quoteExplanation: String,
    val audioFile: String?,
    val currentStepName: String,
    val currentSegmentIndex: Int = 0,
    val totalSegments: Int = 3,
    val expectedSegmentText: String? = null,
    val segments: List<String>,
    val micSkipApplied: Boolean,
    val lastFeedback: String? = null,
    val lastWordDiffJson: String? = null,
    val notice: String? = null,
    val expiresAtEpochSec: Long,
    val endsByInactivity: Boolean
)

data class PhotoFirstChallengeState(
    val actionKind: String = "pause",
    val targetValue: String = "15",
    val actionLabel: String = "Pause YouTube & Reels (15 min)",
    val baseQuoteCount: Int = 4,
    val itemKeys: List<String>,
    val verifiedIndices: Set<Int> = emptySet(),
    val currentIndex: Int = 0
) {
    val remainingCount: Int get() = (itemKeys.size - verifiedIndices.size).coerceAtLeast(0)
    val nextQuotesIfSkipped: Int get() = baseQuoteCount + remainingCount
    val isUninstall: Boolean get() = actionKind == "uninstall"
    val pauseMinutes: Int get() = targetValue.toIntOrNull() ?: 15
}

data class AlarmReadinessStatus(
    val canScheduleExactAlarms: Boolean = false,
    val canUseFullScreenIntent: Boolean = false,
    val canPostNotifications: Boolean = false,
    val cameraPermissionGranted: Boolean = false,
    val watchStatus: WatchStatus = WatchStatus(detected = false),
    val healthConnectAvailable: Boolean = false,
    val healthConnectSleepGranted: Boolean = false,
    val mobileClipStatus: VerifierStatus = VerifierStatus.MODEL_MISSING,
    val mobileClipDetail: String = ""
)

class GuardianViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = GuardianRepository.getInstance(application)

    val state: StateFlow<GuardianState> = repository.state
    val evalLog: StateFlow<List<EvalLogEntry>> = repository.evalHistory
    val activePlayback: StateFlow<ActiveYoutubePlayback?> = repository.activePlayback
    val notificationListenerConnected: StateFlow<Boolean> = repository.notificationListenerConnected
    val accessibilityConnected: StateFlow<Boolean> = repository.accessibilityConnected
    val deviceOwnerStatus: StateFlow<DeviceOwnerStatus> = repository.deviceOwnerStatus
    val youtubeBypassScan: StateFlow<YouTubeBypassScanResult> = repository.youtubeBypassScan
    val vpnActive: StateFlow<Boolean> = repository.vpnActive
    val vpnRevoked: StateFlow<Boolean> = repository.vpnRevoked
    val clockTamperDetected: StateFlow<Boolean> = repository.clockTamperDetected
    val alarmSnapshot: StateFlow<AlarmStoreSnapshot> = repository.alarmSnapshot

    private val _alarmReadiness = MutableStateFlow(AlarmReadinessStatus())
    val alarmReadiness: StateFlow<AlarmReadinessStatus> = _alarmReadiness.asStateFlow()

    private val _qotdOffset = MutableStateFlow(0)
    val qotdOffset: StateFlow<Int> = _qotdOffset.asStateFlow()

    private val _qotdState = MutableStateFlow<QuoteOfTheDayState?>(null)
    val qotdState: StateFlow<QuoteOfTheDayState?> = _qotdState.asStateFlow()

    private val _qotdArtwork = MutableStateFlow<LoadedArtwork?>(null)
    val qotdArtwork: StateFlow<LoadedArtwork?> = _qotdArtwork.asStateFlow()

    private val _challengeArtwork = MutableStateFlow<LoadedArtwork?>(null)
    val challengeArtwork: StateFlow<LoadedArtwork?> = _challengeArtwork.asStateFlow()

    private var qotdArtworkJob: Job? = null
    private var challengeArtworkJob: Job? = null
    private var lastBudgetJson: String? = null
    private var cachedBudgetStatus: BudgetStatusDto? = null

    private val quoteExplanations: Map<String, String> by lazy {
        runCatching {
            val raw = getApplication<Application>().assets.open("quote_explanations.json")
                .bufferedReader().use { it.readText() }
            val obj = JSONObject(raw)
            val map = HashMap<String, String>(obj.length())
            obj.keys().forEach { k ->
                val v = obj.optString(k)
                if (v.isNotBlank()) map[k] = v
            }
            map
        }.getOrDefault(emptyMap())
    }

    private val _notificationAccessGranted = MutableStateFlow(
        GuardianRepository.isNotificationListenerEnabled(application)
    )
    val notificationAccessGranted: StateFlow<Boolean> = _notificationAccessGranted.asStateFlow()

    private val _accessibilityAccessGranted = MutableStateFlow(
        GuardianRepository.isAccessibilityServiceEnabled(application)
    )
    val accessibilityAccessGranted: StateFlow<Boolean> = _accessibilityAccessGranted.asStateFlow()

    private val _setupCheck = MutableStateFlow(
        SetupWizardVerifier.evaluateRuntime(
            context = application,
            state = repository.state.value,
            deviceOwnerStatus = repository.deviceOwnerStatus.value,
            accessibilityConnected = repository.accessibilityConnected.value,
            notificationListenerConnected = repository.notificationListenerConnected.value
        )
    )
    val setupCheck: StateFlow<SetupStepCheck> = _setupCheck.asStateFlow()

    init {
        viewModelScope.launch {
            repository.deviceOwnerStatus.collect { refreshSetupCheck() }
        }
        viewModelScope.launch {
            repository.accessibilityConnected.collect { refreshSetupCheck() }
        }
        viewModelScope.launch {
            repository.notificationListenerConnected.collect { refreshSetupCheck() }
        }
        loadQuoteOfTheDay(0, loadArtwork = false)
        refreshAlarmReadiness()
    }

    private val _challenge = MutableStateFlow<ActiveChallengeState?>(null)
    val challenge: StateFlow<ActiveChallengeState?> = _challenge.asStateFlow()

    private val _photoFirstChallenge = MutableStateFlow<PhotoFirstChallengeState?>(null)
    val photoFirstChallenge: StateFlow<PhotoFirstChallengeState?> = _photoFirstChallenge.asStateFlow()

    private val _launchSystemUninstall = MutableStateFlow(false)
    val launchSystemUninstall: StateFlow<Boolean> = _launchSystemUninstall.asStateFlow()

    fun consumeLaunchSystemUninstall() {
        _launchSystemUninstall.value = false
    }

    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    private val externalProofKeyHex: String by lazy {
        runCatching { hmacGenerateKeyHex() }.getOrDefault("00112233445566778899aabbccddeeff")
    }
    private val externalProofVerifier: HmacStubExternalProofVerifier by lazy {
        HmacStubExternalProofVerifier(externalProofKeyHex)
    }

    fun issueStubExternalProof(nonce: String = "demo1234"): String =
        externalProofVerifier.issueTestProof(nonce)

    fun verifyExternalProof(rawPayload: String, isNfc: Boolean): ProofVerificationResult {
        val proof = if (isNfc) {
            ExternalProof.NfcTagProof(tagUidHex = "04AABBCC", payload = rawPayload)
        } else {
            ExternalProof.QrPayloadProof(rawPayload = rawPayload)
        }
        val res = externalProofVerifier.verify(proof)
        _bannerMessage.value = if (res.accepted) {
            "External proof accepted (${res.source})."
        } else {
            "External proof rejected: ${res.reason}"
        }
        return res
    }

    val devSkipEnabled: Boolean = DeviceOwnerPolicy.isDevSkipAllowed(
        isDebugBuild = BuildConfig.DEBUG,
        coreFlag = runCatching { challengeDevSkipEnabled() }.getOrDefault(false)
    )
    val inactivityTimeoutSecs: Long =
        runCatching { challengeInactivityTimeoutSecs().toLong() }.getOrDefault(300L)

    fun nowEpochSec(): Long = repository.effectiveNowEpochSec()

    fun nowEpochMs(): Long = repository.effectiveNowEpochMs()

    fun morningFocusLockRemainingMs(): Long = repository.morningFocusLockRemainingMs()

    fun refreshAlarmReadiness() {
        val app = getApplication<Application>()
        val watchStatus = repository.watchDetector.checkWatchStatus()
        val hcAvailable = repository.sleepStageProvider.isAvailable()
        val clipStatus = repository.alarmPhotoVerifier.status()
        val clipDetail = repository.alarmPhotoVerifier.statusDetail()
        _alarmReadiness.value = AlarmReadinessStatus(
            canScheduleExactAlarms = AlarmScheduler.canScheduleExactAlarms(app),
            canUseFullScreenIntent = AlarmNotificationHelper.canUseFullScreenIntent(app),
            canPostNotifications = AlarmNotificationHelper.canPostNotifications(app),
            cameraPermissionGranted = ContextCompat.checkSelfPermission(
                app,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED,
            watchStatus = watchStatus,
            healthConnectAvailable = hcAvailable,
            healthConnectSleepGranted = _alarmReadiness.value.healthConnectSleepGranted,
            mobileClipStatus = clipStatus,
            mobileClipDetail = clipDetail
        )
        if (hcAvailable) {
            viewModelScope.launch {
                val sleepGranted = repository.sleepStageProvider.hasReadSleepPermission()
                _alarmReadiness.value = _alarmReadiness.value.copy(healthConnectSleepGranted = sleepGranted)
            }
        }
        viewModelScope.launch {
            WearCompanionClient.queryCompanionCapability(app)
            val refreshedWatch = repository.watchDetector.checkWatchStatus()
            _alarmReadiness.value = _alarmReadiness.value.copy(watchStatus = refreshedWatch)
        }
    }

    fun testWatchVibration() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val sent = WearCompanionClient.sendTestVibration(app)
            _bannerMessage.value = if (sent) {
                "Sent 4s test vibration pulse to Galaxy Watch 7."
            } else {
                "Galaxy Watch 7 companion not reachable (check BT & companion install)."
            }
            refreshAlarmReadiness()
        }
    }

    fun sendDebugFakeCompanionSample(state: WearSleepProxyState) {
        if (!BuildConfig.DEBUG) return
        val app = getApplication<Application>()
        WearCompanionStore(app).recordDebugFakeSample(state, nowEpochMs())
        _bannerMessage.value = "Injected Watch companion sample: ${state.name}"
        refreshAlarmReadiness()
    }

    fun saveAlarm(alarm: GuardianAlarm): Boolean {
        return when (val res = repository.upsertAlarm(alarm)) {
            AlarmMutationCheck.Allowed -> {
                _bannerMessage.value = "Saved alarm '${alarm.label}'"
                true
            }
            is AlarmMutationCheck.Denied -> {
                _bannerMessage.value = res.reason
                false
            }
        }
    }

    fun toggleAlarm(alarmId: String, enabled: Boolean): Boolean {
        return when (val res = repository.toggleAlarmEnabled(alarmId, enabled)) {
            AlarmMutationCheck.Allowed -> {
                _bannerMessage.value = if (enabled) "Alarm enabled" else "Alarm disabled"
                true
            }
            is AlarmMutationCheck.Denied -> {
                _bannerMessage.value = res.reason
                false
            }
        }
    }

    fun deleteAlarm(alarmId: String): Boolean {
        return when (val res = repository.deleteAlarm(alarmId)) {
            AlarmMutationCheck.Allowed -> {
                _bannerMessage.value = "Alarm deleted"
                true
            }
            is AlarmMutationCheck.Denied -> {
                _bannerMessage.value = res.reason
                false
            }
        }
    }

    fun setDebugFakeSleepMode(mode: DebugFakeSleepMode) {
        repository.setDebugFakeSleepMode(mode)
        _bannerMessage.value = "Watch 7 simulator: ${mode.displayName}"
    }

    fun triggerDebugTestAlarm(type: AlarmType, delayMs: Long = 0L) {
        repository.triggerDebugTestAlarm(type, delayMs)
        _bannerMessage.value = if (delayMs <= 0L) {
            "Triggering ${type.displayName} test alarm..."
        } else {
            "Scheduled ${type.displayName} test alarm in ${delayMs / 1000L}s"
        }
    }

    fun triggerDebugWakeUpCheckNow() {
        repository.triggerDebugWakeUpCheckNow()
        _bannerMessage.value = "Triggering 15-min Still-Awake Check test now..."
    }

    fun createDebugLockedAlarm() {
        val targetMs = System.currentTimeMillis() + 15L * 60_000L
        val targetZdt = java.time.Instant.ofEpochMilli(targetMs).atZone(java.time.ZoneId.systemDefault())
        val alarm = GuardianAlarm(
            id = "dev_lock_window_alarm",
            label = "Dev 15m Lock Test",
            hour = targetZdt.hour,
            minute = targetZdt.minute,
            repeatDays = emptySet(),
            enabled = true,
            type = AlarmType.IMPORTANT,
            simonSaysConfig = SimonSaysConfig.defaultFor(AlarmType.IMPORTANT),
            requiredPhotoItemKeys = GuardianAlarm.defaultPhotoItemsFor(AlarmType.IMPORTANT)
        )
        saveAlarm(alarm)
    }

    fun resetDebugAlarmState() {
        repository.resetDebugAlarmLocksAndState()
        _bannerMessage.value = "Cleared active alarm runtime & Morning Focus Lock"
    }

    fun isPrivateDnsActiveOnNetwork(): Boolean =
        GuardianDnsVpnService.isPrivateDnsActive(getApplication())

    fun refreshYoutubeBypassScan() {
        repository.refreshYoutubeBypassScanAsync(syncDeviceOwnerAfter = true)
    }

    fun setThemePreference(preference: AppThemePreference) {
        repository.mutateState { it.copy(themePreference = preference) }
    }

    fun setThemeEffectsSoundEnabled(enabled: Boolean) {
        repository.mutateState { it.copy(themeEffectsSoundEnabled = enabled) }
    }

    fun allowBypassPackage(packageName: String) {
        val clean = packageName.trim().lowercase()
        if (clean.isEmpty()) return
        repository.mutateState {
            it.copy(allowedBypassPackages = (it.allowedBypassPackages + clean).distinct())
        }
        _bannerMessage.value = "Allowed package: $clean"
    }

    fun blockBypassPackage(packageName: String) {
        val clean = packageName.trim().lowercase()
        if (clean.isEmpty()) return
        repository.mutateState {
            it.copy(
                blockedPackages = (it.blockedPackages + clean).distinct(),
                allowedBypassPackages = it.allowedBypassPackages.filterNot { a -> a.equals(clean, ignoreCase = true) }
            )
        }
        _bannerMessage.value = "Permanently blocked package: $clean"
    }

    fun stepQotdOffset(delta: Int) {
        loadQuoteOfTheDay(_qotdOffset.value + delta, loadArtwork = true)
    }

    fun resetQotdToToday() {
        loadQuoteOfTheDay(0, loadArtwork = true)
    }

    fun loadQuoteOfTheDay(offset: Int, loadArtwork: Boolean = true) {
        _qotdOffset.value = offset
        val today = LocalDate.now()
        val displayDate = today.plusDays(offset.toLong())
        val formatted = displayDate.format(DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH))
        runCatching {
            val raw = qotdQuoteJson(today.year, today.monthValue.toUInt(), today.dayOfMonth.toUInt(), offset)
            val obj = JSONObject(raw)
            val q = obj.getJSONObject("quote")
            val qId = q.optString("id")
            val catRaw = q.optString("category", "bible").lowercase()
            val catLabel = when (catRaw) {
                "bible" -> "Bible"
                "stoic" -> "Stoic"
                "dostoevsky" -> "Dostoevsky"
                "western_classic" -> "Western Classic"
                else -> catRaw.replace('_', ' ')
            }
            val attribution = listOfNotNull(
                q.optString("author").takeIf { it.isNotBlank() },
                q.optString("work").takeIf { it.isNotBlank() },
                q.optString("reference").takeIf { it.isNotBlank() }
            ).joinToString(" — ")
            val explanation = q.optString("explanation").ifBlank { quoteExplanations[qId].orEmpty() }
            val loaded = QuoteOfTheDayState(
                index = obj.optInt("index", 0),
                totalQuotes = obj.optInt("total_quotes", 338),
                dayNum = obj.optLong("day_num", 0L),
                formattedDate = formatted,
                quoteId = qId,
                categorySlug = catRaw,
                categoryLabel = catLabel,
                text = q.optString("text"),
                attribution = attribution,
                explanation = explanation,
                audioFile = q.optString("audio_file").takeIf { it.isNotBlank() }
            )
            _qotdState.value = loaded
            if (loadArtwork) {
                loadQotdArtworkAsync(
                    dayNum = loaded.dayNum,
                    categorySlug = loaded.categorySlug
                )
            }
        }
    }

    fun ensureQotdArtworkLoaded() {
        val loaded = _qotdState.value ?: return
        val cur = _qotdArtwork.value
        if (cur == null || cur.bitmap.isRecycled) {
            loadQotdArtworkAsync(loaded.dayNum, loaded.categorySlug)
        }
    }

    fun ensureChallengeArtworkLoaded() {
        val active = _challenge.value ?: return
        val cur = _challengeArtwork.value
        if (cur == null || cur.bitmap.isRecycled) {
            loadChallengeArtworkAsync(active.sessionId, active.currentQuoteIndex, active.quoteCategorySlug)
        }
    }

    private fun loadQotdArtworkAsync(dayNum: Long, categorySlug: String) {
        qotdArtworkJob?.cancel()
        qotdArtworkJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                repository.artworkGallery.getOrLoad(
                    sessionId = "qotd:$dayNum",
                    quoteIndex = 0,
                    categorySlug = categorySlug
                )
            }
            if (_qotdState.value?.dayNum == dayNum) {
                _qotdArtwork.value = loaded
            }
        }
    }

    private fun loadChallengeArtworkAsync(sessionId: String, quoteIndex: Int, categorySlug: String) {
        challengeArtworkJob?.cancel()
        challengeArtworkJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                repository.artworkGallery.getOrLoad(
                    sessionId = sessionId,
                    quoteIndex = quoteIndex,
                    categorySlug = categorySlug
                )
            }
            val current = _challenge.value
            if (current?.sessionId == sessionId && current.currentQuoteIndex == quoteIndex) {
                _challengeArtwork.value = loaded
            }
        }
    }

    fun toggleCarryIntoToday(dayNum: Long) {
        val current = state.value.qotdCommittedDayNum
        val nextDay = if (current == dayNum) null else dayNum
        repository.mutateState { it.copy(qotdCommittedDayNum = nextDay) }
        _bannerMessage.value = if (nextDay != null) {
            "Committed to carrying today's quote into your day."
        } else {
            "Cleared daily commitment."
        }
    }

    // TODO: remove before final release — development & testing fast uninstall helper
    fun prepareFastDevUninstall(): Boolean {
        if (!BuildConfig.DEBUG) return false
        _challenge.value = null
        val ok = repository.prepareFastDevUninstall()
        _bannerMessage.value = if (ok) {
            "Dev fast uninstall ready — launching Android uninstaller..."
        } else {
            "Fast uninstall prep finished (check Device Admin status if uninstall prompt fails)."
        }
        return ok
    }

    fun budgetStatusAt(nowEpochSec: Long): BudgetStatusDto {
        val currentJson = state.value.youtubeBudgetJson
        val cached = cachedBudgetStatus
        if (cached != null && currentJson == lastBudgetJson) {
            val resetPassed = cached.resetsAt?.let { nowEpochSec >= it.toLong() } == true
            val overridePassed = cached.overrideAvailableAt?.let { nowEpochSec >= it.toLong() } == true
            if (!resetPassed && !overridePassed) {
                return cached
            }
        }
        val fresh = ytBudgetStatus(currentJson, nowEpochSec.toULong())
        lastBudgetJson = currentJson
        cachedBudgetStatus = fresh
        return fresh
    }

    fun refreshFromDisk() {
        repository.refreshFromDisk()
    }

    fun refreshDeviceOwnerStatus() {
        repository.refreshDeviceOwnerStatus()
    }

    fun syncDeviceOwnerEnforcement() {
        repository.syncDeviceOwnerEnforcement(nowEpochSec())
    }

    fun syncDeviceOwnerEnforcementAsync() {
        repository.syncDeviceOwnerEnforcementAsync(nowEpochSec())
    }

    fun activateTamperGuardIfVerified(): Boolean {
        refreshServicePermissions()
        val check = _setupCheck.value
        if (!SetupWizardVerifier.canArmTamperGuard(check)) {
            _bannerMessage.value =
                "Complete and verify all 4 setup steps before activating Tamper Guard (${check.completedCount}/4)."
            return false
        }
        repository.mutateState { it.copy(setupCompleted = true) }
        _bannerMessage.value = "Core setup steps verified — Tamper Guard is now active."
        return true
    }

    fun refreshServicePermissions() {
        val app = getApplication<Application>()
        _notificationAccessGranted.value = GuardianRepository.isNotificationListenerEnabled(app)
        _accessibilityAccessGranted.value = GuardianRepository.isAccessibilityServiceEnabled(app)
        refreshSetupCheck()
    }

    private fun refreshSetupCheck() {
        val app = getApplication<Application>()
        _setupCheck.value = SetupWizardVerifier.evaluateRuntime(
            context = app,
            state = state.value,
            deviceOwnerStatus = deviceOwnerStatus.value,
            accessibilityConnected = accessibilityConnected.value,
            notificationListenerConnected = notificationListenerConnected.value
        )
    }

    fun trimMemory() {
        qotdArtworkJob?.cancel()
        challengeArtworkJob?.cancel()
        _qotdArtwork.value = null
        _challengeArtwork.value = null
        repository.trimMemory()
    }

    fun clearBanner() {
        _bannerMessage.value = null
    }

    fun addBlockedDomain(raw: String, hideForever: Boolean = false) {
        runCatching { normalizeDomainStr(raw) }
            .onSuccess { norm ->
                val cur = state.value
                if (hideForever) {
                    repository.mutateState { it.withBlockedDomain(norm, hideForever = true) }
                    _bannerMessage.value = "Website blocked and hidden forever"
                } else if (!cur.blockedDomains.contains(norm)) {
                    repository.mutateState { it.withBlockedDomain(norm, hideForever = false) }
                    _bannerMessage.value = "Permanently blocked domain: $norm"
                } else {
                    _bannerMessage.value = "Already blocked: $norm"
                }
            }
            .onFailure { _bannerMessage.value = "Invalid domain: ${it.message}" }
    }

    fun addCustomPackage(pkg: String) {
        val clean = pkg.trim().lowercase()
        if (clean.isBlank() || !clean.contains('.')) {
            _bannerMessage.value = "Enter a valid package name (e.g. com.example.app)"
            return
        }
        val cur = state.value
        if (!cur.blockedPackages.contains(clean)) {
            repository.mutateState { it.copy(blockedPackages = (it.blockedPackages + clean).distinct()) }
            _bannerMessage.value = "Blocked app: $clean (5 quotes to remove)"
        } else {
            _bannerMessage.value = "Already blocked: $clean"
        }
    }

    fun addBlockedUrlPath(raw: String) {
        runCatching { normalizeUrlPathStr(raw) }
            .onSuccess { norm ->
                if (runCatching { isHiddenDefaultUrlPathStr(norm) }.getOrDefault(false)) {
                    _bannerMessage.value = "URL path is already protected internally."
                    return
                }
                val cur = state.value
                if (!cur.blockedUrlPaths.contains(norm)) {
                    repository.mutateState { it.copy(blockedUrlPaths = (it.blockedUrlPaths + norm).distinct()) }
                    _bannerMessage.value = "Blocked URL path: $norm (5 quotes to remove)"
                } else {
                    _bannerMessage.value = "Already blocked: $norm"
                }
            }
            .onFailure { _bannerMessage.value = "Invalid URL path: ${it.message}" }
    }

    fun addInstagramBlockedKeyword(raw: String) {
        val norm = InstagramContentBlocker.normalizeKeyword(raw)
        if (norm == null) {
            _bannerMessage.value = "Enter a valid search word or phrase (at least 2 letters/digits)."
            return
        }
        val cur = state.value
        if (cur.instagramBlockedKeywords.none { it.equals(norm, ignoreCase = true) }) {
            repository.mutateState {
                it.copy(instagramBlockedKeywords = (it.instagramBlockedKeywords + norm).distinct())
            }
            _bannerMessage.value = "Blocked Instagram word: $norm (5 quotes to remove)"
        } else {
            _bannerMessage.value = "Already blocked on Instagram: $norm"
        }
    }

    fun addInstagramBlockedProfile(raw: String) {
        val norm = InstagramContentBlocker.normalizeProfileHandle(raw)
        if (norm == null) {
            _bannerMessage.value = "Enter a valid Instagram username or @handle."
            return
        }
        val cur = state.value
        if (cur.instagramBlockedProfiles.none { it.equals(norm, ignoreCase = true) }) {
            repository.mutateState {
                it.copy(instagramBlockedProfiles = (it.instagramBlockedProfiles + norm).distinct())
            }
            _bannerMessage.value = "Blocked Instagram profile: @$norm (5 quotes to remove)"
        } else {
            _bannerMessage.value = "Already blocked on Instagram: @$norm"
        }
    }

    fun activateYoutubeOverride(urlOrId: String) {
        runCatching {
            ytBudgetActivateOverride(state.value.youtubeBudgetJson, urlOrId, nowEpochSec().toULong())
        }.onSuccess { updated ->
            repository.mutateState { it.copy(youtubeBudgetJson = updated.updatedBudgetJson) }
            _bannerMessage.value = "1-video override activated (4-day cooldown started)."
        }.onFailure {
            _bannerMessage.value = "Override failed: ${it.message}"
        }
    }

    fun evaluateYoutubeManual(urlOrId: String, title: String, description: String) {
        viewModelScope.launch {
            val trimmedInput = urlOrId.trim()
            val extractedId = extractYtVideoId(trimmedInput)
                ?: trimmedInput.takeIf { isValidYtVideoId(it) }
            var thumbBitmap: Bitmap? = null

            runCatching {
                val fetchedMeta = if (extractedId != null) {
                    repository.innerTubeClient.fetchMetadata(extractedId).getOrNull()
                } else {
                    null
                }
                if (extractedId != null) {
                    val bytes = repository.innerTubeClient.fetchThumbnailBytes(extractedId)
                    if (bytes != null && bytes.isNotEmpty()) {
                        thumbBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                }

                val effectiveId = extractedId ?: trimmedInput.ifBlank { "manual" }.take(24)
                val effectiveTitle = title.trim().ifBlank { fetchedMeta?.title.orEmpty() }.ifBlank { trimmedInput }
                val effectiveDesc = description.trim().ifBlank { fetchedMeta?.description.orEmpty() }
                val meta = FetchedVideoMeta(
                    videoId = effectiveId,
                    title = effectiveTitle,
                    description = effectiveDesc,
                    channelId = fetchedMeta?.channelId?.ifBlank { "manual" } ?: "manual",
                    channelName = fetchedMeta?.channelName.orEmpty(),
                    durationSec = fetchedMeta?.durationSec
                )
                val verdict = repository.catGuardPipeline.evaluate(meta, thumbBitmap)
                val entry = EvalLogEntry(
                    videoId = effectiveId,
                    title = meta.title.ifBlank { effectiveId },
                    channelName = meta.channelName,
                    block = verdict.block,
                    reason = verdict.matchedRule ?: verdict.reason,
                    score = verdict.score,
                    timestampEpochSec = nowEpochSec(),
                    source = "Manual"
                )
                repository.recordEval(entry)
                val pct = "%.1f%%".format((verdict.score * 100f).coerceIn(0f, 100f))
                _bannerMessage.value = if (verdict.block) {
                    "BLOCKED ($pct AI): ${entry.title}"
                } else {
                    "ALLOWED ($pct AI): ${entry.title}"
                }
            }.onFailure {
                _bannerMessage.value = "Evaluation error: ${it.message}"
            }

            runCatching { thumbBitmap?.recycle() }
        }
    }

    fun photoVerifierStatus(): VerifierStatus = repository.alarmPhotoVerifier.status()

    fun photoVerifierDetail(): String = repository.alarmPhotoVerifier.statusDetail()

    suspend fun verifyChallengePhoto(bitmap: Bitmap, itemKey: String): PhotoVerificationResult =
        repository.alarmPhotoVerifier.verify(bitmap, itemKey, ThresholdProfile.BALANCED)

    fun unloadPhotoChallengeVerifier() {
        repository.alarmPhotoVerifier.unload()
    }

    fun resumePausedYoutubeAndReels() {
        repository.mutateState { it.copy(pausedUntilEpochSec = null) }
        _bannerMessage.value = "YouTube & Instagram Reels protection resumed."
    }

    fun reEnableYoutubeGuard() {
        repository.mutateState { it.copy(youtubeGuardEnabled = true) }
        _bannerMessage.value = "YouTube AI Guard enabled."
    }

    fun startChallenge(actionKind: String, targetValue: String, label: String) {
        if (actionKind == "pause") {
            val mins = targetValue.toIntOrNull() ?: 15
            challengeArtworkJob?.cancel()
            _challenge.value = null
            _challengeArtwork.value = null
            _photoFirstChallenge.value = PhotoFirstChallengeState(
                actionKind = "pause",
                targetValue = mins.toString(),
                actionLabel = label.ifBlank { "Pause YouTube & Reels ($mins min)" },
                baseQuoteCount = 4,
                itemKeys = PhotoChallengeCatalog.pickRandomPauseItems(3)
            )
            return
        }
        if (actionKind == "uninstall") {
            challengeArtworkJob?.cancel()
            _challenge.value = null
            _challengeArtwork.value = null
            _photoFirstChallenge.value = PhotoFirstChallengeState(
                actionKind = "uninstall",
                targetValue = targetValue,
                actionLabel = label.ifBlank { "Uninstall Android Guardian" },
                baseQuoteCount = 6,
                itemKeys = PhotoChallengeCatalog.pickRandomPauseItems(3)
            )
            return
        }
        _photoFirstChallenge.value = null
        val rustActionKind = when (actionKind) {
            "remove_instagram_keyword" -> "remove_keyword"
            "remove_instagram_profile" -> "remove_domain"
            else -> actionKind
        }
        runCatching {
            challengeStartSessionJson(rustActionKind, targetValue, nowEpochSec().toULong())
        }.onSuccess { rawJson ->
            val parsed = parseSessionView(rawJson, actionKind, targetValue, label)
            _challenge.value = parsed
            loadChallengeArtworkAsync(
                sessionId = parsed.sessionId,
                quoteIndex = parsed.currentQuoteIndex,
                categorySlug = parsed.quoteCategorySlug
            )
        }.onFailure {
            _bannerMessage.value = "Failed to start challenge: ${it.message}"
        }
    }

    fun selectPhotoFirstSlot(slotIndex: Int) {
        val cur = _photoFirstChallenge.value ?: return
        if (slotIndex in cur.itemKeys.indices && slotIndex !in cur.verifiedIndices) {
            _photoFirstChallenge.value = cur.copy(currentIndex = slotIndex)
        }
    }

    fun replacePhotoFirstSlot(slotIndex: Int, newItemKey: String) {
        val cur = _photoFirstChallenge.value ?: return
        val updated = PhotoChallengeCatalog.swapOrReplaceSlot(
            currentSlots = cur.itemKeys,
            verifiedIndices = cur.verifiedIndices,
            slotIndex = slotIndex,
            newItemKey = newItemKey,
            allowedPool = PhotoChallengeCatalog.PAUSE_POOL_KEYS
        )
        _photoFirstChallenge.value = cur.copy(itemKeys = updated)
    }

    fun markPhotoFirstVerified(slotIndex: Int) {
        val cur = _photoFirstChallenge.value ?: return
        if (slotIndex !in cur.itemKeys.indices) return
        val nextVerified = cur.verifiedIndices + slotIndex
        val nextUnverified = cur.itemKeys.indices.firstOrNull { it !in nextVerified }
        if (nextUnverified == null) {
            transitionPhotoFirstToQuotes(cur, skippedRemaining = 0)
        } else {
            _photoFirstChallenge.value = cur.copy(
                verifiedIndices = nextVerified,
                currentIndex = nextUnverified
            )
        }
    }

    fun skipPhotoFirstToQuotes() {
        val cur = _photoFirstChallenge.value ?: return
        transitionPhotoFirstToQuotes(cur, skippedRemaining = cur.remainingCount)
    }

    fun cancelPhotoFirstChallenge() {
        _photoFirstChallenge.value = null
        unloadPhotoChallengeVerifier()
    }

    private fun transitionPhotoFirstToQuotes(
        photoState: PhotoFirstChallengeState,
        skippedRemaining: Int
    ) {
        _photoFirstChallenge.value = null
        unloadPhotoChallengeVerifier()
        val totalQuotes = photoState.baseQuoteCount + skippedRemaining.coerceAtLeast(0)
        val transitionNotice = when {
            photoState.isUninstall && skippedRemaining == 0 ->
                "All 3 photos verified — complete 6 quotes to disarm protection and uninstall Android Guardian."
            photoState.isUninstall ->
                "Photos skipped (+$skippedRemaining quote${if (skippedRemaining == 1) "" else "s"} added) — complete $totalQuotes quotes total to uninstall Android Guardian."
            skippedRemaining == 0 ->
                "All 3 photos verified — complete 4 quotes to pause YouTube & Instagram Reels for ${photoState.pauseMinutes} minutes."
            else ->
                "Photos skipped (+$skippedRemaining quote${if (skippedRemaining == 1) "" else "s"} added) — complete $totalQuotes quotes total."
        }
        runCatching {
            challengeStartExactQuoteSessionJson(
                actionKind = photoState.actionKind,
                targetValue = photoState.targetValue,
                quoteCount = totalQuotes.toUInt(),
                nowSecs = nowEpochSec().toULong()
            )
        }.onSuccess { rawJson ->
            val parsed = parseSessionView(
                rawJson = rawJson,
                actionKind = photoState.actionKind,
                targetValue = photoState.targetValue,
                label = photoState.actionLabel
            ).copy(notice = transitionNotice)
            _challenge.value = parsed
            loadChallengeArtworkAsync(
                sessionId = parsed.sessionId,
                quoteIndex = parsed.currentQuoteIndex,
                categorySlug = parsed.quoteCategorySlug
            )
        }.onFailure {
            _bannerMessage.value = "Failed to start quote challenge: ${it.message}"
        }
    }

    fun submitAudioListened() {
        val active = _challenge.value ?: return
        val submission = JSONObject().apply {
            put("kind", "audio_listened")
        }.toString()
        advanceChallenge(active, submission)
    }

    fun submitTypedSegment(text: String) {
        val active = _challenge.value ?: return
        val submission = JSONObject().apply {
            put("kind", "segment_typed")
            put("text", text)
        }.toString()
        advanceChallenge(active, submission)
    }

    fun submitSpokenTranscript(transcript: String, durationMs: Long) {
        val active = _challenge.value ?: return
        runCatching {
            verifySpokenQuoteJson(
                expectedText = active.quoteText,
                transcript = transcript,
                speechDurationMs = durationMs.coerceAtLeast(0L).toULong(),
                totalRecordingMs = durationMs.coerceAtLeast(0L).toULong(),
                referenceAudioDurationMs = null,
                vadSpeechRatio = null,
                engineName = "android.speech.SpeechRecognizer"
            )
        }.onSuccess { verifyJson ->
            val parsed = JSONObject(verifyJson)
            val passed = parsed.optBoolean("passed", false)
            val diffs = parsed.optJSONArray("word_diffs")?.toString()
            if (passed) {
                val outputObj = JSONObject().apply {
                    put("transcript", transcript)
                    put("speech_duration_ms", durationMs.coerceAtLeast(0L))
                    put("total_recording_ms", durationMs.coerceAtLeast(0L))
                    put("vad_speech_ratio", JSONObject.NULL)
                    put("engine_name", "android.speech.SpeechRecognizer")
                }
                val submission = JSONObject().apply {
                    put("kind", "speech_verified")
                    put("output", outputObj)
                }.toString()
                advanceChallenge(active.copy(lastWordDiffJson = diffs), submission)
            } else {
                val msg = parsed.optJSONObject("failure")?.optString("reason") ?: "Speech did not match"
                _challenge.value = active.copy(
                    lastFeedback = "Speech check failed ($msg). Try again or skip mic once.",
                    lastWordDiffJson = diffs
                )
            }
        }.onFailure {
            _challenge.value = active.copy(lastFeedback = "Speech verify error: ${it.message}")
        }
    }

    fun skipMicOnce() {
        val active = _challenge.value ?: return
        val submission = JSONObject().apply { put("kind", "skip_microphone") }.toString()
        advanceChallenge(active, submission)
    }

    // TODO: remove before final release — development & testing challenge step skip
    fun devSkipStep() {
        if (!devSkipEnabled) return
        val active = _challenge.value ?: return
        val submission = JSONObject().apply { put("kind", "dev_skip_step") }.toString()
        advanceChallenge(active, submission)
    }

    fun cancelChallenge() {
        challengeArtworkJob?.cancel()
        _challenge.value = null
        _challengeArtwork.value = null
    }

    fun checkChallengeExpiry() {
        val active = _challenge.value ?: return
        if (nowEpochSec() >= active.expiresAtEpochSec) {
            cancelChallenge()
            _bannerMessage.value = if (active.endsByInactivity) {
                ChallengeSessionExpiry.INACTIVITY_MESSAGE
            } else {
                ChallengeSessionExpiry.OVERALL_CAP_MESSAGE
            }
        }
    }

    private fun advanceChallenge(active: ActiveChallengeState, submissionJson: String) {
        runCatching {
            challengeAdvanceJson(active.sessionId, submissionJson, nowEpochSec().toULong())
        }.onSuccess { raw ->
            val obj = JSONObject(raw)
            when (obj.optString("status")) {
                "completed" -> {
                    challengeArtworkJob?.cancel()
                    _challenge.value = null
                    _challengeArtwork.value = null
                    val customBanner = applyUnlockedAction(active.actionKind, active.targetValue)
                    _bannerMessage.value = customBanner ?: "Challenge completed: ${active.actionLabel}"
                }
                "in_progress" -> {
                    val sessionObj = obj.getJSONObject("session")
                    val next = parseSessionView(
                        sessionObj.toString(),
                        active.actionKind,
                        active.targetValue,
                        active.actionLabel,
                        lastWordDiffJson = active.lastWordDiffJson
                    )
                    _challenge.value = next
                    loadChallengeArtworkAsync(
                        sessionId = next.sessionId,
                        quoteIndex = next.currentQuoteIndex,
                        categorySlug = next.quoteCategorySlug
                    )
                }
            }
        }.onFailure {
            val endedMessage = ChallengeSessionExpiry.sessionEndedMessage(it.message)
            if (endedMessage != null) {
                cancelChallenge()
                _bannerMessage.value = endedMessage
            } else {
                _challenge.value = active.copy(lastFeedback = it.message ?: "Step rejected")
            }
        }
    }

    private fun applyUnlockedAction(kind: String, targetValue: String): String? {
        when (kind) {
            "pause" -> {
                val mins = targetValue.toLongOrNull() ?: 15L
                repository.mutateState { it.copy(pausedUntilEpochSec = nowEpochSec() + mins * 60L) }
                return null
            }
            "remove_domain" -> {
                val norm = targetValue.trim().lowercase()
                repository.mutateState { it.withoutBlockedDomain(norm) }
                return null
            }
            "remove_url_path" -> {
                val norm = targetValue.trim().lowercase()
                repository.mutateState {
                    it.copy(blockedUrlPaths = it.blockedUrlPaths.filterNot { p -> p.equals(norm, ignoreCase = true) })
                }
                return null
            }
            "remove_package" -> {
                val norm = targetValue.trim().lowercase()
                repository.mutateState {
                    it.copy(blockedPackages = it.blockedPackages.filterNot { p -> p.equals(norm, ignoreCase = true) })
                }
                return null
            }
            "remove_instagram_keyword" -> {
                val norm = targetValue.trim().lowercase()
                repository.mutateState {
                    it.copy(
                        instagramBlockedKeywords = it.instagramBlockedKeywords.filterNot { w ->
                            w.equals(norm, ignoreCase = true)
                        }
                    )
                }
                return null
            }
            "remove_instagram_profile" -> {
                val norm = targetValue.trim().lowercase()
                repository.mutateState {
                    it.copy(
                        instagramBlockedProfiles = it.instagramBlockedProfiles.filterNot { p ->
                            p.equals(norm, ignoreCase = true)
                        }
                    )
                }
                return null
            }
            "disable_youtube_guard" -> {
                repository.mutateState { it.copy(youtubeGuardEnabled = false) }
                return null
            }
            "uninstall" -> {
                if (targetValue == "release_only") {
                    val released = repository.releaseDeviceOwnerAfterChallenge()
                    return if (released) {
                        "Device Owner released cleanly. App can now be uninstalled."
                    } else {
                        "Device Owner was not active or could not be released."
                    }
                } else {
                    val ready = repository.prepareAuthorizedUninstallAfterChallenge()
                    _launchSystemUninstall.value = true
                    return if (ready) {
                        "Protection disarmed cleanly. Launching Android uninstaller..."
                    } else {
                        "Uninstall unlocked — launching Android uninstaller (check Device Admin if prompted)."
                    }
                }
            }
            else -> return null
        }
    }

    private fun parseSessionView(
        rawJson: String,
        actionKind: String,
        targetValue: String,
        label: String,
        lastWordDiffJson: String? = null
    ): ActiveChallengeState {
        val obj = JSONObject(rawJson)
        val q = obj.getJSONObject("current_quote")
        val qId = q.optString("id")
        val segmentsJson: JSONArray? = q.optJSONArray("segments")
        val segments = if (segmentsJson != null) {
            List(segmentsJson.length()) { i -> segmentsJson.optString(i) }
        } else {
            emptyList()
        }
        val stepObj = obj.optJSONObject("current_step")
        val stepName = stepObj?.optString("step_type")?.takeIf { it.isNotBlank() } ?: "type_segment"
        val segIdx = stepObj?.optInt("segment_index", 0) ?: 0
        val totalSegs = stepObj?.optInt("total_segments", segments.size.coerceAtLeast(1)) ?: segments.size.coerceAtLeast(1)
        val expectedSegText = stepObj?.optString("expected_text")?.takeIf { it.isNotBlank() }
            ?: segments.getOrNull(segIdx)
        val catRaw = q.optString("category", "bible").lowercase()
        val catDisplay = when (catRaw) {
            "bible" -> "Bible"
            "stoic" -> "Stoic"
            "dostoevsky" -> "Dostoevsky"
            "western_classic" -> "Western Classic"
            else -> catRaw
        }
        val explanation = q.optString("explanation").ifBlank { quoteExplanations[qId].orEmpty() }
        val now = nowEpochSec()
        val overallCap = obj.optLong("expires_at", now + inactivityTimeoutSecs)
        val deadline = ChallengeSessionExpiry.deadlineEpochSec(
            expiresAt = overallCap,
            lastProgressAt = obj.optLong("last_progress_at", now),
            inactivityTimeoutSecs = inactivityTimeoutSecs
        )
        return ActiveChallengeState(
            sessionId = obj.getString("session_id"),
            actionLabel = label,
            actionKind = actionKind,
            targetValue = targetValue,
            currentQuoteIndex = obj.optInt("current_quote_index", 0),
            totalQuotes = obj.optInt("total_quotes", 1),
            quoteId = qId,
            quoteText = q.optString("text"),
            quoteAttribution = listOfNotNull(
                q.optString("author").takeIf { it.isNotBlank() },
                q.optString("work").takeIf { it.isNotBlank() },
                q.optString("reference").takeIf { it.isNotBlank() }
            ).joinToString(" — "),
            quoteCategory = catDisplay,
            quoteCategorySlug = catRaw,
            quoteExplanation = explanation,
            audioFile = q.optString("audio_file").takeIf { it.isNotBlank() },
            currentStepName = stepName,
            currentSegmentIndex = segIdx,
            totalSegments = totalSegs,
            expectedSegmentText = expectedSegText,
            segments = segments,
            micSkipApplied = obj.optBoolean("mic_skip_penalty_applied", false),
            lastWordDiffJson = lastWordDiffJson,
            notice = obj.optString("notice").takeIf { it.isNotBlank() },
            expiresAtEpochSec = deadline,
            endsByInactivity = deadline < overallCap
        )
    }
}
