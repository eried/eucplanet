package com.eried.eucplanet.tpms

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The cap's battery as a percent, and that it rides with the cap speaking
 * for the tyre without changing which cap that is.
 */
class TpmsBatteryTest {

    @Test fun `a fresh cell is full and a spent one is empty`() {
        // A tester's new cell read 2.88 V while its own app said 100%.
        assertEquals(100, TpmsBattery.percentOf(2.88f))
        assertEquals(100, TpmsBattery.percentOf(3.3f))
        assertEquals(0, TpmsBattery.percentOf(2.3f))
        assertEquals(50, TpmsBattery.percentOf(2.65f))
        assertNull(TpmsBattery.percentOf(null))
        assertNull(TpmsBattery.percentOf(Float.NaN))
    }

    @Test fun `the curve only ever rises`() {
        var last = -1
        var v = 2.3f
        while (v < 3.1f) {
            val p = TpmsBattery.percentOf(v)!!
            assertEquals(true, p >= last, "at $v V")
            last = p
            v += 0.01f
        }
    }

    private val now = 1_000_000L

    @Test fun `the battery comes with the cap that speaks for the tyre`() {
        val tpms = TpmsRepository()
        tpms.submitPaired(300f, "AA:AA:AA:AA:AA:AA", now)
        tpms.submitPairedVolts("AA:AA:AA:AA:AA:AA", 2.88f)
        assertEquals(100, tpms.current.value!!.batteryPercent)
        assertEquals(100, tpms.sensors.value.single().batteryPercent)
    }

    @Test fun `a cap that sends a percent is taken as it is`() {
        val tpms = TpmsRepository()
        tpms.submitPaired(300f, "AA:AA:AA:AA:AA:AA", now)
        tpms.submitPairedPercent("AA:AA:AA:AA:AA:AA", 75)
        assertEquals(75, tpms.current.value!!.batteryPercent)
        assertNull(tpms.sensors.value.single().volts)
    }

    @Test fun `the wheel's own sensor has no battery`() {
        val tpms = TpmsRepository()
        tpms.submitWheel(250f, now)
        assertEquals(TpmsSource.WHEEL, tpms.current.value!!.source)
        assertNull(tpms.current.value!!.batteryPercent)
    }

    @Test fun `another cap's battery does not change who speaks`() {
        val tpms = TpmsRepository()
        tpms.submitPaired(300f, "AA:AA:AA:AA:AA:AA", now)
        val active = tpms.activeAddress.value
        tpms.submitPaired(280f, "BB:BB:BB:BB:BB:BB", now + 1)
        val after = tpms.activeAddress.value
        // Whatever the rules picked, a battery report must not move it.
        tpms.submitPairedVolts("BB:BB:BB:BB:BB:BB", 2.5f)
        tpms.submitPairedVolts("AA:AA:AA:AA:AA:AA", 2.9f)
        assertEquals(after, tpms.activeAddress.value)
        val speaking = tpms.sensors.value.first { it.address == tpms.activeAddress.value }
        assertEquals(speaking.batteryPercent, tpms.current.value!!.batteryPercent)
        check(active != null)
    }
}
