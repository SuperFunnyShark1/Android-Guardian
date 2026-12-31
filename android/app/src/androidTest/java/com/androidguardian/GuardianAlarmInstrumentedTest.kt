package com.androidguardian

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.androidguardian.alarm.challenge.photo.OnnxMobileClipPhotoVerifier
import com.androidguardian.alarm.challenge.photo.UnconfiguredMobileClipVerifier
import com.androidguardian.alarm.challenge.photo.VerifierStatus
import com.androidguardian.alarm.data.DirectBootAlarmStore
import com.androidguardian.alarm.model.ActiveAlarmRuntime
import com.androidguardian.alarm.model.AlarmRuntimePhase
import com.androidguardian.alarm.model.AlarmStoreSnapshot
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.alarm.model.GuardianAlarm
import com.androidguardian.alarm.model.SimonSaysConfig
import com.androidguardian.alarm.scheduler.AlarmScheduler
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
