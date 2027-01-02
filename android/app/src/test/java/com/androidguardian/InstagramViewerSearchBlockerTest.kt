package com.androidguardian

import com.androidguardian.service.InstagramViewerSearchBlocker.isBlockedSearch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstagramViewerSearchBlockerTest {
    private fun blocked(vararg texts: String) = texts.forEach { assertTrue("should block: $it", isBlockedSearch(it)) }
    private fun allowed(vararg texts: String) = texts.forEach { assertFalse("should allow: $it", isBlockedSearch(it)) }

    @Test
    fun blocksSearchesForViewingInstagram() = blocked(
        "see instagram stories",
        "see instagram profile",
        "instagram stories",
        "instagram story viewer",
        "Instagram Story Viewer",
        "anonymous instagram viewer",
        "instagram profile viewer",
        "watch ig stories",
        "insta stories anonymously",
        "instastories",
        "igstoryviewer",
        "instgram stories",
        "view private instagram account",
        "view instagram without account",
        "instagram without login",
        "ver historias de instagram",
        "ver perfil de instagram",
        "picuki"
    )

    @Test
    fun blocksResultPagesInSearchEngines() = blocked(
        "google.com/search?q=see+instagram+stories&sei=abc",
        "https://www.google.com/search?client=firefox&q=instagram%20story%20viewer",
        "duckduckgo.com/?q=instagram+stories&ia=web",
        "bing.com/search?q=see+instagram+profile",
        "search.yahoo.com/search?p=instagram+stories"
    )

    @Test
    fun allowsOrdinaryInstagramAndStorySearches() = allowed(
        "",
        "instagram",
        "insta",
        "instagram login",
        "instagram download",
        "instagram profile picture size",
        "delete instagram account",
        "instagram not working",
        "instagram stock price",
        "toy story",
        "short stories to read",
        "see my google account",
        "user stories examples",
        "anonymous letter",
        "without login",
        "google.com/search?q=instagram",
        "google.com/search?q=toy+story+5"
    )

    @Test
    fun addressesThemselvesAreNotSearches() = allowed(
        "instagram.com",
        "instagram.com/stories/someone/",
        "example.com/instagram-stories",
        "google.com"
    )
}
