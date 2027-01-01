package com.eried.eucplanet.ui.recording

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CombinedChartTest {

    private fun labels(a: ChartTimeline.Axis) = (0..ChartTimeline.Axis.DIVISIONS).map { a.label(it) }

    @Test fun axesHoldTheirDataOnRoundSteps() {
        for ((lo, hi) in listOf(0f to 42.2f, 42f to 96f, -0.38f to 0.27f, -45f to 83.2f, 108.9f to 125.4f, 0f to 9951f, -900f to 9951f, 0f to 0f)) {
            val a = ChartTimeline.axis(lo, hi, 0.5f)
            assertTrue(a.start <= lo + 1e-3f && a.end >= hi - 1e-3f, "$a does not hold $lo..$hi")
            assertEquals(6, labels(a).toSet().size, "labels repeat: ${labels(a)}")
        }
        assertEquals(listOf("0", "10", "20", "30", "40", "50"), labels(ChartTimeline.axis(0f, 42.2f, 10f)))
    }

    @Test fun zeroIsOnAGridline() {
        val a = ChartTimeline.axis(-0.38f, 0.27f, 0.5f)
        assertTrue(labels(a).any { it.toFloat() == 0f }, labels(a).toString())
    }

    @Test fun aFlatSeriesStillGetsItsSpan() {
        val a = ChartTimeline.axis(0f, 0.2f, 10f)
        assertEquals(0f, a.start)
        assertTrue(a.end >= 10f)
    }

    @Test fun everyMetricIsARealChart() {
        assertTrue(COMBINED_KEYS.all { it in CHART_KEYS_DEFAULT })
        assertTrue(COMBINED_DEFAULT.all { it in COMBINED_KEYS })
        assertTrue(COMBINED_DEFAULT.size <= COMBINED_MAX)
    }

    @Test fun theNewGraphsStartSwitchedOff() {
        assertTrue(listOf("combined", "forwardG").all { it in EXTRA_CHART_KEYS && it in CHART_KEYS_DEFAULT })
    }

    @Test fun thePickIsCutToTheRideAndNeverEmpty() {
        assertEquals(COMBINED_DEFAULT, combinedShown(emptyList(), COMBINED_KEYS))
        assertEquals(listOf("speed"), combinedShown(listOf("pwm"), listOf("speed", "battery")))
        assertEquals(COMBINED_MAX, combinedShown(COMBINED_KEYS, COMBINED_KEYS).size)
        assertEquals(emptyList(), combinedShown(emptyList(), emptyList()))
    }

    @Test fun aRoundedZeroHasNoMinus() {
        assertEquals("0.00", chartNumber(-0.001f, 2))
        assertEquals("-0.10", chartNumber(-0.1f, 2))
        assertEquals("--", chartNumber(Float.NaN, 1))
    }

    private fun row(speed: Float, extra: String = "") = TripDataPoint(
        date = "", speed = speed, voltage = 0f, temperature = 0f, battery = 0, altitude = 0f,
        latitude = 0.0, longitude = 0.0, totalMileage = 0f, extra = extra,
    )

    @Test fun gpsSpeedIsNotTakenForTheWheels() {
        val rows = listOf(row(1f), row(2f, "wheel.name=X"), row(3f), row(4f, "wheel.disconnected=1"), row(5f), row(6f, "wheel.name=X"))
        assertEquals(listOf(false, true, true, false, false, true), wheelSpeeds(rows).map { !it.isNaN() })
        assertTrue(wheelSpeeds(listOf(row(1f), row(2f))).none { it.isNaN() })
    }
}
