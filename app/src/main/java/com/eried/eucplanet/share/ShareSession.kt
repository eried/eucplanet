package com.eried.eucplanet.share

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.repository.TripRepository
import com.eried.eucplanet.data.repository.WheelRepository
import com.eried.eucplanet.data.sync.SyncManager
import com.eried.eucplanet.data.eucstats.EucStatsApiContract
import com.eried.eucplanet.service.WheelService
import com.eried.eucplanet.ui.dashboard.toPhoneLocation
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Android's live share: the shared [LiveShareSession] room protocol over an
 * OkHttp WebSocket, fed from TripRepository's fix. WheelService calls
 * [publishTick] on telemetry, and TripRepository reads [sharing].
 */
class ShareSession(
    context: Context,
    settingsRepository: SettingsRepository,
    tripRepository: TripRepository,
    wheelRepository: WheelRepository,
    syncManager: SyncManager,
    eucStatsApi: EucStatsApiContract,
) : LiveShareSession(
    settingsRepository = settingsRepository,
    connectionState = wheelRepository.connectionState,
    wheelData = wheelRepository.wheelData,
    sockets = OkHttpShareSockets(OkHttpClient()),
    location = { tripRepository.currentLocation.value?.toPhoneLocation() },
    loadRider = {
        syncManager.readRiderIdFile()?.let { id ->
            runCatching { eucStatsApi.getProfile(id) }.getOrNull()?.let { LinkedRider(id, it) }
        }
    },
    onJoin = { ensureForegroundService(context) },
    dispatcher = Dispatchers.IO,
) {
    companion object {
        const val PUBLISH_INTERVAL_MS = LiveShareSession.PUBLISH_INTERVAL_MS
        const val PUBLISH_MOVE_M = LiveShareSession.PUBLISH_MOVE_M
        /** See [LiveShare.ERR_ROOM_FULL]. */
        const val ERR_ROOM_FULL = LiveShare.ERR_ROOM_FULL
        /** See [LiveShare.CLOSE_ROOM_FULL]. */
        const val CLOSE_ROOM_FULL = LiveShare.CLOSE_ROOM_FULL

        /**
         * Sharing is about the phone's position, not the wheel's, so a rider can
         * be sharing with nothing connected and "Keep app running" off. That
         * leaves a plain background process, and Doze freezes the heartbeat with
         * it: the rider's dot stops moving on everyone else's map while their own
         * screen still says Connected. Bringing WheelService up as a foreground
         * service for the duration keeps the beat running with the phone in a
         * pocket. WheelService's own teardown gate counts an active share as a
         * reason to stay up, so this is not undone the moment the rider turns
         * "Keep app running" off. Android 12+ refuses the start once the app has
         * slipped into the background, so it runs on the tap that joins.
         */
        private fun ensureForegroundService(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, WheelService::class.java))
            }
        }
    }
}

/** The relay's WebSocket over OkHttp. */
private class OkHttpShareSockets(private val client: OkHttpClient) : ShareSocket.Factory {
    override fun open(url: String, listener: ShareSocket.Listener): ShareSocket {
        // A url OkHttp cannot read throws here, as it always did.
        val req = Request.Builder().url(url).build()
        return OkHttpShareSocket(client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: okhttp3.Response) = listener.onOpen(OkHttpShareSocket(w))
            override fun onMessage(w: WebSocket, text: String) = listener.onMessage(text)
            override fun onFailure(w: WebSocket, t: Throwable, r: okhttp3.Response?) = listener.onFailure(t.message)
            /**
             * The peer sent a Close frame: a relay redeploy, an nginx reload, or
             * a 1013 for a room that is already full. OkHttp only calls
             * [onClosed] once THIS side has enqueued its own close, so without
             * the answer the session sat at connected = true publishing into a
             * dead socket and never reconnecting. Answering the close hands
             * control to onClosed, which owns the reconnect decision.
             */
            override fun onClosing(w: WebSocket, code: Int, reason: String) {
                listener.onPeerClose(code)
                w.close(LiveShareSession.NORMAL_CLOSURE, null)
            }
            override fun onClosed(w: WebSocket, code: Int, reason: String) = listener.onClosed()
        }))
    }
}

private class OkHttpShareSocket(private val ws: WebSocket) : ShareSocket {
    override fun send(text: String) { ws.send(text) }
    override fun close(code: Int, reason: String?) { ws.close(code, reason) }
}
