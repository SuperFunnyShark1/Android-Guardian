package com.androidguardian.alarm.challenge

import kotlin.random.Random

enum class SoundCue(
    val id: Int,
    val label: String,
    val subtitle: String
) {
    LOW_BELL(0, "Low Bell", "Deep resonant chime"),
    WOOD_MARIMBA(1, "Wood Marimba", "Warm percussive tap"),
    CLEAR_FLUTE(2, "Clear Flute", "Smooth bright note"),
    DOUBLE_CHIRP(3, "Double Chirp", "Quick two-note ping")
}

enum class SoundOrderPhase {
    PLAYING_SEQUENCE,
    WAITING_INPUT,
    ERROR_FLASH,
    COMPLETED
}

enum class SoundTapResult {
    IGNORED,
    CORRECT_STEP,
    WRONG,
    COMPLETED
}

data class SoundOrderSnapshot(
    val targetOrder: List<SoundCue>,
    val enteredOrder: List<SoundCue>,
    val phase: SoundOrderPhase,
    val attemptCount: Int,
    val lastWrongCue: SoundCue? = null
) {
    val totalCues: Int get() = targetOrder.size
    val inputProgress: Int get() = enteredOrder.size
}

/**
 * Pure JVM-testable state machine for Stage 2 of Guardian Alarm wake-up verification:
 * plays 4 distinct sounds in a random permutation, then requires tapping them in exact order.
 */
class SoundOrderStateMachine(
    private val rng: Random = Random.Default
) {
    private var targetOrder: List<SoundCue> = generatePermutation(previous = null)
    private var enteredOrder: MutableList<SoundCue> = mutableListOf()
    private var phase: SoundOrderPhase = SoundOrderPhase.PLAYING_SEQUENCE
    private var attemptCount: Int = 1
    private var lastWrongCue: SoundCue? = null

    fun snapshot(): SoundOrderSnapshot = SoundOrderSnapshot(
        targetOrder = targetOrder,
        enteredOrder = enteredOrder.toList(),
        phase = phase,
        attemptCount = attemptCount,
        lastWrongCue = lastWrongCue
    )

    fun onSequencePlaybackFinished(): SoundOrderSnapshot {
        if (phase == SoundOrderPhase.PLAYING_SEQUENCE) {
            phase = SoundOrderPhase.WAITING_INPUT
        }
        return snapshot()
    }

    fun requestReplaySequence(): SoundOrderSnapshot {
        if (phase == SoundOrderPhase.WAITING_INPUT) {
            enteredOrder.clear()
            lastWrongCue = null
            phase = SoundOrderPhase.PLAYING_SEQUENCE
        }
        return snapshot()
    }

    fun onCueTapped(cue: SoundCue): SoundTapResult {
        if (phase != SoundOrderPhase.WAITING_INPUT) return SoundTapResult.IGNORED
        val idx = enteredOrder.size
        val expected = targetOrder.getOrNull(idx) ?: return SoundTapResult.IGNORED
        return if (cue == expected) {
            enteredOrder.add(cue)
            if (enteredOrder.size >= targetOrder.size) {
                phase = SoundOrderPhase.COMPLETED
                SoundTapResult.COMPLETED
            } else {
                SoundTapResult.CORRECT_STEP
            }
        } else {
            lastWrongCue = cue
            enteredOrder.clear()
            phase = SoundOrderPhase.ERROR_FLASH
            SoundTapResult.WRONG
        }
    }

    fun onErrorFlashFinished(): SoundOrderSnapshot {
        if (phase == SoundOrderPhase.ERROR_FLASH) {
            attemptCount += 1
            lastWrongCue = null
            enteredOrder.clear()
            targetOrder = generatePermutation(previous = targetOrder)
            phase = SoundOrderPhase.PLAYING_SEQUENCE
        }
        return snapshot()
    }

    private fun generatePermutation(previous: List<SoundCue>?): List<SoundCue> {
        val base = SoundCue.entries
        repeat(4) {
            val cand = base.shuffled(rng)
            if (previous == null || cand != previous) return cand
        }
        return base.shuffled(rng)
    }
}
