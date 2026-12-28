package com.eried.eucplanet.hud.net

import android.content.Context
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager

/** The HUD's own Wi-Fi, as the link watchdog and auto start both read it. */
object HudWifi {
    /**
     * True when `wlan0` reports a completed association with a real DHCP
     * address. We deliberately do NOT check the BSSID: without location
     * permission Android redacts it to 02:00:00:00:00:00, which would
     * false-negative. SupplicantState COMPLETED + a non-zero IP is the
     * location-free "we're joined" signal.
     */
    @Suppress("DEPRECATION")
    fun joined(context: Context): Boolean = runCatching {
        val wifi = context.applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return false
        val info = wifi.connectionInfo ?: return false
        info.supplicantState == SupplicantState.COMPLETED && info.ipAddress != 0
    }.getOrDefault(false)
}
