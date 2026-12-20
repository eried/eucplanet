package com.eried.eucplanet.amazfit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Amazfit loopback's HTTP, as both phones now read and answer it.
 * Android's AmazfitLocalServerTest drives the same code over a real socket.
 */
class AmazfitHttpTest {

    private fun read(text: String, ended: Boolean = false): AmazfitHttp.Read {
        val bytes = text.encodeToByteArray()
        val buf = ByteArray(AmazfitHttp.MAX_REQUEST_BYTES)
        bytes.copyInto(buf)
        return AmazfitHttp.read(buf, bytes.size, ended)
    }

    private fun done(text: String, ended: Boolean = false): AmazfitRequest =
        (read(text, ended) as AmazfitHttp.Read.Done).request

    @Test fun aGetWithNoBodyIsDoneAtTheBlankLine() {
        assertEquals(AmazfitRequest("GET", "/poll", ""), done("GET /poll HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"))
    }

    @Test fun aPostWaitsForItsWholeBody() {
        val head = "POST /cmd HTTP/1.1\r\nContent-Length: 11\r\n\r\n"
        assertEquals(AmazfitHttp.Read.More, read(head + "{\"a\":"))
        assertEquals(AmazfitRequest("POST", "/cmd", "{\"a\":\"horn\"}".take(11)), done(head + "{\"a\":\"horn\"}"))
    }

    @Test fun theHeaderNameIsReadInAnyCase() {
        assertEquals("hi", done("POST /x HTTP/1.1\r\ncontent-LENGTH: 2\r\n\r\nhi").body)
    }

    @Test fun aHeadNotYetCompleteAsksForMore() {
        assertEquals(AmazfitHttp.Read.More, read("GET /poll HTTP/1.1\r\nHost: 127"))
    }

    @Test fun queryStringsAreDroppedFromThePath() {
        assertEquals("/poll", done("GET /poll?seq=4 HTTP/1.1\r\n\r\n").path)
    }

    @Test fun bareLineFeedsAreAccepted() {
        assertEquals(AmazfitRequest("POST", "/cmd", "ok"), done("post /cmd HTTP/1.1\nContent-Length: 2\n\nok"))
    }

    @Test fun aBodyCutShortIsTakenAsItIsOnceTheClientStops() {
        assertEquals("ab", done("POST /cmd HTTP/1.1\r\nContent-Length: 9\r\n\r\nab", ended = true).body)
    }

    @Test fun whatIsNotARequestIsBad() {
        assertEquals(AmazfitHttp.Read.Bad, read("\u0000\u0001garbage\r\n\r\n"))
        assertEquals(AmazfitHttp.Read.Bad, read("BREW /pot HTTP/1.1\r\n\r\n"))
        assertEquals(AmazfitHttp.Read.Bad, read("GET poll HTTP/1.1\r\n\r\n"))
        assertEquals(AmazfitHttp.Read.Bad, read("POST /x HTTP/1.1\r\nContent-Length: lots\r\n\r\n"))
        assertEquals(AmazfitHttp.Read.Bad, read("GET /poll HTTP/1.1\r\nHost", ended = true))
    }

    @Test fun aBadRequestLineIsBadBeforeTheHeadEnds() {
        assertEquals(AmazfitHttp.Read.Bad, read("GET\r\n"))
        assertEquals(AmazfitHttp.Read.More, read("GET /poll HTTP/1.1\r\n"))
    }

    @Test fun oversizeRequestsAreBad() {
        val tooLong = AmazfitHttp.MAX_BODY_BYTES + 1
        assertEquals(AmazfitHttp.Read.Bad, read("POST /x HTTP/1.1\r\nContent-Length: $tooLong\r\n\r\n"))
        val hugeHead = "GET /poll HTTP/1.1\r\nX: " + "a".repeat(AmazfitHttp.MAX_HEAD_BYTES)
        assertEquals(AmazfitHttp.Read.Bad, read(hugeHead))
    }

    @Test fun theAnswerCarriesItsLengthAndClosesTheConnection() {
        val text = AmazfitHttp.encode(AmazfitResponse(200, "{\"ok\":\"é\"}")).decodeToString()
        assertTrue(text.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue("Content-Length: 11\r\n" in text)
        assertTrue("Connection: close\r\n\r\n" in text)
        assertTrue(text.endsWith("{\"ok\":\"é\"}"))
        assertTrue(AmazfitHttp.encode(AmazfitHttp.BAD_REQUEST).decodeToString().startsWith("HTTP/1.1 400 Bad Request"))
        assertTrue(AmazfitHttp.encode(AmazfitHttp.INTERNAL).decodeToString().startsWith("HTTP/1.1 500 Internal Server Error"))
    }
}
