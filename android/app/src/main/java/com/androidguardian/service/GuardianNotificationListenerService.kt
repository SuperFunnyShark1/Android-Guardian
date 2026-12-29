package com.androidguardian.service

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import com.androidguardian.data.GuardianStateStore
import uniffi.guardian_bridge.extractYtVideoId
import uniffi.guardian_bridge.ytBudgetIsVideoOverridden
import uniffi.guardian_bridge.ytBudgetRecordWatch

class GuardianNotificationListenerService : NotificationListenerService() {
    private lateinit var store: GuardianStateStore
    private lateinit var tracker: YouTubeMediaTracker

    override fun onCreate() {
        super.onCreate()
        store = GuardianStateStore(this)
        tracker = YouTubeMediaTracker(this, store)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        tracker.start(ComponentName(this, GuardianNotificationListenerService::class.java))
    }

    override fun onListenerDisconnected() {
        tracker.stop()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        tracker.stop()
        super.onDestroy()
    }
}

class YouTubeMediaTracker(
    private val context: Context,
    private val store: GuardianStateStore
) {
    private val handler = Handler(Looper.getMainLooper())
    private var mediaSessionManager: MediaSessionManager? = null
    private var running = false
    private var lastTickMs: Long = 0L

    private val flushRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            val nowMs = System.currentTimeMillis()
            val deltaSecs = ((nowMs - lastTickMs) / 1000L).coerceIn(0L, 10L)
            lastTickMs = nowMs

            if (deltaSecs > 0L) {
                tickActiveYouTubeSession(deltaSecs, nowMs / 1000L)
            }
            handler.postDelayed(this, 3_000L)
        }
    }

    fun start(listenerComponent: ComponentName) {
        if (running) return
        running = true
        lastTickMs = System.currentTimeMillis()
        mediaSessionManager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        runCatching {
            val sessions = mediaSessionManager?.getActiveSessions(listenerComponent).orEmpty()
            handleSessions(sessions)
        }
        handler.postDelayed(flushRunnable, 3_000L)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(flushRunnable)
    }

    private fun handleSessions(sessions: List<MediaController>) {
        // Initial inspection only; periodic 3 s flush tracks PLAYING vs PAUSED.
        val yt = sessions.firstOrNull { it.packageName == YOUTUBE_PACKAGE } ?: return
        if (yt.playbackState?.state == PlaybackState.STATE_PLAYING) {
            tickController(yt, 0L, System.currentTimeMillis() / 1000L)
        }
    }

    private fun tickActiveYouTubeSession(deltaSecs: Long, nowSec: Long) {
        val component = ComponentName(context, GuardianNotificationListenerService::class.java)
        val sessions = runCatching { mediaSessionManager?.getActiveSessions(component).orEmpty() }.getOrDefault(emptyList())
        val yt = sessions.firstOrNull { it.packageName == YOUTUBE_PACKAGE } ?: return
        if (yt.playbackState?.state != PlaybackState.STATE_PLAYING) return
        tickController(yt, deltaSecs, nowSec)
    }

    private fun tickController(controller: MediaController, deltaSecs: Long, nowSec: Long) {
        val state = store.load()
        if (!state.youtubeGuardEnabled || state.isPaused(nowSec)) return

        val mediaId = controller.metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
        val videoId = mediaId?.let { extractYtVideoId(it) ?: it.take(11) }

        if (videoId != null) {
            val overridden = runCatching {
                ytBudgetIsVideoOverridden(state.youtubeBudgetJson, videoId, nowSec.toULong())
            }.getOrDefault(false)
            if (overridden) return
        }

        if (deltaSecs > 0L) {
            runCatching {
                ytBudgetRecordWatch(state.youtubeBudgetJson, deltaSecs.toULong(), nowSec.toULong())
            }.onSuccess { updated ->
                store.save(state.copy(youtubeBudgetJson = updated.updatedBudgetJson))
                if (updated.status.blockingActive) {
                    controller.transportControls.pause()
                }
            }
        }
    }

    companion object {
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
    }
}
