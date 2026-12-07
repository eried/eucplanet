package com.eried.eucplanet.app

import com.eried.eucplanet.amazfit.AmazfitBridgeCore
import com.eried.eucplanet.amazfit.AmazfitInbox
import com.eried.eucplanet.amazfit.AmazfitKeys
import com.eried.eucplanet.amazfit.AmazfitPorts
import com.eried.eucplanet.amazfit.AmazfitRequest
import com.eried.eucplanet.amazfit.AmazfitResponse
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.util.GpsExtraSpeed
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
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
        if (bind(fd, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) != 0 || listen(fd, BACKLOG) != 0) {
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
                val limit = alloc<timeval>().apply { tv_sec = TIMEOUT_S }
                setsockopt(c, SOL_SOCKET, SO_RCVTIMEO, limit.ptr, sizeOf<timeval>().convert())
                setsockopt(c, SOL_SOCKET, SO_SNDTIMEO, limit.ptr, sizeOf<timeval>().convert())
            }
            val request = readRequest(c)
            val response = if (request == null) {
                AmazfitResponse(400, "{\"error\":\"bad request\"}")
            } else {
                runCatching { handler(request) }.getOrElse {
                    log("Amazfit request failed: ${it.message}")
                    AmazfitResponse(500, "{\"error\":\"internal\"}")
                }
            }
            val body = response.body.encodeToByteArray()
            val head = "HTTP/1.1 ${response.status} ${reason(response.status)}\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Connection: close\r\n\r\n"
            if (sendAll(c, head.encodeToByteArray())) sendAll(c, body)
        } finally {
            close(c)
        }
    }

    /** The request line, the headers up to the blank line, and a Content-Length body. */
    private fun readRequest(c: Int): AmazfitRequest? = memScoped {
        val cap = MAX_HEAD + MAX_BODY
        val buf = allocArray<ByteVar>(cap)
        var have = 0
        var headEnd = -1
        while (have < cap) {
            val n = recv(c, buf + have, (cap - have).convert(), 0).toInt()
            if (n <= 0) break
            have += n
            if (headEnd < 0) headEnd = indexOfBlankLine(buf, have)
            if (headEnd >= 0) {
                val head = ByteArray(headEnd) { buf[it] }.decodeToString()
                val length = contentLength(head)
                if (length > MAX_BODY) return null
                if (have >= headEnd + 4 + length) break
            }
            if (headEnd < 0 && have >= MAX_HEAD) return null
        }
        if (headEnd < 0) return null
        val head = ByteArray(headEnd) { buf[it] }.decodeToString()
        val parts = head.substringBefore("\r\n").split(' ')
        if (parts.size < 2) return null
        val length = contentLength(head).coerceAtMost(have - headEnd - 4).coerceAtLeast(0)
        val body = ByteArray(length) { buf[headEnd + 4 + it] }.decodeToString()
        AmazfitRequest(parts[0].uppercase(), parts[1].substringBefore('?'), body)
    }

    private fun indexOfBlankLine(buf: kotlinx.cinterop.CPointer<ByteVar>, have: Int): Int {
        for (i in 0..have - 4) {
            if (buf[i] == CR && buf[i + 1] == LF && buf[i + 2] == CR && buf[i + 3] == LF) return i
        }
        return -1
    }

    private fun contentLength(head: String): Int = head.split("\r\n")
        .firstOrNull { it.startsWith("content-length:", ignoreCase = true) }
        ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0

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

    private fun reason(status: Int) = when (status) {
        200 -> "OK"
        400 -> "Bad Request"
        404 -> "Not Found"
        else -> "Internal Server Error"
    }

    private companion object {
        const val BACKLOG = 8
        const val TIMEOUT_S = 3L
        const val MAX_HEAD = 8 * 1024
        const val MAX_BODY = 64 * 1024
        const val CR: Byte = 13
        const val LF: Byte = 10
    }
}
