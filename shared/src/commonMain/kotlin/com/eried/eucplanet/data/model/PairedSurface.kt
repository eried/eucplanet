package com.eried.eucplanet.data.model

/**
 * Snapshot of a paired companion device, Wear OS watch, Garmin watch, Garmin
 * Edge. Used by the Settings → Watch screen to render the collapsible
 * "Paired devices" card so the rider sees what surfaces will actually receive
 * the dial.
 *
 * Both surfaces can be active at the same time: the phone publishes the same
 * telemetry frame to every paired Wear OS node AND every paired Garmin
 * device. The two bridges don't coordinate, each treats the phone as the
 * source of truth, and the wheel only processes one horn command per
 * debounce window, so double-fire from "horn pressed on both wrists at once"
 * is harmless.
 */
data class PairedSurface(
    val kind: Kind,
    /** Human-readable device name (Wear OS friendlyName / Garmin friendlyName).
     *  Empty when the bridge hasn't resolved one yet. */
    val name: String,
    /** True when the bridge is actively pushing snapshots to this device
     *  right now (vs known-paired but currently offline). */
    val active: Boolean,
    /**
     * Approximate frames-per-second the rider should expect on this
     * surface. Wear OS uses the bridge's nominal publish interval; Garmin
     * uses a rolling 1-second average of successful CIQ sendMessage calls
     * (the Connect IQ Mobile SDK rate-caps near 1 Hz, so the measured
     * value tracks closely to that on the wire).
     */
    val updateRateHz: Double = 0.0,
    /**
     * Whether this watch's dial can draw the clock, as the watch app said at
     * launch (see WatchInfo). Null until it says, or for an app too old to.
     */
    val clockSupported: Boolean? = null,
) {
    /** APPLE_WATCH only on the iPhone (IosWatchBridge). */
    enum class Kind { WEAR_OS, GARMIN, AMAZFIT, APPLE_WATCH }

    companion object {
        /**
         * How long after the last Garmin ALIVE the surface still reads Live.
         * The watch beats every 1.5 s but skips beats while one of its
         * transmits is outstanding: 2 to 3 s on a congested link, and up to
         * 8 s before it gives a lost transmit up. The window has to outlast
         * that worst gap, or the badge flips to Idle between two beats.
         */
        const val GARMIN_LIVE_WINDOW_MS = 10_000L

        /** Same for Amazfit, which polls the phone at most 1 s apart. */
        const val AMAZFIT_LIVE_WINDOW_MS = 3_000L

        /**
         * True when the bridge last heard from the watch less than [windowMs]
         * before [nowMs]. [lastSuccessAtMs] is 0 until the first contact.
         */
        fun isLive(lastSuccessAtMs: Long, nowMs: Long, windowMs: Long): Boolean =
            lastSuccessAtMs > 0L && (nowMs - lastSuccessAtMs) < windowMs
    }
}
