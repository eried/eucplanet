package com.eried.eucplanet.tpms

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The cap's battery as a percent, and that it rides with the cap speaking
 * for the tyre without changing which cap that is.
 */
class TpmsBatteryTest {

    @Test fun `the steps the ITPMS app showed on a lab supply`() {
        // Klaus's bench: the voltage he set, what the cap sent, what the app said.
        assertEquals(100, TpmsBattery.percentOf(3.30f))
        assertEquals(100, TpmsBattery.percentOf(3.00f))
        assertEquals(75, TpmsBattery.percentOf(2.80f))
        assertEquals(50, TpmsBattery.percentOf(2.60f))
        assertEquals(25, TpmsBattery.percentOf(2.29f))
        // His fresh cell on the tyre: 2.88 V here, 100% in the app.
        assertEquals(100, TpmsBattery.percentOf(2.88f))
        assertNull(TpmsBattery.percentOf(null))
        assertNull(TpmsBattery.percentOf(Float.NaN))
    }

    @Test fun `every byte the cap can send lands on the step the app shows`() {
        // The app rounds to tenths, so each byte goes where its tenth goes.
        for (b in 0..255) {
            val volts = b * 0.01f + 1.22f
            // Half up, in whole numbers so no float decides the edge.
            val tenths = (b + 122 + 5) / 10
            val expected = when {
                tenths >= 29 -> 100
                tenths >= 27 -> 75
                tenths >= 24 -> 50
                else -> 25
            }
            assertEquals(expected, TpmsBattery.percentOf(volts), "byte $b, $volts V")
        }
    }

    @Test fun `the steps only ever rise`() {
        var last = -1
        var v = 2.0f
        while (v < 3.5f) {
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
