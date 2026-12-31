package com.androidguardian.alarm.challenge

import com.androidguardian.alarm.model.SimonSaysConfig
import kotlin.random.Random

enum class SimonSaysPhase {
    COUNTDOWN,
    SHOWING_SEQUENCE,
    AWAITING_INPUT,
    ERROR_FLASH,
    ROUND_CLEARED,
    COMPLETED
}

enum class SimonTapResult {
    IGNORED,
    ADVANCE_TILE,
    ROUND_COMPLETE,
    CHALLENGE_COMPLETE,
    WRONG_TILE
}

data class SimonSaysSnapshot(
    val gridSize: Int,
    val tileCount: Int,
    val sequenceLength: Int,
    val totalRounds: Int,
    val currentRound: Int,
    val sequence: List<Int>,
    val inputProgress: Int,
    val phase: SimonSaysPhase,
    val lastWrongTile: Int? = null,
    val errorCount: Int = 0
)

/**
 * Pure deterministic/testable Simon Says state machine supporting 3x3 & 4x4 grids,
 * 5..7 tile sequences, multi-round progression, and fresh-sequence regeneration on wrong tap.
 */
class SimonSaysStateMachine(
    rawConfig: SimonSaysConfig,
    private val rng: Random = Random.Default
) {
    val config: SimonSaysConfig = rawConfig.validated()
    val tileCount: Int = config.gridSize * config.gridSize

    private var currentRound: Int = 1
    private var sequence: List<Int> = generateSequence(config.sequenceLength, tileCount, rng)
    private var inputProgress: Int = 0
    private var phase: SimonSaysPhase = SimonSaysPhase.COUNTDOWN
    private var lastWrongTile: Int? = null
    private var errorCount: Int = 0

    fun snapshot(): SimonSaysSnapshot = SimonSaysSnapshot(
        gridSize = config.gridSize,
        tileCount = tileCount,
        sequenceLength = config.sequenceLength,
        totalRounds = config.rounds,
        currentRound = currentRound,
        sequence = sequence,
        inputProgress = inputProgress,
        phase = phase,
        lastWrongTile = lastWrongTile,
        errorCount = errorCount
    )

    fun startShowingSequence(): SimonSaysSnapshot {
        if (phase != SimonSaysPhase.COMPLETED) {
            inputProgress = 0
            lastWrongTile = null
            phase = SimonSaysPhase.SHOWING_SEQUENCE
        }
        return snapshot()
    }

    fun finishShowingSequence(): SimonSaysSnapshot {
        if (phase == SimonSaysPhase.SHOWING_SEQUENCE) {
            inputProgress = 0
            phase = SimonSaysPhase.AWAITING_INPUT
        }
        return snapshot()
    }

    fun onTileTapped(tileIndex: Int): SimonTapResult {
        if (phase != SimonSaysPhase.AWAITING_INPUT) {
            return SimonTapResult.IGNORED
        }
        if (tileIndex !in 0 until tileCount) {
            return SimonTapResult.IGNORED
        }
        val expected = sequence.getOrNull(inputProgress) ?: return SimonTapResult.IGNORED
        return if (tileIndex == expected) {
            inputProgress += 1
            if (inputProgress >= sequence.size) {
                if (currentRound >= config.rounds) {
                    phase = SimonSaysPhase.COMPLETED
                    SimonTapResult.CHALLENGE_COMPLETE
                } else {
                    phase = SimonSaysPhase.ROUND_CLEARED
                    SimonTapResult.ROUND_COMPLETE
                }
            } else {
                SimonTapResult.ADVANCE_TILE
            }
        } else {
            lastWrongTile = tileIndex
            errorCount += 1
            inputProgress = 0
            phase = SimonSaysPhase.ERROR_FLASH
            SimonTapResult.WRONG_TILE
        }
    }

    fun regenerateAfterError(): SimonSaysSnapshot {
        sequence = generateSequence(config.sequenceLength, tileCount, rng)
        inputProgress = 0
        lastWrongTile = null
        phase = SimonSaysPhase.SHOWING_SEQUENCE
        return snapshot()
    }

    fun advanceToNextRound(): SimonSaysSnapshot {
        if (phase == SimonSaysPhase.ROUND_CLEARED && currentRound < config.rounds) {
            currentRound += 1
            sequence = generateSequence(config.sequenceLength, tileCount, rng)
            inputProgress = 0
            lastWrongTile = null
            phase = SimonSaysPhase.SHOWING_SEQUENCE
        }
        return snapshot()
    }

    fun resetCurrentChallenge(): SimonSaysSnapshot {
        currentRound = 1
        sequence = generateSequence(config.sequenceLength, tileCount, rng)
        inputProgress = 0
        lastWrongTile = null
        phase = SimonSaysPhase.COUNTDOWN
        return snapshot()
    }

    companion object {
        fun generateSequence(length: Int, tileCount: Int, rng: Random): List<Int> {
            val safeLen = length.coerceAtLeast(1)
            val safeTiles = tileCount.coerceAtLeast(2)
            val result = ArrayList<Int>(safeLen)
            var prev = -1
            for (i in 0 until safeLen) {
                var next = rng.nextInt(safeTiles)
                if (next == prev) {
                    next = (next + 1 + rng.nextInt(safeTiles - 1)) % safeTiles
                }
                result.add(next)
                prev = next
            }
            return result
        }
    }
}
