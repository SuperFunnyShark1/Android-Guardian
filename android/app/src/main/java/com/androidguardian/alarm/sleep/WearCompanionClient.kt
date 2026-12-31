package com.androidguardian.alarm.sleep

import android.content.Context
import android.util.Log
import com.androidguardian.alarm.model.AlarmType
import com.androidguardian.wear.contract.AlarmSnoozePayload
import com.androidguardian.wear.contract.AlarmStartPayload
import com.androidguardian.wear.contract.AlarmStopPayload
import com.androidguardian.wear.contract.SleepArmPayload
import com.androidguardian.wear.contract.SleepDisarmPayload
import com.androidguardian.wear.contract.WearAlarmType
import com.androidguardian.wear.contract.WearProtocol
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

data class CompanionCapabilityResult(
    val installed: Boolean,
    val reachable: Boolean,
    val nodeName: String?
)

/**
 * Best-effort Wear Data Layer client on the phone (`:app`) communicating with the
 * Galaxy Watch 7 companion (`:wear`).
 *
 * All operations execute off the main thread and fail safely without throwing so a
 * disconnected or unequipped watch can never delay or disrupt phone alarm ringing.
 */
object WearCompanionClient {
    private const val TAG = "WearCompanionClient"
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun queryCompanionCapability(context: Context): CompanionCapabilityResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val capClient = Wearable.getCapabilityClient(context)
                val reachableInfo = capClient.getCapability(
                    WearProtocol.CAPABILITY_WATCH_COMPANION,
                    CapabilityClient.FILTER_REACHABLE
                ).await()
                val reachableNode = reachableInfo.nodes.firstOrNull { it.isNearby }
                    ?: reachableInfo.nodes.firstOrNull()

                val allInfo = if (reachableNode == null) {
                    capClient.getCapability(
                        WearProtocol.CAPABILITY_WATCH_COMPANION,
                        CapabilityClient.FILTER_ALL
                    ).await()
                } else {
                    reachableInfo
                }
                val anyNode = reachableNode ?: allInfo.nodes.firstOrNull()
                val res = CompanionCapabilityResult(
                    installed = anyNode != null,
                    reachable = reachableNode != null,
                    nodeName = anyNode?.displayName
                )
                WearCompanionStore(context).updateCapabilityStatus(
                    installed = res.installed,
                    reachable = res.reachable,
                    nodeName = res.nodeName
                )
                res
            }.getOrElse { err ->
                Log.d(TAG, "Wearable capability query unavailable: ${err.message}")
                CompanionCapabilityResult(installed = false, reachable = false, nodeName = null)
            }
        }

    fun sendAlarmStartAsync(
        context: Context,
        alarmInstanceId: String,
        alarmType: AlarmType,
        startedAtEpochMs: Long,
        label: String,
        maxDurationMs: Long = WearProtocol.DEFAULT_WATCH_VIBRATION_MAX_DURATION_MS
    ) {
        val appCtx = context.applicationContext
        val wearType = if (alarmType == AlarmType.IMPORTANT) {
            WearAlarmType.IMPORTANT
        } else {
            WearAlarmType.DEFAULT
        }
        val payload = AlarmStartPayload(
            alarmInstanceId = alarmInstanceId,
            type = wearType,
            startedAtEpochMs = startedAtEpochMs,
            maxDurationMs = maxDurationMs,
            label = label
        ).toBytes()
        ioScope.launch {
            sendMessageToCompanionNodes(appCtx, WearProtocol.PATH_ALARM_START, payload)
        }
    }

    fun sendAlarmStopAsync(context: Context, alarmInstanceId: String) {
        val appCtx = context.applicationContext
        val payload = AlarmStopPayload(alarmInstanceId).toBytes()
        ioScope.launch {
            sendMessageToCompanionNodes(appCtx, WearProtocol.PATH_ALARM_STOP, payload)
        }
    }

    fun sendAlarmSnoozeAsync(context: Context, alarmInstanceId: String, snoozeUntilEpochMs: Long) {
        val appCtx = context.applicationContext
        val payload = AlarmSnoozePayload(alarmInstanceId, snoozeUntilEpochMs).toBytes()
        ioScope.launch {
            sendMessageToCompanionNodes(appCtx, WearProtocol.PATH_ALARM_SNOOZE, payload)
        }
    }

    suspend fun sendSleepArmIfCompanionReachable(
        context: Context,
        alarmInstanceId: String,
        alarmTriggerEpochMs: Long,
        windowMinutes: Int = WearProtocol.DEFAULT_SLEEP_WINDOW_MINUTES
    ): Boolean {
        val cap = queryCompanionCapability(context)
        if (!cap.reachable) return false
        val payload = SleepArmPayload(
            alarmInstanceId = alarmInstanceId,
            alarmTriggerEpochMs = alarmTriggerEpochMs,
            windowMinutes = windowMinutes
        ).toBytes()
        return sendMessageToCompanionNodes(context, WearProtocol.PATH_SLEEP_ARM, payload)
    }

    fun sendSleepDisarmAsync(context: Context, alarmInstanceId: String) {
        val appCtx = context.applicationContext
        val payload = SleepDisarmPayload(alarmInstanceId).toBytes()
        ioScope.launch {
            sendMessageToCompanionNodes(appCtx, WearProtocol.PATH_SLEEP_DISARM, payload)
        }
    }

    suspend fun sendTestVibration(context: Context): Boolean {
        val now = System.currentTimeMillis()
        val payload = AlarmStartPayload(
            alarmInstanceId = "test_vibrate:$now",
            type = WearAlarmType.DEFAULT,
            startedAtEpochMs = now,
            maxDurationMs = 4_000L,
            label = "Test Watch Vibration"
        ).toBytes()
        return sendMessageToCompanionNodes(context, WearProtocol.PATH_ALARM_START, payload)
    }

    private suspend fun sendMessageToCompanionNodes(
        context: Context,
        path: String,
        payload: ByteArray
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val capInfo = Wearable.getCapabilityClient(context)
                .getCapability(
                    WearProtocol.CAPABILITY_WATCH_COMPANION,
                    CapabilityClient.FILTER_REACHABLE
                ).await()
            val targetNodeIds = capInfo.nodes.map { it.id }.ifEmpty {
                Wearable.getNodeClient(context).connectedNodes.await().map { it.id }
            }
            if (targetNodeIds.isEmpty()) return@runCatching false

            val msgClient = Wearable.getMessageClient(context)
            var sentAny = false
            for (nodeId in targetNodeIds) {
                runCatching {
                    msgClient.sendMessage(nodeId, path, payload).await()
                    sentAny = true
                }.onFailure { err ->
                    Log.w(TAG, "Failed sending $path to watch node $nodeId: ${err.message}")
                }
            }
            sentAny
        }.getOrElse { err ->
            Log.d(TAG, "Wearable send ($path) skipped: ${err.message}")
            false
        }
    }
}
