package com.eried.eucplanet.data

import com.eried.eucplanet.data.repository.ChargeEnergy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargeEnergyTest {

    private val DRAW_IS_NEGATIVE = false
    private val DRAW_IS_POSITIVE = true    // every family whose sign is known

    @Test fun negativeDraw_positivePower_countsAsEnergyIn() {
        // 100 V x 5 A for one hour = 500 Wh into the battery.
        val wh = ChargeEnergy.stepWh(500f, 500f, 60_000L, DRAW_IS_NEGATIVE)
        // One minute of it.
        assertEquals(500f / 60f, wh, 0.01f)
        assertTrue(wh > 0f)
    }

    @Test fun negativeDraw_negativePower_countsAsEnergyOut() {
        val wh = ChargeEnergy.stepWh(-500f, -500f, 60_000L, DRAW_IS_NEGATIVE)
        assertTrue(wh < 0f)
    }

    @Test fun v1_chargingIsNegativePower_stillCountsAsEnergyIn() {
        // The V8S bug: charging reports negative power, which used to land in
        // the bucket the Battery screen labels "Used".
        val wh = ChargeEnergy.stepWh(-500f, -500f, 60_000L, DRAW_IS_POSITIVE)
        assertTrue("V1 charging must integrate as energy IN", wh > 0f)
        assertEquals(500f / 60f, wh, 0.01f)
    }

    @Test fun v1_ridingIsPositivePower_stillCountsAsEnergyOut() {
        // The V8S idle +3 W that used to be reported as "Charged".
        val wh = ChargeEnergy.stepWh(3f, 3f, 60_000L, DRAW_IS_POSITIVE)
        assertTrue("V1 riding must integrate as energy OUT", wh < 0f)
    }

    @Test fun theTwoDirections_areExactMirrorImages() {
        val a = ChargeEnergy.stepWh(120f, 140f, 10_000L, DRAW_IS_NEGATIVE)
        val b = ChargeEnergy.stepWh(120f, 140f, 10_000L, DRAW_IS_POSITIVE)
        assertEquals(a, -b, 0.0001f)
    }

    @Test fun trapezoidUsesTheAverageOfTheTwoSamples() {
        // 0 W rising to 200 W over 60 s averages 100 W, so 100 Wh x 60/3600.
        val wh = ChargeEnergy.stepWh(0f, 200f, 60_000L, DRAW_IS_NEGATIVE)
        assertEquals(100f * (60f / 3600f), wh, 0.001f)
    }

    @Test fun nonPositiveElapsed_contributesNothing() {
        assertEquals(0f, ChargeEnergy.stepWh(500f, 500f, 0L, DRAW_IS_NEGATIVE), 0f)
        assertEquals(0f, ChargeEnergy.stepWh(500f, 500f, -1_000L, DRAW_IS_NEGATIVE), 0f)
    }

    @Test fun aGapLongerThanTheCap_contributesNothing() {
        assertEquals(0f, ChargeEnergy.stepWh(500f, 500f, ChargeEnergy.MAX_GAP_MS + 1, DRAW_IS_NEGATIVE), 0f)
    }

    @Test fun aSlowChargingSampleIsNoLongerTruncated() {
        // Wheels throttle their notify rate while charging. A 30 s gap used to
        // be clamped to 5 s, losing five sixths of the energy for that step.
        val wh = ChargeEnergy.stepWh(500f, 500f, 30_000L, DRAW_IS_NEGATIVE)
        assertEquals(500f * (30f / 3600f), wh, 0.01f)
    }

    @Test fun capIsFifteenMinutes() {
        assertEquals(15 * 60_000L, ChargeEnergy.MAX_GAP_MS)
    }

    // A wheel that says it is charging is taking energy in, whatever sign it
    // puts on the reading. This is what keeps "Charged" off zero when adapter
    // detection has not resolved the family, which is how a V8S ended up with
    // its whole charge filed as energy OUT and the row hidden entirely.

    @Test fun chargingFilesAsEnergyIn_whicheverSignTheWheelReports() {
        val negative = ChargeEnergy.stepWh(-500f, -500f, 60_000L, DRAW_IS_NEGATIVE, charging = true)
        val positive = ChargeEnergy.stepWh(500f, 500f, 60_000L, DRAW_IS_NEGATIVE, charging = true)
        assertTrue("negative-power charging must count as IN", negative > 0f)
        assertTrue("positive-power charging must count as IN", positive > 0f)
        assertEquals(negative, positive, 0.0001f)
    }

    @Test fun chargingIgnoresTheFamilyFlag() {
        // The regression this guards: with the flag resolved wrong, a whole
        // charge integrated to zero energy IN and the Battery row disappeared.
        val v1 = ChargeEnergy.stepWh(-500f, -500f, 60_000L, DRAW_IS_POSITIVE, charging = true)
        val v2 = ChargeEnergy.stepWh(-500f, -500f, 60_000L, DRAW_IS_NEGATIVE, charging = true)
        assertEquals(v1, v2, 0.0001f)
        assertEquals(500f / 60f, v1, 0.01f)
    }

    @Test fun notChargingStillSplitsBySign() {
        // Riding has both consumption and regen, and only the sign separates
        // them, so the direction still decides there.
        assertTrue(ChargeEnergy.stepWh(3f, 3f, 60_000L, DRAW_IS_POSITIVE, charging = false) < 0f)
        assertTrue(ChargeEnergy.stepWh(3f, 3f, 60_000L, DRAW_IS_NEGATIVE, charging = false) > 0f)
    }

    @Test fun aChargingSampleMinutesApartIsStillIntegrated() {
        // The reported regression: a wheel whose charging heartbeat is slower
        // than the old 60 s cap contributed nothing at all, so a short charge
        // accumulated zero and the row never appeared.
        val wh = ChargeEnergy.stepWh(500f, 500f, 5 * 60_000L, DRAW_IS_NEGATIVE, charging = true)
        assertEquals(500f * (5f / 60f), wh, 0.01f)
    }
}
