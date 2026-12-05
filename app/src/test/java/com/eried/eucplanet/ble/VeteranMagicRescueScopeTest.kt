package com.eried.eucplanet.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Veteran rescue (a `DC 5A 5C` magic seen on an HM-10 link moves the
 * connection to the Veteran adapter) must stay inside the HM-10 families and
 * before telemetry has decoded.
 *
 * It used to scan every notification of every family for the whole session.
 * A P6 sends its pack voltage first, little-endian: 232.60 V is `DC 5A`, and a
 * following `5C` (1 frame in 256 near full charge) switched a working P6 to
 * the Veteran decoder for good. Readings froze while the link stayed up.
 */
class VeteranMagicRescueScopeTest {

    private fun composite() = CompositeWheelAdapter(
        InMotionV2Adapter(),
        InMotionV1Adapter(),
        KingsongAdapter(),
        BegodeAdapter(),
        VeteranAdapter(),
        NinebotAdapter(),
    )

    private val magicInside = byteArrayOf(
        0xAA.toByte(), 0xAA.toByte(), 0x14, 0x31, 0x84.toByte(),
        0xDC.toByte(), 0x5A, 0x5C, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    )

    @Test fun `a P6 never moves to Veteran on bytes inside its frames`() {
        val c = composite().apply { notifyConnectingTo("P6-5678") }
        val before = c.familyId
        repeat(5) { c.onRawNotification(magicInside) }
        assertNotEquals("veteran", c.familyId)
        assertEquals(before, c.familyId)
    }

    @Test fun `a Ninebot Z never moves to Veteran`() {
        val c = composite().apply { notifyConnectingTo("Ninebot Z10") }
        val before = c.familyId
        c.onRawNotification(magicInside)
        assertEquals(before, c.familyId)
    }

    @Test fun `an unnamed Veteran on HM-10 is still rescued`() {
        val c = composite().apply {
            notifyConnectingTo("LynxS-0001x")
            pickAdapterByDiscoveredServices(setOf(BleProfile.HM10.serviceUuid), "LynxS-0001x")
        }
        if (c.familyId != "veteran") {
            c.onRawNotification(byteArrayOf(0xDC.toByte(), 0x5A, 0x5C, 0x20, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        }
        assertEquals("veteran", c.familyId)
    }

    @Test fun `a KingSong already reading is not moved by the magic later`() {
        val c = composite().apply {
            notifyConnectingTo("RW")
            assertTrue(pickAdapterByDiscoveredServices(setOf(BleProfile.HM10.serviceUuid), "RW"))
        }
        // A KingSong live frame (A9) decodes to telemetry and settles the family.
        val ks = ByteArray(20).also {
            it[0] = 0xAA.toByte(); it[1] = 0x55
            it[2] = 0x10; it[3] = 0x27
            it[16] = 0xA9.toByte(); it[17] = 0x14; it[18] = 0x5A; it[19] = 0x5A
        }
        val decoded = c.onRawNotification(ks)
        assertTrue(decoded.any { it is DecodeResult.Telemetry })
        c.onRawNotification(magicInside)
        assertEquals("kingsong", c.familyId)
    }
}
