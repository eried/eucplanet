package com.eried.eucplanet.data.repository

import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.ui.metrics.MetricText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** When the PWM tile turns to its braking side. */
class RegenDetectorTest {

    private val detector = RegenDetector()
    private var now = 1_000_000L

    private fun feed(
        vararg amps: Float, speed: Float = 20f, stepMs: Long = 150L, signKnown: Boolean = true,
    ): List<Boolean> = amps.map { now += stepMs; detector.update(now, it, speed, signKnown) }

    @Test fun steadyBrakingShowsWithinHalfASecond() {
        feed(5f, 5f, 5f, 5f)
        assertTrue(feed(-15f, -15f, -15f).last())
    }

    @Test fun oneOddFrameWhileCruisingDoesNot() {
        assertFalse(feed(5f, 5f, 5f, -4f, 5f, 5f).any { it })
    }

    @Test fun theVeryFirstFrameNeverDecides() = assertFalse(feed(-30f).single())

    @Test fun wobblingAroundZeroDoesNotFlicker() {
        assertFalse(feed(0.5f, -0.9f, 0.4f, -0.8f, 0.3f, -0.9f).any { it })
        assertTrue(feed(-8f, -8f, -8f, -8f).last())
        assertTrue(feed(-0.9f, -0.7f, -0.9f, -0.6f, -0.9f).all { it })
        assertFalse(feed(2f, 2f, 2f, 2f).last())
    }

    @Test fun aWheelOnTheChargerIsNotBraking() =
        assertFalse(feed(-5f, -5f, -5f, -5f, speed = 0f).any { it })

    @Test fun aWheelWithUnknownSignNeverShowsIt() =
        assertFalse(feed(-20f, -20f, -20f, -20f, signKnown = false).any { it })

    @Test fun aSlowWheelNeedsTwoFrames() {
        feed(5f, 5f, stepMs = 1_000L)
        assertFalse(feed(-3f, stepMs = 1_000L).single())
        assertTrue(feed(-3f, stepMs = 1_000L).single())
    }

    @Test fun brakingBeforeALostLinkIsForgotten() {
        assertTrue(feed(-20f, -20f, -20f).last())
        assertFalse(feed(-20f, stepMs = 10_000L).single())
    }

    @Test fun theTileTextCarriesTheSideAndNeverMinusZero() {
        assertEquals("31%", MetricText.twoWayPwm(WheelData(pwm = 31f)))
        // InMotion signs PWM by riding direction, which is not regen.
        assertEquals("31%", MetricText.twoWayPwm(WheelData(pwm = -31f)))
        assertEquals("-31%", MetricText.twoWayPwm(WheelData(pwm = 31f, regenActive = true)))
        assertEquals("-31%", MetricText.twoWayPwm(WheelData(pwm = -31f, regenActive = true)))
        assertEquals("0%", MetricText.twoWayPwm(WheelData(pwm = 0.3f, regenActive = true)))
    }
}
