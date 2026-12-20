package com.eried.eucplanet.hud.update

/**
 * When the app may open after the HUD started. Kept free of Android so the
 * rules can be tested.
 *
 * The app waits for the remote and for Wi-Fi. A MotoEye goes back to its own
 * screen when the remote connects, so an app opened before that ends up
 * behind it. And an app opened before the HUD joined the phone's hotspot was
 * reported to slow the join down.
 *
 * Not every MotoEye shows its remote as an input device, and a remote not
 * used in the app yet is not known. There the app opens without it, and
 * [comesBack] brings it back after the MotoEye's jump.
 */
internal object HudAutoStartGate {
    /** Seconds between checks. Android runs no alarm sooner than this. */
    const val CHECK_SECONDS = 5

    /** The remote is waited for this long. Past it Wi-Fi alone is enough, so
     *  a rider who left the remote off still gets the app. */
    const val REMOTE_WAIT_SECONDS = 120

    /** Without Wi-Fi the app has no phone to show. Past this the checks end,
     *  and the rider opens the app by hand. */
    const val WIFI_WAIT_SECONDS = 600

    /** Times the app comes back by itself. A rider who leaves the app by a
     *  way of the MotoEye's own is past it soon. */
    const val MAX_RETURNS = 3

    const val REMOTE = 1
    const val WIFI = 2

    enum class Step {
        /** Open the app now. */
        OPEN,
        /** All in since this check: look once more, then open. That leaves
         *  the MotoEye time for its own jump when the remote connects. */
        SETTLE,
        /** Something is missing: look again. */
        WAIT,
        /** Waited long enough, the app stays closed. */
        STOP,
    }

    /**
     * What is still missing, as [REMOTE] and [WIFI] bits; 0 when the app may
     * open. [remoteKnown] is false until the remote was used in the app once,
     * and then there is no remote to wait for.
     */
    fun missing(sinceStartS: Long, remoteKnown: Boolean, remoteIn: Boolean, wifiIn: Boolean): Int {
        var out = 0
        if (remoteKnown && !remoteIn && sinceStartS < REMOTE_WAIT_SECONDS) out = out or REMOTE
        if (!wifiIn) out = out or WIFI
        return out
    }

    /**
     * What a check does. [missing] is this check's answer and [missingBefore]
     * the one before it; [waited] is false only at the first check, where a
     * HUD with all in opens the app at once.
     */
    fun step(sinceStartS: Long, missing: Int, missingBefore: Int, waited: Boolean): Step = when {
        missing == 0 && (!waited || missingBefore == 0) -> Step.OPEN
        missing == 0 -> Step.SETTLE
        sinceStartS >= WIFI_WAIT_SECONDS -> Step.STOP
        else -> Step.WAIT
    }

    /**
     * Whether the app comes back after another screen took its place. Only
     * an app this start opened itself does, and only until the rider acts
     * (a key of the remote, leaving the app): from then on where the app is
     * is the rider's doing. [returns] counts the times it came back so far.
     */
    fun comesBack(openedItself: Boolean, riderActed: Boolean, returns: Int, screenOn: Boolean): Boolean =
        openedItself && !riderActed && returns < MAX_RETURNS && screenOn
}
