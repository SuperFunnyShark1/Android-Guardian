package com.androidguardian

import com.androidguardian.alarm.challenge.SimonSaysPhase
import com.androidguardian.alarm.challenge.SimonSaysStateMachine
import com.androidguardian.alarm.challenge.SimonTapResult
import com.androidguardian.alarm.model.SimonSaysConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SimonSaysStateMachineTest {

    @Test
    fun supports3x3And4x4GridsWith5To7TilesAndMultiRoundCompletion() {
        val m3 = SimonSaysStateMachine(SimonSaysConfig(gridSize = 3, sequenceLength = 5, rounds = 1), Random(42))
        val s3 = m3.snapshot()
        assertEquals(3, s3.gridSize)
        assertEquals(9, s3.tileCount)
        assertEquals(5, s3.sequence.size)
        assertEquals(1, s3.totalRounds)

        m3.startShowingSequence()
        m3.finishShowingSequence()
        val seq3 = m3.snapshot().sequence
        for (i in 0 until seq3.size - 1) {
            assertNotEquals("Adjacent tiles should not duplicate", seq3[i], seq3[i + 1])
            assertEquals(SimonTapResult.ADVANCE_TILE, m3.onTileTapped(seq3[i]))
        }
        assertEquals(SimonTapResult.CHALLENGE_COMPLETE, m3.onTileTapped(seq3.last()))
        assertEquals(SimonSaysPhase.COMPLETED, m3.snapshot().phase)

        // 4x4, 7 tiles, 2 rounds
        val m4 = SimonSaysStateMachine(SimonSaysConfig(gridSize = 4, sequenceLength = 7, rounds = 2), Random(99))
        assertEquals(16, m4.tileCount)
        assertEquals(7, m4.snapshot().sequence.size)
        assertEquals(2, m4.snapshot().totalRounds)

        m4.startShowingSequence()
        m4.finishShowingSequence()
        val round1Seq = m4.snapshot().sequence
        for (i in 0 until round1Seq.size - 1) {
            assertEquals(SimonTapResult.ADVANCE_TILE, m4.onTileTapped(round1Seq[i]))
        }
        assertEquals(SimonTapResult.ROUND_COMPLETE, m4.onTileTapped(round1Seq.last()))
        assertEquals(SimonSaysPhase.ROUND_CLEARED, m4.snapshot().phase)

        m4.advanceToNextRound()
        assertEquals(2, m4.snapshot().currentRound)
        m4.finishShowingSequence()
        val round2Seq = m4.snapshot().sequence
        for (i in 0 until round2Seq.size - 1) {
            assertEquals(SimonTapResult.ADVANCE_TILE, m4.onTileTapped(round2Seq[i]))
        }
        assertEquals(SimonTapResult.CHALLENGE_COMPLETE, m4.onTileTapped(round2Seq.last()))
        assertEquals(SimonSaysPhase.COMPLETED, m4.snapshot().phase)
    }

    @Test
    fun wrongTapTriggersErrorAndRegeneratesFreshSequence() {
        val machine = SimonSaysStateMachine(SimonSaysConfig(gridSize = 3, sequenceLength = 6, rounds = 2), Random(7))
        machine.startShowingSequence()
        machine.finishShowingSequence()

        val initialSeq = machine.snapshot().sequence
        assertEquals(SimonTapResult.ADVANCE_TILE, machine.onTileTapped(initialSeq[0]))
        val wrongTile = (initialSeq[1] + 1) % machine.tileCount
        assertEquals(SimonTapResult.WRONG_TILE, machine.onTileTapped(wrongTile))

        val errorSnap = machine.snapshot()
        assertEquals(SimonSaysPhase.ERROR_FLASH, errorSnap.phase)
        assertEquals(wrongTile, errorSnap.lastWrongTile)
        assertEquals(0, errorSnap.inputProgress)
        assertEquals(1, errorSnap.errorCount)

        // Ignored while in error flash
        assertEquals(SimonTapResult.IGNORED, machine.onTileTapped(initialSeq[0]))

        val regenerated = machine.regenerateAfterError()
        assertEquals(SimonSaysPhase.SHOWING_SEQUENCE, regenerated.phase)
        assertEquals(6, regenerated.sequence.size)
        assertFalse(regenerated.sequence == initialSeq)
    }

    @Test
    fun resetCurrentChallengeResetsRoundAndProgressForTimeout() {
        val machine = SimonSaysStateMachine(SimonSaysConfig(gridSize = 4, sequenceLength = 5, rounds = 2), Random(123))
        machine.startShowingSequence()
        machine.finishShowingSequence()
        val seq1 = machine.snapshot().sequence
        seq1.dropLast(1).forEach { machine.onTileTapped(it) }
        machine.onTileTapped(seq1.last())
        machine.advanceToNextRound()
        assertEquals(2, machine.snapshot().currentRound)

        val reset = machine.resetCurrentChallenge()
        assertEquals(1, reset.currentRound)
        assertEquals(0, reset.inputProgress)
        assertEquals(SimonSaysPhase.COUNTDOWN, reset.phase)
    }
}
