package com.eried.eucplanet.amazfit

/**
 * The HTTP the Zepp app's Side Service speaks to the phone's loopback
 * server: one request per connection, a `Content-Length` body, JSON in and
 * out, `Connection: close`. Shared by Android's AmazfitLocalServer and the
 * iPhone's IosLoopbackHttp, so both read and answer a request the same way;
 * only the sockets are each phone's.
 */
object AmazfitHttp {
    /** The request line and headers, up to the blank line. */
    const val MAX_HEAD_BYTES = 8 * 1024
    const val MAX_BODY_BYTES = 64 * 1024
    /** The most a request can take: the buffer a phone reads it into. */
    const val MAX_REQUEST_BYTES = MAX_HEAD_BYTES + MAX_BODY_BYTES
    /** A client that stops sending is dropped after this long. */
    const val TIMEOUT_MS = 3_000
    const val BACKLOG = 8

    private val KNOWN_METHODS = setOf("GET", "POST", "HEAD", "PUT", "DELETE", "OPTIONS")

    /** How far a request has come in. */
    sealed interface Read {
        /** Not all of it yet: read more. */
        data object More : Read
        /** Not a request this server answers: say 400 and close. */
        data object Bad : Read
        data class Done(val request: AmazfitRequest) : Read
    }

    /**
     * What the first [have] bytes of [buf] hold. [ended] when the client
     * sent no more: a cut body is then taken as it is, a cut head is [Read.Bad].
     * Lines may end in CRLF or a bare LF.
     */
    fun read(buf: ByteArray, have: Int, ended: Boolean): Read {
        // The request line is judged as soon as it is in: a client that sent
        // only "GET" and holds the socket open gets its 400 now, not at the timeout.
        val firstLf = (0 until have).firstOrNull { buf[it] == LF }
        val start = firstLf?.let { requestLine(buf.decodeToString(0, it)) ?: return Read.Bad }
        val headEnd = headEnd(buf, have)
        if (headEnd < 0) {
            return if (ended || have >= MAX_HEAD_BYTES) Read.Bad else Read.More
        }
        if (headEnd > MAX_HEAD_BYTES || start == null) return Read.Bad
        val (method, path) = start
        val lines = buf.decodeToString(0, headEnd).split('\n').map { it.removeSuffix("\r") }
        var length = 0
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            if (line.substring(0, colon).trim().equals("content-length", ignoreCase = true)) {
                length = line.substring(colon + 1).trim().toIntOrNull() ?: return Read.Bad
            }
        }
        if (length < 0 || length > MAX_BODY_BYTES) return Read.Bad
        val got = have - headEnd
        if (got < length && !ended) return Read.More
        val body = buf.decodeToString(headEnd, headEnd + minOf(got, length))
        return Read.Done(AmazfitRequest(method, path, body))
    }

    /** The method and path of a request line this server answers, or null. */
    private fun requestLine(line: String): Pair<String, String>? {
        val parts = line.removeSuffix("\r").trim().split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val path = parts[1].substringBefore('?')
        return if (method in KNOWN_METHODS && path.startsWith("/")) method to path else null
    }

    /** Where the body starts: just past the blank line, or -1 before it has come. */
    private fun headEnd(buf: ByteArray, have: Int): Int {
        var i = 0
        while (i < have) {
            if (buf[i] == LF) {
                if (i + 1 < have && buf[i + 1] == LF) return i + 2
                if (i + 2 < have && buf[i + 1] == CR && buf[i + 2] == LF) return i + 3
            }
            i++
        }
        return -1
    }

    /** The whole answer: status line, headers and the JSON body. */
    fun encode(response: AmazfitResponse): ByteArray {
        val body = response.body.encodeToByteArray()
        val head = "HTTP/1.1 ${response.status} ${reason(response.status)}\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        return head.encodeToByteArray() + body
    }

    val BAD_REQUEST = AmazfitResponse(400, "{\"error\":\"bad request\"}")
    val INTERNAL = AmazfitResponse(500, "{\"error\":\"internal\"}")

    private fun reason(status: Int) = when (status) {
        200 -> "OK"
        400 -> "Bad Request"
        404 -> "Not Found"
        500 -> "Internal Server Error"
        else -> "OK"
    }

    private const val CR: Byte = 13
    private const val LF: Byte = 10
}
