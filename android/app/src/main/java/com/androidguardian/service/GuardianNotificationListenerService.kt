package com.androidguardian.service

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaController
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

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val YT_URL_ID_REGEX = Regex(
        """(?:youtube\.com/(?:watch\?(?:[^#\s]*&)?v=|shorts/|live/|embed/|v/|e/)|(?:m\.)?youtu\.be/)([A-Za-z0-9_-]{11})""",
        RegexOption.IGNORE_CASE
    )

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

        val videoKey = videoId ?: buildTitleKey(effectiveTitle, cleanArtist)
        return YouTubeMediaIdentity(
            videoKey = videoKey,
            videoId = videoId,
            title = effectiveTitle.ifBlank { videoId ?: "YouTube Video" },
            channelName = cleanArtist
        )
    }

    private fun buildTitleKey(title: String, artist: String): String {
        val input = "${title.trim().lowercase()}|${artist.trim().lowercase()}"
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
    private var lastLoggedVideoKey: String? = null
    private var lastLimitToastMs: Long = 0L
    private var selfHealTickCounter: Int = 0
    private var wasPausedOnLastTick: Boolean? = null

    private val verdictsByKey = ConcurrentHashMap<String, CatGuardVerdictDto>()
    private val inFlightKeys = ConcurrentHashMap.newKeySet<String>()
    private val pendingUnclassifiedSecs = ConcurrentHashMap<String, Long>()
    private val registeredCallbacks = LinkedHashMap<MediaController, MediaController.Callback>()

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            handler.post {
                if (!running) return@post
                syncControllerCallbacks(controllers.orEmpty())
                evaluateSnapshot(controllers.orEmpty(), deltaSecs = 0L)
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
            runSelfHealAndPauseExpiryCheck()
            handler.postDelayed(this, TICK_INTERVAL_MS)
        }
    }

    fun start(component: ComponentName) {
        if (running) return
        running = true
        listenerComponent = component
        lastTickElapsedMs = SystemClock.elapsedRealtime()
        mediaSessionManager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager

        runCatching {
            mediaSessionManager?.addOnActiveSessionsChangedListener(sessionsChangedListener, component, handler)
        }
        val initial = queryActiveSessions()
        syncControllerCallbacks(initial)
        evaluateSnapshot(initial, deltaSecs = 0L)
        runSelfHealAndPauseExpiryCheck(forceCheck = true)
        handler.postDelayed(tickRunnable, TICK_INTERVAL_MS)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tickRunnable)
        runCatching {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
        }
        clearControllerCallbacks()
        repository.setActivePlayback(null)
        scope.cancel()
    }

    private fun queryActiveSessions(): List<MediaController> {
        val component = listenerComponent ?: return emptyList()
        return runCatching {
            mediaSessionManager?.getActiveSessions(component).orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun syncControllerCallbacks(controllers: List<MediaController>) {
        val activeSet = controllers.toSet()
        val toRemove = registeredCallbacks.keys.filter { it !in activeSet }
        toRemove.forEach { controller ->
            registeredCallbacks.remove(controller)?.let { cb ->
                runCatching { controller.unregisterCallback(cb) }
            }
        }
        controllers.forEach { controller ->
            if (!registeredCallbacks.containsKey(controller)) {
                val cb = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        handler.post {
                            if (!running) return@post
                            val nowElapsed = SystemClock.elapsedRealtime()
                            val deltaSecs = ((nowElapsed - lastTickElapsedMs) / 1000L).coerceIn(0L, 10L)
                            if (deltaSecs > 0L) {
                                lastTickElapsedMs += deltaSecs * 1000L
                            }
                            evaluateSnapshot(queryActiveSessions(), deltaSecs = deltaSecs)
                        }
                    }

                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        handler.post {
                            if (!running) return@post
                            evaluateSnapshot(queryActiveSessions(), deltaSecs = 0L)
                        }
                    }

                    override fun onSessionDestroyed() {
                        handler.post {
                            if (!running) return@post
                            evaluateSnapshot(queryActiveSessions(), deltaSecs = 0L)
                        }
                    }
                }
                runCatching {
                    controller.registerCallback(cb, handler)
                    registeredCallbacks[controller] = cb
                }
            }
        }
    }

    private fun clearControllerCallbacks() {
        registeredCallbacks.forEach { (controller, cb) ->
            runCatching { controller.unregisterCallback(cb) }
        }
        registeredCallbacks.clear()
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
            val meta = controller.metadata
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

        if (candidates.isEmpty()) {
            repository.setActivePlayback(null)
            return
        }

        val chosen = candidates.firstOrNull { it.first.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: candidates.firstOrNull { it.first.playbackState?.state == PlaybackState.STATE_BUFFERING }
            ?: candidates.first()

        val (controller, meta, identity) = chosen
        val playbackState = controller.playbackState?.state
        val isPlaying = playbackState == PlaybackState.STATE_PLAYING

        val cachedVerdict = verdictsByKey[identity.videoKey]
        if (cachedVerdict == null) {
            if (inFlightKeys.add(identity.videoKey)) {
                val bitmapCopy = copyMetadataBitmap(meta)
                launchClassification(controller, identity, bitmapCopy)
            }
        } else if (identity.videoKey != lastLoggedVideoKey) {
            lastLoggedVideoKey = identity.videoKey
            repository.recordEval(
                EvalLogEntry(
                    videoId = identity.videoId ?: identity.videoKey,
                    title = identity.title,
                    channelName = identity.channelName,
                    block = cachedVerdict.block,
                    reason = cachedVerdict.matchedRule ?: cachedVerdict.reason,
                    score = cachedVerdict.score,
                    timestampEpochSec = nowSec,
                    source = "YouTube"
                )
            )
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

    private fun launchClassification(
        controller: MediaController,
        identity: YouTubeMediaIdentity,
        metadataBitmap: Bitmap?
    ) {
        scope.launch {
            var fetchedBitmap: Bitmap? = null
            try {
                val meta: FetchedVideoMeta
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
                    val thumbBytes = repository.innerTubeClient.fetchThumbnailBytes(identity.videoId)
                    if (thumbBytes != null && thumbBytes.isNotEmpty()) {
                        fetchedBitmap = BitmapFactory.decodeByteArray(thumbBytes, 0, thumbBytes.size)
                    }
                } else {
                    meta = FetchedVideoMeta(
                        videoId = identity.videoKey,
                        title = identity.title,
                        description = "",
                        channelId = "",
                        channelName = identity.channelName
                    )
                }

                val effectiveBitmap = fetchedBitmap ?: metadataBitmap
                val verdict = repository.catGuardPipeline.evaluate(meta, effectiveBitmap)

                if (verdictsByKey.size >= MAX_VERDICT_CACHE) {
                    verdictsByKey.clear()
                }
                verdictsByKey[identity.videoKey] = verdict

                val nowSec = System.currentTimeMillis() / 1000L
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

                lastLoggedVideoKey = identity.videoKey
                repository.recordEval(
                    EvalLogEntry(
                        videoId = identity.videoId ?: identity.videoKey,
                        title = meta.title.ifBlank { identity.title },
                        channelName = meta.channelName.ifBlank { identity.channelName },
                        block = verdict.block,
                        reason = verdict.matchedRule ?: verdict.reason,
                        score = verdict.score,
                        timestampEpochSec = nowSec,
                        source = "YouTube"
                    )
                )

                val currentActive = repository.activePlayback.value
                if (currentActive?.videoKey == identity.videoKey) {
                    repository.setActivePlayback(
                        currentActive.copy(
                            title = meta.title.ifBlank { currentActive.title },
                            channelName = meta.channelName.ifBlank { currentActive.channelName },
                            isClassifying = false,
                            block = verdict.block,
                            probability = verdict.score,
                            reason = verdict.matchedRule ?: verdict.reason,
                            countsTowardTimer = verdict.block && currentActive.isPlaying && guardActive && !overridden,
                            updatedAtEpochSec = nowSec
                        )
                    )
                }
            } catch (t: Throwable) {
                Log.w(TAG, "YouTube classification failed for ${identity.videoKey}", t)
            } finally {
                inFlightKeys.remove(identity.videoKey)
                runCatching { metadataBitmap?.recycle() }
                runCatching { fetchedBitmap?.recycle() }
            }
        }
    }

    private fun copyMetadataBitmap(meta: MediaMetadata?): Bitmap? {
        if (meta == null) return null
        val raw = meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            ?: return null
        return runCatching { raw.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
    }

    private fun runSelfHealAndPauseExpiryCheck(forceCheck: Boolean = false) {
        val nowSec = repository.effectiveNowEpochSec()
        val state = repository.state.value
        val isPaused = state.isPaused(nowSec)

        if (wasPausedOnLastTick == true && !isPaused) {
            repository.syncDeviceOwnerEnforcement(nowSec)
        }
        wasPausedOnLastTick = isPaused

        if (!forceCheck) {
            selfHealTickCounter += 1
            if (selfHealTickCounter < 10) return
            selfHealTickCounter = 0
        }
        if (forceCheck) {
            repository.syncNetClockAsync()
        }

        if (!isPaused) {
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
        private const val TICK_INTERVAL_MS = 1_000L
        private const val MAX_PENDING_UNCLASSIFIED_SECS = 15L
        private const val MAX_VERDICT_CACHE = 200
    }
}
