package com.androidguardian.wear

import android.content.Context
import android.os.BatteryManager
import android.util.Log
import com.androidguardian.wear.contract.WatchSnoozeRequestPayload
import com.androidguardian.wear.contract.WatchStatusPayload
import com.androidguardian.wear.contract.WearProtocol
import com.androidguardian.wear.contract.WearSensorSourceKind
import com.androidguardian.wear.contract.WearSleepSamplePayload
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Best-effort Wear Data Layer sender from Galaxy Watch 7 (`:wear`) to phone (`:app`).
 */
object WatchMessageSender {
    private const val TAG = "WatchMessageSender"

    suspend fun sendSleepSample(context: Context, sample: WearSleepSamplePayload): Boolean =
        sendToConnectedNodes(context, WearProtocol.PATH_SLEEP_SAMPLE, sample.toBytes())

    suspend fun sendSnoozeRequest(context: Context, alarmInstanceId: String): Boolean =
        sendToConnectedNodes(
            context,
            WearProtocol.PATH_WATCH_SNOOZE_REQUEST,
            WatchSnoozeRequestPayload(alarmInstanceId).toBytes()
        )

    suspend fun sendWatchStatus(
        context: Context,
        sensorSource: WearSensorSourceKind = WatchStateStore.state.value.activeSensorSource
    ): Boolean {
        val st = WatchStateStore.state.value
        val payload = WatchStatusPayload(
            batteryPercent = readBatteryPercent(context),
            sensorSource = sensorSource,
            companionVersion = BuildConfig.VERSION_NAME,
            lastSampleEpochMs = st.lastSample?.timestampEpochMs ?: 0L,
            armedAlarmInstanceId = st.armedAlarmInstanceId
        )
        return sendToConnectedNodes(context, WearProtocol.PATH_WATCH_STATUS, payload.toBytes())
    }

    fun readBatteryPercent(context: Context): Int = runCatching {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.coerceIn(0, 100) ?: -1
    }.getOrDefault(-1)

    private suspend fun sendToConnectedNodes(
        context: Context,
        path: String,
        payload: ByteArray
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val nodes = Wearable.getNodeClient(context).connectedNodes.await()
            if (nodes.isEmpty()) return@runCatching false
            val msgClient = Wearable.getMessageClient(context)
            var sentAny = false
            for (node in nodes) {
                runCatching {
                    msgClient.sendMessage(node.id, path, payload).await()
                    sentAny = true
                }.onFailure { err ->
                    Log.w(TAG, "Failed sending $path to ${node.displayName}: ${err.message}")
                }
            }
            sentAny
        }.getOrElse { err ->
            Log.w(TAG, "Wearable send ($path) failed: ${err.message}")
            false
        }
    }
}
