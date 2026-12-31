package com.eried.eucplanet.data.repository

import com.eried.eucplanet.ble.WheelCapabilities
import com.eried.eucplanet.data.model.WheelData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wh used and Regen on the dashboard: which is which, and how large. */
class SessionEnergyTest {

    private fun SessionEnergy.hour(
        watts: Float, signKnown: Boolean, charging: Boolean = false, hours: Int = 1,
    ) = repeat(hours * 60) {
        add(watts, watts, 60_000L, charging, measuresChargeCurrent = true, currentSignKnown = signKnown)
    }

    @Test fun `a P6 ride counts as used and its braking as regen`() {
        val e = SessionEnergy()
        e.hour(600f, signKnown = true)
        e.hour(-60f, signKnown = true)
        assertEquals(600f, e.outWh, 0.5f)
        assertEquals(60f, e.inWh, 0.5f)
    }

    @Test fun `on a wheel with unknown sign both wirings give the same answer`() {
        for (sign in listOf(1f, -1f)) {
            val e = SessionEnergy()
            e.hour(sign * 1000f, signKnown = false, hours = 3)
            e.hour(sign * -400f, signKnown = false)
            assertEquals(3000f, e.outWh, 2f)
            assertEquals(400f, e.inWh, 0.5f)
        }
    }

    @Test fun `a charge in the middle of the day is not regen that outweighs the ride`() {
        val e = SessionEnergy()
        e.hour(-500f, signKnown = false)
        e.hour(-1500f, signKnown = false, charging = true, hours = 2)
        e.hour(-500f, signKnown = false)
        assertEquals(1000f, e.outWh, 1f)
        assertEquals(3000f, e.inWh, 2f)
    }

    @Test fun `the used total never falls when the larger side changes`() {
        val e = SessionEnergy()
        var last = 0f
        for (w in listOf(-300f, -200f, 100f, 900f, 900f, -50f)) {
            e.hour(w, signKnown = false)
            assertTrue(e.outWh >= last)
            last = e.outWh
        }
        assertEquals(1900f, last, 1.5f)
    }

    @Test fun `reset clears every total`() {
        val e = SessionEnergy()
        e.hour(500f, signKnown = false)
        e.hour(500f, signKnown = false, charging = true)
        e.reset()
        assertEquals(0f, e.outWh, 0f)
        assertEquals(0f, e.inWh, 0f)
    }

    @Test fun `phase current is scaled by PWM, a charger's is not`() {
        val riding = WheelData(voltage = 130f, current = 30f, pwm = 25f, currentIsPhase = true)
        assertEquals(975f, ChargeEnergy.batteryPowerW(riding, charging = false), 0.1f)
        assertEquals(3900f, ChargeEnergy.batteryPowerW(riding, charging = true), 0.1f)
        assertEquals(3900f, ChargeEnergy.batteryPowerW(riding.copy(currentIsPhase = false), charging = false), 0.1f)
        assertEquals("no PWM, no figure", 0f, ChargeEnergy.batteryPowerW(riding.copy(pwm = 0f), charging = false), 0f)
    }

    @Test fun `only the wheels wired either way leave the sign open`() {
        assertFalse(WheelCapabilities.VETERAN.currentSignKnown)
        assertFalse(WheelCapabilities.BEGODE.currentSignKnown)
        assertTrue(WheelCapabilities.INMOTION_V1.currentSignKnown)
        assertTrue(WheelCapabilities.INMOTION_V2.currentSignKnown)
        assertTrue(WheelCapabilities.KINGSONG.currentSignKnown)
    }
}
