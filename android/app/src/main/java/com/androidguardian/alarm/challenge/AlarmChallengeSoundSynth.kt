package com.androidguardian.alarm.challenge

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * Offline synthesized audio engine for:
 * 1. The 4 distinct Sound Order challenge cues (played on USAGE_ALARM).
 * 2. A distinct calm looping chime melody for the 15-min Still-Awake Confirmation alarm.
 */
class AlarmChallengeSoundSynth {
    private val lock = Any()
    private var activeTrack: AudioTrack? = null
    private var loopingTrack: AudioTrack? = null

    fun durationMs(cue: SoundCue): Long = when (cue) {
        SoundCue.LOW_BELL -> 440L
        SoundCue.WOOD_MARIMBA -> 320L
        SoundCue.CLEAR_FLUTE -> 440L
        SoundCue.DOUBLE_CHIRP -> 360L
    }

    fun playCue(cue: SoundCue) {
        val samples = synthesizeCueSamples(cue)
        synchronized(lock) {
            releaseSingleLocked()
            val track = createStaticTrack(samples, loop = false) ?: return
            activeTrack = track
            runCatching { track.play() }
        }
    }

    fun startWakeUpCheckLoop(gain: Float = 0.72f) {
        val samples = synthesizeWakeUpCheckLoopSamples(gain.coerceIn(0.15f, 1.0f))
        synchronized(lock) {
            stopWakeUpCheckLoopLocked()
            val track = createStaticTrack(samples, loop = true) ?: return
            loopingTrack = track
            runCatching { track.play() }
        }
    }

    fun stopWakeUpCheckLoop() {
        synchronized(lock) {
            stopWakeUpCheckLoopLocked()
        }
    }

    fun release() {
        synchronized(lock) {
            releaseSingleLocked()
            stopWakeUpCheckLoopLocked()
        }
    }

    private fun releaseSingleLocked() {
        activeTrack?.let { tr ->
            runCatching { tr.pause() }
            runCatching { tr.flush() }
            runCatching { tr.stop() }
            runCatching { tr.release() }
        }
        activeTrack = null
    }

    private fun stopWakeUpCheckLoopLocked() {
        loopingTrack?.let { tr ->
            runCatching { tr.pause() }
            runCatching { tr.flush() }
            runCatching { tr.stop() }
            runCatching { tr.release() }
        }
        loopingTrack = null
    }

    private fun createStaticTrack(samples: ShortArray, loop: Boolean): AudioTrack? =
        runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(samples.size * 2)
                .build()
            track.write(samples, 0, samples.size)
            if (loop) {
                track.setLoopPoints(0, samples.size, -1)
            }
            track
        }.getOrNull()

    private fun synthesizeCueSamples(cue: SoundCue): ShortArray {
        val ms = durationMs(cue)
        val n = ((SAMPLE_RATE * ms) / 1000L).toInt().coerceAtLeast(1)
        val out = ShortArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / SAMPLE_RATE
            val durSec = n.toDouble() / SAMPLE_RATE
            val sampleVal = when (cue) {
                SoundCue.LOW_BELL -> {
                    val attack = min(1.0, t / 0.008)
                    val env = attack * exp(-5.2 * t)
                    val sig = 0.65 * sin(2.0 * PI * 246.94 * t) +
                        0.25 * sin(2.0 * PI * 493.88 * t) +
                        0.10 * sin(2.0 * PI * 740.82 * t)
                    sig * env * 0.85
                }
                SoundCue.WOOD_MARIMBA -> {
                    val attack = min(1.0, t / 0.004)
                    val env = attack * exp(-13.5 * t)
                    val sig = 0.72 * sin(2.0 * PI * 415.30 * t) +
                        0.28 * sin(2.0 * PI * 1245.9 * t) * exp(-25.0 * t)
                    sig * env * 0.90
                }
                SoundCue.CLEAR_FLUTE -> {
                    val attack = min(1.0, t / 0.030)
                    val release = min(1.0, ((durSec - t) / 0.045).coerceAtLeast(0.0))
                    val vibrato = 1.0 + 0.008 * sin(2.0 * PI * 6.0 * t)
                    val sig = sin(2.0 * PI * 659.25 * vibrato * t) * 0.85 +
                        sin(2.0 * PI * 1318.5 * t) * 0.12
                    sig * attack * release * 0.72
                }
                SoundCue.DOUBLE_CHIRP -> {
                    // Two distinct crisp pulses: 0..125ms (987.8 Hz) and 195..320ms (1318.5 Hz)
                    when {
                        t < 0.125 -> {
                            val local = t / 0.125
                            val env = min(1.0, t / 0.005) * min(1.0, (1.0 - local) * 5.0)
                            sin(2.0 * PI * 987.77 * t) * env * 0.82
                        }
                        t in 0.195..0.330 -> {
                            val lt = t - 0.195
                            val local = lt / 0.135
                            val env = min(1.0, lt / 0.005) * min(1.0, (1.0 - local) * 5.0)
                            sin(2.0 * PI * 1318.51 * lt) * env * 0.82
                        }
                        else -> 0.0
                    }
                }
            }
            out[i] = (sampleVal.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private fun synthesizeWakeUpCheckLoopSamples(gain: Float): ShortArray {
        // Calm 2.0-second C5-E5-G5 soft chime loop distinct from shrill alarms
        val totalSamples = SAMPLE_RATE * 2
        val out = ShortArray(totalSamples)
        val notes = listOf(
            Triple(0.00, 0.38, 523.25),
            Triple(0.32, 0.74, 659.25),
            Triple(0.66, 1.15, 783.99)
        )
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE
            var acc = 0.0
            for ((start, end, freq) in notes) {
                if (t in start..end) {
                    val lt = t - start
                    val env = min(1.0, lt / 0.020) * exp(-5.0 * lt)
                    acc += (0.75 * sin(2.0 * PI * freq * lt) + 0.20 * sin(2.0 * PI * freq * 2.0 * lt)) * env
                }
            }
            out[i] = ((acc * gain * 0.60).coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    companion object {
        private const val SAMPLE_RATE = 24_000
    }
}
