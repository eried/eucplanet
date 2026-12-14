package com.eried.eucplanet.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VeteranModelTest {

    @Test
    fun `NOSFET models resolve from advertised BLE names`() {
        assertEquals(VeteranModel.NOSFET_APEX, VeteranModel.fromReportedName("NOSFET Apex"))
        assertEquals(VeteranModel.NOSFET_APEX, VeteranModel.fromReportedName("nosfetapex"))
        assertEquals(VeteranModel.NOSFET_AERO, VeteranModel.fromReportedName("NOSFET Aero"))
        assertEquals(VeteranModel.NOSFET_AERO, VeteranModel.fromReportedName("nosfetaero"))
        assertEquals(VeteranModel.NOSFET_AEON, VeteranModel.fromReportedName("NOSFET Aeon"))
        assertEquals(VeteranModel.NOSFET_AEON, VeteranModel.fromReportedName("nosfetaeon"))
        assertEquals(VeteranModel.NOSFET_XENO, VeteranModel.fromReportedName("NOSFET Xeno"))
        assertEquals(VeteranModel.NOSFET_XENO, VeteranModel.fromReportedName("nosfetxeno"))
        assertEquals(VeteranModel.NOSFET_XENO, VeteranModel.fromReportedName("Xeno"))
        assertEquals(VeteranModel.NOSFET_XENO, VeteranModel.fromReportedName("xeno"))
    }

    @Test
    fun `NOSFET models resolve from mVer code`() {
        assertEquals(VeteranModel.NOSFET_APEX, VeteranModel.fromMVer(42))
        assertEquals(VeteranModel.NOSFET_AERO, VeteranModel.fromMVer(43))
        assertEquals(VeteranModel.NOSFET_AEON, VeteranModel.fromMVer(44))
        assertEquals(VeteranModel.NOSFET_XENO, VeteranModel.fromMVer(45))
        assertNull(VeteranModel.fromMVer(999))
    }

    @Test
    fun `NOSFET models have brandOverride set and correct cell counts`() {
        val nosfetModels = listOf(
            VeteranModel.NOSFET_APEX,
            VeteranModel.NOSFET_AERO,
            VeteranModel.NOSFET_AEON,
            VeteranModel.NOSFET_XENO
        )
        for (m in nosfetModels) {
            assertEquals("NOSFET", m.brandOverride)
        }
        assertEquals(30, VeteranModel.NOSFET_AERO.seriesCells)
        assertEquals(30, VeteranModel.NOSFET_XENO.seriesCells)
        assertEquals(36, VeteranModel.NOSFET_APEX.seriesCells)
        assertEquals(36, VeteranModel.NOSFET_AEON.seriesCells)
    }

    @Test
    fun `a generic name takes brand and cell count from telemetry`() {
        val adapter = VeteranAdapter()
        adapter.notifyConnectingTo("LK7445")
        assertEquals("LeaperKim", adapter.brand)
        assertNull(adapter.seriesCells)

        // Aeon 503.0.02 owner capture (mVer 44) with its original CRC.
        val frame = ("dc5a5c4733f00000d4b20001d69e0001" +
            "00000d22046b0000015e0190acda07b41f140000" +
            "80c800008080808080800800008050002841231e" +
            "00000000808028003e91328000808049e9cee1")
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        adapter.onRawNotification(frame)

        assertEquals("NOSFET", adapter.brand)
        assertEquals(VeteranModel.NOSFET_AEON.seriesCells, adapter.seriesCells)
        adapter.onDisconnect()
        assertEquals("LeaperKim", adapter.brand)
    }
}
