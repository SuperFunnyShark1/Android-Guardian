package com.androidguardian.ui.theme

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.SystemClock
import com.androidguardian.R
import java.util.concurrent.ConcurrentHashMap

interface ThemeSoundPlayer {
    fun playClick(theme: ResolvedAppTheme)
    fun playTabSwitch(theme: ResolvedAppTheme)
    fun playThemeSelect(theme: ResolvedAppTheme)
}

/**
 * Low-latency SoundPool engine for non-serious seasonal theme tap, tab-switch, and theme-picker SFX.
 * Uses USAGE_ASSISTANCE_SONIFICATION so it never interrupts media playback and respects ringer mode.
 */
class ThemeSoundEngine(private val appContext: Context) : ThemeSoundPlayer {
    private enum class SfxKey(val resId: Int) {
        XMAS_CLICK(R.raw.sfx_xmas_click),
        XMAS_TAB(R.raw.sfx_xmas_tab),
        XMAS_THEME(R.raw.sfx_xmas_theme),
        HALLOW_CLICK(R.raw.sfx_hallow_click),
        HALLOW_TAB(R.raw.sfx_hallow_tab),
        HALLOW_THEME(R.raw.sfx_hallow_theme),
        STAR_CLICK(R.raw.sfx_star_click),
        STAR_TAB(R.raw.sfx_star_tab),
        STAR_THEME(R.raw.sfx_star_theme)
    }

    private val lock = Any()
    private val audioManager by lazy {
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    private var soundPool: SoundPool? = null
    private val sampleIds = HashMap<SfxKey, Int>(SfxKey.entries.size)
    private val loadedIds = ConcurrentHashMap.newKeySet<Int>()

    private var pendingSampleId: Int = 0
    private var pendingVolume: Float = 0f
    private var pendingRequestedAtMs: Long = 0L

    private var lastClickMs: Long = 0L
    private var lastTabMs: Long = 0L
    private var lastThemeMs: Long = 0L

    override fun playClick(theme: ResolvedAppTheme) {
        if (theme == ResolvedAppTheme.DEFAULT) return
        val now = SystemClock.uptimeMillis()
        synchronized(lock) {
            if (now - lastClickMs < DEBOUNCE_MS) return
            lastClickMs = now
        }
        val key = when (theme) {
            ResolvedAppTheme.CHRISTMAS -> SfxKey.XMAS_CLICK
            ResolvedAppTheme.HALLOWEEN -> SfxKey.HALLOW_CLICK
            ResolvedAppTheme.DEFAULT -> return
        }
        playInternal(key, volume = 0.65f)
    }

    override fun playTabSwitch(theme: ResolvedAppTheme) {
        if (theme == ResolvedAppTheme.DEFAULT) return
        val now = SystemClock.uptimeMillis()
        synchronized(lock) {
            if (now - lastTabMs < DEBOUNCE_MS) return
            lastTabMs = now
        }
        val key = when (theme) {
            ResolvedAppTheme.CHRISTMAS -> SfxKey.XMAS_TAB
            ResolvedAppTheme.HALLOWEEN -> SfxKey.HALLOW_TAB
            ResolvedAppTheme.DEFAULT -> return
        }
        playInternal(key, volume = 0.78f)
    }

    override fun playThemeSelect(theme: ResolvedAppTheme) {
        if (theme == ResolvedAppTheme.DEFAULT) return
        val now = SystemClock.uptimeMillis()
        synchronized(lock) {
            if (now - lastThemeMs < DEBOUNCE_MS) return
            lastThemeMs = now
        }
        val key = when (theme) {
            ResolvedAppTheme.CHRISTMAS -> SfxKey.XMAS_THEME
            ResolvedAppTheme.HALLOWEEN -> SfxKey.HALLOW_THEME
            ResolvedAppTheme.DEFAULT -> return
        }
        playInternal(key, volume = 0.85f)
    }

    private fun isRingerNormal(): Boolean =
        runCatching {
            val mode = audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
            mode == AudioManager.RINGER_MODE_NORMAL
        }.getOrDefault(true)

    private fun ensurePoolLocked(): SoundPool {
        soundPool?.let { return it }
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val pool = SoundPool.Builder()
            .setMaxStreams(4)
            .setAudioAttributes(attrs)
            .build()
        pool.setOnLoadCompleteListener { sp, sampleId, status ->
            if (status == 0) {
                loadedIds.add(sampleId)
                val playNowVol = synchronized(lock) {
                    if (pendingSampleId == sampleId &&
                        (SystemClock.uptimeMillis() - pendingRequestedAtMs) <= PENDING_TTL_MS
                    ) {
                        pendingSampleId = 0
                        pendingVolume
                    } else {
                        0f
                    }
                }
                if (playNowVol > 0f) {
                    runCatching { sp.play(sampleId, playNowVol, playNowVol, 1, 0, 1.0f) }
                }
            }
        }
        soundPool = pool
        return pool
    }

    private fun playInternal(key: SfxKey, volume: Float) {
        if (!isRingerNormal()) return
        synchronized(lock) {
            val pool = ensurePoolLocked()
            val sampleId = sampleIds[key] ?: runCatching {
                pool.load(appContext, key.resId, 1)
            }.getOrDefault(0).also { loadedId ->
                if (loadedId != 0) sampleIds[key] = loadedId
            }
            if (sampleId == 0) return

            if (sampleId in loadedIds) {
                runCatching { pool.play(sampleId, volume, volume, 1, 0, 1.0f) }
            } else {
                pendingSampleId = sampleId
                pendingVolume = volume
                pendingRequestedAtMs = SystemClock.uptimeMillis()
            }
        }
    }

    fun release() {
        synchronized(lock) {
            runCatching { soundPool?.release() }
            soundPool = null
            sampleIds.clear()
            loadedIds.clear()
            pendingSampleId = 0
        }
    }

    companion object {
        private const val DEBOUNCE_MS = 55L
        private const val PENDING_TTL_MS = 400L
    }
}
