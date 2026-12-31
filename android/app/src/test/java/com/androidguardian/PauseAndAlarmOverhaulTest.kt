package com.androidguardian

import com.androidguardian.alarm.challenge.SoundCue
import com.androidguardian.alarm.challenge.SoundOrderPhase
import com.androidguardian.alarm.challenge.SoundOrderStateMachine
import com.androidguardian.alarm.challenge.SoundTapResult
import com.androidguardian.alarm.challenge.photo.PhotoChallengeCatalog
import com.androidguardian.alarm.model.ActiveAlarmRuntime
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmStoreJson
import com.androidguardian.alarm.model.AlarmStoreSnapshot
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.GuardianAlarm
import com.androidguardian.alarm.model.PendingWakeUpCheck
import com.androidguardian.alarm.model.SimonSaysConfig
import com.androidguardian.data.GuardianState
import com.androidguardian.data.GuardianStateStore
import com.androidguardian.data.PrivateDnsFilterMode
import com.androidguardian.service.DeviceOwnerPolicy
import com.androidguardian.service.InstagramContentBlocker
import com.androidguardian.ui.PhotoFirstChallengeState
import com.androidguardian.ui.screens.formatAlarmyCountdown
import com.androidguardian.ui.screens.formatAlarmyDayContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import kotlin.random.Random

class PauseAndAlarmOverhaulTest {

    @Test
    fun pausePhotoPoolHasExactSevenItemsAndSwapRulesWorkCorrectly() {
        val expectedPausePool = setOf(
            "bible",
            "cross",
            "static_bicycle",
            "painting",
            "me_shirtless",
            "golden_coin",
            "kettlebell"
        )
        assertEquals(7, PhotoChallengeCatalog.PAUSE_POOL_KEYS.size)
        assertEquals(expectedPausePool, PhotoChallengeCatalog.PAUSE_POOL_KEYS.toSet())

        val picked = PhotoChallengeCatalog.pickRandomPauseItems(3, Random(42))
        assertEquals(3, picked.size)
        assertEquals(3, picked.toSet().size)
        assertTrue(picked.all { it in expectedPausePool })

        // Replacing unverified slot with another pool item not currently selected updates that slot
        val altUnused = PhotoChallengeCatalog.PAUSE_POOL_KEYS.first { it !in picked }
        val replaced = PhotoChallengeCatalog.swapOrReplaceSlot(
            currentSlots = picked,
            verifiedIndices = setOf(0),
            slotIndex = 1,
            newItemKey = altUnused,
            allowedPool = PhotoChallengeCatalog.PAUSE_POOL_KEYS
        )
        assertEquals(picked[0], replaced[0])
        assertEquals(altUnused, replaced[1])
        assertEquals(picked[2], replaced[2])

        // Picking an item from another UNVERIFIED slot swaps cleanly while staying distinct
        val swapped = PhotoChallengeCatalog.swapOrReplaceSlot(
            currentSlots = replaced,
            verifiedIndices = setOf(0),
            slotIndex = 1,
            newItemKey = replaced[2],
            allowedPool = PhotoChallengeCatalog.PAUSE_POOL_KEYS
        )
        assertEquals(replaced[2], swapped[1])
        assertEquals(altUnused, swapped[2])
        assertEquals(3, swapped.toSet().size)

        // Cannot modify already-verified slot, cannot pick an already-verified item, cannot pick outside pool
        assertEquals(
            swapped,
            PhotoChallengeCatalog.swapOrReplaceSlot(swapped, setOf(0), 0, altUnused, PhotoChallengeCatalog.PAUSE_POOL_KEYS)
        )
        assertEquals(
            swapped,
            PhotoChallengeCatalog.swapOrReplaceSlot(swapped, setOf(0), 1, swapped[0], PhotoChallengeCatalog.PAUSE_POOL_KEYS)
        )
        assertEquals(
            swapped,
            PhotoChallengeCatalog.swapOrReplaceSlot(swapped, setOf(0), 1, "toothbrush", PhotoChallengeCatalog.PAUSE_POOL_KEYS)
        )
    }

    @Test
    fun pausePhotoStateComputesExactQuoteSkipPenaltyCounts() {
        val slots = listOf("bible", "cross", "kettlebell")
        val s0 = PhotoFirstChallengeState(
            actionKind = "pause",
            targetValue = "15",
            baseQuoteCount = 4,
            itemKeys = slots,
            verifiedIndices = emptySet(),
            currentIndex = 0
        )
        assertFalse(s0.isUninstall)
        assertEquals(15, s0.pauseMinutes)
        assertEquals(3, s0.remainingCount)
        assertEquals(7, s0.nextQuotesIfSkipped)

        val s1 = s0.copy(verifiedIndices = setOf(0), currentIndex = 1)
        assertEquals(2, s1.remainingCount)
        assertEquals(6, s1.nextQuotesIfSkipped)

        val s2 = s1.copy(verifiedIndices = setOf(0, 1), currentIndex = 2)
        assertEquals(1, s2.remainingCount)
        assertEquals(5, s2.nextQuotesIfSkipped)

        val s3 = s2.copy(verifiedIndices = setOf(0, 1, 2))
        assertEquals(0, s3.remainingCount)
        assertEquals(4, s3.nextQuotesIfSkipped)
    }

    @Test
    fun uninstallPhotoStateComputesExactSixPlusSkipPenaltyCounts() {
        val slots = PhotoChallengeCatalog.pickRandomPauseItems(3, Random(7))
        assertEquals(3, slots.size)
        assertTrue(slots.all { it in PhotoChallengeCatalog.PAUSE_POOL_KEYS })

        val u0 = PhotoFirstChallengeState(
            actionKind = "uninstall",
            targetValue = "launch_uninstaller",
            actionLabel = "Uninstall Android Guardian",
            baseQuoteCount = 6,
            itemKeys = slots,
            verifiedIndices = emptySet(),
            currentIndex = 0
        )
        assertTrue(u0.isUninstall)
        assertEquals(3, u0.remainingCount)
        assertEquals(9, u0.nextQuotesIfSkipped)

        val u1 = u0.copy(verifiedIndices = setOf(0), currentIndex = 1)
        assertEquals(2, u1.remainingCount)
        assertEquals(8, u1.nextQuotesIfSkipped)

        val u2 = u1.copy(verifiedIndices = setOf(0, 1), currentIndex = 2)
        assertEquals(1, u2.remainingCount)
        assertEquals(7, u2.nextQuotesIfSkipped)

        val u3 = u2.copy(verifiedIndices = setOf(0, 1, 2))
        assertEquals(0, u3.remainingCount)
        assertEquals(6, u3.nextQuotesIfSkipped)

        // Swapping unverified slot on uninstall follows identical 7-item pool rules
        val replacement = PhotoChallengeCatalog.PAUSE_POOL_KEYS.first { it !in slots }
        val swapped = PhotoChallengeCatalog.swapOrReplaceSlot(
            currentSlots = u1.itemKeys,
            verifiedIndices = u1.verifiedIndices,
            slotIndex = 1,
            newItemKey = replacement,
            allowedPool = PhotoChallengeCatalog.PAUSE_POOL_KEYS
        )
        assertEquals(replacement, swapped[1])
        assertEquals(3, swapped.toSet().size)
    }

    @Test
    fun alarmyCountdownFormatterHandlesMinutesHoursDays() {
        val base = 1_700_000_000_000L
        assertEquals("Ring in less than 1 min", formatAlarmyCountdown(base + 30_000L, base))
        assertEquals("Ring in 42 min", formatAlarmyCountdown(base + 42L * 60_000L, base))
        assertEquals("Ring in 1 hr", formatAlarmyCountdown(base + 60L * 60_000L, base))
        assertEquals("Ring in 7 hr 25 min", formatAlarmyCountdown(base + (7L * 60L + 25L) * 60_000L, base))
        assertEquals("Ring in 1 d", formatAlarmyCountdown(base + 24L * 3_600_000L, base))
        assertEquals("Ring in 2 d 4 hr", formatAlarmyCountdown(base + (2L * 24L + 4L) * 3_600_000L, base))

        val utcMidnight = 1_700_006_400_000L // 2023-11-15T00:00:00Z
        assertEquals("Today", formatAlarmyDayContext(utcMidnight + 3_600_000L, utcMidnight, ZoneId.of("UTC")))
        assertEquals("Tomorrow", formatAlarmyDayContext(utcMidnight + 25L * 3_600_000L, utcMidnight, ZoneId.of("UTC")))
    }

    @Test
    fun alarmPhotoPoolHasExactSixItemsAndSelectsTwoDistinct() {
        val expectedAlarmPool = setOf(
            "coffee_machine",
            "electric_kettle",
            "microwave",
            "me_shirtless",
            "soap_dispenser",
            "toothbrush"
        )
        assertEquals(6, PhotoChallengeCatalog.ALARM_POOL_KEYS.size)
        assertEquals(expectedAlarmPool, PhotoChallengeCatalog.ALARM_POOL_KEYS.toSet())

        val picked = PhotoChallengeCatalog.pickRandomAlarmItems(2, Random(99))
        assertEquals(2, picked.size)
        assertEquals(2, picked.toSet().size)
        assertTrue(picked.all { it in expectedAlarmPool })
    }

    @Test
    fun pausePreservesTamperGuardAdultDnsBlockedSitesAndInstagramRules() {
        val now = 1_700_000_000L
        val pausedState = GuardianState(
            blockedPackages = GuardianStateStore.PERMANENT_BLOCKED_PACKAGES + "org.telegram.messenger",
            blockedDomains = listOf("example-bad-site.com"),
            blockedUrlPaths = listOf("example.com/restricted"),
            youtubeGuardEnabled = true,
            reelsWatchedInWindow = 40,
            reelsWindowStartedAtEpochSec = now - 100L,
            pausedUntilEpochSec = now + 900L,
            youtubeBudgetJson = "{}",
            privateDnsFilterMode = PrivateDnsFilterMode.ADULT,
            setupCompleted = true,
            instagramBlockedKeywords = listOf("badword"),
            instagramBlockedProfiles = listOf("blockeduser")
        )
        assertTrue(pausedState.isPaused(now))
        assertTrue(pausedState.isTamperGuardActive(now))

        val plan = DeviceOwnerPolicy.computeEnforcementPlan(
            state = pausedState,
            nowEpochSec = now,
            youtubeProxyDomains = listOf("yewtu.be", "piped.video"),
            hiddenDefaultUrlPaths = listOf("store.steampowered.com/adultonly"),
            morningFocusLockActive = true
        )
        assertEquals(PrivateDnsFilterMode.ADULT.host, plan.privateDnsHost)
        assertTrue(plan.suspendBlockedPackages)
        assertTrue("example-bad-site.com" in plan.chromeUrlBlocklist)
        assertTrue("example.com/restricted" in plan.chromeUrlBlocklist)
        assertTrue("store.steampowered.com/adultonly" in plan.chromeUrlBlocklist)
        assertFalse("yewtu.be" in plan.chromeUrlBlocklist)
        assertFalse("instagram.com" in plan.chromeUrlBlocklist)

        // Instagram blocked profile/keyword evaluation remains strict (independent of pause state)
        assertNotNull(
            InstagramContentBlocker.evaluateSearchInput(
                queryText = "blockeduser",
                blockedKeywords = pausedState.instagramBlockedKeywords,
                blockedProfiles = pausedState.instagramBlockedProfiles
            )
        )
        assertNotNull(
            InstagramContentBlocker.evaluateSearchInput(
                queryText = "badword",
                blockedKeywords = pausedState.instagramBlockedKeywords,
                blockedProfiles = pausedState.instagramBlockedProfiles
            )
        )
    }

    @Test
    fun soundOrderStateMachineHandlesSuccessWrongTapReshuffleAndReplay() {
        val machine = SoundOrderStateMachine(Random(17))
        val initial = machine.snapshot()
        assertEquals(SoundOrderPhase.PLAYING_SEQUENCE, initial.phase)
        assertEquals(4, initial.targetOrder.size)
        assertEquals(4, initial.targetOrder.toSet().size)
        assertTrue(initial.targetOrder.containsAll(SoundCue.entries))

        // Tapping while playing sequence is ignored
        assertEquals(SoundTapResult.IGNORED, machine.onCueTapped(initial.targetOrder[0]))

        val waiting = machine.onSequencePlaybackFinished()
        assertEquals(SoundOrderPhase.WAITING_INPUT, waiting.phase)

        // Wrong tap triggers ERROR_FLASH and generates fresh permutation
        val wrongCue = initial.targetOrder[1]
        assertEquals(SoundTapResult.WRONG, machine.onCueTapped(wrongCue))
        assertEquals(SoundOrderPhase.ERROR_FLASH, machine.snapshot().phase)
        assertEquals(wrongCue, machine.snapshot().lastWrongCue)

        val retried = machine.onErrorFlashFinished()
        assertEquals(SoundOrderPhase.PLAYING_SEQUENCE, retried.phase)
        assertEquals(2, retried.attemptCount)
        assertEquals(0, retried.inputProgress)

        // Replay returns to PLAYING_SEQUENCE cleanly from WAITING_INPUT
        machine.onSequencePlaybackFinished()
        assertEquals(SoundTapResult.CORRECT_STEP, machine.onCueTapped(retried.targetOrder[0]))
        val replayed = machine.requestReplaySequence()
        assertEquals(SoundOrderPhase.PLAYING_SEQUENCE, replayed.phase)
        assertEquals(0, replayed.inputProgress)

        // Completing all 4 cues in exact order finishes stage
        val finalOrder = machine.onSequencePlaybackFinished().targetOrder
        assertEquals(SoundTapResult.CORRECT_STEP, machine.onCueTapped(finalOrder[0]))
        assertEquals(SoundTapResult.CORRECT_STEP, machine.onCueTapped(finalOrder[1]))
        assertEquals(SoundTapResult.CORRECT_STEP, machine.onCueTapped(finalOrder[2]))
        assertEquals(SoundTapResult.COMPLETED, machine.onCueTapped(finalOrder[3]))
        assertEquals(SoundOrderPhase.COMPLETED, machine.snapshot().phase)
    }

    @Test
    fun alarmOverhaulConstantsDefaultsAndJsonRoundTripPreserveWakeUpCheck() {
        assertEquals(120_000L, AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS)
        assertEquals(2_000L, AlarmConstants.ALARM_VOLUME_ESCALATION_STEP_INTERVAL_MS)
        assertEquals(15L * 60_000L, AlarmConstants.WAKEUP_CHECK_DELAY_MS)
        assertEquals(3L * 60_000L, AlarmConstants.WAKEUP_CHECK_CONFIRM_WINDOW_MS)
        assertEquals(3, SimonSaysConfig.defaultFor(AlarmType.DEFAULT).gridSize)
        assertEquals(3, SimonSaysConfig.defaultFor(AlarmType.IMPORTANT).gridSize)

        val alarm = GuardianAlarm(
            id = "wk_check_1",
            label = "Early Rise",
            hour = 6,
            minute = 15,
            type = AlarmType.DEFAULT,
            randomizePhotoItems = true,
            randomPhotoCount = 2,
            wakeUpCheckEnabled = true
        )
        val pending = PendingWakeUpCheck(
            alarmId = "wk_check_1",
            alarmLabel = "Early Rise",
            fireAtEpochMs = 1_800_000_900_000L,
            fireAtElapsedMs = 950_000L,
            bootCount = 4L
        )
        val rt = ActiveAlarmRuntime(
            alarmId = "wk_check_1",
            alarmInstanceId = "wk_check_1:1800000000000",
            alarmLabel = "Early Rise",
            alarmType = AlarmType.DEFAULT,
            scheduledTriggerEpochMs = 1_800_000_000_000L,
            phase = AlarmRuntimePhase.IN_CHALLENGE_QUOTE_FALLBACK,
            fallbackQuoteCount = 2,
            isWakeUpCheckEscalation = true,
            bootCount = 4L
        )
        assertTrue(rt.isRingingOrChallenged())
        assertTrue(rt.isInChallenge())

        val decoded = AlarmStoreJson.decodeSnapshot(
            AlarmStoreJson.encodeSnapshot(
                AlarmStoreSnapshot(
                    alarms = listOf(alarm),
                    activeRuntime = rt,
                    pendingWakeUpCheck = pending
                )
            )
        )
        assertEquals(true, decoded.alarms[0].wakeUpCheckEnabled)
        assertEquals(AlarmRuntimePhase.IN_CHALLENGE_QUOTE_FALLBACK, decoded.activeRuntime?.phase)
        assertEquals(2, decoded.activeRuntime?.fallbackQuoteCount)
        assertEquals(true, decoded.activeRuntime?.isWakeUpCheckEscalation)
        assertEquals(pending, decoded.pendingWakeUpCheck)

        // WAKEUP_CHECK_CONFIRM is ringing/challenged (keeps WakeLock/LockTask) without challenge idle timer
        val wakeCheckRt = rt.copy(phase = AlarmRuntimePhase.WAKEUP_CHECK_CONFIRM)
        assertTrue(wakeCheckRt.isRingingOrChallenged())
        assertFalse(wakeCheckRt.isInChallenge())
    }
}
