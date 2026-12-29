package com.androidguardian.challenge

/**
 * Deterministic Cloze / Recall mode helper for Quote Challenges.
 * Blanks ~25-30% of words with length >= 4 (ignoring edge punctuation).
 */
data class ClozeBlank(
    val index: Int, // 1-based blank index displayed to user
    val expectedWord: String,
    val tokenPosition: Int
)

data class ClozePuzzle(
    val maskedText: String,
    val blanks: List<ClozeBlank>
)

data class ClozeVerificationResult(
    val passed: Boolean,
    val matchedCount: Int,
    val totalBlanks: Int,
    val wrongIndices: List<Int>
)

object ClozeChallengeHelper {
    private val edgePunctRegex = Regex("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$")

    fun buildPuzzle(quoteText: String, maxBlanks: Int = 5): ClozePuzzle {
        val tokens = quoteText.split(Regex("\\s+")).filter { it.isNotBlank() }
        val candidates = tokens.mapIndexedNotNull { idx, raw ->
            val clean = raw.replace(edgePunctRegex, "")
            if (clean.length >= 4 && clean.any { it.isLetter() }) idx to clean else null
        }

        if (candidates.isEmpty()) {
            return ClozePuzzle(maskedText = quoteText, blanks = emptyList())
        }

        val targetCount = ((candidates.size * 0.30).toInt()).coerceIn(1, maxBlanks.coerceAtLeast(1))
        val step = (candidates.size.toDouble() / targetCount.toDouble()).coerceAtLeast(1.0)
        val pickedIndices = LinkedHashSet<Int>()
        for (i in 0 until targetCount) {
            val pos = ((i * step).toInt()).coerceIn(0, candidates.lastIndex)
            pickedIndices.add(candidates[pos].first)
        }

        val blanks = mutableListOf<ClozeBlank>()
        val maskedTokens = tokens.mapIndexed { idx, raw ->
            if (idx in pickedIndices) {
                val blankIdx = blanks.size + 1
                val prefix = raw.takeWhile { !it.isLetterOrDigit() }
                val suffix = raw.takeLastWhile { !it.isLetterOrDigit() }
                val clean = raw.replace(edgePunctRegex, "")
                blanks.add(ClozeBlank(index = blankIdx, expectedWord = clean, tokenPosition = idx))
                "$prefix[$blankIdx] ____$suffix"
            } else {
                raw
            }
        }

        return ClozePuzzle(maskedText = maskedTokens.joinToString(" "), blanks = blanks)
    }

    fun verify(puzzle: ClozePuzzle, userAnswers: Map<Int, String>): ClozeVerificationResult {
        if (puzzle.blanks.isEmpty()) {
            return ClozeVerificationResult(passed = true, matchedCount = 0, totalBlanks = 0, wrongIndices = emptyList())
        }
        val wrong = mutableListOf<Int>()
        var matched = 0
        for (blank in puzzle.blanks) {
            val expected = normalizeWord(blank.expectedWord)
            val actual = normalizeWord(userAnswers[blank.index].orEmpty())
            if (expected.isNotEmpty() && expected == actual) {
                matched += 1
            } else {
                wrong.add(blank.index)
            }
        }
        return ClozeVerificationResult(
            passed = wrong.isEmpty(),
            matchedCount = matched,
            totalBlanks = puzzle.blanks.size,
            wrongIndices = wrong
        )
    }

    private fun normalizeWord(raw: String): String =
        raw.trim().replace(edgePunctRegex, "").lowercase()
}
