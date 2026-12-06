package com.eried.eucplanet.wear

import android.util.Log
import com.eried.eucplanet.data.repository.WheelRepository
import com.eried.eucplanet.flic.FlicManager
import com.eried.eucplanet.hud.protocol.WatchMapProtocol
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import org.koin.android.ext.android.get

/**
 * Receives `/euc/control` messages sent from the watch and dispatches them to
 * [WheelRepository]. The watch never talks to the wheel directly; it asks the
 * phone, the phone enqueues the BLE write, the wheel responds, telemetry
 * picks up the new state and gets pushed back via [WearBridge].
 *
 * Wear OS auto-creates this service when a message lands at the matching path.
 * Koin hands it the repository singleton so the call goes
 * through the same code path the phone UI uses.
 */
class PhoneWearListenerService : WearableListenerService() {

    companion object {
        private const val TAG = "PhoneWear"
        private const val PATH_CONTROL = "/euc/control"
        private const val PATH_WATCH_INFO = "/euc/watch_info"
    }

    val wheelRepository: WheelRepository = get()
    val flicManager: FlicManager = get()
    val wearMapBridge: WearMapBridge = get()

    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            WatchMapProtocol.PRESENCE_PATH ->
                wearMapBridge.onPresence(event.sourceNodeId, event.data)
            PATH_CONTROL -> handleControl(String(event.data))
            PATH_WATCH_INFO -> {
                // Watch sends this once per launch with its own Build /
                // BuildConfig info so the Service Mode log captures both
                // sides of a paired session. Only logged when the diagnostic
                // logger is enabled, no-op otherwise.
                val info = String(event.data)
                Log.i(TAG, "watch info: $info")
                com.eried.eucplanet.diagnostics.DiagnosticsLogger.info("watch: $info")
            }
        }
    }

    private fun handleControl(command: String) {
        Log.i(TAG, "control from watch: $command")
        // The commands both watches send, handled as on the iPhone (WatchCommands).
        val known = com.eried.eucplanet.watch.WatchCommands.handle(
            command,
            horn = { wheelRepository.sendHorn() },
            // The same path as the dashboard and Flic light buttons: auto-lights
            // steps aside for the session instead of switching it straight back.
            toggleLight = { flicManager.dispatchActionByName("LIGHT_TOGGLE") },
            runAction = { flicManager.dispatchActionByName(it) },
            // The Service Mode Filter tab surfaces these via this note.
            note = { com.eried.eucplanet.diagnostics.DiagnosticsLogger.note("wearos input: $it") },
        )
        if (!known) Log.w(TAG, "unknown control: $command")
    }
}
