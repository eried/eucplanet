package com.eried.eucplanet.ui.recording

import com.eried.eucplanet.platform.format
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TripBatteryStatsTest {

    private fun assertNear(expected: Float, actual: Float, tolerance: Float) =
        assertTrue(abs(expected - actual) <= tolerance, "expected $expected, got $actual")

    private fun point(i: Int, battery: Int, voltage: Float = 80f, current: Float = Float.NaN, pwm: Float = Float.NaN) =
        TripDataPoint(
            date = "2026-12-02 12:%02d:%02d.000".format(i / 60, i % 60),
            speed = 20f, voltage = voltage, temperature = 30f, battery = battery,
            altitude = 0f, latitude = 0.0, longitude = 0.0, totalMileage = 0f,
            current = current, pwm = pwm,
        )

    @Test fun staleHighPrefix_doesNotVoidTheRide() {
        // 8 rows of another wheel's frozen 51 %, then the real ride 36 -> 14 %.
        val stale = (0 until 8).map { point(it, 51, voltage = 84f, current = 0f, pwm = 0f) }
        val ride = (0 until 200).map { i ->
            point(8 + i, 36 - i * 22 / 199, voltage = 120f - i * 0.05f, current = 10f + (i % 20), pwm = 20f + (i % 50))
        }
        val s = computeBatteryStats(stale + ride)
        assertEquals(36, s.batteryStart)
        assertEquals(14, s.batteryEnd)
        assertNear(69f, s.maxPwm, 0.01f)
        assertNear(29f, s.maxCurrent, 0.01f)
    }

    @Test fun shortSagUnderLoad_isStillIgnored() {
        // Voltage-derived percent sags 15 points for a few seconds on a climb,
        // then recovers. The sag must not count, and the ride before it stays.
        val before = (0 until 100).map { point(it, 80 - it / 10) }
        val sag = (0 until 6).map { point(100 + it, 55) }
        val after = (0 until 100).map { point(106 + it, 70 - it / 10) }
        val s = computeBatteryStats(before + sag + after)
        assertEquals(80, s.batteryStart)
        assertEquals(61, s.batteryEnd)
        assertEquals(61, s.batteryMin)
    }

    @Test fun negativeWhileDriving_reportsThePeakAsPositive() {
        // Begode-style: current is negative while motoring, small positive on regen.
        val ride = (0 until 100).map { i ->
            val a = if (i % 10 == 0) 2f else -(5f + i % 30)
            point(i, 90 - i / 20, current = a)
        }
        val s = computeBatteryStats(ride)
        assertNear(34f, s.maxCurrent, 0.01f)
        assertNear(80f * 34f, s.maxPower, 0.5f)
    }

    @Test fun positiveWhileDriving_keepsThePositivePeak() {
        val ride = (0 until 100).map { i ->
            val a = if (i % 10 == 0) -8f else 5f + i % 30
            point(i, 90 - i / 20, current = a)
        }
        val s = computeBatteryStats(ride)
        assertNear(34f, s.maxCurrent, 0.01f)
    }
}
