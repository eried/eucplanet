package com.eried.eucplanet.data

import com.eried.eucplanet.data.model.knownWheels
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.KnownWheel
import com.eried.eucplanet.data.repository.withConnected
import com.eried.eucplanet.data.store.SettingsJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The Bluetooth devices list: wheels this phone connected, and the protocol picked by hand. */
class KnownWheelsJsonTest {

    private val wheels = listOf(
        KnownWheel("AA:BB:CC:00:11:22", "WHEEL-7F2A", "VETERAN", 1000L),
        KnownWheel("AA:BB:CC:00:11:33", null, null, 0L),
    )

    @Test fun `the list survives a save and load`() {
        val saved = SettingsJson.toJson(AppSettings(bluetooth = com.eried.eucplanet.data.model.BluetoothDevicesSettings(knownWheels = wheels)))
        val loaded = SettingsJson.fromJson(saved, AppSettings())
        assertEquals(wheels, loaded.knownWheels)
    }

    @Test fun `a shared settings file carries no wheels, and an import keeps this phone's`() {
        val stripped = SettingsJson.toJson(SettingsJson.stripDeviceBindings(AppSettings(bluetooth = com.eried.eucplanet.data.model.BluetoothDevicesSettings(knownWheels = wheels))))
        assertEquals(false, stripped.has("knownWheels"))
        val mine = AppSettings(bluetooth = com.eried.eucplanet.data.model.BluetoothDevicesSettings(knownWheels = listOf(KnownWheel("11:22:33:44:55:66", "LK7445"))))
        assertEquals(mine.knownWheels, SettingsJson.applyPortable(stripped, mine).knownWheels)
    }

    @Test fun `connecting moves the wheel first and keeps its protocol`() {
        val after = wheels.withConnected("AA:BB:CC:00:11:33", "KS-S22", 5000L)
        assertEquals("AA:BB:CC:00:11:33", after.first().address)
        assertEquals("KS-S22", after.first().name)
        assertEquals(5000L, after.first().lastConnectedMs)
        assertEquals("VETERAN", after.first { it.address == "AA:BB:CC:00:11:22" }.protocol)
        assertNull(after.first().protocol)
        assertEquals(2, after.size)
    }
}
