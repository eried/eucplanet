package com.eried.eucplanet.rating

/**
 * When a rider may be asked for a store rating, on both phones (Android's
 * RatingPrompt, the iPhone's IosRatingPrompt). Pure, so every rule is tested.
 * [mayAsk]'s fromPlay is "installed from the phone's store": Play on Android,
 * the App Store on the iPhone (not TestFlight).
 */
object RatingRules {
    /** Finished rides of at least [MIN_RIDE_KM]; short test recordings don't count. */
    const val RIDES_NEEDED = 10
    const val MIN_RIDE_KM = 1f
    /** A crash this recent means the experience was not a good one. */
    const val CRASH_QUIET_MS = 30L * 24 * 60 * 60 * 1000

    fun mayAsk(
        fromPlay: Boolean,
        alreadyAsked: Boolean,
        longRides: Int,
        lastCrashAtMs: Long?,
        crashedOnThisVersion: Boolean,
        nowMs: Long,
    ): Boolean = fromPlay &&
        !alreadyAsked &&
        longRides >= RIDES_NEEDED &&
        !crashedOnThisVersion &&
        (lastCrashAtMs == null || nowMs - lastCrashAtMs >= CRASH_QUIET_MS)

    /** The app version in a crash log's header ("App: <package> <version>"). */
    fun crashVersion(report: String): String? =
        Regex("^App: \\S+ (.+)$", RegexOption.MULTILINE).find(report)?.groupValues?.get(1)?.trim()
}
