package com.eried.eucplanet.amazfit

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * The smallest HTTP/1.1 responder that satisfies a Zepp OS Side Service:
 * one request per connection, `Content-Length` bodies, JSON in and out,
 * `Connection: close`. Bound to the loopback address only, so nothing off the
 * phone can reach it; the Zepp app lives on the same phone.
 *
 * Deliberately built on `java.net` rather than pulling in a server library.
 * The app already ships OkHttp as a client and a WebSocket client for the
 * HUD, but no server, and a dependency for two routes is not worth its
 * weight. Pure JVM, no Android imports, so it runs under plain unit tests;
 * the caller supplies [log] so the bridge can route warnings to logcat.
 */
class AmazfitLocalServer(
    private val port: Int,
    private val handler: (Request) -> Response,
    private val log: (String) -> Unit = {}
) {
    data class Request(val method: String, val path: String, val body: String)
    data class Response(val status: Int, val body: String)


    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val workers = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "AmazfitHttpWorker").apply { isDaemon = true }
    }
    @Volatile private var running = false

    /** The port actually bound (useful when constructed with port 0). */
    val boundPort: Int get() = serverSocket?.localPort ?: -1

    /** Binds and starts accepting. Returns false, without throwing, when the
     *  port is taken; the caller decides whether to retry. */
    fun start(): Boolean {
        if (running) return true
        val ss = try {
            ServerSocket().apply {
                reuseAddress = true
                // Bind the IPv4 loopback explicitly. getLoopbackAddress() can
                // return the IPv6 loopback (::1) on a dual-stack phone, and the
                // watch's Side Service connects to the IPv4 literal
                // http://127.0.0.1, so an ::1-only socket refuses it and the
                // watch never gets a frame. The emulator never showed this
                // because it prefers IPv4.
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), AmazfitHttp.BACKLOG)
            }
        } catch (e: IOException) {
            log("bind 127.0.0.1:$port failed: ${e.message}")
            return false
        }
        serverSocket = ss
        running = true
        acceptThread = Thread({ acceptLoop(ss) }, "AmazfitHttpAccept").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        workers.shutdownNow()
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running) {
            val client = try {
                ss.accept()
            } catch (e: IOException) {
                if (running) log("accept failed: ${e.message}")
                if (ss.isClosed) return
                continue
            }
            try {
                workers.execute { serve(client) }
            } catch (_: RejectedExecutionException) {
                runCatching { client.close() }
            }
        }
    }

    private fun serve(client: Socket) {
        try {
            client.use { c ->
                c.soTimeout = AmazfitHttp.TIMEOUT_MS
                c.tcpNoDelay = true
                val input = BufferedInputStream(c.getInputStream())
                val request = readRequest(input)
                val response = if (request == null) {
                    AmazfitHttp.BAD_REQUEST
                } else {
                    try {
                        handler(Request(request.method, request.path, request.body))
                            .let { AmazfitResponse(it.status, it.body) }
                    } catch (e: Exception) {
                        log("handler failed on ${request.method} ${request.path}: ${e.message}")
                        AmazfitHttp.INTERNAL
                    }
                }
                val out = c.getOutputStream()
                out.write(AmazfitHttp.encode(response))
                out.flush()
            }
        } catch (e: IOException) {
            // A client that hung up mid-request is routine; keep serving.
            log("connection dropped: ${e.message}")
        }
    }

    /** The request as the shared [AmazfitHttp] reads it, or null for a 400. */
    private fun readRequest(input: InputStream): AmazfitRequest? {
        val buf = ByteArray(AmazfitHttp.MAX_REQUEST_BYTES)
        var have = 0
        var read: AmazfitHttp.Read = AmazfitHttp.Read.More
        while (read == AmazfitHttp.Read.More) {
            val n = if (have < buf.size) input.read(buf, have, buf.size - have) else -1
            if (n > 0) have += n
            read = AmazfitHttp.read(buf, have, ended = n < 0)
        }
        return (read as? AmazfitHttp.Read.Done)?.request
    }
}
