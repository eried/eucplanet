package com.eried.eucplanet.data.model

import com.eried.eucplanet.nav.GeoMath
import kotlin.math.abs

/**
 * Which of the phone's own GPS speeds to believe, the same on both phones.
 *
 * The location service puts a wrong position right by moving it in one go,
 * and reports that move as speed. On a phone lying still a 181 m correction
 * read 385 km/h, then 194, 72 and 13 over the next seconds. It happens when
 * GPS starts, after a gap and between tall buildings, and one such fix gave a
 * rider a top GPS speed of 144 mph. A GPS speed alarm believes it too.
 *
 * So a speed counts when the way between the fixes is long enough for it and
 * a vehicle could have got there from the last speed that counted. While a
 * claim is in doubt the last good speed stands for [HOLD_MS], then the speed
 * is unknown. A phone that keeps to its claim for [INSIST_MS] is believed, so
 * an odd receiver can never blank the speed for good. Positions are not
 * touched.
 *
 * Measured on ten recorded city rides (55,000 fixes beside the wheel's own
 * speed): two fixes in a thousand are held, and a launch at 5.5 m/s2, harder
 * than any wheel, comes through without delay. It removes what cannot be
 * true; ordinary GPS noise stays.
 *
 * One caller, one thread: both phones report fixes on the main thread.
 */
class GpsSpeedCheck {

    private class Claim(val at: GeoPoint, val speed: Double, val ms: Long)

    /** The way between two fixes, and the least and most their speeds allow. */
    private class Leg(val way: Double, val least: Double, val most: Double, val fromMs: Long)

    private var last: Claim? = null
    private var lastLeg: Leg? = null

    private var good: Double? = null
    private var goodMs = 0L

    /** Fixes in a row whose speeds fit the way. */
    private var fitting = 0

    /** Since when the phone has kept to a speed that does not count, if it does. */
    private var doubtedSinceMs: Long? = null

    /**
     * The speed to use for this fix, in m/s, or null when it is not known.
     * [speed] is what the phone claims, null when the fix has none, and
     * [speedAccuracy] its own 68 % error, null when it gives none. [ms] is the
     * time of the fix itself, on a clock that only runs forward.
     */
    fun speedFor(latitude: Double, longitude: Double, speed: Float?, speedAccuracy: Float?, ms: Long): Float? {
        // Nothing said about speed is not standing still.
        if (speed == null || !speed.isFinite() || speed < 0f) return held(ms)
        val before = last
        if (before != null && ms <= before.ms) {
            // The same fix again. Further back, the clock was set: start over.
            if (before.ms - ms < MAX_GAP_MS) return held(ms)
            reset()
        }
        val claim = Claim(GeoPoint(latitude, longitude), speed.toDouble(), ms)
        val fits = fits(claim, speedAccuracy)
        fitting = if (fits) fitting + 1 else 0

        val prev = last?.takeIf { ms - it.ms <= MAX_GAP_MS }
        last = claim
        val gapMs = if (prev == null) 0L else ms - prev.ms
        // With a slow GPS interval the last good speed is one fix old, not stale.
        val base = good?.takeIf { ms - goodMs <= maxOf(HOLD_MS, gapMs * 3 / 2) }
        val steady = prev != null &&
            abs(claim.speed - prev.speed) <= HARDEST * minOf(gapMs, REACH_MS) / 1000.0 + SLACK

        if (believable(claim, base, fits) || insists(ms, steady)) {
            good = claim.speed
            goodMs = ms
            doubtedSinceMs = null
            return speed
        }
        return held(ms)
    }

    /** Starts over, as after a stop. */
    fun reset() {
        last = null
        lastLeg = null
        good = null
        fitting = 0
        doubtedSinceMs = null
    }

    private fun held(ms: Long): Float? =
        good?.takeIf { ms - goodMs in 0..HOLD_MS }?.toFloat()

    private fun believable(claim: Claim, base: Double?, fits: Boolean): Boolean = when {
        claim.speed <= SLOW -> true
        base != null && claim.speed <= base + SLACK -> true
        !fits -> false
        base == null -> fitting >= PROOF
        else -> {
            val seconds = minOf(claim.ms - goodMs, REACH_MS) / 1000.0
            claim.speed <= base + (if (fitting >= PROOF) HARDEST else EVERYDAY) * seconds + SLACK
        }
    }

    private fun insists(ms: Long, steady: Boolean): Boolean {
        val since = doubtedSinceMs?.takeIf { steady } ?: ms.also { doubtedSinceMs = it }
        return ms - since >= INSIST_MS
    }

    /**
     * Whether the speeds of this fix and the one before add up to the way
     * between them. Some phones move the position only every other fix, so
     * the last two legs together count as well.
     */
    private fun fits(claim: Claim, speedAccuracy: Float?): Boolean {
        val from = last
        if (from == null || claim.ms - from.ms > MAX_GAP_MS) {
            lastLeg = null
            return false
        }
        val seconds = (claim.ms - from.ms) / 1000.0
        val leg = Leg(
            way = GeoMath.distanceM(from.at, claim.at),
            least = leastWay(from.speed, claim.speed, seconds),
            most = mostWay(from.speed, claim.speed, seconds),
            fromMs = from.ms,
        )
        val prior = lastLeg?.takeIf { claim.ms - it.fromMs <= MAX_GAP_MS }
        lastLeg = leg
        if (speedAccuracy != null && speedAccuracy > MAX_SPEED_ERROR) return false
        return adds(leg.way, leg.least, leg.most) ||
            (prior != null && adds(leg.way + prior.way, leg.least + prior.least, leg.most + prior.most))
    }

    private fun adds(way: Double, least: Double, most: Double): Boolean =
        least - way <= SHORT_M + SHORT_SHARE * least && way - most <= JUMP_M

    /** The shortest way from [v0] to [v1] in [seconds], braking and pulling away as hard as it goes. */
    private fun leastWay(v0: Double, v1: Double, seconds: Double): Double {
        val braking = ((v0 - v1) / HARDEST + seconds).div(2).coerceIn(0.0, seconds)
        val low = v0 - HARDEST * braking
        if (low < 0) return minOf((v0 * v0 + v1 * v1) / (2 * HARDEST), (v0 + v1) / 2 * seconds)
        return (v0 + low) / 2 * braking + (low + v1) / 2 * (seconds - braking)
    }

    /** The longest: pulling away first, braking last. */
    private fun mostWay(v0: Double, v1: Double, seconds: Double): Double {
        val pulling = ((v1 - v0) / HARDEST + seconds).div(2).coerceIn(0.0, seconds)
        val top = v0 + HARDEST * pulling
        return (v0 + top) / 2 * pulling + (top + v1) / 2 * (seconds - pulling)
    }

    companion object {
        /** How long the last good speed stands in for a doubtful or missing one. */
        const val HOLD_MS = 5_000L

        /** A claim the phone keeps to this long is believed. */
        const val INSIST_MS = 8_000L

        /** Fixes further apart say nothing about each other. The slowest GPS interval a rider can set is 10 s. */
        const val MAX_GAP_MS = 12_000L

        /** Speeding up is counted over at most this long. */
        private const val REACH_MS = 4_000L

        /** m/s2 a rise may have at once, and after [PROOF] fixes in a row that fit. */
        private const val EVERYDAY = 4.0
        private const val HARDEST = 7.0
        private const val PROOF = 2

        /** m/s: walking pace needs no proof, and this much more than the last good speed is no news. */
        private const val SLOW = 1.5
        private const val SLACK = 0.8

        /** The way may fall this short of the speeds: metres, and a share. */
        private const val SHORT_M = 2.0
        private const val SHORT_SHARE = 0.1

        /** Metres beyond the speeds that make it a corrected position, not a way. */
        private const val JUMP_M = 8.0

        /**
         * m/s. A still phone indoors claimed 18 km/h with an error of 2.3 m/s,
         * while its good fixes stay well under 1.
         */
        private const val MAX_SPEED_ERROR = 2.0f
    }
}
