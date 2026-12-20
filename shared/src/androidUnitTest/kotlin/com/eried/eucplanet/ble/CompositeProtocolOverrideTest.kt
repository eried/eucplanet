package com.eried.eucplanet.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.ExperimentalUuidApi

/** Connect as: a protocol the rider picked for one wheel wins over the name, and nothing swaps it. */
@OptIn(ExperimentalUuidApi::class)
class CompositeProtocolOverrideTest {

    private fun composite() = CompositeWheelAdapter(
        InMotionV2Adapter(),
        InMotionV1Adapter(),
        KingsongAdapter(),
        BegodeAdapter(),
        VeteranAdapter(),
        NinebotAdapter(),
    )

    @Test fun `an unknown name goes to the family picked for it`() {
        val c = composite()
        c.setProtocolOverrides(mapOf("WHEEL-7F2A" to "VETERAN"))
        c.notifyConnectingTo("wheel-7f2a")
        assertEquals("veteran", c.familyId)
    }

    @Test fun `without a pick the name still decides`() {
        val c = composite()
        c.setProtocolOverrides(mapOf("WHEEL-7F2A" to "VETERAN"))
        c.notifyConnectingTo("KS-S22-0411")
        assertEquals("kingsong", c.familyId)
    }

    @Test fun `a picked family is not swapped by Veteran bytes`() {
        val c = composite()
        c.setProtocolOverrides(mapOf("KS-S22-0411" to "BEGODE"))
        c.notifyConnectingTo("KS-S22-0411")
        c.onRawNotification(byteArrayOf(0xDC.toByte(), 0x5A, 0x5C, 0x20, 0, 0))
        assertEquals("begode", c.familyId)
    }

    @Test fun `a picked family is not swapped by the services, and only connects when its service is there`() {
        val c = composite()
        c.setProtocolOverrides(mapOf("RW" to "VETERAN"))
        c.notifyConnectingTo("RW")
        assertFalse(c.pickAdapterByDiscoveredServices(setOf(BleProfile.NORDIC_UART.serviceUuid), "RW"))
        assertEquals("veteran", c.familyId)
        assertTrue(c.pickAdapterByDiscoveredServices(setOf(BleProfile.HM10.serviceUuid), "RW"))
        assertEquals("veteran", c.familyId)
    }

    @Test fun `an unknown family name is ignored`() {
        val c = composite()
        c.setProtocolOverrides(mapOf("KS-S22-0411" to "BOGUS"))
        c.notifyConnectingTo("KS-S22-0411")
        assertEquals("kingsong", c.familyId)
    }
}
