package com.eried.eucplanet.util

import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.ExternalGpsSample

/**
 * The GPS speed the dashboard shows beside the wheel's, and the watches
 * mirror: km/h and its source ("EXTERNAL" for a RaceBox-style box, "PHONE"),
 * or null when the rider has it off or no source is fresh. A box sample is
 * fresh for 5 s; the rider picks which source wins when both are.
 * [phoneSpeedMps] is the phone fix's speed, or null when the fix has none.
 */
object GpsExtraSpeed {
    const val FRESH_MS = 5_000L

    fun pick(
        settings: AppSettings,
        external: ExternalGpsSample?,
        phoneSpeedMps: Float?,
        nowMs: Long,
    ): Pair<Float, String>? {
        if (!settings.gpsShowOnDashboard) return null
        val externalFresh = external != null && nowMs - external.timestamp < FRESH_MS
        return when {
            settings.gpsPrioritizeExternal && externalFresh -> external!!.speedKmh to "EXTERNAL"
            phoneSpeedMps != null -> (phoneSpeedMps * 3.6f) to "PHONE"
            !settings.gpsPrioritizeExternal && externalFresh -> external!!.speedKmh to "EXTERNAL"
            else -> null
        }
    }
}
