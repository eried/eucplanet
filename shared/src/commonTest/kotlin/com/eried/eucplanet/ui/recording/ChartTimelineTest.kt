package com.eried.eucplanet.ui.recording

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The trip charts' timeline: the centre line stays on the ride, a pinch never
 *  moves the moment being read, and what is drawn and printed is what is there. */
class ChartTimelineTest {

    private val first = 0L
    private val last = 600_000L

    @Test
    fun opensOnTheWholeRideWithItsMiddleUnderTheLine() {
        val v = ChartTimeline.overview(first, last)
        assertEquals(300_000.0, v.centerMs)
        assertEquals(0.0, v.startMs)
        assertEquals(600_000.0, v.endMs)
    }

    @Test
    fun aDragToTheRightBringsEarlierRideToTheLine() {
        val v = ChartTimeline.pan(TimelineView(300_000.0, 100_000.0), 0.5f, first, last)
        assertEquals(250_000.0, v.centerMs)
        assertEquals(100_000.0, v.spanMs)
    }

    @Test
    fun aTapNamesTheMomentUnderTheFinger() {
        val v = TimelineView(300_000.0, 100_000.0)
        assertEquals(250_000L, ChartTimeline.timeAt(v, 0f, first, last))
        assertEquals(300_000L, ChartTimeline.timeAt(v, 0.5f, first, last))
        assertEquals(325_000L, ChartTimeline.timeAt(v, 0.75f, first, last))
    }

    @Test
    fun aTapBesideTheRideGoesToItsNearestEnd() {
        assertEquals(0L, ChartTimeline.timeAt(TimelineView(0.0, 100_000.0), 0.1f, first, last))
        assertEquals(600_000L, ChartTimeline.timeAt(TimelineView(600_000.0, 100_000.0), 0.9f, first, last))
    }

    @Test
    fun bothEndsOfTheRideReachTheLineAndStopThere() {
        val v = TimelineView(300_000.0, 600_000.0)
        assertEquals(0.0, ChartTimeline.pan(v, 5f, first, last).centerMs)
        assertEquals(600_000.0, ChartTimeline.pan(v, -5f, first, last).centerMs)
    }

    @Test
    fun aPinchZoomsAroundTheLine() {
        val v = ChartTimeline.zoom(TimelineView(120_000.0, 400_000.0), 2f, first, last)
        assertEquals(120_000.0, v.centerMs)
        assertEquals(200_000.0, v.spanMs)
    }

    @Test
    fun zoomStopsAtTheWholeRideAndAtTheClosestSpan() {
        var v = ChartTimeline.overview(first, last)
        repeat(40) { v = ChartTimeline.zoom(v, 2f, first, last) }
        assertEquals(ChartTimeline.MIN_SPAN_MS, v.spanMs)
        repeat(40) { v = ChartTimeline.zoom(v, 0.5f, first, last) }
        assertEquals(600_000.0, v.spanMs)
        assertEquals(v, ChartTimeline.zoom(v, 0f, first, last))
        assertEquals(v, ChartTimeline.zoom(v, Float.NaN, first, last))
    }

    @Test
    fun aRideShorterThanTheClosestSpanStillShows() {
        val v = ChartTimeline.zoom(ChartTimeline.overview(0L, 4_000L), 3f, 0L, 4_000L)
        assertEquals(4_000.0, v.spanMs)
        assertEquals(1.0, ChartTimeline.overview(0L, 0L).spanMs)
    }

    @Test
    fun rideTimesNeverRunBackwards() {
        assertContentEquals(
            longArrayOf(0, 1_000, 1_000, 3_000),
            ChartTimeline.rideTimes(longArrayOf(0, 1_000, 0, 3_000), 4, null),
        )
    }

    @Test
    fun rideTimesCarryOnWhileALiveRefreshIsStillBeingParsed() {
        val before = longArrayOf(0, 1_100, 2_300)
        assertContentEquals(
            longArrayOf(0, 1_100, 2_300, 3_300, 4_300),
            ChartTimeline.rideTimes(LongArray(0), 5, before),
        )
        // And without any times at all, one sample a second.
        assertContentEquals(longArrayOf(0, 1_000, 2_000), ChartTimeline.rideTimes(LongArray(3), 3, null))
    }

    @Test
    fun theLineReadsBetweenItsTwoSamples() {
        val t = longArrayOf(0, 1_000, 3_000)
        val v = listOf(10f, 20f, 40f)
        assertEquals(15f, ChartTimeline.valueAt(t, v, 500.0))
        assertEquals(30f, ChartTimeline.valueAt(t, v, 2_000.0))
        assertEquals(40f, ChartTimeline.valueAt(t, v, 3_000.0))
        assertEquals(20f, ChartTimeline.valueAt(t, listOf(10f, 20f, Float.NaN), 2_000.0))
        assertTrue(ChartTimeline.valueAt(t, List(3) { Float.NaN }, 500.0).isNaN())
        assertEquals(1, ChartTimeline.nearest(t, 1_400.0))
        assertNull(ChartTimeline.nearest(LongArray(0), 0.0))
    }

    @Test
    fun theNumbersCoverOnlyWhatIsInView() {
        val t = LongArray(11) { it * 1_000L }
        val v = List(11) { if (it == 5) Float.NaN else it.toFloat() }
        val s = ChartTimeline.stats(t, v, TimelineView(5_000.0, 4_000.0))!!
        assertEquals(3f, s.min)
        assertEquals(7f, s.max)
        assertEquals(5f, s.avg)
        assertNull(ChartTimeline.stats(t, List(11) { Float.NaN }, TimelineView(5_000.0, 4_000.0)))
        // One sample past each edge is drawn, so the line reaches the edge.
        assertEquals(2..8, ChartTimeline.visible(t, TimelineView(5_000.0, 5_000.0)))
    }

    @Test
    fun theLowestAndHighestNameTheirMoment() {
        val t = LongArray(9) { it * 1_000L }
        val v = listOf(0f, 5f, 9f, 5f, 3f, 5f, 0f, 2f, 9f)
        // Two lows and two highs: the ones closest to the line, at 5 s.
        val s = ChartTimeline.stats(t, v, TimelineView(5_000.0, 16_000.0))!!
        assertEquals(6, s.minAt)
        assertEquals(2, s.maxAt)
        // And once there, they stay the answer.
        assertEquals(2, ChartTimeline.stats(t, v, TimelineView(2_000.0, 16_000.0))!!.maxAt)
    }

    @Test
    fun aPeakIsDrawnHoweverFarOutTheZoomIs() {
        val n = 20_000
        val v = List(n) { if (it == 12_345) 80f else 20f }
        val stride = ChartTimeline.stride(n, 600)
        val drawn = mutableListOf<Int>()
        ChartTimeline.forEachDrawn(v, 0 until n, stride, point = { drawn += it }, gap = {})
        assertTrue(12_345 in drawn)
        assertTrue(drawn.size <= 1_200)
        assertEquals(drawn.sorted(), drawn)
    }

    @Test
    fun drawnStepsHoldStillWhileTheRideSlidesPast() {
        val v = List(4_000) { (it * 37 % 101).toFloat() }
        fun drawn(r: IntRange) = buildList {
            ChartTimeline.forEachDrawn(v, r, 4, point = { add(it) }, gap = {})
        }
        val a = drawn(100..3_000).filter { it in 200..2_900 }
        val b = drawn(101..3_001).filter { it in 200..2_900 }
        assertEquals(a, b)
    }

    @Test
    fun missingDataBreaksTheLine() {
        var gaps = 0
        val drawn = mutableListOf<Int>()
        ChartTimeline.forEachDrawn(
            listOf(1f, Float.NaN, 3f), 0..2, 1, point = { drawn += it }, gap = { gaps++ },
        )
        assertEquals(listOf(0, 2), drawn)
        assertEquals(1, gaps)
    }

    @Test
    fun gridlinesLandOnRoundNumbers() {
        assertEquals(listOf(0f, 20f, 40f), ChartTimeline.valueTicks(-4f, 44f, 3))
        assertEquals(listOf(-20f, 0f, 20f), ChartTimeline.valueTicks(-25f, 25f, 3))
        assertTrue(ChartTimeline.valueTicks(5f, 5f, 3).isEmpty())
        assertEquals(120_000L, ChartTimeline.timeStepMs(600_000.0, 5))
        assertEquals(5_000L, ChartTimeline.timeStepMs(10_000.0, 3))
        assertEquals("4:05", ChartTimeline.clock(245_900.0))
        assertEquals("1:04:05", ChartTimeline.clock(3_845_000.0))
    }
}
