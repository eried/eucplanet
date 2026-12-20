package com.eried.eucplanet.ui.settings.btdevices

import com.eried.eucplanet.ble.WheelFamily
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.withAddedDates
import com.eried.eucplanet.data.model.KnownWheel
import com.eried.eucplanet.data.model.TpmsSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BuildBtDevicesTest {

    private fun build(s: AppSettings, links: BtLinks = BtLinks(), nearby: Set<String> = emptySet()) =
        buildBtDevices(s, links, nearby, "Cap", "Radar", "GPS", "Glasses")

    private val wheels = listOf(
        KnownWheel("AA:00", "LK7445"),
        KnownWheel("AA:01", "KS-S22-0411"),
        KnownWheel("AA:02", "V12PRO-88", protocol = "INMOTION_V2"),
    )

    @Test fun `connected, in range and away come from the link and the nearby scan`() {
        val d = build(AppSettings(bluetooth = com.eried.eucplanet.data.model.BluetoothDevicesSettings(knownWheels = wheels)), BtLinks(wheelAddress = "aa:00"), setOf("AA:01"))
        assertEquals(listOf(BtStatus.CONNECTED, BtStatus.IN_RANGE, BtStatus.AWAY), d.wheels.map { it.status })
    }

    @Test fun `the protocol shows the family, and only a hand-picked one is marked`() {
        val d = build(AppSettings(bluetooth = com.eried.eucplanet.data.model.BluetoothDevicesSettings(knownWheels = wheels)))
        assertEquals(listOf("Veteran", "KingSong", "InMotion V11+"), d.wheels.map { it.detail })
        assertNull(d.wheels[0].protocol)
        assertEquals(WheelFamily.INMOTION_V2, d.wheels[2].protocol)
    }

    @Test fun `a wheel whose trips name its model shows the model, then the protocol`() {
        val d = buildBtDevices(
            AppSettings(bluetooth = com.eried.eucplanet.data.model.BluetoothDevicesSettings(
                knownWheels = listOf(KnownWheel("AA:06", "V6-70040773"), KnownWheel("AA:07", "V14-1")))),
            BtLinks(), emptySet(), "Cap", "Radar", "GPS", "Glasses",
            models = mapOf("AA:06" to "InMotion V6"),
        )
        assertEquals(listOf("InMotion V6 · InMotion V11+", "InMotion V11+"), d.wheels.map { it.detail })
    }

    @Test fun `caps are named by the id their own app shows, not the shared address tail`() {
        val s = AppSettings(tpms = TpmsSettings(pairedAddresses = listOf("31:8E:AB:11:11:11", "31:8E:E8:11:11:11")))
        assertEquals(listOf("Cap (318EAB)", "Cap (318EE8)"), build(s).tyreSensors.map { it.name })
    }

    @Test fun `a rider from before the list still sees their last wheel`() {
        val d = build(AppSettings(lastDeviceAddress = "AA:09", lastDeviceName = "Sherman"))
        assertEquals(listOf("Sherman"), d.wheels.map { it.name })
    }

    @Test fun `a wheel with no name is listed by its address`() {
        val d = build(AppSettings(bluetooth = com.eried.eucplanet.data.model.BluetoothDevicesSettings(knownWheels = listOf(KnownWheel("AA:05", null)))))
        assertEquals("AA:05", d.wheels.single().name)
    }

    @Test fun `accessories are listed from their pairings`() {
        val s = AppSettings(
            tpms = TpmsSettings(pairedAddresses = listOf("C0:00:00:00:11:22")),
            flic1Address = "F1", flic1Name = "Horn",
            radarAddress = "R1", radarName = "RTL515",
        )
        val d = build(s, BtLinks(radarConnected = true, capsHeard = mapOf("C0:00:00:00:11:22" to "100%")))
        assertEquals(BtStatus.CONNECTED, d.tyreSensors.single().status)
        assertEquals("100%", d.tyreSensors.single().detail)
        assertEquals("Horn", d.flicButtons.single().name)
        assertEquals(BtStatus.CONNECTED, d.others.single().status)
    }

    @Test
    fun `a wheel's history counts its own trips by MAC, or by name when a trip has no MAC`() {
        fun trip(km: Float, meta: String?) = com.eried.eucplanet.data.model.TripRecord(fileName = "t.csv", distanceKm = km, wheelMetaJson = meta)
        val trips = listOf(
            trip(12f, """{"ble_mac":"AABBCC001122","ble_name":"LK7445","model":"NOSFET Aeon","serial":"S1","firmware":"2.1"}"""),
            trip(8f, """{"ble_mac":"AABBCC001122","model":"old"}"""),
            trip(5f, """{"ble_name":"LK7445"}"""),
            trip(50f, """{"ble_mac":"FFEEDD001122","ble_name":"LK7445"}"""),
            trip(3f, null),
        )
        val h = wheelHistory(trips, "AA:BB:CC:00:11:22", "LK7445")
        kotlin.test.assertEquals(3, h.trips)
        kotlin.test.assertEquals(25f, h.km)
        kotlin.test.assertEquals("NOSFET Aeon", h.model)
        kotlin.test.assertEquals("S1", h.serial)
        kotlin.test.assertEquals("2.1", h.firmware)
    }

    @Test
    fun `devices paired before dates are kept get none, a new one gets now, a removed one is dropped`() {
        val before = AppSettings(radarAddress = "R1", flic1Address = "F1")
        val first = before.withAddedDates(1000L)
        kotlin.test.assertEquals(mapOf("F1" to 0L, "R1" to 0L), first.bluetooth.addedMs)
        val added = first.copy(externalGpsAddress = "G1", flic1Address = null).withAddedDates(5000L)
        kotlin.test.assertEquals(mapOf("R1" to 0L, "G1" to 5000L), added.bluetooth.addedMs)
        kotlin.test.assertEquals(added, added.withAddedDates(9000L))
    }
}
