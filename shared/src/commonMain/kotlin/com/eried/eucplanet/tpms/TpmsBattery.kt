package com.eried.eucplanet.tpms

/**
 * A valve cap's coin cell as a percent, for caps that only send volts.
 *
 * The steps the ITPMS app shows for the Wicarlink caps, measured by Klaus with
 * a lab power supply on the cap: the app only ever says 100, 75, 50 or 25.
 * His capture decodes to 3.30, 3.00, 2.80, 2.60 and 2.29 V, exactly the
 * voltages he set, and the app showed 100, 100, 75, 50 and 25 for them.
 *
 * The app looks at the volts to one decimal. That is why a cell the cap reads
 * at 2.88 V showed 100% in his app while 2.80 V shows 75%, so the steps sit
 * at 2.85, 2.65 and 2.35 V rather than on the tenths he dialled in.
 *
 * The "BR" caps send tenths of a volt and the same kind of cell, so they use
 * the same steps; their own app has not been checked.
 */
object TpmsBattery {

    /** Lowest hundredths of a volt for each step, highest first. */
    private val STEPS = listOf(285 to 100, 265 to 75, 235 to 50)

    /** What the app shows below the last step. */
    private const val LOWEST = 25

    /** Percent for [volts] as the vendor app shows it, or null for no reading. */
    fun percentOf(volts: Float?): Int? {
        if (volts == null || volts.isNaN()) return null
        // Rounded to hundredths first: 1.22 + 0.01 x byte lands a hair either
        // side of the step in a float.
        val centi = kotlin.math.round(volts * 100f).toInt()
        return STEPS.firstOrNull { centi >= it.first }?.second ?: LOWEST
    }
}
