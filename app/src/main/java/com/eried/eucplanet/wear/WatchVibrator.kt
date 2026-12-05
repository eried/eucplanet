package com.eried.eucplanet.wear

import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Sends a one-shot vibrate hint to every paired watch via the Wearable
 * Message API. Used by [com.eried.eucplanet.service.AlarmEngine] when an
 * alarm rule's `vibrateTarget` is `WATCH` or `BOTH`.
 *
 * The wear side's [com.eried.eucplanet.wear.bridge.WatchBridgeService]
 * decodes the 4-byte little-endian payload as a duration in milliseconds and
 * triggers its own [android.os.Vibrator]. The phone never blocks on the
 * round trip, fire-and-forget on a coroutine, exceptions logged.
 */
class WatchVibrator(
    private val context: Context,
    private val amazfitInbox: com.eried.eucplanet.amazfit.AmazfitInbox,
    private val garminBridge: Lazy<com.eried.eucplanet.garmin.GarminBridge>,
) {
    companion object {
        private const val TAG = "WatchVibrator"
        private const val PATH_VIBRATE = "/euc/vibrate"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun vibrate(durationMs: Int) {
        val ms = durationMs.coerceIn(50, 5000)
        // Amazfit cannot be pushed to; the hint rides in the next poll from the watch.
        amazfitInbox.offerVibrate(
            mapOf(
                com.eried.eucplanet.amazfit.AmazfitKeys.KIND to com.eried.eucplanet.amazfit.AmazfitKeys.KIND_VIBRATE,
                com.eried.eucplanet.amazfit.AmazfitKeys.VIBRATE_MS to ms
            ),
            System.currentTimeMillis(),
        )
        // Garmin is pushed to directly; a phone with no Garmin set up sends nothing.
        runCatching { garminBridge.value.vibrate(ms) }
            .onFailure { Log.d(TAG, "Garmin vibrate skipped: ${it.message}") }
        val payload = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(ms).array()
        scope.launch {
            try {
                val nodes = Tasks.await(Wearable.getNodeClient(context).connectedNodes)
                nodes.forEach { node ->
                    Wearable.getMessageClient(context)
                        .sendMessage(node.id, PATH_VIBRATE, payload)
                }
            } catch (e: Exception) {
                Log.d(TAG, "watch vibrate skipped: ${e.message}")
            }
        }
    }
}
