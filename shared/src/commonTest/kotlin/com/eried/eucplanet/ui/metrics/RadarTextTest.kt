package com.eried.eucplanet.ui.metrics

import kotlin.test.Test
import kotlin.test.assertEquals

/** A radar target reads in the rider's units, wherever its text is labelled. */
class RadarTextTest {

    @Test
    fun metresStayMetres() {
        assertEquals(30, RadarText.distance(30, "m"))
    }

    @Test
    fun aRiderOnFeetReadsFeet() {
        assertEquals(98, RadarText.distance(30, "ft"))
        assertEquals(0, RadarText.distance(0, "ft"))
    }

    @Test
    fun theClosingSpeedFollowsTheSpeedUnit() {
        assertEquals(48, RadarText.approach(48, "kmh"))
        assertEquals(30, RadarText.approach(48, "mph"))
        assertEquals(26, RadarText.approach(48, "kn"))
        assertEquals(13, RadarText.approach(48, "ms"))
    }
}
