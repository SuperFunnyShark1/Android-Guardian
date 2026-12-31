package com.androidguardian

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.androidguardian.alarm.challenge.photo.OnnxMobileClipPhotoVerifier
import com.androidguardian.alarm.challenge.photo.UnconfiguredMobileClipVerifier
import com.androidguardian.alarm.challenge.photo.VerifierStatus
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.model.ActiveAlarmRuntime
import com.androidguardian.alarm.model.AlarmConstants
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmStoreSnapshot
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.GuardianAlarm
import com.androidguardian.alarm.model.SimonSaysConfig
import com.androidguardian.alarm.scheduler.AlarmScheduler
import com.androidguardian.alarm.service.AlarmRingingService
import com.androidguardian.alarm.ui.AlarmRingingActivity
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.guardian_bridge.alarmCancelLockWindowMs
import uniffi.guardian_bridge.alarmComputeReminderSlotsJson
import uniffi.guardian_bridge.alarmIsModificationLocked
import uniffi.guardian_bridge.alarmIsPostWakeupBlockActive
import uniffi.guardian_bridge.alarmPostWakeupBlockMs
import java.io.File

@RunWith(AndroidJUnit4::class)
class GuardianAlarmInstrumentedTest {

    @After
    fun cleanupAlarmState() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        ctx.stopService(Intent(ctx, AlarmRingingService::class.java))
        val store = DirectBootAlarmStore(ctx)
        store.save(AlarmStoreSnapshot())
        AlarmScheduler.rescheduleAll(ctx, store, System.currentTimeMillis())
    }

    @Test
    fun directBootAlarmStoreRoundTripAndHmacTamperRejection() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val store = DirectBootAlarmStore(ctx)
        val nowMs = System.currentTimeMillis()
        val triggerMs = nowMs + 10L * 3_600_000L

        val alarm = GuardianAlarm(
            id = "inst_alarm_1",
            label = "Golden Dawn",
            hour = 6,
            minute = 30,
            repeatDays = setOf(1, 2, 3, 4, 5),
            enabled = true,
            type = AlarmType.IMPORTANT,
            simonSaysConfig = SimonSaysConfig(4, 6, 2),
            requiredPhotoItemKeys = listOf("coffee_machine", "bible"),
            createdAtEpochMs = nowMs,
            updatedAtEpochMs = nowMs,
            nextTriggerEpochMs = triggerMs
        )
        val runtime = ActiveAlarmRuntime(
            alarmId = alarm.id,
            alarmInstanceId = "${alarm.id}:$triggerMs",
            alarmLabel = alarm.label,
            alarmType = alarm.type,
            scheduledTriggerEpochMs = triggerMs,
            phase = AlarmRuntimePhase.SNOOZED,
            snoozeUsed = true,
            snoozeUntilEpochMs = nowMs + 600_000L
        )
        store.save(
            AlarmStoreSnapshot(
                alarms = listOf(alarm),
                activeRuntime = runtime,
                deliveredReminderKeys = setOf("${alarm.id}:$triggerMs:24h")
            )
        )

        val loaded = store.load()
        assertFalse(store.lastLoadWasTamperedOrCorrupt())
        assertEquals(1, loaded.alarms.size)
        assertEquals("Golden Dawn", loaded.alarms[0].label)
        assertEquals(AlarmType.IMPORTANT, loaded.alarms[0].type)
        assertEquals(true, loaded.activeRuntime?.snoozeUsed)
        assertEquals(AlarmRuntimePhase.SNOOZED, loaded.activeRuntime?.phase)

        // Tamper payload inside DE state file without updating HMAC -> fail-closed reset
        val deStateFile = File(ctx.createDeviceProtectedStorageContext().filesDir, "guardian_alarm_de_state.json")
        assertTrue(deStateFile.exists())
        val obj = JSONObject(deStateFile.readText())
        obj.put("payload", """{"schema_version":1,"alarms":[]}""")
        deStateFile.writeText(obj.toString())

        val tamperedLoad = store.load()
        assertTrue(store.lastLoadWasTamperedOrCorrupt())
        assertTrue(tamperedLoad.alarms.isEmpty())
    }

    @Test
    fun missingMobileClipModelDegradesCleanlyWithoutCrash() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            val bundledVerifier = OnnxMobileClipPhotoVerifier(ctx)
            assertEquals(VerifierStatus.READY, bundledVerifier.status())
            assertEquals(12, bundledVerifier.availableItems().size)

            val missingVerifier = OnnxMobileClipPhotoVerifier(ctx, assetDir = "mobileclip2_missing_test")
            assertEquals(VerifierStatus.MODEL_MISSING, missingVerifier.status())
            assertEquals(12, missingVerifier.availableItems().size)
            val res = missingVerifier.verify(bitmap, "toothbrush")
            assertFalse(res.passed)
            assertEquals(VerifierStatus.MODEL_MISSING, res.status)
            missingVerifier.unload()

            val fallback = UnconfiguredMobileClipVerifier()
            assertEquals(VerifierStatus.MODEL_MISSING, fallback.status())
            val res2 = fallback.verify(bitmap, "bible")
            assertFalse(res2.passed)
            assertEquals(VerifierStatus.MODEL_MISSING, res2.status)
            fallback.unload()
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun alarmSchedulerSchedulesAndCancelsWithRemindersOnApi36() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val store = DirectBootAlarmStore(ctx)
        val nowMs = System.currentTimeMillis()
        val triggerMs = nowMs + 26L * 3_600_000L

        store.save(
            AlarmStoreSnapshot(
                alarms = listOf(
                    GuardianAlarm(
                        id = "sched_test_1",
                        label = "Schedule Check",
                        hour = 8,
                        minute = 0,
                        repeatDays = emptySet(),
                        enabled = true,
                        type = AlarmType.DEFAULT,
                        nextTriggerEpochMs = triggerMs
                    )
                )
            )
        )

        val scheduled = AlarmScheduler.rescheduleAll(ctx, store, nowMs)
        assertEquals(1, scheduled.alarms.size)
        assertTrue((scheduled.alarms[0].nextTriggerEpochMs ?: 0L) > nowMs)

        // Cancel cleanly
        store.save(AlarmStoreSnapshot())
        val cleared = AlarmScheduler.rescheduleAll(ctx, store, nowMs)
        assertTrue(cleared.alarms.isEmpty())
    }

    @Test
    fun rustUniFfiAlarmPolicyContractMatches() {
        assertEquals(1_200_000UL, alarmCancelLockWindowMs())
        assertEquals(1_800_000UL, alarmPostWakeupBlockMs())

        val triggerMs = 1_800_000_000_000UL
        assertFalse(alarmIsModificationLocked(triggerMs, triggerMs - 1_200_000UL, false))
        assertTrue(alarmIsModificationLocked(triggerMs, triggerMs - 1_199_999UL, false))
        assertTrue(alarmIsModificationLocked(triggerMs, triggerMs - 10_000_000UL, true))

        val untilMs = 1_800_001_800_000UL
        assertTrue(alarmIsPostWakeupBlockActive(untilMs, untilMs - 1000UL))
        assertFalse(alarmIsPostWakeupBlockActive(untilMs, untilMs))

        val slotsJson = alarmComputeReminderSlotsJson(triggerMs, triggerMs - 8UL * 3_600_000UL)
        val arr = JSONArray(slotsJson)
        assertEquals(2, arr.length())
        assertEquals(6, arr.getJSONObject(0).getInt("offset_hours"))
        assertEquals(2, arr.getJSONObject(1).getInt("offset_hours"))
    }

    @Test
    fun rustExactQuoteSessionsSupportPauseAndAlarmSkipCounts() {
        val nowSecs = 1_800_000_000UL
        val alarmSkip2 = JSONObject(
            uniffi.guardian_bridge.challengeStartExactQuoteSessionJson("alarm_photo_skip", "", 2u, nowSecs)
        )
        assertEquals(2, alarmSkip2.getInt("total_quotes"))
        assertFalse(alarmSkip2.optBoolean("pause_bumped_to_five", false))

        val pause4 = JSONObject(
            uniffi.guardian_bridge.challengeStartExactQuoteSessionJson("pause", "15", 4u, nowSecs)
        )
        assertEquals(4, pause4.getInt("total_quotes"))
        assertFalse(pause4.optBoolean("pause_bumped_to_five", false))

        val pauseSkip7 = JSONObject(
            uniffi.guardian_bridge.challengeStartExactQuoteSessionJson("pause", "15", 7u, nowSecs)
        )
        assertEquals(7, pauseSkip7.getInt("total_quotes"))
        assertFalse(pauseSkip7.optBoolean("pause_bumped_to_five", false))
    }

    @Test
    fun alarmSoundOrderTransitionsToPhotoSwapAndQuoteFallback() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val ctx = instr.targetContext
        val uiAuto = instr.uiAutomation
        uiAuto.grantRuntimePermission(ctx.packageName, Manifest.permission.CAMERA)
        ctx.stopService(Intent(ctx, AlarmRingingService::class.java))
        instr.waitForIdleSync()

        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val store = DirectBootAlarmStore(ctx)
        store.save(
            AlarmStoreSnapshot(
                alarms = listOf(
                    GuardianAlarm(
                        id = "stage2_smoke_1",
                        label = "Stage Transition Test",
                        hour = 7,
                        minute = 0,
                        enabled = false,
                        type = AlarmType.DEFAULT,
                        wakeUpCheckEnabled = true
                    )
                ),
                activeRuntime = ActiveAlarmRuntime(
                    alarmId = "stage2_smoke_1",
                    alarmInstanceId = "stage2_smoke_1:$nowMs",
                    alarmLabel = "Stage Transition Test",
                    alarmType = AlarmType.DEFAULT,
                    scheduledTriggerEpochMs = nowMs,
                    phase = AlarmRuntimePhase.IN_CHALLENGE_SOUND_ORDER,
                    lastInteractionEpochMs = nowMs,
                    lastInteractionElapsedMs = nowElapsed,
                    challengeDeadlineEpochMs = nowMs + AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS,
                    challengeDeadlineElapsedMs = nowElapsed + AlarmConstants.CHALLENGE_IDLE_TIMEOUT_MS,
                    simonConfig = SimonSaysConfig.defaultFor(AlarmType.DEFAULT),
                    resolvedPhotoItemKeys = listOf("coffee_machine", "toothbrush"),
                    bootCount = DirectBootAlarmStore.readBootCount(ctx)
                )
            )
        )

        val intent = Intent(ctx, AlarmRingingActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(AlarmRingingActivity.EXTRA_ALARM_ID, "stage2_smoke_1")
            putExtra(AlarmRingingActivity.EXTRA_ALARM_INSTANCE_ID, "stage2_smoke_1:$nowMs")
        }
        val activity = instr.startActivitySync(intent)
        try {
            // 1. Verify Stage 2 4-Sound Order UI is visible
            val stage2Header = waitForNode(uiAuto, 8_000L) {
                it.text?.toString()?.contains("4-Sound Order Memory") == true
            }
            assertNotNull("Expected Stage 2 4-Sound Order Memory header", stage2Header)
            assertNotNull("Expected Low Bell sound pad", waitForNode(uiAuto, 3_000L) { it.text?.toString() == "Low Bell" })
            assertNotNull("Expected Double Chirp sound pad", waitForNode(uiAuto, 3_000L) { it.text?.toString() == "Double Chirp" })

            // 2. Pass Stage 2 via DEV button -> transitions via AlarmRingingService to Stage 3 Photo Verification
            val devPassSound = waitForNode(uiAuto, 5_000L) {
                it.isClickable && findDescendant(it) { c -> c.text?.toString() == "DEV: Pass 4-Sound Order" } != null
            }
            assertNotNull("Expected DEV: Pass 4-Sound Order button", devPassSound)
            assertTrue(devPassSound!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            // 3. Verify Stage 3 Photo Verification (2 random items from 6-item pool) + Change Object picker
            val stage3Header = waitForNode(uiAuto, 8_000L) {
                it.text?.toString()?.contains("Stage 3 of 3 · Photo Verification") == true
            }
            assertNotNull("Expected Stage 3 Photo Verification header", stage3Header)
            val changeObjBtn = waitForNode(uiAuto, 5_000L) {
                it.isClickable && findDescendant(it) { c -> c.text?.toString() == "Change Object" } != null
            }
            assertNotNull("Expected Change Object button in Alarm Photo stage", changeObjBtn)
            assertTrue(changeObjBtn!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            assertNotNull(
                "Expected Soap Dispenser option in 6-item alarm photo pool",
                waitForNode(uiAuto, 4_000L) { it.text?.toString()?.startsWith("Soap Dispenser") == true }
            )

            // Collapse object list (and scroll if needed) so Skip Photos button is visible
            waitForNode(uiAuto, 3_000L) {
                it.isClickable && findDescendant(it) { c -> c.text?.toString() == "Hide Object List" } != null
            }?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            uiAuto.executeShellCommand("input swipe 540 1750 540 450 250").close()

            // 4. Click Skip Photos -> verify transitions to 2-Quote Fallback replacement
            val skipBtn = waitForNode(uiAuto, 5_000L) {
                it.isClickable && findDescendant(it) { c -> c.text?.toString()?.startsWith("Skip Photos (Complete 2 Quotes") == true } != null
            }
            assertNotNull("Expected Skip Photos (Complete 2 Quotes Instead) button", skipBtn)
            assertTrue(skipBtn!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            val quoteFallbackHeader = waitForNode(uiAuto, 8_000L) {
                it.text?.toString()?.contains("Photo Skip Replacement (1 / 2") == true
            }
            assertNotNull("Expected 2-Quote Fallback screen after skipping Alarm photos", quoteFallbackHeader)
        } finally {
            ctx.stopService(Intent(ctx, AlarmRingingService::class.java))
            DirectBootAlarmStore(ctx).save(AlarmStoreSnapshot())
            activity.finish()
            instr.waitForIdleSync()
        }
    }

    private fun waitForNode(
        uiAuto: android.app.UiAutomation,
        timeoutMs: Long,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val root = uiAuto.rootInActiveWindow
            if (root != null) {
                val found = findDescendant(root, predicate)
                if (found != null) return found
            }
            SystemClock.sleep(200L)
        }
        return null
    }

    private fun findDescendant(
        node: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = findDescendant(child, predicate)
            if (match != null) return match
        }
        return null
    }
}
