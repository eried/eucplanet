package com.eried.eucplanet.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForwardGTest {

    private fun times(n: Int, stepMs: Long) = LongArray(n) { it * stepMs }

    @Test fun matchesTheHandCalculation() {
        // 25 to 33 mph in half a second is 0.729 g.
        val kmh = 1.609344f
        val g = ForwardG.series(times(3, 250), floatArrayOf(25 * kmh, 29 * kmh, 33 * kmh))
        assertEquals(0.729f, g[1], 0.001f)
    }

    @Test fun brakingIsNegative() {
        val g = ForwardG.series(times(5, 250), FloatArray(5) { 40f - it * 3f })
        assertTrue(g[2] < 0f)
    }

    @Test fun unevenReportsUseThePairClosestToHalfASecond() {
        // 200 ms with skips, as a real wheel reports. Speed rises at 1 g, except
        // that a wrong time span would read as something else.
        val t = longArrayOf(0, 200, 600, 800, 1_200, 1_400, 1_600, 2_000, 2_200)
        val g = ForwardG.series(t, FloatArray(t.size) { t[it] / 1_000f * 35.30394f })
        g.forEach { assertEquals(1f, it, 0.001f) }
    }

    @Test fun aShortPushIsNotSpreadOverASkippedReport() {
        // Steady, then 10 km/h in the 400 ms after the third report.
        val t = longArrayOf(0, 200, 400, 800, 1_200, 1_400, 1_600)
        val g = ForwardG.series(t, floatArrayOf(20f, 20f, 20f, 30f, 30f, 30f, 30f))
        assertEquals(10f / 3.6f / 0.4f / 9.80665f, g.max(), 0.001f)
        assertEquals(0f, g[0], 0.001f)
        assertEquals(0f, g[6], 0.001f)
    }

    @Test fun aRideWithOneReportASecondUsesOneSecond() {
        val g = ForwardG.series(times(4, 1_000), floatArrayOf(0f, 0f, 35.30394f, 35.30394f))
        assertEquals(0f, g[1], 0.001f)
        assertEquals(1f, g[2], 0.001f)
        assertEquals(0f, g[3], 0.001f)
    }

    @Test fun aRepeatedReportCountsOnce() {
        // Rows every 250 ms, a report every 500 ms, speed rising 5 km/h a report.
        val t = LongArray(12) { (it / 2) * 500L }
        val g = ForwardG.series(t, FloatArray(12) { (it / 2) * 5f })
        val expected = 5f / 3.6f / 0.5f / 9.80665f
        g.drop(2).forEach { assertEquals(expected, it, 0.001f) }
    }

    @Test fun aGapOrMissingSpeedIsBlank() {
        val gap = ForwardG.series(longArrayOf(0, 1_000, 2_000, 30_000, 31_000), floatArrayOf(10f, 10f, 10f, 40f, 40f))
        // Each side of the gap is measured on its own, never across it.
        gap.forEach { assertEquals(0f, it, 0.001f) }
        assertTrue(ForwardG.series(longArrayOf(0, 30_000), floatArrayOf(10f, 40f)).all { it.isNaN() })
        val off = ForwardG.series(times(4, 1_000), floatArrayOf(10f, Float.NaN, 30f, 30f))
        assertTrue(off[0].isNaN() && off[1].isNaN())
        assertEquals(0f, off[2], 0.001f)
        assertEquals(0f, off[3], 0.001f)
    }

    @Test fun oneBadReportDoesNotCount() {
        for (bad in listOf(199f, 0f)) for (step in listOf(200L, 500L, 1_000L)) {
            val g = ForwardG.series(times(9, step), FloatArray(9) { if (it == 4) bad else 60f })
            g.forEach { assertEquals(0f, it, 0.001f, "$bad every $step ms: $g") }
        }
    }

    @Test fun aLongerBadStretchIsBlankAndNeverStretchesTheScale() {
        val speeds = FloatArray(20) { if (it in 8..11) 199f else 30f }
        val g = ForwardG.series(times(20, 1_000), speeds)
        assertTrue(g.all { it.isNaN() || it == 0f }, g.toString())
    }

    @Test fun hardBrakingIsKept() {
        // 1.2 g, held for a second and a half, then steady.
        val lost = 1.2f * 35.30394f
        val g = ForwardG.series(times(12, 250), FloatArray(12) { 70f - lost * (it.coerceIn(3, 9) - 3) * 0.25f })
        assertEquals(-1.2f, g.min(), 0.001f)
        assertTrue(g.none { it.isNaN() })
    }

    @Test fun reportsTooFarApartGiveNothing() {
        assertTrue(ForwardG.series(times(5, 10_000), FloatArray(5) { it * 10f }).all { it.isNaN() })
        assertEquals(1, ForwardG.series(longArrayOf(0), floatArrayOf(5f)).size)
    }
}
