package com.eried.eucplanet.watch

import com.eried.eucplanet.data.model.PairedSurface

/**
 * The identity line each watch app sends once per launch ("model=...|fw=...|
 * clock=1"), read for what the phone's settings need to know.
 *
 * Only the watch knows whether its dial can draw the clock (the Instinct's
 * lens window covers the spot), so it says so itself and the phone keeps no
 * model list.
 */
object WatchInfo {

    /**
     * True or false from the "clock=" field, or null when the line has none:
     * a watch app older than the field, which is treated as able to show it.
     */
    fun clockSupported(info: String): Boolean? =
        info.split('|')
            .map { it.trim() }
            .firstOrNull { it.startsWith("clock=") }
            ?.removePrefix("clock=")
            ?.let {
                when (it) {
                    "1" -> true
                    "0" -> false
                    else -> null
                }
            }

    /**
     * Names of the paired watches that said they can't show the clock, each
     * once, in pairing order. Empty when every watch can, or none has said.
     */
    fun clockUnavailableNames(surfaces: List<PairedSurface>): List<String> =
        surfaces.filter { it.clockSupported == false }
            .map { it.name }
            .filter { it.isNotBlank() }
            .distinct()
}
