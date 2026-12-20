package com.eried.eucplanet.service

import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.platform.format

/**
 * The line under the wheel's name in the ride notification (Android) and the
 * Live Activity (iOS), so both phones show the same thing.
 */
object RideNotificationText {
    /** Riding: speed in the rider's unit, battery and voltage. */
    fun telemetry(displaySpeed: Float, speedUnit: String, batteryPercent: Int, voltage: Float): String =
        "%.1f %s | %d%% | %.1f V".format(displaySpeed, speedUnit, batteryPercent, voltage)

    /** Not moving: the connection state, "Connected", "Connecting"... */
    fun state(state: ConnectionState): String = state.name.lowercase().replaceFirstChar { it.uppercase() }

    /**
     * The title: the wheel connected now, else the last one paired, so the
     * header's app name is not repeated; the app name only before any wheel.
     */
    fun title(connectedName: String?, lastName: String?, appName: String): String =
        connectedName ?: lastName ?: appName

    /**
     * The line under it. Navigating, the next move and its distance take it
     * over, so a pocketed phone still shows what comes next ([navTitle] when
     * both are blank); riding, [telemetry]; standing, the connection [state].
     */
    fun text(
        navigating: Boolean,
        navPrimary: String,
        navDistance: String,
        navTitle: String,
        moving: Boolean,
        telemetry: () -> String,
        state: ConnectionState,
    ): String = when {
        navigating -> listOf(navPrimary, navDistance).filter { it.isNotBlank() }
            .joinToString("  \u00b7  ").ifBlank { navTitle }
        moving -> telemetry()
        else -> state(state)
    }
}
