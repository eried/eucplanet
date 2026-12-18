package com.eried.eucplanet.app

import com.eried.eucplanet.amazfit.AmazfitBridgeCore
import com.eried.eucplanet.amazfit.AmazfitHttp
import com.eried.eucplanet.amazfit.AmazfitInbox
import com.eried.eucplanet.amazfit.AmazfitKeys
import com.eried.eucplanet.amazfit.AmazfitPorts
import com.eried.eucplanet.amazfit.AmazfitRequest
import com.eried.eucplanet.amazfit.AmazfitResponse
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.util.GpsExtraSpeed
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import platform.posix.AF_INET
import platform.posix.F_GETFL
import platform.posix.F_SETFL
import platform.posix.O_NONBLOCK
import platform.posix.POLLIN
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.SO_RCVTIMEO
import platform.posix.SO_REUSEADDR
import platform.posix.SO_SNDTIMEO
import platform.posix.accept
import platform.posix.bind
import platform.posix.close
import platform.posix.fcntl
import platform.posix.listen
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.timeval

/**
 * The Amazfit watch on the iPhone, as AmazfitBridge on Android: the Zepp
 * app's Side Service polls `http://127.0.0.1:28193/state` from inside the
 * Zepp iPhone app and posts its buttons to `/control`; the answers are the
 * shared AmazfitBridgeCore's. It works while EUC Planet runs, which with a
 * wheel connected it does in the background too.
 */
internal object IosAmazfit {
    val inbox = AmazfitInbox()

    val bridge: AmazfitBridgeCore by lazy {
        AmazfitBridgeCore(
            wheelRepository = IosAppGraph.wheel,
            settingsRepository = IosAppGraph.settings,
            cheatState = IosAppGraph.cheats,
            navigationEngine = IosAppGraph.navigation,
            themeController = IosAppGraph.theme,
            inbox = inbox,
            ports = Ports,
        )
    }

    /**
     * An alarm's buzz, queued for the watch's next poll (it cannot be pushed
     * to), only while a watch polls and never more than two waiting, as
     * Android's WatchVibrator.
     */
    fun vibrate(durationMs: Int) {
        inbox.offerVibrate(
            mapOf(AmazfitKeys.KIND to AmazfitKeys.KIND_VIBRATE, AmazfitKeys.VIBRATE_MS to durationMs.coerceIn(50, 5000)),
            System.currentTimeMillis(),
        )
    }

    private object Ports : AmazfitPorts {
        override fun startServer(port: Int, handler: (AmazfitRequest) -> AmazfitResponse, log: (String) -> Unit): Int? =
            IosLoopbackHttp(port, handler, log).takeIf { it.start() }?.let { port }

        override fun phoneBatteryPercent(): Int = IosPhoneDevice.batteryPercent()

        override fun gpsExtraSpeed(settings: AppSettings): Pair<Float, String>? = GpsExtraSpeed.pick(
            settings,
            IosAppGraph.externalGps.currentSample.value,
            IosLocation.fix.value?.takeIf { it.hasSpeed() }?.speed,
            System.currentTimeMillis(),
        )

        override fun dispatchActionByName(name: String) = IosAppGraph.actions.dispatchActionByName(name)
    }
}

/**
 * The smallest HTTP/1.1 responder a Zepp OS Side Service needs, as Android's
 * AmazfitLocalServer: one request per connection, Content-Length bodies, JSON
 * in and out, Connection: close. Bound to the loopback address only, so
 * nothing off the phone can reach it.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosLoopbackHttp(
    private val port: Int,
    private val handler: (AmazfitRequest) -> AmazfitResponse,
    private val log: (String) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start(): Boolean {
        val fd = listenLoopback()
        if (fd < 0) return false
        scope.launch { acceptLoop(fd) }
        return true
    }

    private fun listenLoopback(): Int = memScoped {
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        if (fd < 0) return -1
        val on = alloc<IntVar>().apply { value = 1 }
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, on.ptr, sizeOf<IntVar>().convert())
        fcntl(fd, F_SETFL, fcntl(fd, F_GETFL, 0) or O_NONBLOCK)
        val addr = alloc<sockaddr_in>().apply {
            sin_len = sizeOf<sockaddr_in>().convert()
            sin_family = AF_INET.convert()
            sin_port = (((port and 0xFF) shl 8) or ((port shr 8) and 0xFF)).toUShort()
            // 127.0.0.1, in network order: the IPv4 literal the Side Service fetches.
            sin_addr.s_addr = 127u or (1u shl 24)
        }
        if (bind(fd, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) != 0 || listen(fd, AmazfitHttp.BACKLOG) != 0) {
            close(fd)
            return -1
        }
        fd
    }

    /** Waits for the Side Service in half-second looks. */
    private suspend fun acceptLoop(fd: Int) {
        try {
            while (scope.isActive) {
                val ready = memScoped {
                    val wait = alloc<pollfd>().apply {
                        this.fd = fd
                        events = POLLIN.toShort()
                    }
                    poll(wait.ptr, 1u, 500)
                }
                yield()
                if (ready <= 0) continue
                val c = accept(fd, null, null)
                if (c < 0) continue
                scope.launch { serve(c) }
            }
        } finally {
            close(fd)
        }
    }

    private fun serve(c: Int) {
        try {
            memScoped {
                val on = alloc<IntVar>().apply { value = 1 }
                // A client that hung up mid-answer must not end the app with SIGPIPE.
                setsockopt(c, SOL_SOCKET, SO_NOSIGPIPE, on.ptr, sizeOf<IntVar>().convert())
                fcntl(c, F_SETFL, fcntl(c, F_GETFL, 0) and O_NONBLOCK.inv())
                val limit = alloc<timeval>().apply { tv_sec = AmazfitHttp.TIMEOUT_MS / 1000L }
                setsockopt(c, SOL_SOCKET, SO_RCVTIMEO, limit.ptr, sizeOf<timeval>().convert())
                setsockopt(c, SOL_SOCKET, SO_SNDTIMEO, limit.ptr, sizeOf<timeval>().convert())
            }
            val request = readRequest(c)
            val response = if (request == null) {
                AmazfitHttp.BAD_REQUEST
            } else {
                runCatching { handler(request) }.getOrElse {
                    log("Amazfit request failed: ${it.message}")
                    AmazfitHttp.INTERNAL
                }
            }
            sendAll(c, AmazfitHttp.encode(response))
        } finally {
            close(c)
        }
    }

    /** The request as the shared [AmazfitHttp] reads it, or null for a 400. */
    private fun readRequest(c: Int): AmazfitRequest? {
        val buf = ByteArray(AmazfitHttp.MAX_REQUEST_BYTES)
        var have = 0
        var read: AmazfitHttp.Read = AmazfitHttp.Read.More
        buf.usePinned { pinned ->
            while (read == AmazfitHttp.Read.More) {
                val n = if (have < buf.size) {
                    recv(c, pinned.addressOf(have), (buf.size - have).convert(), 0).toInt()
                } else 0
                if (n > 0) have += n
                read = AmazfitHttp.read(buf, have, ended = n <= 0)
            }
        }
        return (read as? AmazfitHttp.Read.Done)?.request
    }

    private fun sendAll(c: Int, bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return true
        var sent = 0
        bytes.usePinned { pinned ->
            while (sent < bytes.size) {
                val n = send(c, pinned.addressOf(sent), (bytes.size - sent).convert(), 0).toInt()
                if (n <= 0) return false
                sent += n
            }
        }
        return true
    }

}
