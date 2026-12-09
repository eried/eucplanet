package com.eried.eucplanet.tpms

/**
 * A valve cap's coin cell as a percent, for caps that only send volts.
 *
 * PROVISIONAL. The Wicarlink and "BR" caps send volts and their own apps show
 * a percent, but the curve those apps use has not been read out yet. Until it
 * is, this is a plain coin-cell curve under transmit load: a fresh CR2032
 * reads about 2.9 V from these caps (a tester's new cell read 2.88 V while
 * its own app said 100%), and the cell is nearly spent by 2.5 V. Replace the
 * table, and only the table, once the vendor's mapping is known.
 */
object TpmsBattery {

    /** Volts to percent, points in rising order; linear in between. */
    private val CURVE = listOf(
        2.45f to 0,
        2.55f to 20,
        2.65f to 50,
        2.75f to 80,
        2.85f to 100,
    )

    /** Percent for [volts], 0..100, or null for no reading. */
    fun percentOf(volts: Float?): Int? {
        if (volts == null || volts.isNaN()) return null
        val (v0, p0) = CURVE.first()
        if (volts <= v0) return p0
        for (i in 1 until CURVE.size) {
            val (v1, p1) = CURVE[i]
            val (va, pa) = CURVE[i - 1]
            if (volts <= v1) return (pa + (volts - va) / (v1 - va) * (p1 - pa) + 0.5f).toInt()
        }
        return CURVE.last().second
    }
}
