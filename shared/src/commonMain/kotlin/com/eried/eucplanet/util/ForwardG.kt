package com.eried.eucplanet.util

import kotlin.math.abs

/**
 * Forward g of a recorded ride, from the change in wheel speed: positive
 * speeding up, negative braking.
 *
 * (v1 - v0) / t, between the two of the wheel's reports around each row that
 * come closest to half a second apart. Chosen row by row, because reports do not
 * come evenly: a wheel that answers every 200 ms skips every few of them. A ride
 * with a report a second gets a one second window: nothing shorter was recorded.
 */
object ForwardG {
    const val WINDOW_MS = 500L

    /** Reports further apart than this say nothing about one push or brake. */
    private const val MAX_WINDOW_MS = 2_000L

    private const val KMH_PER_G_SECOND = 9.80665f * 3.6f

    /** A report that leaves both its neighbors harder than this, and the same
     *  way, is a bad reading: no wheel gains and loses speed like that. */
    private const val LONE_SPIKE_G = 1.5f

    /** More than any rider feels speeding up or braking, so it is a bad reading too. */
    private const val MAX_G = 3f

    /**
     * One g per row, NaN where there is none to give: with no report near
     * enough, where [speedKmh] is NaN (no wheel speed), and where the speed
     * jumps in a way no ride does.
     */
    fun series(timesMs: LongArray, speedKmh: FloatArray): List<Float> {
        if (timesMs.size != speedKmh.size) return List(speedKmh.size) { Float.NaN }
        // Rows written faster than the wheel reports repeat a report, time and
        // all. Each report counts once, or the repeats read as steady speed.
        val report = IntArray(timesMs.size)
        val first = ArrayList<Int>(timesMs.size)
        for (i in timesMs.indices) {
            if (first.isEmpty() || timesMs[i] > timesMs[first.last()]) first.add(i)
            report[i] = first.lastIndex
        }
        val times = LongArray(first.size) { timesMs[first[it]] }
        val speeds = withoutSpikes(times, FloatArray(first.size) { speedKmh[first[it]] })
        val g = FloatArray(first.size) { at(it, times, speeds) }
        return List(report.size) { g[report[it]].takeIf { v -> abs(v) <= MAX_G } ?: Float.NaN }
    }

    /** [speeds] with each lone bad report put on the line between its neighbors. */
    private fun withoutSpikes(times: LongArray, speeds: FloatArray): FloatArray {
        val out = speeds.copyOf()
        for (i in 1 until speeds.lastIndex) {
            val before = times[i] - times[i - 1]
            val after = times[i + 1] - times[i]
            if (before > MAX_WINDOW_MS || after > MAX_WINDOW_MS) continue
            // Against the corrected one before it, so a second bad report is seen too.
            val up = (speeds[i] - out[i - 1]) / (before / 1_000f) / KMH_PER_G_SECOND
            val down = (speeds[i] - speeds[i + 1]) / (after / 1_000f) / KMH_PER_G_SECOND
            // False as well where a speed is missing (NaN), so none is made up.
            val spike = (up > LONE_SPIKE_G && down > LONE_SPIKE_G) || (up < -LONE_SPIKE_G && down < -LONE_SPIKE_G)
            if (spike) out[i] = out[i - 1] + (speeds[i + 1] - out[i - 1]) * before / (before + after)
        }
        return out
    }

    private fun at(row: Int, times: LongArray, speeds: FloatArray): Float {
        var best = Long.MAX_VALUE
        var g = Float.NaN
        var from = row
        while (from >= 0 && !speeds[from].isNaN()) {
            var to = row
            while (to < times.size && !speeds[to].isNaN()) {
                val ms = times[to] - times[from]
                // Around the row where it can be, so a peak sits on its moment.
                // Equally good pairs: the one before the row, as at one report a second.
                val offCentre = abs(times[to] + times[from] - 2 * times[row]) / 4
                val miss = abs(ms - WINDOW_MS) + offCentre
                if (ms in 1..MAX_WINDOW_MS && miss <= best) {
                    best = miss
                    g = (speeds[to] - speeds[from]) / (ms / 1_000f) / KMH_PER_G_SECOND
                }
                if (ms >= WINDOW_MS) break
                to++
            }
            if (times[row] - times[from] >= WINDOW_MS) break
            from--
        }
        return g
    }
}
