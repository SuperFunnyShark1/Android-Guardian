package com.androidguardian.service

import java.net.URLDecoder

/**
 * Pure JVM-testable matcher for web searches about viewing Instagram outside the app, such as
 * "see instagram stories", "instagram story viewer" or "see instagram profile".
 *
 * Naming Instagram is never enough by itself: the search must also mention stories, a viewer or
 * anonymous tool, or looking at somebody's profile or posts.
 */
object InstagramViewerSearchBlocker {
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    private val INSTAGRAM_NAMES = setOf("instagram", "instagrams", "insta", "ig")
    private val JOINED_PREFIXES = listOf("instagram", "insta", "ig")

    private val STORIES = setOf(
        "story", "stories", "storys", "storis", "storie", "storries", "stroy", "historia", "historias"
    )
    private val VIEWERS = setOf(
        "viewer", "viewers", "visor", "stalk", "stalker", "stalking", "spy",
        "anon", "anonymous", "anonymously", "anonimo", "anonimamente"
    )
    private val VIEW_VERBS = setOf("see", "seeing", "view", "viewing", "watch", "watching", "browse", "browsing", "ver", "mirar")
    private val VIEWED_THINGS = setOf(
        "profile", "profiles", "account", "accounts", "post", "posts", "photo", "photos", "picture", "pictures",
        "highlight", "highlights", "reel", "reels", "perfil", "perfiles", "cuenta", "cuentas", "foto", "fotos"
    )
    private val WITHOUT = setOf("without", "sin")
    private val SIGN_IN = setOf(
        "account", "login", "log", "logging", "logged", "sign", "signing", "registering", "cuenta", "registrarse"
    )

    /** Tools that exist only to view Instagram without the app, so their name alone is enough. */
    private val VIEWER_TOOLS = setOf(
        "storiesig", "storysaver", "storiesdown", "anonyig", "iganony", "instanavigation",
        "picuki", "imginn", "dumpoir", "gramhir", "greatfon"
    )

    private val QUERY_PARAMS = setOf("q", "query", "p", "text", "wd", "search_query", "keyword")

    /** [barText] is whatever a browser's address bar shows: a URL, or words being typed. */
    fun isBlockedSearch(barText: String): Boolean {
        val text = barText.trim()
        if (text.isEmpty()) return false
        searchQueryOf(text)?.let { return matchesPhrase(it) }
        val looksLikeUrl = text.none { it.isWhitespace() } && text.any { it == '.' || it == '/' || it == ':' }
        return !looksLikeUrl && matchesPhrase(text)
    }

    /** The search words carried by a results-page URL, or null if [url] is not one. */
    fun searchQueryOf(url: String): String? {
        if (url.any { it.isWhitespace() }) return null
        val params = url.substringAfter('?', "").ifEmpty { url.substringAfter('#', "") }
        if (params.isEmpty()) return null
        for (param in params.split('&', '#')) {
            if (param.substringBefore('=').lowercase() !in QUERY_PARAMS) continue
            val raw = param.substringAfter('=', "")
            if (raw.isNotEmpty()) return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        }
        return null
    }

    fun matchesPhrase(phrase: String): Boolean {
        val words = ArrayList<String>()
        for (token in NON_ALNUM.split(InstagramContentBlocker.normalizeBase(phrase))) {
            if (token.isEmpty()) continue
            if (token in VIEWER_TOOLS) return true
            words += splitJoined(token)
        }
        if (words.none { isInstagramName(it) }) return false
        return words.any { it in STORIES || it in VIEWERS } ||
            (words.any { it in VIEW_VERBS } && words.any { it in VIEWED_THINGS }) ||
            (words.any { it in WITHOUT } && words.any { it in SIGN_IN })
    }

    /** "instastories" -> insta + stories, "igstoryviewer" -> ig + story + viewer; otherwise unchanged. */
    private fun splitJoined(token: String): List<String> {
        for (prefix in JOINED_PREFIXES) {
            if (token.length <= prefix.length || !token.startsWith(prefix)) continue
            val rest = token.substring(prefix.length)
            if (rest in STORIES || rest in VIEWERS) return listOf(prefix, rest)
            val head = (STORIES + VIEWED_THINGS).filter { rest.startsWith(it) }.maxByOrNull { it.length } ?: continue
            val tail = rest.substring(head.length)
            if (tail in VIEWERS) return listOf(prefix, head, tail)
        }
        return listOf(token)
    }

    private fun isInstagramName(word: String): Boolean =
        word in INSTAGRAM_NAMES || (word.length in 8..10 && isOneEditAway(word, "instagram"))

    /** True if one inserted, missing or wrong letter separates the two words. */
    private fun isOneEditAway(a: String, b: String): Boolean {
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        while (i < a.length && i < b.length && a[i] == b[i]) i++
        val restA = a.substring(i)
        val restB = b.substring(i)
        return when {
            a.length == b.length -> restA.drop(1) == restB.drop(1)
            a.length > b.length -> restA.drop(1) == restB
            else -> restA == restB.drop(1)
        }
    }
}
