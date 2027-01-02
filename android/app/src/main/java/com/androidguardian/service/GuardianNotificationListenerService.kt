package com.androidguardian.service

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.util.Log
import android.widget.Toast
import com.androidguardian.data.ActiveYoutubePlayback
import com.androidguardian.data.BrowserYoutubeHint
import com.androidguardian.data.EvalLogEntry
import com.androidguardian.data.GuardianRepository
import com.androidguardian.youtube.FetchedVideoMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import uniffi.guardian_bridge.CatGuardVerdictDto
import uniffi.guardian_bridge.ytBudgetIsVideoOverridden
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

data class YouTubeMediaIdentity(
    val videoKey: String,
    val videoId: String?,
    val title: String,
    val channelName: String
)

internal object YouTubeIdentityParser {
    private val YOUTUBE_PACKAGES = setOf(
        "com.google.android.youtube"
    )

    private val BROWSER_PACKAGES = YouTubeAntiBypassDetector.KNOWN_BROWSER_PACKAGES

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val YT_URL_ID_REGEX = Regex(
        """(?:youtube\.com/(?:watch\?(?:[^#\s]*&)?v=|shorts/|live/|embed/|v/|e/)|(?:m\.)?youtu\.be/)([A-Za-z0-9_-]{11})""",
        RegexOption.IGNORE_CASE
    )

    fun normalizeTitleForDedup(title: String?): String =
        title?.trim()?.replace(WHITESPACE_REGEX, " ")?.lowercase().orEmpty()

    fun isGenericDedupTitle(normTitle: String, videoId: String?): Boolean =
        normTitle.isEmpty() ||
            normTitle == "youtube video" ||
            (videoId != null && normTitle == videoId.lowercase())

    /** False for apps (music, podcasts...) whose sessions [extractYouTubeMediaIdentity] always rejects. */
    fun mayPlayYouTube(packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        return pkg in YOUTUBE_PACKAGES || pkg in BROWSER_PACKAGES
    }

    fun extractVideoId(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        if (VIDEO_ID_REGEX.matches(s)) return s
        val match = YT_URL_ID_REGEX.find(s) ?: return null
        return match.groupValues[1].takeIf { VIDEO_ID_REGEX.matches(it) }
    }

    fun extractYouTubeMediaIdentity(
        packageName: String?,
        mediaId: String?,
        mediaUri: String?,
        title: String?,
        artist: String?,
        browserHint: BrowserYoutubeHint?,
        nowMs: Long = System.currentTimeMillis()
    ): YouTubeMediaIdentity? {
        val pkg = packageName?.trim().orEmpty()
        val cleanTitle = title?.trim().orEmpty()
        val cleanArtist = artist?.trim().orEmpty()

        val recentBrowserHint = browserHint?.takeIf {
            it.packageName == pkg && (nowMs - it.updatedAtMs) in 0L..30_000L
        }

        val isYtApp = pkg in YOUTUBE_PACKAGES
        val isYtBrowser = pkg in BROWSER_PACKAGES && (
            recentBrowserHint != null ||
                cleanArtist.contains("youtube", ignoreCase = true) ||
                cleanTitle.contains("youtube", ignoreCase = true) ||
                extractVideoId(mediaId) != null ||
                extractVideoId(mediaUri) != null
            )

        if (!isYtApp && !isYtBrowser) return null

        val videoId = extractVideoId(mediaId)
            ?: extractVideoId(mediaUri)
            ?: recentBrowserHint?.videoId?.takeIf { VIDEO_ID_REGEX.matches(it) }

        val effectiveTitle = cleanTitle.ifBlank { recentBrowserHint?.title.orEmpty() }
        if (videoId == null && effectiveTitle.isBlank()) return null

        val videoKey = videoId ?: buildTitleKey(effectiveTitle)
        return YouTubeMediaIdentity(
            videoKey = videoKey,
            videoId = videoId,
            title = effectiveTitle.ifBlank { videoId ?: "YouTube Video" },
            channelName = cleanArtist
        )
    }

    private fun buildTitleKey(title: String): String {
        val input = normalizeTitleForDedup(title)
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val hex = digest.take(6).joinToString("") { "%02x".format(it) }
        return "yt_$hex"
    }
}

class GuardianNotificationListenerService : NotificationListenerService() {
    private lateinit var repository: GuardianRepository
    private lateinit var tracker: YouTubeMediaTracker

    override fun onCreate() {
        super.onCreate()
        repository = GuardianRepository.getInstance(applicationContext)
        tracker = YouTubeMediaTracker(applicationContext, repository)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        repository.setNotificationListenerConnected(true)
        tracker.start(ComponentName(this, GuardianNotificationListenerService::class.java))
    }

    override fun onListenerDisconnected() {
        repository.setNotificationListenerConnected(false)
        tracker.stop()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        repository.setNotificationListenerConnected(false)
        tracker.stop()
        super.onDestroy()
    }
}

class YouTubeMediaTracker(
    private val context: Context,
    private val repository: GuardianRepository
) {
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var mediaSessionManager: MediaSessionManager? = null
    private var listenerComponent: ComponentName? = null
    private var running = false
    private var lastTickElapsedMs: Long = 0L
    private var lastSelfHealElapsedMs: Long = 0L
    private var lastLimitToastMs: Long = 0L
    private var wasPausedOnLastTick: Boolean? = null
    private var wasMorningLockActiveOnLastTick: Boolean? = null

    @Volatile
    private var isTrackingActiveSession: Boolean = false

    @Volatile
    private var lastLoggedVideoKey: String? = null

    @Volatile
    private var lastLoggedTitleNorm: String? = null

    private val dedupLock = Any()
    private val verdictsByKey = HashMap<String, CatGuardVerdictDto>()
    private val verdictsByNormalizedTitle = HashMap<String, CatGuardVerdictDto>()
    private val inFlightKeys = HashSet<String>()
    private val inFlightTitles = HashSet<String>()
    private val pendingDebounceRunnables = HashMap<String, Runnable>()
    private val pendingUnclassifiedSecs = ConcurrentHashMap<String, Long>()

    private class TrackedSession(val controller: MediaController, val callback: MediaController.Callback) {
        var metadata: MediaMetadata? = null
        var metadataFetchedAtMs: Long = -METADATA_REFRESH_MS
    }

    // Keyed by token: every getActiveSessions() call returns new MediaController objects, and
    // MediaController has no equals(), so keying by controller re-registered everything each tick.
    private val trackedSessions = LinkedHashMap<MediaSession.Token, TrackedSession>()

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            handler.post {
                if (!running) return@post
                if (!isTrackingActiveSession) {
                    lastTickElapsedMs = SystemClock.elapsedRealtime()
                }
                syncControllerCallbacks(controllers.orEmpty())
                evaluateSnapshot(controllers.orEmpty(), deltaSecs = 0L)
                rescheduleTick(nextTickDelayMs())
            }
        }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            val nowElapsed = SystemClock.elapsedRealtime()
            val deltaSecs = ((nowElapsed - lastTickElapsedMs) / 1000L).coerceIn(0L, 10L)
            if (deltaSecs > 0L) {
                lastTickElapsedMs += deltaSecs * 1000L
            }
            val controllers = queryActiveSessions()
            syncControllerCallbacks(controllers)
            evaluateSnapshot(controllers, deltaSecs = deltaSecs)
            runSelfHealAndPauseExpiryCheck(nowElapsed)
            rescheduleTick(nextTickDelayMs())
        }
    }

    fun start(component: ComponentName) {
        if (running) return
        running = true
        listenerComponent = component
        val nowElapsed = SystemClock.elapsedRealtime()
        lastTickElapsedMs = nowElapsed
        lastSelfHealElapsedMs = nowElapsed
        mediaSessionManager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager

        runCatching {
            mediaSessionManager?.addOnActiveSessionsChangedListener(sessionsChangedListener, component, handler)
        }
        val initial = queryActiveSessions()
        syncControllerCallbacks(initial)
        evaluateSnapshot(initial, deltaSecs = 0L)
        runSelfHealAndPauseExpiryCheck(nowElapsed, forceCheck = true)
        rescheduleTick(nextTickDelayMs())
    }

    fun stop() {
        running = false
        isTrackingActiveSession = false
        handler.removeCallbacks(tickRunnable)
        synchronized(dedupLock) {
            pendingDebounceRunnables.values.forEach { handler.removeCallbacks(it) }
            pendingDebounceRunnables.clear()
            inFlightKeys.clear()
            inFlightTitles.clear()
        }
        runCatching {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
        }
        clearControllerCallbacks()
        repository.setActivePlayback(null)
        scope.cancel()
    }

    private fun rescheduleTick(delayMs: Long) {
        handler.removeCallbacks(tickRunnable)
        if (running) {
            handler.postDelayed(tickRunnable, delayMs)
        }
    }

    private fun nextTickDelayMs(): Long {
        if (isTrackingActiveSession) return ACTIVE_TICK_INTERVAL_MS
        val nowSec = repository.effectiveNowEpochSec()
        val pausedUntil = repository.state.value.pausedUntilEpochSec ?: return IDLE_TICK_INTERVAL_MS
        if (nowSec >= pausedUntil) return IDLE_TICK_INTERVAL_MS
        // Nothing to do while paused except notice the moment it ends
        return ((pausedUntil - nowSec) * 1000L).coerceIn(ACTIVE_TICK_INTERVAL_MS, IDLE_TICK_INTERVAL_MS)
    }

    private fun queryActiveSessions(): List<MediaController> {
        val component = listenerComponent ?: return emptyList()
        return runCatching {
            mediaSessionManager?.getActiveSessions(component).orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun syncControllerCallbacks(controllers: List<MediaController>) {
        val activeTokens = controllers.mapTo(HashSet()) { it.sessionToken }
        val toRemove = trackedSessions.keys.filter { it !in activeTokens }
        toRemove.forEach { token ->
            trackedSessions.remove(token)?.let { tracked ->
                runCatching { tracked.controller.unregisterCallback(tracked.callback) }
            }
        }
        controllers.forEach { controller ->
            val token = controller.sessionToken
            if (!trackedSessions.containsKey(token)) {
                val cb = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        handler.post {
                            if (!running) return@post
                            val nowElapsed = SystemClock.elapsedRealtime()
                            val deltaSecs = if (isTrackingActiveSession) {
                                ((nowElapsed - lastTickElapsedMs) / 1000L).coerceIn(0L, 10L)
                            } else {
                                lastTickElapsedMs = nowElapsed
                                0L
                            }
                            if (deltaSecs > 0L) {
                                lastTickElapsedMs += deltaSecs * 1000L
                            }
                            evaluateSnapshot(queryActiveSessions(), deltaSecs = deltaSecs)
                            rescheduleTick(nextTickDelayMs())
                        }
                    }

                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        handler.post {
                            if (!running) return@post
                            trackedSessions[token]?.let {
                                it.metadata = null
                                it.metadataFetchedAtMs = -METADATA_REFRESH_MS
                            }
                            evaluateSnapshot(queryActiveSessions(), deltaSecs = 0L)
                            rescheduleTick(nextTickDelayMs())
                        }
                    }

                    override fun onSessionDestroyed() {
                        handler.post {
                            if (!running) return@post
                            evaluateSnapshot(queryActiveSessions(), deltaSecs = 0L)
                            rescheduleTick(nextTickDelayMs())
                        }
                    }
                }
                runCatching {
                    controller.registerCallback(cb, handler)
                    trackedSessions[token] = TrackedSession(controller, cb)
                }
            }
        }
    }

    /**
     * Session metadata carries artwork bitmaps across processes, so fetching it on every one-second
     * tick is expensive. Reuse it until the session reports a change, with a periodic safety refresh.
     */
    private fun metadataOf(controller: MediaController): MediaMetadata? {
        val tracked = trackedSessions[controller.sessionToken] ?: return controller.metadata
        val nowMs = SystemClock.elapsedRealtime()
        if (tracked.metadata == null || nowMs - tracked.metadataFetchedAtMs >= METADATA_REFRESH_MS) {
            tracked.metadata = controller.metadata
            tracked.metadataFetchedAtMs = nowMs
        }
        return tracked.metadata
    }

    private fun clearControllerCallbacks() {
        trackedSessions.values.forEach { tracked ->
            runCatching { tracked.controller.unregisterCallback(tracked.callback) }
        }
        trackedSessions.clear()
    }

    private fun evaluateSnapshot(controllers: List<MediaController>, deltaSecs: Long) {
        val nowMs = System.currentTimeMillis()
        val nowSec = repository.effectiveNowEpochSec()
        val state = repository.state.value

        // Layer 5: Immediately pause & stop playback from any detected YouTube bypass app (ReVanced, NewPipe, LibreTube, etc.)
        if (state.youtubeGuardEnabled && !state.isPaused(nowSec)) {
            controllers.forEach { ctrl ->
                val pkg = ctrl.packageName
                if (pkg != YOUTUBE_PACKAGE && repository.isPackageBlocked(pkg, nowSec)) {
                    val playbackState = ctrl.playbackState?.state
                    if (playbackState == PlaybackState.STATE_PLAYING || playbackState == PlaybackState.STATE_BUFFERING) {
                        runCatching { ctrl.transportControls.pause() }
                        runCatching { ctrl.transportControls.stop() }
                        val toastNow = System.currentTimeMillis()
                        if (toastNow - lastLimitToastMs >= 3_000L) {
                            lastLimitToastMs = toastNow
                            Toast.makeText(
                                context,
                                "Blocked YouTube bypass media playback ($pkg)",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        }

        val browserHint = repository.latestBrowserYoutubeHint()
        val fgTitleHint = repository.latestForegroundYoutubeTitleHint()?.takeIf {
            (nowMs - it.second) in 0L..15_000L
        }?.first

        val candidates = controllers.mapNotNull { controller ->
            if (!YouTubeIdentityParser.mayPlayYouTube(controller.packageName)) return@mapNotNull null
            val meta = metadataOf(controller)
            val rawTitle = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: if (controller.packageName == YOUTUBE_PACKAGE) fgTitleHint else null
            val rawArtist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_AUTHOR)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            val mediaId = meta?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
            val mediaUri = meta?.getString(MediaMetadata.METADATA_KEY_MEDIA_URI)
            val identity = YouTubeIdentityParser.extractYouTubeMediaIdentity(
                packageName = controller.packageName,
                mediaId = mediaId,
                mediaUri = mediaUri,
                title = rawTitle,
                artist = rawArtist,
                browserHint = browserHint,
                nowMs = nowMs
            ) ?: return@mapNotNull null
            Triple(controller, meta, identity)
        }

        // Morning Focus Lock (30 min post-wakeup): blocks ALL YouTube playback regardless of budget or 1-video override
        if (enforceMorningFocusLockIfNeeded(candidates)) {
            return
        }

        if (candidates.isEmpty()) {
            isTrackingActiveSession = false
            repository.setActivePlayback(null)
            return
        }

        val chosen = candidates.firstOrNull { it.first.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: candidates.firstOrNull { it.first.playbackState?.state == PlaybackState.STATE_BUFFERING }
            ?: candidates.first()

        val (controller, meta, identity) = chosen
        val playbackState = controller.playbackState?.state
        val isPlaying = playbackState == PlaybackState.STATE_PLAYING
        isTrackingActiveSession = isPlaying || playbackState == PlaybackState.STATE_BUFFERING

        val rawNormTitle = YouTubeIdentityParser.normalizeTitleForDedup(identity.title)
        val dedupTitleKey = if (YouTubeIdentityParser.isGenericDedupTitle(rawNormTitle, identity.videoId)) {
            ""
        } else {
            rawNormTitle
        }

        var cachedVerdict: CatGuardVerdictDto? = null
        var verdictToLog: CatGuardVerdictDto? = null
        var launchNow = false
        var scheduleDebounceForKey: String? = null

        synchronized(dedupLock) {
            cachedVerdict = verdictsByKey[identity.videoKey]
            if (cachedVerdict == null && dedupTitleKey.isNotEmpty()) {
                val byTitle = verdictsByNormalizedTitle[dedupTitleKey]
                if (byTitle != null) {
                    cachedVerdict = byTitle
                    verdictsByKey[identity.videoKey] = byTitle
                }
            }

            if (cachedVerdict != null) {
                val titleDiffers = dedupTitleKey.isEmpty() || dedupTitleKey != lastLoggedTitleNorm
                if (identity.videoKey != lastLoggedVideoKey && titleDiffers) {
                    lastLoggedVideoKey = identity.videoKey
                    lastLoggedTitleNorm = dedupTitleKey.takeIf { it.isNotEmpty() }
                    verdictToLog = cachedVerdict
                }
            } else {
                val alreadyInFlight = identity.videoKey in inFlightKeys ||
                    (dedupTitleKey.isNotEmpty() && dedupTitleKey in inFlightTitles)
                if (!alreadyInFlight) {
                    val metadataComplete = identity.videoId != null ||
                        (identity.channelName.isNotBlank() && hasMetadataBitmap(meta))
                    val debounceKey = dedupTitleKey.ifEmpty { identity.videoKey }
                    if (metadataComplete) {
                        pendingDebounceRunnables.remove(debounceKey)?.let { handler.removeCallbacks(it) }
                        inFlightKeys.add(identity.videoKey)
                        if (dedupTitleKey.isNotEmpty()) {
                            inFlightTitles.add(dedupTitleKey)
                        }
                        launchNow = true
                    } else if (!pendingDebounceRunnables.containsKey(debounceKey)) {
                        scheduleDebounceForKey = debounceKey
                    }
                }
            }
        }

        if (verdictToLog != null) {
            val verdict = verdictToLog!!
            repository.recordEval(
                EvalLogEntry(
                    videoId = identity.videoId ?: identity.videoKey,
                    title = identity.title,
                    channelName = identity.channelName,
                    block = verdict.block,
                    reason = verdict.matchedRule ?: verdict.reason,
                    score = verdict.score,
                    timestampEpochSec = nowSec,
                    source = "YouTube"
                )
            )
        } else if (launchNow) {
            // Only copy MediaMetadata artwork on the main thread when there is no videoId for InnerTube thumbnail fetch.
            val bitmapCopy = if (identity.videoId == null) copyMetadataBitmap(meta) else null
            launchClassification(controller, identity, dedupTitleKey, bitmapCopy)
        } else if (scheduleDebounceForKey != null) {
            val keyToSchedule = scheduleDebounceForKey!!
            val fallbackVideoKey = identity.videoKey
            val settleRunnable = Runnable {
                synchronized(dedupLock) {
                    pendingDebounceRunnables.remove(keyToSchedule)
                }
                if (running) {
                    triggerClassificationForSettledMetadata(
                        targetDebounceKey = keyToSchedule,
                        fallbackVideoKey = fallbackVideoKey
                    )
                }
            }
            val added = synchronized(dedupLock) {
                if (!pendingDebounceRunnables.containsKey(keyToSchedule)) {
                    pendingDebounceRunnables[keyToSchedule] = settleRunnable
                    true
                } else {
                    false
                }
            }
            if (added) {
                handler.postDelayed(settleRunnable, METADATA_SETTLE_DEBOUNCE_MS)
            }
        }

        val guardActive = state.youtubeGuardEnabled && !state.isPaused(nowSec)
        val overridden = identity.videoId != null && runCatching {
            ytBudgetIsVideoOverridden(state.youtubeBudgetJson, identity.videoId, nowSec.toULong())
        }.getOrDefault(false)

        var countsTowardTimer = false
        if (isPlaying && guardActive && !overridden) {
            when {
                cachedVerdict == null -> {
                    if (deltaSecs > 0L) {
                        pendingUnclassifiedSecs.compute(identity.videoKey) { _, prev ->
                            ((prev ?: 0L) + deltaSecs).coerceAtMost(MAX_PENDING_UNCLASSIFIED_SECS)
                        }
                    }
                }
                cachedVerdict.block -> {
                    countsTowardTimer = true
                    if (deltaSecs > 0L) {
                        val updated = repository.recordYoutubeWatchSecs(deltaSecs, nowSec)
                        if (updated?.status?.blockingActive == true) {
                            pauseWithToast(controller)
                        }
                    }
                }
                else -> {
                    countsTowardTimer = false
                }
            }
        }

        repository.setActivePlayback(
            ActiveYoutubePlayback(
                videoKey = identity.videoKey,
                videoId = identity.videoId,
                title = identity.title,
                channelName = identity.channelName,
                isPlaying = isPlaying,
                isClassifying = cachedVerdict == null,
                block = cachedVerdict?.block,
                probability = cachedVerdict?.score,
                reason = cachedVerdict?.let { it.matchedRule ?: it.reason },
                countsTowardTimer = countsTowardTimer,
                updatedAtEpochSec = nowSec
            )
        )
    }

    private fun triggerClassificationForSettledMetadata(
        targetDebounceKey: String,
        fallbackVideoKey: String
    ) {
        val nowMs = System.currentTimeMillis()
        val controllers = queryActiveSessions()
        if (controllers.isEmpty()) return

        val browserHint = repository.latestBrowserYoutubeHint()
        val fgTitleHint = repository.latestForegroundYoutubeTitleHint()?.takeIf {
            (nowMs - it.second) in 0L..15_000L
        }?.first

        val candidates = controllers.mapNotNull { controller ->
            if (!YouTubeIdentityParser.mayPlayYouTube(controller.packageName)) return@mapNotNull null
            val meta = metadataOf(controller)
            val rawTitle = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: if (controller.packageName == YOUTUBE_PACKAGE) fgTitleHint else null
            val rawArtist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_AUTHOR)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            val mediaId = meta?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
            val mediaUri = meta?.getString(MediaMetadata.METADATA_KEY_MEDIA_URI)
            val identity = YouTubeIdentityParser.extractYouTubeMediaIdentity(
                packageName = controller.packageName,
                mediaId = mediaId,
                mediaUri = mediaUri,
                title = rawTitle,
                artist = rawArtist,
                browserHint = browserHint,
                nowMs = nowMs
            ) ?: return@mapNotNull null
            Triple(controller, meta, identity)
        }

        // Morning Focus Lock (30 min post-wakeup): blocks ALL YouTube playback regardless of budget or 1-video override
        if (enforceMorningFocusLockIfNeeded(candidates)) {
            return
        }

        val chosen = candidates.firstOrNull { it.first.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: candidates.firstOrNull { it.first.playbackState?.state == PlaybackState.STATE_BUFFERING }
            ?: candidates.firstOrNull()
            ?: return

        val (controller, meta, identity) = chosen
        val rawNorm = YouTubeIdentityParser.normalizeTitleForDedup(identity.title)
        val dedupTitleKey = if (YouTubeIdentityParser.isGenericDedupTitle(rawNorm, identity.videoId)) {
            ""
        } else {
            rawNorm
        }
        val currentKey = dedupTitleKey.ifEmpty { identity.videoKey }
        if (currentKey != targetDebounceKey && identity.videoKey != fallbackVideoKey) {
            return
        }

        val shouldLaunch = synchronized(dedupLock) {
            val cached = verdictsByKey[identity.videoKey]
                ?: dedupTitleKey.takeIf { it.isNotEmpty() }?.let { verdictsByNormalizedTitle[it] }
            val inFlight = identity.videoKey in inFlightKeys ||
                (dedupTitleKey.isNotEmpty() && dedupTitleKey in inFlightTitles)
            if (cached != null || inFlight) {
                false
            } else {
                inFlightKeys.add(identity.videoKey)
                if (dedupTitleKey.isNotEmpty()) {
                    inFlightTitles.add(dedupTitleKey)
                }
                true
            }
        }
        if (shouldLaunch) {
            val bitmapCopy = if (identity.videoId == null) copyMetadataBitmap(meta) else null
            launchClassification(controller, identity, dedupTitleKey, bitmapCopy)
        }
    }

    private fun launchClassification(
        controller: MediaController,
        identity: YouTubeMediaIdentity,
        dedupTitleKey: String,
        metadataBitmap: Bitmap?
    ) {
        scope.launch {
            try {
                // Fast cache check before touching InnerTube network endpoints or thumbnail decoding.
                val quickCached = identity.videoId?.let { repository.catGuardPipeline.getCachedVerdict(it) }
                if (quickCached != null) {
                    applyClassificationResult(
                        controller = controller,
                        identity = identity,
                        resolvedTitle = identity.title,
                        resolvedChannel = identity.channelName,
                        verdict = quickCached
                    )
                    return@launch
                }

                val meta: FetchedVideoMeta
                val verdict: CatGuardVerdictDto
                if (identity.videoId != null) {
                    val fetched = repository.innerTubeClient.fetchMetadata(identity.videoId).getOrNull()
                    meta = if (fetched != null) {
                        fetched.copy(
                            title = fetched.title.ifBlank { identity.title },
                            channelName = fetched.channelName.ifBlank { identity.channelName }
                        )
                    } else {
                        FetchedVideoMeta(
                            videoId = identity.videoId,
                            title = identity.title,
                            description = "",
                            channelId = "",
                            channelName = identity.channelName
                        )
                    }
                    verdict = repository.catGuardPipeline.evaluateWithLazyThumbnail(meta) {
                        val thumbBytes = repository.innerTubeClient.fetchThumbnailBytes(identity.videoId)
                        if (thumbBytes != null && thumbBytes.isNotEmpty()) {
                            BitmapFactory.decodeByteArray(thumbBytes, 0, thumbBytes.size)
                        } else {
                            null
                        }
                    }
                } else {
                    meta = FetchedVideoMeta(
                        videoId = identity.videoKey,
                        title = identity.title,
                        description = "",
                        channelId = "",
                        channelName = identity.channelName
                    )
                    verdict = repository.catGuardPipeline.evaluate(meta, metadataBitmap)
                }

                applyClassificationResult(
                    controller = controller,
                    identity = identity,
                    resolvedTitle = meta.title.ifBlank { identity.title },
                    resolvedChannel = meta.channelName.ifBlank { identity.channelName },
                    verdict = verdict
                )
            } catch (t: Throwable) {
                Log.w(TAG, "YouTube classification failed for ${identity.videoKey}", t)
            } finally {
                val hasVerdict = synchronized(dedupLock) {
                    inFlightKeys.remove(identity.videoKey)
                    if (dedupTitleKey.isNotEmpty()) {
                        inFlightTitles.remove(dedupTitleKey)
                    }
                    verdictsByKey.containsKey(identity.videoKey)
                }
                if (!hasVerdict) {
                    pendingUnclassifiedSecs.remove(identity.videoKey)
                }
                runCatching { metadataBitmap?.recycle() }
            }
        }
    }

    private fun applyClassificationResult(
        controller: MediaController,
        identity: YouTubeMediaIdentity,
        resolvedTitle: String,
        resolvedChannel: String,
        verdict: CatGuardVerdictDto
    ) {
        val initialNorm = YouTubeIdentityParser.normalizeTitleForDedup(identity.title)
        val resolvedNorm = YouTubeIdentityParser.normalizeTitleForDedup(resolvedTitle)
        val initialDedup = if (YouTubeIdentityParser.isGenericDedupTitle(initialNorm, identity.videoId)) "" else initialNorm
        val resolvedDedup = if (YouTubeIdentityParser.isGenericDedupTitle(resolvedNorm, identity.videoId)) "" else resolvedNorm
        val effectiveDedupTitle = resolvedDedup.ifEmpty { initialDedup }

        val shouldLog = synchronized(dedupLock) {
            if (verdictsByKey.size >= MAX_VERDICT_CACHE) {
                verdictsByKey.clear()
            }
            verdictsByKey[identity.videoKey] = verdict

            if (verdictsByNormalizedTitle.size >= MAX_VERDICT_CACHE) {
                verdictsByNormalizedTitle.clear()
            }
            if (initialDedup.isNotEmpty()) {
                verdictsByNormalizedTitle[initialDedup] = verdict
            }
            if (resolvedDedup.isNotEmpty()) {
                verdictsByNormalizedTitle[resolvedDedup] = verdict
            }

            val titleDiffers = effectiveDedupTitle.isEmpty() || effectiveDedupTitle != lastLoggedTitleNorm
            val log = identity.videoKey != lastLoggedVideoKey && titleDiffers
            if (log) {
                lastLoggedVideoKey = identity.videoKey
                lastLoggedTitleNorm = effectiveDedupTitle.takeIf { it.isNotEmpty() }
            }
            log
        }

        val nowSec = repository.effectiveNowEpochSec()
        val pending = pendingUnclassifiedSecs.remove(identity.videoKey) ?: 0L
        val state = repository.state.value
        val guardActive = state.youtubeGuardEnabled && !state.isPaused(nowSec)
        val overridden = identity.videoId != null && runCatching {
            ytBudgetIsVideoOverridden(state.youtubeBudgetJson, identity.videoId, nowSec.toULong())
        }.getOrDefault(false)

        if (verdict.block && pending > 0L && guardActive && !overridden) {
            val updated = repository.recordYoutubeWatchSecs(pending, nowSec)
            if (updated?.status?.blockingActive == true) {
                handler.post { pauseWithToast(controller) }
            }
        }

        if (shouldLog) {
            repository.recordEval(
                EvalLogEntry(
                    videoId = identity.videoId ?: identity.videoKey,
                    title = resolvedTitle,
                    channelName = resolvedChannel,
                    block = verdict.block,
                    reason = verdict.matchedRule ?: verdict.reason,
                    score = verdict.score,
                    timestampEpochSec = nowSec,
                    source = "YouTube"
                )
            )
        }

        val currentActive = repository.activePlayback.value
        if (currentActive?.videoKey == identity.videoKey) {
            repository.setActivePlayback(
                currentActive.copy(
                    title = resolvedTitle.ifBlank { currentActive.title },
                    channelName = resolvedChannel.ifBlank { currentActive.channelName },
                    isClassifying = false,
                    block = verdict.block,
                    probability = verdict.score,
                    reason = verdict.matchedRule ?: verdict.reason,
                    countsTowardTimer = verdict.block && currentActive.isPlaying && guardActive && !overridden,
                    updatedAtEpochSec = nowSec
                )
            )
        }
    }

    private fun hasMetadataBitmap(meta: MediaMetadata?): Boolean =
        meta != null && (
            meta.getBitmap(MediaMetadata.METADATA_KEY_ART) != null ||
                meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) != null ||
                meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON) != null
            )

    private fun copyMetadataBitmap(meta: MediaMetadata?): Bitmap? {
        if (meta == null) return null
        val raw = meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            ?: return null
        return runCatching { raw.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
    }

    private fun runSelfHealAndPauseExpiryCheck(nowElapsedMs: Long, forceCheck: Boolean = false) {
        val nowSec = repository.effectiveNowEpochSec()
        val state = repository.state.value
        val isPaused = state.isPaused(nowSec)
        val morningLockActive = repository.morningFocusLockRemainingMs(nowSec * 1000L) > 0L

        if (wasPausedOnLastTick == true && !isPaused) {
            repository.syncDeviceOwnerEnforcement(nowSec)
        }
        wasPausedOnLastTick = isPaused

        if (wasMorningLockActiveOnLastTick == true && !morningLockActive) {
            repository.clearMorningFocusLockIfExpired()
        }
        wasMorningLockActiveOnLastTick = morningLockActive

        if (!forceCheck && (nowElapsedMs - lastSelfHealElapsedMs) < SELF_HEAL_INTERVAL_MS) {
            return
        }
        lastSelfHealElapsedMs = nowElapsedMs

        if (forceCheck) {
            repository.syncNetClockAsync()
        }

        if (state.isTamperGuardActive(nowSec) && !repository.accessibilityConnected.value) {
            AccessibilitySelfHealer.attemptSelfHeal(
                context = context,
                state = state,
                nowEpochSec = nowSec
            )
        }
        val ownerStatus = repository.deviceOwnerStatus.value
        if (ownerStatus.isDeviceOwner &&
            !DeviceOwnerPolicy.isPrivateDnsEnforced(
                ownerStatus.privateDnsMode,
                ownerStatus.privateDnsHost,
                state.privateDnsFilterMode.host,
                ownerStatus.activeRestrictions
            )
        ) {
            repository.syncDeviceOwnerEnforcementAsync(nowSec)
        }
    }

    private fun enforceMorningFocusLockIfNeeded(
        candidates: List<Triple<MediaController, MediaMetadata?, YouTubeMediaIdentity>>,
        state: com.androidguardian.data.GuardianState = repository.state.value,
        nowSec: Long = repository.effectiveNowEpochSec()
    ): Boolean {
        val morningLockRemMs = repository.morningFocusLockRemainingMs()
        if (morningLockRemMs <= 0L || state.isPaused(nowSec)) return false
        var stoppedAny = false
        candidates.forEach { (ctrl, _, _) ->
            val pState = ctrl.playbackState?.state
            if (pState == PlaybackState.STATE_PLAYING || pState == PlaybackState.STATE_BUFFERING) {
                runCatching { ctrl.transportControls.pause() }
                runCatching { ctrl.transportControls.stop() }
                stoppedAny = true
            }
        }
        if (stoppedAny) {
            val toastNow = System.currentTimeMillis()
            if (toastNow - lastLimitToastMs >= 3_000L) {
                lastLimitToastMs = toastNow
                val minsLeft = (morningLockRemMs / 60_000L).coerceAtLeast(0L)
                Toast.makeText(
                    context,
                    "Morning Focus Lock active (${minsLeft}m left) — YouTube blocked.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        if (candidates.isNotEmpty()) {
            isTrackingActiveSession = false
            repository.setActivePlayback(null)
            return true
        }
        return false
    }

    private fun pauseWithToast(controller: MediaController) {
        runCatching { controller.transportControls.pause() }
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastLimitToastMs >= 5_000L) {
            lastLimitToastMs = nowMs
            Toast.makeText(
                context,
                "YouTube 40m/6h unproductive cap reached.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    companion object {
        private const val TAG = "YouTubeMediaTracker"
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        private const val ACTIVE_TICK_INTERVAL_MS = 1_000L
        private const val IDLE_TICK_INTERVAL_MS = 10_000L
        private const val SELF_HEAL_INTERVAL_MS = 10_000L
        private const val METADATA_REFRESH_MS = 10_000L
        private const val METADATA_SETTLE_DEBOUNCE_MS = 450L
        private const val MAX_PENDING_UNCLASSIFIED_SECS = 15L
        private const val MAX_VERDICT_CACHE = 200
    }
}
