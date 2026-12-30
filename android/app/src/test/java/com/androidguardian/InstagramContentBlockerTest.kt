package com.androidguardian

import com.androidguardian.service.InstagramContentBlocker
import com.androidguardian.service.InstagramHomeNavHelper
import com.androidguardian.service.InstagramMatchKind
import com.androidguardian.service.InstagramNavAction
import com.androidguardian.service.InstagramScreenSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstagramContentBlockerTest {

    @Test
    fun matchesShortKeywordAndDerivativesWithoutOverBlockingUnrelatedWords() {
        val rule = "pxp"
        val shouldMatch = listOf(
            "pxp",
            "Pxp",
            "PxP",
            "PXP",
            "pXp",
            "p.x.p",
            "p_x_p",
            "p-x-p",
            "p x p",
            "P / X / P",
            "pxxxp",
            "pppxp",
            "#pxp",
            "@pxp",
            "pxp123",
            "pxp_official",
            "official.pxp",
            "pxpofficial",
            "pxps",
            "𝐩𝐱𝐩",
            "ＰｘＰ",
            "search a p x p now"
        )
        for (sample in shouldMatch) {
            assertTrue("Expected '$sample' to match '$rule'", InstagramContentBlocker.matchesKeyword(sample, rule))
        }

        val mustNotMatch = listOf(
            "pop",
            "p.o.p",
            "pep",
            "pip",
            "pup",
            "pop music",
            "exp",
            "export",
            "app",
            "paper",
            "px",
            "top x park",
            "popular"
        )
        for (benign in mustNotMatch) {
            assertFalse("Expected benign '$benign' NOT to match '$rule'", InstagramContentBlocker.matchesKeyword(benign, rule))
        }
    }

    @Test
    fun runLengthSafetyPreservesDoubleLettersWhileAllowingExtensions() {
        assertTrue(InstagramContentBlocker.matchesKeyword("ass", "ass"))
        assertTrue(InstagramContentBlocker.matchesKeyword("asssss", "ass"))
        assertFalse(InstagramContentBlocker.matchesKeyword("as", "ass"))

        assertTrue(InstagramContentBlocker.matchesKeyword("boooobs", "boobs"))
        assertFalse(InstagramContentBlocker.matchesKeyword("bobs", "boobs"))
    }

    @Test
    fun matchesMultiWordPhrasesAndJoinedTags() {
        val rule = "only fans"
        assertTrue(InstagramContentBlocker.matchesKeyword("only fans", rule))
        assertTrue(InstagramContentBlocker.matchesKeyword("ONLY  FANS", rule))
        assertTrue(InstagramContentBlocker.matchesKeyword("onlyfans", rule))
        assertTrue(InstagramContentBlocker.matchesKeyword("#only_fans", rule))
        assertFalse(InstagramContentBlocker.matchesKeyword("only cats", rule))
    }

    @Test
    fun normalizesAndMatchesBlockedProfilesAndCloseDerivatives() {
        assertEquals("some_user", InstagramContentBlocker.normalizeProfileHandle("@Some_User"))
        assertEquals(
            "some_user",
            InstagramContentBlocker.normalizeProfileHandle("https://www.instagram.com/some_user/?hl=en")
        )

        val shouldMatchUser = listOf(
            "some_user",
            "Some.User",
            "someuser",
            "some_user2",
            "some_user_backup",
            "real_some_user",
            "@some.user"
        )
        for (handle in shouldMatchUser) {
            assertTrue("Expected profile '$handle' to match 'some_user'", InstagramContentBlocker.matchesProfile(handle, "some_user"))
        }

        assertTrue(InstagramContentBlocker.matchesProfile("PxP", "pxp"))
        assertTrue(InstagramContentBlocker.matchesProfile("p.x.p", "pxp"))
        assertTrue(InstagramContentBlocker.matchesProfile("pxp_official", "pxp"))
        assertTrue(InstagramContentBlocker.matchesProfile("pxp123", "pxp"))
        assertFalse(InstagramContentBlocker.matchesProfile("pop", "pxp"))
        assertFalse(InstagramContentBlocker.matchesProfile("pop_music", "pxp"))
    }

    @Test
    fun evaluateSearchInputChecksKeywordsAndProfiles() {
        val kwMatch = InstagramContentBlocker.evaluateSearchInput(
            queryText = "looking for p.x.p",
            blockedKeywords = listOf("pxp"),
            blockedProfiles = emptyList()
        )
        assertNotNull(kwMatch)
        assertEquals(InstagramMatchKind.SEARCH_KEYWORD, kwMatch!!.kind)
        assertEquals("pxp", kwMatch.matchedRule)

        val profileMatch = InstagramContentBlocker.evaluateSearchInput(
            queryText = "@blocked_creator_2",
            blockedKeywords = emptyList(),
            blockedProfiles = listOf("blocked_creator")
        )
        assertNotNull(profileMatch)
        assertEquals(InstagramMatchKind.SEARCH_PROFILE, profileMatch!!.kind)
        assertEquals("blocked_creator", profileMatch.matchedRule)

        val hiddenQuery = InstagramContentBlocker.evaluateSearchInput(
            queryText = "looking for pxpgirl",
            blockedKeywords = emptyList(),
            blockedProfiles = emptyList()
        )
        assertNotNull(hiddenQuery)
        assertTrue(hiddenQuery!!.isHidden)
        assertEquals("", hiddenQuery.matchedRule)

        assertNull(
            InstagramContentBlocker.evaluateSearchInput(
                queryText = "popcorn recipe",
                blockedKeywords = emptyList(),
                blockedProfiles = emptyList()
            )
        )
    }

    @Test
    fun hiddenAccountRuleBlocksDerivativesInUsernameDisplayNameAndBioSilently() {
        val blockedNamesAndHandles = listOf(
            "maria_pxp",
            "pxpgirl",
            "soypxp",
            "p.x.p.chile",
            "real_p_x_p_24",
            "p\u00D7p",
            "p\u2715p",
            "\u0440\u0445\u0440",
            "\uD835\uDC29\uD835\uDC31\uD835\uDC29",
            "pxp18+",
            "Sof\u00EDa \u2728 PXP"
        )
        for (handle in blockedNamesAndHandles) {
            val match = InstagramContentBlocker.evaluateProfileScreen(
                candidateHandles = listOf(handle),
                blockedProfiles = emptyList(),
                profileTexts = emptyList()
            )
            assertNotNull("Expected hidden rule to match handle/name '$handle'", match)
            assertEquals(InstagramMatchKind.PROFILE_SCREEN, match!!.kind)
            assertTrue(match.isHidden)
            assertEquals("", match.matchedRule)
            assertEquals("", match.observedText)
        }

        val blockedDescriptions = listOf(
            "DM for p.x.p",
            "hago p x p \uD83D\uDC8C",
            "solo p\u00D7p",
            "p.x.p18",
            "pp.xx.pp",
            "hagopxp",
            "pxp/collab"
        )
        for (bio in blockedDescriptions) {
            val match = InstagramContentBlocker.evaluateProfileScreen(
                candidateHandles = listOf("sofia.creator"),
                blockedProfiles = emptyList(),
                profileTexts = listOf("Photographer in Santiago", bio)
            )
            assertNotNull("Expected hidden rule to match bio '$bio'", match)
            assertEquals(InstagramMatchKind.PROFILE_DESCRIPTION, match!!.kind)
            assertTrue(match.isHidden)
            assertEquals("", match.matchedRule)
            assertEquals("", match.observedText)
        }

        val benignNames = listOf(
            "Pop Music Lover",
            "app.x.photo",
            "top x park",
            "Export specialist",
            "Pepsi fan",
            "Pixel Photography",
            "photo x photo"
        )
        for (benign in benignNames) {
            val match = InstagramContentBlocker.evaluateProfileScreen(
                candidateHandles = listOf(benign),
                blockedProfiles = emptyList(),
                profileTexts = listOf(benign)
            )
            assertNull("Expected benign text '$benign' NOT to trigger", match)
        }
    }

    @Test
    fun hiddenRuleMatchesEmojiAndEnclosedConfusablesWithoutFalsePositives() {
        val confusables = listOf(
            "\uD83C\uDD7Fx\uD83C\uDD7F",
            "\uD83C\uDD7F\uFE0F\u274C\uD83C\uDD7F\uFE0F",
            "\u24DF\u24E7\u24DF",
            "p \u2764\uFE0F x \u2764\uFE0F p"
        )
        for (sample in confusables) {
            val hit = InstagramContentBlocker.evaluateSearchInput(
                queryText = sample,
                blockedKeywords = emptyList(),
                blockedProfiles = emptyList()
            )
            assertNotNull("Expected confusable '$sample' to match hidden rule", hit)
            assertTrue(hit!!.isHidden)
        }

        val benign = listOf("app.x.photo", "top x park", "photo x photo", "pop")
        for (sample in benign) {
            assertNull(
                "Expected benign '$sample' NOT to match",
                InstagramContentBlocker.evaluateSearchInput(
                    queryText = sample,
                    blockedKeywords = emptyList(),
                    blockedProfiles = emptyList()
                )
            )
        }
    }

    @Test
    fun evaluateProfileScreenMatchesBlockedKeywordsInHandleAndBio() {
        val handleMatch = InstagramContentBlocker.evaluateProfileScreen(
            candidateHandles = listOf("studio.onlyfans.vip"),
            blockedProfiles = emptyList(),
            profileTexts = emptyList(),
            blockedKeywords = listOf("onlyfans")
        )
        assertNotNull(handleMatch)
        assertEquals(InstagramMatchKind.PROFILE_SCREEN, handleMatch!!.kind)
        assertEquals("onlyfans", handleMatch.matchedRule)
        assertFalse(handleMatch.isHidden)

        val bioMatch = InstagramContentBlocker.evaluateProfileScreen(
            candidateHandles = listOf("creative.photographer"),
            blockedProfiles = emptyList(),
            profileTexts = listOf("Portrait artist", "Subscribe to my only fans link"),
            blockedKeywords = listOf("only fans")
        )
        assertNotNull(bioMatch)
        assertEquals(InstagramMatchKind.PROFILE_DESCRIPTION, bioMatch!!.kind)
        assertEquals("only fans", bioMatch.matchedRule)
        assertFalse(bioMatch.isHidden)

        assertNull(
            InstagramContentBlocker.evaluateProfileScreen(
                candidateHandles = listOf("coffee.roasters"),
                blockedProfiles = listOf("blocked_user"),
                profileTexts = listOf("Fresh beans every morning", "Santiago"),
                blockedKeywords = listOf("only fans")
            )
        )
    }

    @Test
    fun recentsTaskHelperMatchesOnlyTargetCardDismissesSafelyAndSwipesUp() {
        // Replaced by InstagramHomeNavHelper; kept as comprehensive home-nav & hidden-default suite below.
        assertTrue(InstagramHomeNavHelper.isHomeTabLabel("Home"))
        assertTrue(InstagramHomeNavHelper.isHomeTabLabel("Inicio"))
        assertTrue(InstagramHomeNavHelper.isHomeTabLabel("Home, tab 1 of 5"))
        assertFalse(InstagramHomeNavHelper.isHomeTabLabel("Reels"))

        assertTrue(InstagramHomeNavHelper.isReelsTabLabel("Reels"))
        assertTrue(InstagramHomeNavHelper.isReelsTabLabel("Reels, tab 4 of 5"))
        assertFalse(InstagramHomeNavHelper.isReelsTabLabel("Home"))

        assertTrue(InstagramHomeNavHelper.isBackButtonLabel("Back"))
        assertTrue(InstagramHomeNavHelper.isBackButtonLabel("Navigate up"))
        assertTrue(InstagramHomeNavHelper.isBackButtonLabel("Atrás"))
        assertTrue(InstagramHomeNavHelper.isBackButtonLabel("Volver"))
        assertFalse(InstagramHomeNavHelper.isBackButtonLabel("Search"))

        assertTrue(InstagramHomeNavHelper.isClearSearchLabel("Clear"))
        assertTrue(InstagramHomeNavHelper.isClearSearchLabel("Clear search"))
        assertTrue(InstagramHomeNavHelper.isClearSearchLabel("Borrar"))
        assertFalse(InstagramHomeNavHelper.isClearSearchLabel("Submit"))
    }

    @Test
    fun hiddenDefaultRulesBlockDominvqueDominvAndPxpDerivativesSilently() {
        val blockedSearchTerms = listOf(
            "pxp", "PxP", "Pxp", "PXP", "p.x.p", "p x p", "pxxxp",
            "dominv", "Dominv", "DOMINV", "d.o.m.i.n.v", "d o m i n v", "d0minv", "dominvv",
            "dominvque", "@dominvque", "Dominvque", "DOMINVQUE", "doominvque",
            "d o m i n v q u e", "d.o.o.m.i.n.v.q.u.e", "d0minv_que",
            "dominv.que", "dominv_que", "dominvque_official", "dominvque2",
            "real_dominvque", "d0minvque", "https://instagram.com/dominvque"
        )
        for (term in blockedSearchTerms) {
            val hit = InstagramContentBlocker.evaluateSearchInput(
                queryText = term,
                blockedKeywords = emptyList(),
                blockedProfiles = emptyList()
            )
            assertNotNull("Expected hidden search rule to match '$term'", hit)
            assertTrue("Expected isHidden=true for '$term'", hit!!.isHidden)
            assertEquals("", hit.matchedRule)
            assertEquals("", hit.observedText)
        }

        val blockedProfileHandles = listOf(
            "dominvque", "@dominvque", "Dominvque", "DOMINVQUE",
            "dominv.que", "dominv_que", "dominvque_official", "dominvque2",
            "real_dominvque", "d0minvque", "https://www.instagram.com/dominvque/?hl=en"
        )
        for (handle in blockedProfileHandles) {
            val hit = InstagramContentBlocker.evaluateProfileScreen(
                candidateHandles = listOf(handle),
                blockedProfiles = emptyList(),
                profileTexts = emptyList()
            )
            assertNotNull("Expected hidden profile rule to match '$handle'", hit)
            assertTrue("Expected isHidden=true for '$handle'", hit!!.isHidden)
            assertEquals("", hit.matchedRule)
            assertEquals("", hit.observedText)
        }

        val hiddenBios = listOf("d o m i n v", "d0minv backup", "follow dominvque", "p.x.p")
        for (bio in hiddenBios) {
            val hit = InstagramContentBlocker.evaluateProfileScreen(
                candidateHandles = listOf("some.random.account"),
                blockedProfiles = emptyList(),
                profileTexts = listOf(bio)
            )
            assertNotNull("Expected hidden bio rule to match '$bio'", hit)
            assertTrue(hit!!.isHidden)
            assertEquals("", hit.matchedRule)
        }

        val benignWords = listOf(
            "pop", "pep", "pip", "pup", "pop music", "popular",
            "domino", "dominos", "dominate", "dominion", "domingo",
            "dominic", "dominique", "domain", "top x park", "photo x photo"
        )
        for (benign in benignWords) {
            assertNull(
                "Expected benign search '$benign' NOT to match",
                InstagramContentBlocker.evaluateSearchInput(benign, emptyList(), emptyList())
            )
            assertNull(
                "Expected benign profile '$benign' NOT to match",
                InstagramContentBlocker.evaluateProfileScreen(listOf(benign), emptyList(), listOf(benign))
            )
        }
    }

    @Test
    fun browserInstagramUrlEvaluatorRespectsHiddenAndUserRules() {
        val hiddenProfileHit = InstagramContentBlocker.evaluateBrowserInstagramUrl(
            urlText = "https://www.instagram.com/dominvque/",
            blockedProfiles = emptyList(),
            blockedKeywords = emptyList()
        )
        assertNotNull(hiddenProfileHit)
        assertTrue(hiddenProfileHit!!.isHidden)
        assertEquals("", hiddenProfileHit.matchedRule)

        val hiddenTagHit = InstagramContentBlocker.evaluateBrowserInstagramUrl(
            urlText = "https://instagram.com/explore/tags/pxp/",
            blockedProfiles = emptyList(),
            blockedKeywords = emptyList()
        )
        assertNotNull(hiddenTagHit)
        assertTrue(hiddenTagHit!!.isHidden)

        val userProfileHit = InstagramContentBlocker.evaluateBrowserInstagramUrl(
            urlText = "https://www.instagram.com/custom_blocked_user/?igsh=xyz",
            blockedProfiles = listOf("custom_blocked_user"),
            blockedKeywords = emptyList()
        )
        assertNotNull(userProfileHit)
        assertFalse(userProfileHit!!.isHidden)
        assertEquals("custom_blocked_user", userProfileHit.matchedRule)

        assertNull(
            InstagramContentBlocker.evaluateBrowserInstagramUrl(
                urlText = "https://www.instagram.com/popmusic/",
                blockedProfiles = emptyList(),
                blockedKeywords = emptyList()
            )
        )
        assertNull(
            InstagramContentBlocker.evaluateBrowserInstagramUrl(
                urlText = "https://www.instagram.com/dominique/",
                blockedProfiles = emptyList(),
                blockedKeywords = emptyList()
            )
        )
        assertNull(
            InstagramContentBlocker.evaluateBrowserInstagramUrl(
                urlText = "https://www.instagram.com/explore/",
                blockedProfiles = emptyList(),
                blockedKeywords = emptyList()
            )
        )
        assertNull(
            InstagramContentBlocker.evaluateBrowserInstagramUrl(
                urlText = "https://www.instagram.com/p/C9xyz123/",
                blockedProfiles = emptyList(),
                blockedKeywords = emptyList()
            )
        )
    }

    @Test
    fun homeNavStateMachineTransitionsCleanlyToInstagramHome() {
        // 1. Already cleanly at Home feed
        assertEquals(
            InstagramNavAction.DONE,
            InstagramHomeNavHelper.decideNextHomeNavAction(
                InstagramScreenSnapshot(
                    inInstagram = true,
                    hasBlockedContent = false,
                    hasVisibleSearchInput = false,
                    hasBlockedSearchText = false,
                    inProfileScreen = false,
                    inReelsViewer = false,
                    hasHomeTab = true,
                    isHomeTabSelected = true,
                    hasBackButton = false,
                    imeVisible = false
                ),
                attempt = 0,
                popReels = false
            )
        )

        // 2. Active blocked search with back button -> click back first
        assertEquals(
            InstagramNavAction.CLICK_BACK,
            InstagramHomeNavHelper.decideNextHomeNavAction(
                InstagramScreenSnapshot(
                    inInstagram = true,
                    hasBlockedContent = true,
                    hasVisibleSearchInput = true,
                    hasBlockedSearchText = true,
                    inProfileScreen = false,
                    inReelsViewer = false,
                    hasHomeTab = true,
                    isHomeTabSelected = false,
                    hasBackButton = true,
                    imeVisible = true
                ),
                attempt = 0,
                popReels = false
            )
        )

        // 3. Blocked search with neither back button nor home tab -> clear search inline first
        assertEquals(
            InstagramNavAction.CLEAR_SEARCH,
            InstagramHomeNavHelper.decideNextHomeNavAction(
                InstagramScreenSnapshot(
                    inInstagram = true,
                    hasBlockedContent = true,
                    hasVisibleSearchInput = true,
                    hasBlockedSearchText = true,
                    inProfileScreen = false,
                    inReelsViewer = false,
                    hasHomeTab = false,
                    isHomeTabSelected = false,
                    hasBackButton = false,
                    imeVisible = true
                ),
                attempt = 0,
                popReels = false
            )
        )

        // 4. SERP with home tab unselected on attempt 1 -> click home tab
        assertEquals(
            InstagramNavAction.CLICK_HOME_TAB,
            InstagramHomeNavHelper.decideNextHomeNavAction(
                InstagramScreenSnapshot(
                    inInstagram = true,
                    hasBlockedContent = false,
                    hasVisibleSearchInput = true,
                    hasBlockedSearchText = false,
                    inProfileScreen = false,
                    inReelsViewer = false,
                    hasHomeTab = true,
                    isHomeTabSelected = false,
                    hasBackButton = false,
                    imeVisible = false
                ),
                attempt = 1,
                popReels = false
            )
        )

        // 5. Blocked profile on Home tab -> click back on attempt 0
        assertEquals(
            InstagramNavAction.CLICK_BACK,
            InstagramHomeNavHelper.decideNextHomeNavAction(
                InstagramScreenSnapshot(
                    inInstagram = true,
                    hasBlockedContent = true,
                    hasVisibleSearchInput = false,
                    hasBlockedSearchText = false,
                    inProfileScreen = true,
                    inReelsViewer = false,
                    hasHomeTab = true,
                    isHomeTabSelected = true,
                    hasBackButton = true,
                    imeVisible = false
                ),
                attempt = 0,
                popReels = false
            )
        )

        // 6. Reels cap hit on Reels tab -> click home tab
        assertEquals(
            InstagramNavAction.CLICK_HOME_TAB,
            InstagramHomeNavHelper.decideNextHomeNavAction(
                InstagramScreenSnapshot(
                    inInstagram = true,
                    hasBlockedContent = false,
                    hasVisibleSearchInput = false,
                    hasBlockedSearchText = false,
                    inProfileScreen = false,
                    inReelsViewer = true,
                    hasHomeTab = true,
                    isHomeTabSelected = false,
                    hasBackButton = false,
                    imeVisible = false
                ),
                attempt = 0,
                popReels = true
            )
        )

        // 7. ModalActivity without Home tab escalates GLOBAL_BACK -> LAUNCH_MAINFEED_INTENT -> FALLBACK_ANDROID_HOME
        val modalBlocked = InstagramScreenSnapshot(
            inInstagram = true,
            hasBlockedContent = true,
            hasVisibleSearchInput = false,
            hasBlockedSearchText = false,
            inProfileScreen = true,
            inReelsViewer = false,
            hasHomeTab = false,
            isHomeTabSelected = false,
            hasBackButton = false,
            imeVisible = false
        )
        assertEquals(InstagramNavAction.GLOBAL_BACK, InstagramHomeNavHelper.decideNextHomeNavAction(modalBlocked, 0, false))
        assertEquals(InstagramNavAction.GLOBAL_BACK, InstagramHomeNavHelper.decideNextHomeNavAction(modalBlocked, 2, false))
        assertEquals(InstagramNavAction.LAUNCH_MAINFEED_INTENT, InstagramHomeNavHelper.decideNextHomeNavAction(modalBlocked, 3, false))
        assertEquals(InstagramNavAction.FALLBACK_ANDROID_HOME, InstagramHomeNavHelper.decideNextHomeNavAction(modalBlocked, 5, false))

        // 8. Left Instagram accidentally on back -> relaunch mainfeed
        val leftInstagram = InstagramScreenSnapshot(
            inInstagram = false,
            hasBlockedContent = false,
            hasVisibleSearchInput = false,
            hasBlockedSearchText = false,
            inProfileScreen = false,
            inReelsViewer = false,
            hasHomeTab = false,
            isHomeTabSelected = false,
            hasBackButton = false,
            imeVisible = false
        )
        assertEquals(InstagramNavAction.LAUNCH_MAINFEED_INTENT, InstagramHomeNavHelper.decideNextHomeNavAction(leftInstagram, 1, false))
        assertEquals(InstagramNavAction.DONE, InstagramHomeNavHelper.decideNextHomeNavAction(leftInstagram, 3, false))
    }
}
