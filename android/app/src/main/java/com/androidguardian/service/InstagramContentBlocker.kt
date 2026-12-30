package com.androidguardian.service

import java.text.Normalizer
import java.util.Locale

enum class InstagramMatchKind {
    SEARCH_KEYWORD,
    SEARCH_PROFILE,
    PROFILE_SCREEN,
    PROFILE_DESCRIPTION
}

data class InstagramBlockMatch(
    val kind: InstagramMatchKind,
    val matchedRule: String,
    val observedText: String,
    val isHidden: Boolean = false
)

/**
 * Pure JVM-testable matcher for Instagram search keywords and profile handles/bios.
 *
 * Matches case variations, separator/spaced derivatives, repeated characters, hashtags/handles,
 * numeric suffixes, safe leetspeak / confusables, and handle/inflection derivatives while strictly
 * avoiding naive edit-distance over-blocking so unrelated short words are never matched.
 */
object InstagramContentBlocker {
    private val COMBINING_MARKS_REGEX = Regex("\\p{M}+")
    private val ZERO_WIDTH_REGEX = Regex("[\\u200B-\\u200F\\uFEFF\\u00AD\\u2060-\\u2064\\uFE0E\\uFE0F\\u034F]")
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
    private val WHITESPACE_SLASH_REGEX = Regex("[\\s/]+")
    private val WHITESPACE_REGEX = Regex("\\s+")

    private const val HIDDEN_ACCOUNT_KEYWORD = "pxp"
    private val HIDDEN_PXP_IN_TOKEN_REGEX = Regex("p+x+p+")
    private val HIDDEN_PXP_SEPARATED_REGEX = Regex("(?<![a-z])p+(?:[^a-z0-9]{1,5})x+(?:[^a-z0-9]{1,5})p+(?![a-z])")

    private val INFLECTION_SUFFIXES = listOf("ers", "ing", "es", "ed", "er", "s")
    private val HANDLE_AFFIXES = listOf(
        "official", "backup", "private", "priv", "reels", "clips", "real", "alt",
        "vip", "page", "fans", "fan", "hub", "tv", "hq", "the", "mr", "ms", "miss", "x"
    )

    fun normalizeBase(raw: String): String {
        val stripped = ZERO_WIDTH_REGEX.replace(raw, "")
        val decomposed = Normalizer.normalize(stripped, Normalizer.Form.NFKD)
        val noMarks = COMBINING_MARKS_REGEX.replace(decomposed, "")
        val lowered = noMarks.lowercase(Locale.ROOT)
        return buildString(lowered.length) {
            var i = 0
            while (i < lowered.length) {
                val cp = lowered.codePointAt(i)
                i += Character.charCount(cp)
                when (cp) {
                    0x00D7, 0x2715, 0x2716, 0x2717, 0x2718, 0x2A2F, 0x2573,
                    0x274C, 0x274E, 0x0445, 0x03C7, 0x24E7, 0x1F167, 0x1F147,
                    0x02E3, 0x2093 -> append('x')
                    0x0440, 0x03C1, 0x1F17F, 0x24DF, 0x1F15F, 0x1F13F,
                    0x1D56, 0x209A -> append('p')
                    0x0430 -> append('a')
                    0x0435 -> append('e')
                    0x043E -> append('o')
                    0x0441 -> append('c')
                    0x0456 -> append('i')
                    else -> appendCodePoint(cp)
                }
            }
        }
    }

    fun normalizeKeyword(raw: String): String? {
        val base = normalizeBase(raw)
        val tokens = NON_ALNUM_REGEX.split(base).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val cleaned = if (tokens.size >= 2 && tokens.all { it.length == 1 }) {
            tokens.joinToString("")
        } else {
            tokens.joinToString(" ")
        }
        val alnumCount = cleaned.count { it.isLetterOrDigit() }
        return if (alnumCount >= 2) cleaned else null
    }

    fun normalizeProfileHandle(raw: String): String? {
        var base = normalizeBase(raw).trim()
        if (base.isEmpty()) return null

        val igIdx = base.indexOf("instagram.com/")
        if (igIdx >= 0) {
            base = base.substring(igIdx + "instagram.com/".length)
        } else {
            base = base.removePrefix("https://")
                .removePrefix("http://")
                .removePrefix("www.")
                .removePrefix("m.")
        }

        base = base.substringBefore('?')
            .substringBefore('#')
            .trim()
            .trimStart('@', '/')
            .substringBefore('/')
            .trim()

        val cleaned = buildString(base.length) {
            for (ch in base) {
                if (ch in 'a'..'z' || ch in '0'..'9' || ch == '.' || ch == '_') {
                    append(ch)
                }
            }
        }.trim('.')

        val alnumCount = cleaned.count { it in 'a'..'z' || it in '0'..'9' }
        return if (alnumCount >= 2) cleaned else null
    }

    fun evaluateSearchInput(
        queryText: String,
        blockedKeywords: List<String>,
        blockedProfiles: List<String>
    ): InstagramBlockMatch? {
        if (queryText.isBlank()) return null
        if (blockedKeywords.isNotEmpty()) {
            for (rule in blockedKeywords) {
                val normRule = normalizeKeyword(rule) ?: continue
                if (matchesNormalizedKeyword(queryText, normRule)) {
                    return InstagramBlockMatch(
                        kind = InstagramMatchKind.SEARCH_KEYWORD,
                        matchedRule = normRule,
                        observedText = queryText.trim()
                    )
                }
            }
        }
        if (blockedProfiles.isNotEmpty()) {
            val rawCandidates = LinkedHashSet<String>()
            rawCandidates.add(queryText)
            for (part in WHITESPACE_REGEX.split(queryText.trim())) {
                if (part.isNotBlank()) rawCandidates.add(part)
            }
            for (rule in blockedProfiles) {
                val normProfile = normalizeProfileHandle(rule) ?: continue
                if (rawCandidates.any { cand -> matchesNormalizedProfile(cand, normProfile) }) {
                    return InstagramBlockMatch(
                        kind = InstagramMatchKind.SEARCH_PROFILE,
                        matchedRule = normProfile,
                        observedText = queryText.trim()
                    )
                }
            }
        }
        if (matchesHiddenAccountRule(queryText)) {
            return InstagramBlockMatch(
                kind = InstagramMatchKind.SEARCH_KEYWORD,
                matchedRule = "",
                observedText = "",
                isHidden = true
            )
        }
        return null
    }

    fun evaluateProfileScreen(
        candidateHandles: List<String>,
        blockedProfiles: List<String>,
        profileTexts: List<String> = emptyList(),
        blockedKeywords: List<String> = emptyList()
    ): InstagramBlockMatch? {
        if (candidateHandles.isNotEmpty() && blockedProfiles.isNotEmpty()) {
            for (rule in blockedProfiles) {
                val normProfile = normalizeProfileHandle(rule) ?: continue
                for (observed in candidateHandles) {
                    if (matchesNormalizedProfile(observed, normProfile)) {
                        return InstagramBlockMatch(
                            kind = InstagramMatchKind.PROFILE_SCREEN,
                            matchedRule = normProfile,
                            observedText = observed.trim()
                        )
                    }
                }
            }
        }
        if (blockedKeywords.isNotEmpty()) {
            for (rule in blockedKeywords) {
                val normRule = normalizeKeyword(rule) ?: continue
                for (observed in candidateHandles) {
                    if (matchesNormalizedKeyword(observed, normRule)) {
                        return InstagramBlockMatch(
                            kind = InstagramMatchKind.PROFILE_SCREEN,
                            matchedRule = normRule,
                            observedText = observed.trim()
                        )
                    }
                }
                for (text in profileTexts) {
                    if (matchesNormalizedKeyword(text, normRule)) {
                        return InstagramBlockMatch(
                            kind = InstagramMatchKind.PROFILE_DESCRIPTION,
                            matchedRule = normRule,
                            observedText = text.trim()
                        )
                    }
                }
            }
        }
        if (candidateHandles.any { matchesHiddenAccountRule(it) }) {
            return InstagramBlockMatch(
                kind = InstagramMatchKind.PROFILE_SCREEN,
                matchedRule = "",
                observedText = "",
                isHidden = true
            )
        }
        if (profileTexts.any { matchesHiddenAccountRule(it) }) {
            return InstagramBlockMatch(
                kind = InstagramMatchKind.PROFILE_DESCRIPTION,
                matchedRule = "",
                observedText = "",
                isHidden = true
            )
        }
        return null
    }

    internal fun matchesHiddenAccountRule(rawText: String): Boolean {
        if (rawText.isBlank()) return false
        if (matchesNormalizedKeyword(rawText, HIDDEN_ACCOUNT_KEYWORD)) return true
        val base = normalizeBase(rawText)
        if (HIDDEN_PXP_SEPARATED_REGEX.containsMatchIn(base)) return true
        val tokens = NON_ALNUM_REGEX.split(base)
        for (token in tokens) {
            if (token.isNotEmpty() && HIDDEN_PXP_IN_TOKEN_REGEX.containsMatchIn(token)) {
                return true
            }
        }
        return false
    }

    fun matchesKeyword(inputText: String, rawKeyword: String): Boolean {
        val normRule = normalizeKeyword(rawKeyword) ?: return false
        return matchesNormalizedKeyword(inputText, normRule)
    }

    fun matchesProfile(observedRaw: String, rawBlockedProfile: String): Boolean {
        val normRule = normalizeProfileHandle(rawBlockedProfile) ?: return false
        return matchesNormalizedProfile(observedRaw, normRule)
    }

    private fun matchesNormalizedKeyword(inputText: String, normRule: String): Boolean {
        if (inputText.isBlank()) return false
        val base = normalizeBase(inputText)
        val alphaTokens = NON_ALNUM_REGEX.split(base).filter { it.isNotEmpty() }
        if (alphaTokens.isEmpty()) return false

        val keywordWords = normRule.split(' ').filter { it.isNotEmpty() }
        if (keywordWords.isEmpty()) return false

        if (keywordWords.size == 1) {
            val target = keywordWords[0]
            val candidates = LinkedHashSet<String>(alphaTokens.size * 2)
            candidates.addAll(alphaTokens)

            // Rejoin separator-obfuscated handles/hashtags such as p.x.p, p_x_p, p-x-p
            for (chunk in WHITESPACE_SLASH_REGEX.split(base.trim())) {
                val trimmed = chunk.trim('@', '#', '.', '_', '-')
                if (trimmed.isEmpty()) continue
                val joined = NON_ALNUM_REGEX.replace(trimmed, "")
                if (joined.length >= 2) candidates.add(joined)
            }

            // Rejoin spaced single-character obfuscations like "p x p" or "a p x p" without
            // gluing normal multi-letter words like "top x park".
            var i = 0
            while (i < alphaTokens.size) {
                if (alphaTokens[i].length == 1) {
                    var end = i
                    while (end < alphaTokens.size && alphaTokens[end].length == 1) {
                        end++
                    }
                    val runLen = end - i
                    if (runLen >= 2) {
                        for (start in i until end - 1) {
                            val maxW = (end - start).coerceAtMost(8)
                            for (len in 2..maxW) {
                                candidates.add(alphaTokens.subList(start, start + len).joinToString(""))
                            }
                        }
                    }
                    i = end
                } else {
                    i++
                }
            }

            return candidates.any { cand -> tokenMatchesSingleKeyword(cand, target) }
        }

        // Multi-word keyword phrase: match contiguous token windows or concatenated single-token form
        val winLen = keywordWords.size
        if (alphaTokens.size >= winLen) {
            for (i in 0..(alphaTokens.size - winLen)) {
                var allMatched = true
                for (j in 0 until winLen) {
                    if (!tokenMatchesSingleKeyword(alphaTokens[i + j], keywordWords[j])) {
                        allMatched = false
                        break
                    }
                }
                if (allMatched) return true
            }
        }

        val joinedRule = keywordWords.joinToString("")
        if (joinedRule.length >= 4) {
            if (alphaTokens.any { tokenMatchesSingleKeyword(it, joinedRule) }) return true
            for (chunk in WHITESPACE_SLASH_REGEX.split(base.trim())) {
                val joinedChunk = NON_ALNUM_REGEX.replace(chunk, "")
                if (joinedChunk.length >= 4 && tokenMatchesSingleKeyword(joinedChunk, joinedRule)) {
                    return true
                }
            }
        }
        return false
    }

    private fun matchesNormalizedProfile(observedRaw: String, normProfile: String): Boolean {
        val observed = normalizeProfileHandle(observedRaw) ?: return false
        if (observed == normProfile) return true

        val obsCompact = compactHandle(observed)
        val ruleCompact = compactHandle(normProfile)
        if (obsCompact.length < 2 || ruleCompact.length < 2) return false

        if (matchesRunLength(obsCompact, ruleCompact)) return true
        if (matchesRunLength(foldLeet(obsCompact), foldLeet(ruleCompact))) return true

        // Dot/underscore boundary derivatives: pxp_official, pxp.backup, real_pxp
        if (observed.startsWith("$normProfile.") ||
            observed.startsWith("${normProfile}_") ||
            observed.endsWith(".$normProfile") ||
            observed.endsWith("_$normProfile")
        ) {
            return true
        }

        // Digit-trimmed ends: someuser2, pxp123, some_user_99
        val obsNoEdgeDigits = obsCompact.trim { it.isDigit() }
        if (obsNoEdgeDigits.length >= 2 &&
            (matchesRunLength(obsNoEdgeDigits, ruleCompact) ||
                matchesRunLength(foldLeet(obsNoEdgeDigits), foldLeet(ruleCompact)))
        ) {
            return true
        }

        // Known backup/official affixes even without separator: pxpofficial, realpxp
        return matchesHandleAffix(obsCompact, ruleCompact) ||
            (obsNoEdgeDigits.length >= 2 && matchesHandleAffix(obsNoEdgeDigits, ruleCompact))
    }

    private fun tokenMatchesSingleKeyword(rawToken: String, keyword: String): Boolean {
        if (rawToken.isEmpty() || keyword.isEmpty()) return false
        val leetKeyword = foldLeet(keyword)

        val trimmedDigits = rawToken.trim { it.isDigit() }
        val leetRaw = foldLeet(rawToken)
        val leetTrimmed = foldLeet(trimmedDigits)

        val variants = arrayOf(rawToken, trimmedDigits, leetRaw, leetTrimmed)
        for (idx in variants.indices) {
            val cand = variants[idx]
            if (cand.isEmpty()) continue
            val target = if (idx >= 2) leetKeyword else keyword

            if (cand == target || matchesRunLength(cand, target)) return true

            // Inflections for words of length >= 3 (e.g., pxps, pxped, models)
            if (target.length >= 3) {
                for (suffix in INFLECTION_SUFFIXES) {
                    if (cand.length > suffix.length + 1 && cand.endsWith(suffix)) {
                        val stem = cand.substring(0, cand.length - suffix.length)
                        if (matchesRunLength(stem, target)) return true
                    }
                }
            }

            // Explicit handle/account affixes (e.g., pxpofficial, realpxp) without broad substrings
            if (matchesHandleAffix(cand, target)) return true

            // Substring match strictly reserved for longer keywords (>= 5 chars)
            if (target.length >= 5 && cand.contains(target)) return true
        }
        return false
    }

    private fun matchesHandleAffix(cand: String, target: String): Boolean {
        if (cand.length <= target.length) return false
        for (affix in HANDLE_AFFIXES) {
            if (cand.endsWith(affix) && cand.length - affix.length >= target.length) {
                val stem = cand.substring(0, cand.length - affix.length)
                if (matchesRunLength(stem, target)) return true
            }
            if (cand.startsWith(affix) && cand.length - affix.length >= target.length) {
                val stem = cand.substring(affix.length)
                if (matchesRunLength(stem, target)) return true
            }
        }
        return false
    }

    private fun compactHandle(handle: String): String =
        handle.filter { it in 'a'..'z' || it in '0'..'9' }

    private fun foldLeet(token: String): String = buildString(token.length) {
        for (ch in token) {
            append(
                when (ch) {
                    '0' -> 'o'
                    '1', '!' -> 'i'
                    '3' -> 'e'
                    '4', '@' -> 'a'
                    '5', '$' -> 's'
                    '7' -> 't'
                    else -> ch
                }
            )
        }
    }

    /**
     * Exact run sequence match allowing stretched repeated letters (`pxxxp` matches `pxp`),
     * while rejecting changed letters (`pop` NEVER matches `pxp`) and shortened double letters
     * (`as` NEVER matches `ass`).
     */
    internal fun matchesRunLength(candidate: String, target: String): Boolean {
        if (candidate.length < target.length) return false
        var ci = 0
        var ti = 0
        val cLen = candidate.length
        val tLen = target.length

        while (ci < cLen && ti < tLen) {
            val ch = target[ti]
            if (candidate[ci] != ch) return false

            var tCount = 0
            while (ti < tLen && target[ti] == ch) {
                ti++
                tCount++
            }
            var cCount = 0
            while (ci < cLen && candidate[ci] == ch) {
                ci++
                cCount++
            }
            if (cCount < tCount) return false
        }
        return ci == cLen && ti == tLen
    }
}

object RecentsTaskHelper {
    data class SwipeLine(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float
    )

    fun isTargetAppRecentsLabel(label: String?, targetAppName: String = "Instagram"): Boolean {
        val norm = label?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val target = targetAppName.trim().lowercase(Locale.ROOT)
        if (norm.isEmpty() || target.isEmpty()) return false
        if (norm.contains("guardian") || norm.contains("settings")) return false
        if (norm == target ||
            norm.startsWith("$target,") ||
            norm.startsWith("$target:") ||
            norm.startsWith("$target -") ||
            norm.startsWith("$target ") ||
            norm == "dismiss $target" ||
            norm == "close $target" ||
            norm == "cerrar $target"
        ) {
            return true
        }
        val standaloneWordRegex = Regex("(?<![a-z0-9])${Regex.escape(target)}(?![a-z0-9])")
        return standaloneWordRegex.containsMatchIn(norm)
    }

    fun isPerTaskDismissActionLabel(label: String?): Boolean {
        val norm = label?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (norm.isEmpty()) return false
        if (norm.contains("all") || norm.contains("todo") || norm.contains("todas")) return false
        return norm.contains("dismiss") ||
            norm.contains("close") ||
            norm.contains("remove") ||
            norm.contains("cerrar") ||
            norm.contains("descartar") ||
            norm.contains("quitar")
    }

    fun computeUpwardDismissSwipe(
        cardLeft: Int,
        cardTop: Int,
        cardRight: Int,
        cardBottom: Int,
        screenWidth: Int,
        screenHeight: Int
    ): SwipeLine {
        val cx = ((cardLeft + cardRight) / 2f).coerceIn(screenWidth * 0.12f, screenWidth * 0.88f)
        val cardH = (cardBottom - cardTop).coerceAtLeast(100)
        val startY = (cardTop + cardH * 0.62f).coerceIn(screenHeight * 0.25f, screenHeight * 0.82f)
        val endY = (screenHeight * 0.05f)
            .coerceAtLeast(30f)
            .coerceAtMost((startY - 250f).coerceAtLeast(30f))
        return SwipeLine(cx, startY, cx, endY)
    }
}
