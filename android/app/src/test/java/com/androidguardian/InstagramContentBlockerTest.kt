package com.androidguardian

import com.androidguardian.service.InstagramContentBlocker
import com.androidguardian.service.InstagramMatchKind
import com.androidguardian.service.RecentsTaskHelper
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
        assertTrue(RecentsTaskHelper.isTargetAppRecentsLabel("Instagram"))
        assertTrue(RecentsTaskHelper.isTargetAppRecentsLabel("Recent app, Instagram"))
        assertTrue(RecentsTaskHelper.isTargetAppRecentsLabel("Instagram, 2 of 3"))
        assertTrue(RecentsTaskHelper.isTargetAppRecentsLabel("Dismiss Instagram"))
        assertFalse(RecentsTaskHelper.isTargetAppRecentsLabel("Android Guardian"))
        assertFalse(RecentsTaskHelper.isTargetAppRecentsLabel("Settings"))
        assertFalse(RecentsTaskHelper.isTargetAppRecentsLabel(null))

        assertTrue(RecentsTaskHelper.isPerTaskDismissActionLabel("Dismiss"))
        assertTrue(RecentsTaskHelper.isPerTaskDismissActionLabel("Dismiss Instagram"))
        assertTrue(RecentsTaskHelper.isPerTaskDismissActionLabel("Cerrar"))
        assertFalse(RecentsTaskHelper.isPerTaskDismissActionLabel("Close all"))
        assertFalse(RecentsTaskHelper.isPerTaskDismissActionLabel("Clear all"))
        assertFalse(RecentsTaskHelper.isPerTaskDismissActionLabel("Cerrar todo"))

        val swipe = RecentsTaskHelper.computeUpwardDismissSwipe(
            cardLeft = 173,
            cardTop = 293,
            cardRight = 907,
            cardBottom = 1924,
            screenWidth = 1080,
            screenHeight = 2400
        )
        assertTrue(swipe.startX in 500f..580f)
        assertTrue(swipe.endY < swipe.startY - 250f)
        assertTrue(swipe.endY >= 30f)
    }
}
