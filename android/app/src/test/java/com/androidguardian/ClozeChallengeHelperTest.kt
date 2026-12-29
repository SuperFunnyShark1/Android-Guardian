package com.androidguardian

import com.androidguardian.challenge.ClozeChallengeHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClozeChallengeHelperTest {

    @Test
    fun buildsDeterministicPuzzleAndVerifiesCaseInsensitiveAnswers() {
        val quote = "We suffer more often in imagination than in reality."
        val puzzle1 = ClozeChallengeHelper.buildPuzzle(quote)
        val puzzle2 = ClozeChallengeHelper.buildPuzzle(quote)

        assertEquals(puzzle1.maskedText, puzzle2.maskedText)
        assertTrue(puzzle1.blanks.isNotEmpty())
        assertTrue(puzzle1.maskedText.contains("[1] ____"))

        val rightAnswers = puzzle1.blanks.associate { it.index to it.expectedWord.uppercase() }
        val ok = ClozeChallengeHelper.verify(puzzle1, rightAnswers)
        assertTrue(ok.passed)
        assertEquals(puzzle1.blanks.size, ok.matchedCount)
        assertTrue(ok.wrongIndices.isEmpty())

        val badAnswers = rightAnswers.toMutableMap().apply { put(puzzle1.blanks.first().index, "wrong") }
        val fail = ClozeChallengeHelper.verify(puzzle1, badAnswers)
        assertFalse(fail.passed)
        assertEquals(listOf(puzzle1.blanks.first().index), fail.wrongIndices)
    }

    @Test
    fun handlesShortQuotesGracefully() {
        val puzzle = ClozeChallengeHelper.buildPuzzle("Be still.")
        assertTrue(puzzle.blanks.isNotEmpty())
        val ok = ClozeChallengeHelper.verify(puzzle, mapOf(1 to "still"))
        assertTrue(ok.passed)
    }
}
