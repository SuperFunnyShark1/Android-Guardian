package com.androidguardian.service

import java.net.URLDecoder
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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

    private const val MAX_CACHED_RULES = 512

    private val HIDDEN_DEFAULT_PROFILES = listOf("dominvque")
    private val HIDDEN_DEFAULT_KEYWORDS = listOf("pxp", "dominv", "dominvque")
    private val HIDDEN_PXP_IN_TOKEN_REGEX = Regex("p+x+p+")
    private val HIDDEN_PXP_SEPARATED_REGEX = Regex("(?<![a-z])p+(?:[^a-z0-9]{1,5})x+(?:[^a-z0-9]{1,5})p+(?![a-z])")
    private val HIDDEN_DOMINV_IN_TOKEN_REGEX = Regex("d+o+m+i+n+v+")
    private val INSTAGRAM_HOST_REGEX = Regex("^(?:https?://)?(?:[a-z0-9-]+\\.)*instagram\\.com(?::\\d+)?/", RegexOption.IGNORE_CASE)
    private val INSTAGRAM_RESERVED_ROUTES = setOf(
        "p", "reel", "reels", "stories", "explore", "direct", "accounts",
        "about", "legal", "developer", "tv", "tags", "locations", "share",
        "oauth", "challenge"
    )

    private val INFLECTION_SUFFIXES = listOf("ers", "ing", "es", "ed", "er", "s")
    private val HANDLE_AFFIXES = listOf(
        "official", "backup", "private", "priv", "reels", "clips", "real", "alt",
        "vip", "page", "fans", "fan", "hub", "tv", "hq", "the", "mr", "ms", "miss", "x"
    )

    /** Rules are re-checked against every visible text, so remember their normalised form ("" = invalid). */
    private val keywordRuleCache = ConcurrentHashMap<String, String>()
    private val profileRuleCache = ConcurrentHashMap<String, String>()

    private fun cachedRule(cache: ConcurrentHashMap<String, String>, rule: String, normalize: (String) -> String?): String? {
        cache[rule]?.let { return it.ifEmpty { null } }
        if (cache.size >= MAX_CACHED_RULES) cache.clear()
        return normalize(rule).also { cache[rule] = it.orEmpty() }
    }

    private fun keywordRule(rule: String): String? = cachedRule(keywordRuleCache, rule, ::normalizeKeyword)

    private fun profileRule(rule: String): String? = cachedRule(profileRuleCache, rule, ::normalizeProfileHandle)

    fun normalizeBase(raw: String): String {
        // Unicode folding leaves plain ASCII unchanged, and nearly all on-screen text is ASCII
        if (raw.all { it.code < 0x80 }) return raw.lowercase(Locale.ROOT)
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
        val query = PreparedText(queryText)
        if (blockedKeywords.isNotEmpty()) {
            for (rule in blockedKeywords) {
                val normRule = keywordRule(rule) ?: continue
                if (matchesNormalizedKeyword(query, normRule)) {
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
                val normProfile = profileRule(rule) ?: continue
                if (rawCandidates.any { cand -> matchesNormalizedProfile(cand, normProfile) }) {
                    return InstagramBlockMatch(
                        kind = InstagramMatchKind.SEARCH_PROFILE,
                        matchedRule = normProfile,
                        observedText = queryText.trim()
                    )
                }
            }
        }
        if (matchesHiddenProfileRule(queryText)) {
            return InstagramBlockMatch(
                kind = InstagramMatchKind.SEARCH_PROFILE,
                matchedRule = "",
                observedText = "",
                isHidden = true
            )
        }
        if (matchesHiddenAccountRule(query)) {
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
                val normProfile = profileRule(rule) ?: continue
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
        val handles = candidateHandles.map { PreparedText(it) }
        val texts = profileTexts.map { PreparedText(it) }
        if (blockedKeywords.isNotEmpty()) {
            for (rule in blockedKeywords) {
                val normRule = keywordRule(rule) ?: continue
                for (observed in handles) {
                    if (matchesNormalizedKeyword(observed, normRule)) {
                        return InstagramBlockMatch(
                            kind = InstagramMatchKind.PROFILE_SCREEN,
                            matchedRule = normRule,
                            observedText = observed.raw.trim()
                        )
                    }
                }
                for (text in texts) {
                    if (matchesNormalizedKeyword(text, normRule)) {
                        return InstagramBlockMatch(
                            kind = InstagramMatchKind.PROFILE_DESCRIPTION,
                            matchedRule = normRule,
                            observedText = text.raw.trim()
                        )
                    }
                }
            }
        }
        if (handles.any { matchesHiddenProfileRule(it.raw) || matchesHiddenAccountRule(it) }) {
            return InstagramBlockMatch(
                kind = InstagramMatchKind.PROFILE_SCREEN,
                matchedRule = "",
                observedText = "",
                isHidden = true
            )
        }
        if (texts.any { matchesHiddenAccountRule(it) }) {
            return InstagramBlockMatch(
                kind = InstagramMatchKind.PROFILE_DESCRIPTION,
                matchedRule = "",
                observedText = "",
                isHidden = true
            )
        }
        return null
    }

    fun evaluateBrowserInstagramUrl(
        urlText: String,
        blockedProfiles: List<String>,
        blockedKeywords: List<String>
    ): InstagramBlockMatch? {
        val trimmed = urlText.trim()
        if (trimmed.isEmpty()) return null
        val match = INSTAGRAM_HOST_REGEX.find(trimmed) ?: return null
        val pathAndQuery = trimmed.substring(match.range.last + 1)
        val pathOnly = pathAndQuery.substringBefore('?').substringBefore('#')
        val segments = pathOnly.split('/')
            .mapNotNull { seg ->
                val raw = seg.trim()
                if (raw.isEmpty()) null
                else runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
            }
        if (segments.isEmpty()) return null

        val seg1 = segments[0].lowercase(Locale.ROOT)
        if (seg1 == "explore" && segments.size >= 3 && segments[1].equals("tags", ignoreCase = true)) {
            return evaluateSearchInput(segments[2], blockedKeywords, blockedProfiles)
        }
        if (seg1 in INSTAGRAM_RESERVED_ROUTES) return null

        return evaluateProfileScreen(
            candidateHandles = listOf(segments[0]),
            blockedProfiles = blockedProfiles,
            profileTexts = emptyList(),
            blockedKeywords = blockedKeywords
        )
    }

    internal fun matchesHiddenProfileRule(rawText: String): Boolean {
        if (rawText.isBlank()) return false
        val candidates = LinkedHashSet<String>()
        candidates.add(rawText)
        for (part in WHITESPACE_REGEX.split(rawText.trim())) {
            if (part.isNotBlank()) candidates.add(part)
        }
        for (hiddenProfile in HIDDEN_DEFAULT_PROFILES) {
            val normProfile = profileRule(hiddenProfile) ?: continue
            if (candidates.any { cand -> matchesNormalizedProfile(cand, normProfile) }) {
                return true
            }
        }
        return false
    }

    internal fun matchesHiddenAccountRule(rawText: String): Boolean =
        matchesHiddenAccountRule(PreparedText(rawText))

    private fun matchesHiddenAccountRule(text: PreparedText): Boolean {
        if (text.raw.isBlank()) return false
        for (kw in HIDDEN_DEFAULT_KEYWORDS) {
            if (matchesNormalizedKeyword(text, kw)) return true
        }
        val base = text.base
        if (HIDDEN_PXP_SEPARATED_REGEX.containsMatchIn(base)) return true
        val tokens = NON_ALNUM_REGEX.split(base)
        for (token in tokens) {
            if (token.isNotEmpty() &&
                (HIDDEN_PXP_IN_TOKEN_REGEX.containsMatchIn(token) ||
                    HIDDEN_DOMINV_IN_TOKEN_REGEX.containsMatchIn(foldLeet(token)))
            ) {
                return true
            }
        }
        for (chunk in WHITESPACE_SLASH_REGEX.split(base.trim())) {
            val joined = NON_ALNUM_REGEX.replace(chunk, "")
            if (joined.isNotEmpty() && HIDDEN_DOMINV_IN_TOKEN_REGEX.containsMatchIn(foldLeet(joined))) {
                return true
            }
        }
        return false
    }

    fun matchesKeyword(inputText: String, rawKeyword: String): Boolean {
        val normRule = normalizeKeyword(rawKeyword) ?: return false
        return matchesNormalizedKeyword(PreparedText(inputText), normRule)
    }

    fun matchesProfile(observedRaw: String, rawBlockedProfile: String): Boolean {
        val normRule = normalizeProfileHandle(rawBlockedProfile) ?: return false
        return matchesNormalizedProfile(observedRaw, normRule)
    }

    /** Spellings of one observed token that are compared with a keyword; the last two are leet-folded. */
    private class TokenVariants(raw: String) {
        val plain = raw
        val plainTrimmed = raw.trim { it.isDigit() }
        val leet = foldLeet(plain)
        val leetTrimmed = foldLeet(plainTrimmed)
    }

    /** One observed text, normalised and split once however many rules it is checked against. */
    private class PreparedText(val raw: String) {
        val base: String by lazy(LazyThreadSafetyMode.NONE) { normalizeBase(raw) }

        val alphaTokens: List<String> by lazy(LazyThreadSafetyMode.NONE) {
            if (raw.isBlank()) emptyList() else NON_ALNUM_REGEX.split(base).filter { it.isNotEmpty() }
        }

        val alphaVariants: List<TokenVariants> by lazy(LazyThreadSafetyMode.NONE) {
            alphaTokens.map { TokenVariants(it) }
        }

        val joinedChunkVariants: List<TokenVariants> by lazy(LazyThreadSafetyMode.NONE) {
            WHITESPACE_SLASH_REGEX.split(base.trim())
                .map { NON_ALNUM_REGEX.replace(it, "") }
                .filter { it.length >= 4 }
                .map { TokenVariants(it) }
        }

        val singleWordVariants: List<TokenVariants> by lazy(LazyThreadSafetyMode.NONE) {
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
                            val maxW = (end - start).coerceAtMost(12)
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

            candidates.map { TokenVariants(it) }
        }
    }

    private fun matchesNormalizedKeyword(text: PreparedText, normRule: String): Boolean {
        val alphaTokens = text.alphaVariants
        if (alphaTokens.isEmpty()) return false

        val keywordWords = normRule.split(' ').filter { it.isNotEmpty() }
        if (keywordWords.isEmpty()) return false

        if (keywordWords.size == 1) {
            val target = keywordWords[0]
            return text.singleWordVariants.any { cand -> tokenMatchesSingleKeyword(cand, target) }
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
            if (text.joinedChunkVariants.any { tokenMatchesSingleKeyword(it, joinedRule) }) return true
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

    private fun tokenMatchesSingleKeyword(token: TokenVariants, keyword: String): Boolean {
        if (token.plain.isEmpty() || keyword.isEmpty()) return false
        val leetKeyword = foldLeet(keyword)

        for (idx in 0..3) {
            val cand = when (idx) {
                0 -> token.plain
                1 -> token.plainTrimmed
                2 -> token.leet
                else -> token.leetTrimmed
            }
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

enum class InstagramNavAction {
    DONE,
    CLEAR_SEARCH,
    CLICK_BACK,
    CLICK_HOME_TAB,
    GLOBAL_BACK,
    LAUNCH_MAINFEED_INTENT,
    FALLBACK_ANDROID_HOME
}

data class InstagramScreenSnapshot(
    val inInstagram: Boolean,
    val hasBlockedContent: Boolean,
    val hasVisibleSearchInput: Boolean,
    val hasBlockedSearchText: Boolean,
    val inProfileScreen: Boolean,
    val inReelsViewer: Boolean,
    val hasHomeTab: Boolean,
    val isHomeTabSelected: Boolean,
    val hasBackButton: Boolean,
    val imeVisible: Boolean
)

/**
 * Pure JVM-testable helper for navigating Instagram back to its Home feed screen
 * without exiting or killing the Instagram app unless navigation is completely stuck.
 */
object InstagramHomeNavHelper {
    fun isHomeTabLabel(label: String?): Boolean {
        val norm = label?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (norm.isEmpty()) return false
        return norm == "home" ||
            norm == "inicio" ||
            norm == "home tab" ||
            norm == "feed" ||
            norm == "página de inicio" ||
            norm == "pagina de inicio" ||
            norm.startsWith("home,") ||
            norm.startsWith("inicio,")
    }

    fun isReelsTabLabel(label: String?): Boolean {
        val norm = label?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (norm.isEmpty()) return false
        return norm == "reels" ||
            norm == "reels tab" ||
            norm.startsWith("reels,")
    }

    fun isBackButtonLabel(label: String?): Boolean {
        val norm = label?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (norm.isEmpty()) return false
        return norm == "back" ||
            norm == "navigate up" ||
            norm == "atrás" ||
            norm == "atras" ||
            norm == "volver" ||
            norm == "go back" ||
            norm == "close search"
    }

    fun isClearSearchLabel(label: String?): Boolean {
        val norm = label?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (norm.isEmpty()) return false
        return norm == "clear" ||
            norm == "clear search" ||
            norm == "clear query" ||
            norm == "clear text" ||
            norm == "borrar" ||
            norm == "limpiar" ||
            norm == "eliminar"
    }

    fun decideNextHomeNavAction(
        snapshot: InstagramScreenSnapshot,
        attempt: Int,
        popReels: Boolean
    ): InstagramNavAction {
        if (!snapshot.inInstagram) {
            return if (attempt <= 2) {
                InstagramNavAction.LAUNCH_MAINFEED_INTENT
            } else {
                InstagramNavAction.DONE
            }
        }

        if (!snapshot.hasBlockedContent &&
            !snapshot.hasBlockedSearchText &&
            !snapshot.hasVisibleSearchInput &&
            !snapshot.inProfileScreen &&
            (!popReels || !snapshot.inReelsViewer) &&
            snapshot.isHomeTabSelected
        ) {
            return InstagramNavAction.DONE
        }

        if (snapshot.hasBlockedSearchText && attempt == 0 && !snapshot.hasBackButton && !snapshot.hasHomeTab) {
            return InstagramNavAction.CLEAR_SEARCH
        }

        if (attempt == 0 && (snapshot.inProfileScreen || snapshot.hasVisibleSearchInput)) {
            return when {
                snapshot.hasBackButton -> InstagramNavAction.CLICK_BACK
                snapshot.hasHomeTab && !snapshot.isHomeTabSelected -> InstagramNavAction.CLICK_HOME_TAB
                else -> InstagramNavAction.GLOBAL_BACK
            }
        }

        if (snapshot.hasHomeTab) {
            return if (!snapshot.isHomeTabSelected) {
                InstagramNavAction.CLICK_HOME_TAB
            } else if (snapshot.hasBackButton && attempt <= 1) {
                InstagramNavAction.CLICK_BACK
            } else if (attempt <= 2) {
                InstagramNavAction.CLICK_HOME_TAB
            } else {
                InstagramNavAction.LAUNCH_MAINFEED_INTENT
            }
        }

        return when {
            attempt < 3 -> if (snapshot.hasBackButton) InstagramNavAction.CLICK_BACK else InstagramNavAction.GLOBAL_BACK
            attempt < 5 -> InstagramNavAction.LAUNCH_MAINFEED_INTENT
            snapshot.hasBlockedContent || (popReels && snapshot.inReelsViewer) -> InstagramNavAction.FALLBACK_ANDROID_HOME
            else -> InstagramNavAction.DONE
        }
    }
}
