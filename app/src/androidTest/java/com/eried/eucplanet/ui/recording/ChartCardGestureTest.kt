package com.eried.eucplanet.ui.recording

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The trip chart's gestures, on a real touch screen.
 *
 * One canvas carries a sideways drag, a two-finger zoom and the page's scroll.
 * adb has no multitouch at all, so they are pinned here.
 */
@RunWith(AndroidJUnit4::class)
class ChartCardGestureTest {

    @get:Rule
    val rule = createComposeRule()

    private val n = 601
    private val values = List(n) { i -> 20f + (i % 40) }
    private val times = LongArray(n) { it * 1_000L }
    private lateinit var timeline: TripTimelineState

    private fun view() = timeline.view(times.first(), times.last())

    private fun content() {
        rule.setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                timeline = androidx.compose.runtime.remember { TripTimelineState(scope) }
                Box(Modifier.testTag("chart")) {
                    ChartCard(
                        title = "Speed",
                        values = values,
                        timesMs = times,
                        timeline = timeline,
                        color = Color.Red,
                        unitLabel = "km/h",
                        minSpan = 1f,
                    )
                }
            }
        }
    }

    @Test
    fun aTapOnACombinedGraphsMaxBringsItToTheLine() {
        val peak = List(n) { i -> if (i == 450) 50f else 20f }
        rule.setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                timeline = androidx.compose.runtime.remember { TripTimelineState(scope) }
                CombinedChartCard(
                    title = "Combined",
                    lines = listOf(
                        CombinedLine("speed", "Speed", "km/h", Color.Red, peak, ChartTimeline.axis(20f, 50f, 1f), 1),
                        CombinedLine("pwm", "PWM", "%", Color.Blue, values, ChartTimeline.axis(20f, 59f, 1f), 1),
                    ),
                    choices = emptyList(),
                    onToggle = {},
                    timesMs = times,
                    timeline = timeline,
                )
            }
        }
        rule.onNodeWithContentDescription("50.0 km/h", substring = true).performClick()
        rule.waitForIdle()
        assertEquals(450_000.0, view().centerMs, 1.0)
        assertEquals(600_000.0, view().spanMs, 1.0)
    }

    private fun drag(dx: Float, dy: Float) {
        rule.onNodeWithTag("chart").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(dx / 10, dy / 10)) }
            // Held still before lifting, so there is no fling on top.
            advanceEventTime(500)
            move()
            up()
        }
        rule.waitForIdle()
    }

    @Test
    fun aSidewaysDragBringsEarlierRideToTheLine() {
        content()
        drag(dx = 200f, dy = 0f)
        assertTrue("the line should sit earlier, view was ${view()}", view().centerMs < 300_000.0)
        assertEquals(600_000.0, view().spanMs, 1.0)
    }

    @Test
    fun aDragHeldStillStaysWhereItWasPut() {
        content()
        rule.onNodeWithTag("chart").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(20f, 0f)) }
        }
        val held = rule.runOnIdle { view() }
        // A still finger sends nothing, so the lift is all there is to go by.
        rule.onNodeWithTag("chart").performTouchInput {
            advanceEventTime(500)
            up()
        }
        rule.waitForIdle()
        assertEquals(held.centerMs, view().centerMs, 1.0)
    }

    @Test
    fun anUpwardDragIsLeftToThePage() {
        content()
        drag(dx = 0f, dy = -200f)
        assertFalse(timeline.touched)
    }

    @Test
    fun aQuickTapBringsThatMomentToTheLine() {
        content()
        rule.onNodeWithTag("chart").performTouchInput { click(Offset(width * 0.75f, centerY)) }
        rule.waitForIdle()
        // The card's padding shifts it a little from three quarters.
        assertEquals(450_000.0, view().centerMs, 30_000.0)
        assertEquals(600_000.0, view().spanMs, 1.0)
    }

    @Test
    fun aDoubleTapStillShowsTheWholeRide() {
        content()
        drag(dx = 200f, dy = 0f)
        rule.onNodeWithTag("chart").performTouchInput { doubleClick(Offset(width * 0.75f, centerY)) }
        rule.waitForIdle()
        assertFalse(timeline.touched)
    }

    @Test
    fun aHoldWithoutMovingIsNotATap() {
        content()
        rule.onNodeWithTag("chart").performTouchInput { longClick(Offset(width * 0.75f, centerY)) }
        rule.waitForIdle()
        assertEquals(300_000.0, view().centerMs, 1.0)
    }

    @Test
    fun afterAHoldEvenASmallDragMovesTheRide() {
        content()
        rule.onNodeWithTag("chart").performTouchInput {
            down(center)
            advanceEventTime(400)
            // Less than the slop a drag without the hold has to cross.
            moveBy(Offset(viewConfiguration.touchSlop / 2f, 0f))
            advanceEventTime(500)
            up()
        }
        rule.waitForIdle()
        assertTrue("the line should sit earlier, view was ${view()}", view().centerMs < 300_000.0)
    }

    @Test
    fun aPinchZoomsWithoutMovingTheLine() {
        content()
        rule.onNodeWithTag("chart").performTouchInput {
            // Off centre and drifting to the right, like a real pair of fingers.
            val y = centerY
            var a = width * 0.3f - 60f
            var b = width * 0.3f + 60f
            down(0, Offset(a, y))
            down(1, Offset(b, y))
            repeat(10) {
                a += -10f + 4f
                b += 10f + 4f
                updatePointerTo(0, Offset(a, y))
                updatePointerTo(1, Offset(b, y))
                move()
            }
            up(0)
            up(1)
        }
        rule.waitForIdle()
        assertTrue("the pinch should have zoomed in, view was ${view()}", view().spanMs < 590_000.0)
        assertEquals(300_000.0, view().centerMs, 1.0)
    }
}
