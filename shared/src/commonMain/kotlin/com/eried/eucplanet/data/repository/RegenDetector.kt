package com.eried.eucplanet.data.repository

/**
 * Says when braking is charging the battery, steadily enough to show.
 *
 * Battery current flips sign for a frame or two all the time while the wheel
 * balances, so this averages it over [WINDOW_MS] and wants a little more to
 * start than to go on. Only negative current counts, which means the answer is
 * always no on a wheel whose sign follows the motor's wiring.
 */
class RegenDetector {
    private val samples = ArrayDeque<Pair<Long, Float>>()
    private var active = false

    fun update(nowMs: Long, currentA: Float, speedKmh: Float, signKnown: Boolean): Boolean {
        // Current into a wheel that stands still is a charger.
        if (!signKnown || currentA.isNaN() || kotlin.math.abs(speedKmh) < MIN_SPEED_KMH) {
            samples.clear()
            active = false
            return false
        }
        // A gap, or a clock set back: what came before says nothing about now.
        val last = samples.lastOrNull()
        if (last != null && nowMs - last.first !in 0..MAX_GAP_MS) samples.clear()
        samples.addLast(nowMs to currentA)
        // At least two, so one odd frame never decides on a wheel that reports slowly.
        while (samples.size > 2 && nowMs - samples.first().first > WINDOW_MS) samples.removeFirst()
        val mean = samples.sumOf { it.second.toDouble() } / samples.size
        active = samples.size >= 2 && mean < if (active) STOP_A else START_A
        return active
    }

    private companion object {
        const val WINDOW_MS = 500L
        const val MAX_GAP_MS = 3_000L
        const val MIN_SPEED_KMH = 1f
        const val START_A = -1f
        const val STOP_A = -0.4f
    }
}
