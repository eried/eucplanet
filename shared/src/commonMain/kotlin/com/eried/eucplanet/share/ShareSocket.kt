package com.eried.eucplanet.share

/**
 * One WebSocket connection to the share relay, as each phone opens it:
 * OkHttp on Android, NSURLSessionWebSocketTask on the iPhone. The room
 * protocol on top of it is [LiveShareSession], the same on both.
 */
interface ShareSocket {
    /** Queues [text] as one text frame. */
    fun send(text: String)

    /** Closes with [code]. The iPhone sends no [reason], as it never did. */
    fun close(code: Int, reason: String?)

    /**
     * What a socket reports. The session ignores every call from a socket it
     * has already moved on from, so a phone may report a leftover freely.
     */
    interface Listener {
        /** The socket is open; [socket] is the one that opened. */
        fun onOpen(socket: ShareSocket)

        /** One text frame from the relay. */
        fun onMessage(text: String)

        /** The relay sent a Close frame with [code]. [onClosed] follows. */
        fun onPeerClose(code: Int)

        /** The socket is closed without a failure. */
        fun onClosed()

        /** The socket broke, with the platform's [message]. */
        fun onFailure(message: String?)
    }

    fun interface Factory {
        /** Opens [url]. Null when the phone cannot read the url at all. */
        fun open(url: String, listener: Listener): ShareSocket?
    }
}
