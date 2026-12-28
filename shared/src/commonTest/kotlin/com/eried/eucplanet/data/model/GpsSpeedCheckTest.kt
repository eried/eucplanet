package com.eried.eucplanet.data.model

import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fixes one after the other: seconds since the last one, the speed the phone
 * claims in km/h, and the metres the position really moved.
 */
class GpsSpeedCheckTest {

    private val check = GpsSpeedCheck()
    private var ms = 1_000_000L
    private var north = 0.0

    /** The speed that counts, in whole km/h, or null. */
    private fun fix(seconds: Double, kmh: Double?, metres: Double, error: Float? = null): Int? {
        ms += (seconds * 1000).toLong()
        north += metres
        return check.speedFor(
            latitude = 48.8584 + north / 111_194.93,
            longitude = 2.2945,
            speed = kmh?.let { (it / 3.6).toFloat() },
            speedAccuracy = error,
            ms = ms,
        )?.let { (it * 3.6f).roundToInt() }
    }

    private fun ride(kmh: Double, fixes: Int) = List(fixes) { fix(1.0, kmh, kmh / 3.6) }
    private fun stand(fixes: Int) = List(fixes) { fix(1.0, 0.0, 0.0) }

    @Test fun `a corrected position is not a speed`() {
        // Android's fused location on a still phone, 2026-12-02: 181 m put right.
        stand(5)
        val seen = listOf(
            fix(1.0, 385.2, 181.3), fix(1.0, 193.7, 18.6), fix(1.0, 72.1, 2.1), fix(1.0, 30.0, 1.5),
            fix(1.0, 13.3, 1.4), fix(1.0, 2.5, 0.7), fix(1.0, 0.0, 0.1),
        )
        assertTrue(seen.all { it == null || it <= 13 }, "$seen")
        assertEquals(0, seen.last())
    }

    @Test fun `a cold start says nothing until the speed settles`() {
        assertEquals(
            listOf(null, null, null, null, 5, 0),
            listOf(
                fix(1.0, 232.0, 0.0), fix(1.0, 120.0, 60.0), fix(1.0, 50.0, 6.0), fix(1.0, 20.0, 2.0),
                fix(1.0, 5.0, 1.0), fix(1.0, 0.0, 0.0),
            ),
        )
    }

    @Test fun `standing at a light between tall buildings the wild claims are held back`() {
        // A recorded ride, wheel standing still: 5.8, 5.9, 0.0, 15.8, 10.3, then 53.2.
        fix(1.0, 5.8, 1.4); fix(1.0, 5.9, 1.5); fix(1.0, 0.0, 0.0); fix(1.0, 15.8, 3.1)
        val before = fix(1.0, 10.3, 1.9)
        assertEquals(10, before)
        assertEquals(10, fix(1.0, 53.2, 8.9), "the last good speed stands in")
        assertTrue((fix(1.0, 23.8, 3.0) ?: 0) < 25)
    }

    @Test fun `one wild fix while riding keeps the riding speed`() {
        ride(25.0, 6)
        assertEquals(25, fix(1.0, 71.0, 31.0))
        assertEquals(25, fix(1.0, 48.0, 10.0))
        fix(1.0, 26.0, 7.2)
        assertEquals(25, fix(1.0, 25.0, 7.0))
    }

    @Test fun `a hard launch comes through without delay`() {
        // 5.5 m/s2 from standing to 60 km/h.
        stand(4)
        var v = 0.0
        while (v < 60 / 3.6) {
            val next = minOf(60 / 3.6, v + 5.5)
            val seen = fix(1.0, next * 3.6, (v + next) / 2)
            assertEquals((next * 3.6).roundToInt(), seen)
            v = next
        }
    }

    @Test fun `braking hard comes through too`() {
        ride(50.0, 5)
        var v = 50 / 3.6
        while (v > 0) {
            val next = maxOf(0.0, v - 7.0)
            assertEquals((next * 3.6).roundToInt(), fix(1.0, next * 3.6, (v + next) / 2))
            v = next
        }
    }

    @Test fun `opened in a train the speed shows from the third fix`() {
        assertEquals(listOf(null, null, 160, 160), ride(160.0, 4))
    }

    @Test fun `a ten second GPS interval still shows a speed`() {
        assertEquals(
            listOf(0, 25, 28, 0, 35),
            listOf(fix(10.0, 0.0, 0.0), fix(10.0, 25.0, 40.0), fix(10.0, 28.0, 74.0), fix(10.0, 0.0, 30.0), fix(10.0, 35.0, 50.0)),
        )
    }

    @Test fun `a corrected position in a ten second interval is no speed either`() {
        repeat(3) { fix(10.0, 0.0, 0.0) }
        assertNull(fix(10.0, 232.0, 110.0))
        assertEquals(0, fix(10.0, 0.0, 3.0))
    }

    @Test fun `a phone that moves the position every other fix keeps its speed`() {
        ride(50.0, 4)
        repeat(5) {
            assertEquals(50, fix(1.0, 50.0, 0.0))
            assertEquals(50, fix(1.0, 50.0, 27.8))
        }
    }

    @Test fun `a phone that keeps to its claim is believed in the end`() {
        // Position frozen for good while it says 40: odd, but not ours to blank for ever.
        val seen = List(12) { fix(1.0, 40.0, 0.0) }
        assertNull(seen[0])
        assertEquals(40, seen.last())
    }

    @Test fun `a fix without a speed keeps the last one for five seconds`() {
        ride(30.0, 4)
        assertEquals(List(5) { 30 } + null, List(6) { fix(1.0, null, 8.3) })
    }

    @Test fun `after a tunnel the first claim waits for the next fixes`() {
        ride(30.0, 4)
        assertNull(fix(40.0, 44.0, 300.0))
        fix(1.0, 24.0, 6.7)
        assertEquals(24, fix(1.0, 24.0, 6.7))
    }

    @Test fun `a claim the phone itself is unsure of does not raise the speed`() {
        // An HTC lying still indoors, 2026-12-24: 18 km/h for four seconds, give or take 8.
        stand(4)
        assertEquals(List(4) { 0 }, List(4) { fix(1.0, 17.9, 4.0, error = 2.3f) })
        assertEquals(18, fix(1.0, 17.9, 5.0, error = 0.4f).let { fix(1.0, 18.0, 5.0, error = 0.4f) })
    }

    @Test fun `a repeated fix changes nothing and a clock set back starts over`() {
        ride(30.0, 4)
        assertEquals(30, fix(0.0, 90.0, 0.0))
        ms -= 3_600_000L
        assertNull(fix(0.0, 30.0, 0.0))
        assertEquals(listOf(null, 30), ride(30.0, 2))
    }
}
