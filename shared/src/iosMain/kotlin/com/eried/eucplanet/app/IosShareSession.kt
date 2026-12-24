package com.eried.eucplanet.app

import com.eried.eucplanet.data.eucstats.EucStatsApi
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.repository.WheelRepository
import com.eried.eucplanet.platform.HttpClient
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.share.LinkedRider
import com.eried.eucplanet.share.LiveShareSession
import com.eried.eucplanet.share.ShareSocket
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionWebSocketCloseCode
import platform.Foundation.NSURLSessionWebSocketDelegateProtocol
import platform.Foundation.NSURLSessionWebSocketMessage
import platform.Foundation.NSURLSessionWebSocketTask
import platform.darwin.NSObject

/**
 * The live location share on the iPhone: the shared [LiveShareSession] room
 * protocol, the same as Android's ShareSession, over an
 * NSURLSessionWebSocketTask where Android has OkHttp. An iPhone and an
 * Android phone ride in one group.
 *
 * Everything runs on the main thread: the socket's delegate and its receive
 * callbacks are on the main queue, and so are the heartbeat and the age tick.
 * The GPS stays at the riding rate while joined ([IosGpsPower.setSharing]),
 * which also keeps the app running with the phone locked.
 */
internal class IosShareSession(
    settingsRepository: SettingsRepository,
    wheelRepository: WheelRepository,
) : LiveShareSession(
    settingsRepository = settingsRepository,
    connectionState = wheelRepository.connectionState,
    wheelData = wheelRepository.wheelData,
    sockets = IosShareSockets,
    location = { IosLocation.fix.value },
    loadRider = {
        IosEucStats.riderStoreId.value?.let { id ->
            withContext(Dispatchers.IO) {
                runCatching { EucStatsApi(HttpClient()) { IosEucStats.baseUrl }.getProfile(id) }.getOrNull()
            }?.let { LinkedRider(id, it) }
        }
    },
    // The GPS that the dot is drawn from.
    onJoin = { IosLocation.start() },
    dispatcher = Dispatchers.Main,
    onConnected = { Log.i(TAG, "connected to the relay") },
) {
    init {
        // The GPS tier follows being in a room, as Android's TripRepository reads ShareSession.sharing.
        scope.launch { sharing.collect { IosGpsPower.setSharing(it) } }
    }

    companion object {
        private const val TAG = "LiveShare"
    }
}

/** The relay's WebSocket over NSURLSession. A url NSURL cannot read opens nothing. */
private object IosShareSockets : ShareSocket.Factory {
    override fun open(url: String, listener: ShareSocket.Listener): ShareSocket? =
        NSURL.URLWithString(url)?.let { IosShareSocket(it, listener) }
}

/**
 * One connection to the relay. Its delegate is on the main queue, so the
 * open, the frames and the close arrive in order on the main thread.
 */
private class IosShareSocket(url: NSURL, private val listener: ShareSocket.Listener) : ShareSocket {
    private val delegate = Delegate()
    private val session = NSURLSession.sessionWithConfiguration(
        NSURLSessionConfiguration.defaultSessionConfiguration, delegate, NSOperationQueue.mainQueue,
    )
    private val task: NSURLSessionWebSocketTask = session.webSocketTaskWithURL(url)
    private var ended = false

    init {
        task.resume()
        receive()
    }

    override fun send(text: String) {
        task.sendMessage(NSURLSessionWebSocketMessage(string = text)) { error ->
            if (error != null) Log.w(TAG, "send failed: ${error.localizedDescription}")
        }
    }

    /** No close reason goes out, as before; [code] is always a normal closure here. */
    override fun close(code: Int, reason: String?) {
        ended = true
        task.cancelWithCloseCode(code.toLong(), reason = null)
        session.finishTasksAndInvalidate()
    }

    private fun receive() {
        task.receiveMessageWithCompletionHandler { message, error ->
            if (error != null || ended) return@receiveMessageWithCompletionHandler
            message?.string?.let { listener.onMessage(it) }
            receive()
        }
    }

    /** The socket went away: [code] when the relay closed it, else [error]. Reported once. */
    private fun ended(code: Long?, error: String?) {
        if (ended) return
        ended = true
        session.finishTasksAndInvalidate()
        when {
            code != null -> {
                listener.onPeerClose(code.toInt())
                listener.onClosed()
            }
            error != null -> listener.onFailure(error)
            // Completed without an error: closed, keeping the last error shown.
            else -> listener.onClosed()
        }
    }

    private inner class Delegate : NSObject(), NSURLSessionWebSocketDelegateProtocol {
        @ObjCSignatureOverride
        override fun URLSession(
            session: NSURLSession,
            webSocketTask: NSURLSessionWebSocketTask,
            didOpenWithProtocol: String?,
        ) = listener.onOpen(this@IosShareSocket)

        @ObjCSignatureOverride
        override fun URLSession(
            session: NSURLSession,
            webSocketTask: NSURLSessionWebSocketTask,
            didCloseWithCode: NSURLSessionWebSocketCloseCode,
            reason: NSData?,
        ) = ended(didCloseWithCode, null)

        @ObjCSignatureOverride
        override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) =
            ended(null, didCompleteWithError?.localizedDescription)
    }

    private companion object {
        const val TAG = "LiveShare"
    }
}
