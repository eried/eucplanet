package com.eried.eucplanet.ui.pip

import com.eried.eucplanet.data.model.WheelData
import kotlin.test.Test
import kotlin.test.assertEquals

/** The PIP window's readings follow the dashboard's own tiles, the trip meter among them. */
class PipMetricTest {

    @Test
    fun tripMeterReadsTheAppsMeter() {
        val (value, unit) = pipMetricValue("TRIP_METER", WheelData(tripMeterKm = 12.34f), "km", "C")
        assertEquals("12", value.substringBefore('.').substringBefore(','))
        assertEquals("km", unit)
    }

    @Test
    fun tripMeterWithoutAReadingIsDashes() {
        assertEquals("--", pipMetricValue("TRIP_METER", WheelData(), "km", "C").first)
    }

    @Test
    fun odometerKeyOfTheDashboardReads() {
        val (value, _) = pipMetricValue("ODOMETER", WheelData(totalDistance = 1234f), "km", "C")
        assertEquals("1234", value)
    }

    @Test
    fun captionsSpellKeysAsWords() {
        assertEquals("trip meter km", pipMetricLabel("TRIP_METER", "km"))
        assertEquals("battery %", pipMetricLabel("BATTERY", "%"))
    }
}
