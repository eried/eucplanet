package com.eried.eucplanet.ble

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * A V2 frame's checksum may arrive raw (what the wheels send) or escaped like
 * the payload (the spec, 3.1). The parser took the last raw byte as the
 * checksum, so an escaped 0xAA or 0xA5 checksum failed and the frame was lost.
 */
class InMotionV2ChecksumEscapeTest {

    /** A packet whose XOR checksum comes out as [target], by choosing one data byte. */
    private fun packetWithChecksum(target: Byte): ByteArray {
        for (b in 0..255) {
            val p = InMotionV2Protocol.buildPacket(0x14, 0x04, byteArrayOf(0x01, b.toByte(), 0x10))
            if (p.last() == target) return p
        }
        error("no data byte gives checksum $target")
    }

    @Test fun `an escaped checksum parses`() {
        for (ck in listOf(0xA5.toByte(), 0xAA.toByte())) {
            val raw = packetWithChecksum(ck)
            val escaped = InMotionV2Protocol.escapeChecksum(raw)
            assertEquals(raw.size + 1, escaped.size)
            val fromRaw = InMotionV2Protocol.parsePacket(raw)
            val fromEscaped = InMotionV2Protocol.parsePacket(escaped)
            assertNotNull("raw checksum $ck", fromRaw)
            assertNotNull("escaped checksum $ck", fromEscaped)
            assertArrayEquals(fromRaw!!.data, fromEscaped!!.data)
        }
    }

    @Test fun `ordinary frames parse as before`() {
        val p = InMotionV2Protocol.buildPacket(0x14, 0x04, byteArrayOf(0x01, 0x02, 0x03))
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03), InMotionV2Protocol.parsePacket(p)!!.data)
    }
}
