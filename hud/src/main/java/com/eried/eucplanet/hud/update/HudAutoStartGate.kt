package com.eried.eucplanet.hud.update

/**
 * When the app may open after the HUD started. Kept free of Android so the
 * rules can be tested.
 *
 * The app waits for Wi-Fi, and for the remote on a HUD that needs one. A
 * MotoEye goes back to its own screen when the remote connects, so an app
 * opened before that ends up behind it. And an app opened before the HUD
 * joined the phone's hotspot was reported to slow the join down.
 *
 * No HUD model and no remote is known by name. The remote is the device the
 * rider steered the app with, or one that [looksLikeRemote]. Where none is
 * known, a HUD that nothing can steer yet is taken to wait for its remote,
 * and one with keys or touch of its own has none to wait for. A remote that
 * stays away start after start is no longer waited for, and an app that
 * opened too early all the same is brought back by [comesBack].
 */
internal object HudAutoStartGate {
    /** Seconds between looks. Android runs no alarm sooner than this. */
    const val CHECK_SECONDS = 5

    /** Seconds between looks once Wi-Fi stayed away [WIFI_WAIT_SECONDS]. */
    const val SLOW_CHECK_SECONDS = 60

    /** The remote is waited for this long. Past it Wi-Fi alone is enough, so
     *  a rider who left the remote off still gets the app. */
    const val REMOTE_WAIT_SECONDS = 120

    /** Without Wi-Fi the app has no phone to show. Past this the looks go on
     *  at the slow pace, so a hotspot switched on late still opens the app. */
    const val WIFI_WAIT_SECONDS = 600

    /** Starts in a row the app may open without the remote. Past it the
     *  remote is not waited for until it shows up again: it may be gone,
     *  or the HUD has none. */
    const val MAX_REMOTE_MISSES = 3

    /** Times the app comes back by itself. A rider who leaves the app by a
     *  way of the MotoEye's own is past it soon. */
    const val MAX_RETURNS = 3

    const val REMOTE = 1
    const val WIFI = 2

    enum class Step {
        /** Open the app now. */
        OPEN,
        /** All in since this look: look once more, then open. That leaves
         *  the MotoEye time for its own jump when the remote connects. */
        SETTLE,
        /** Something is missing: look again. */
        WAIT,
    }

    /** Whether an input device is taken for a remote without the rider
     *  having used it: one that can be taken away and has the arrow keys. */
    fun looksLikeRemote(virtual: Boolean, detachable: Boolean, arrowKeys: Boolean): Boolean =
        !virtual && detachable && arrowKeys

    /** Whether an input device can steer a HUD: arrow keys or touch. */
    fun steers(virtual: Boolean, arrowKeys: Boolean, touch: Boolean): Boolean =
        !virtual && (arrowKeys || touch)

    /**
     * Whether what steers the HUD is connected. With a remote [known] that
     * is the remote itself ([knownIn]). With none known, anything that can
     * steer the HUD counts ([canSteer]): a HUD with keys of its own needs
     * no remote, and one with nothing is still waiting for it.
     */
    fun remoteThere(known: Boolean, knownIn: Boolean, canSteer: Boolean): Boolean =
        if (known) knownIn else canSteer

    /** Whether the remote is still waited for, after the app opened without
     *  it on [missesInARow] starts. */
    fun expectsRemote(missesInARow: Int): Boolean = missesInARow < MAX_REMOTE_MISSES

    /**
     * What is still missing, as [REMOTE] and [WIFI] bits; 0 when the app may
     * open. See [expectsRemote] and [remoteThere] for the two remote answers.
     */
    fun missing(sinceStartS: Long, remoteExpected: Boolean, remoteThere: Boolean, wifiIn: Boolean): Int {
        var out = 0
        if (remoteExpected && !remoteThere && sinceStartS < REMOTE_WAIT_SECONDS) out = out or REMOTE
        if (!wifiIn) out = out or WIFI
        return out
    }

    /**
     * What a look does. [missing] is this look's answer and [missingBefore]
     * the one before it; [waited] is false only at the first look, where a
     * HUD with all in opens the app at once.
     */
    fun step(missing: Int, missingBefore: Int, waited: Boolean): Step = when {
        missing == 0 && (!waited || missingBefore == 0) -> Step.OPEN
        missing == 0 -> Step.SETTLE
        else -> Step.WAIT
    }

    /** Seconds to the look after one that answered [step]. The looks never
     *  end, they only slow down. */
    fun lookSeconds(step: Step, sinceStartS: Long): Int =
        if (step == Step.WAIT && sinceStartS >= WIFI_WAIT_SECONDS) SLOW_CHECK_SECONDS else CHECK_SECONDS

    /**
     * Whether the app comes back after another screen took its place. Only
     * an app this start opened itself does, and only until the rider acts
     * (a key of the remote, leaving the app): from then on where the app is
     * is the rider's doing. [returns] counts the times it came back so far.
     */
    fun comesBack(openedItself: Boolean, riderActed: Boolean, returns: Int, screenOn: Boolean): Boolean =
        openedItself && !riderActed && returns < MAX_RETURNS && screenOn
}
