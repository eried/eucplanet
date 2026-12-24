package com.eried.eucplanet.diagnostics

import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.store.SettingsJson

/** Stands in for a value that is set but must not be in a log. */
private const val HIDDEN = "(hidden)"

/**
 * The rider's settings as a Service mode log may carry them: every field by
 * name, without what opens an account, unlocks a wheel or says where the rider
 * lives.
 *
 * Riders post these logs in public issues. Printed whole, the settings held
 * the Dropbox tokens (the refresh token works for anyone, until the rider
 * removes the app at Dropbox), home and work, and the wheel's password.
 * DiagnosticsConfigTest fails when a new field looks private and still shows.
 */
fun diagnosticsConfigText(settings: AppSettings): String {
    val s = SettingsJson.stripDeviceBindings(settings)
    fun hidden(text: String) = if (text.isBlank()) text else HIDDEN
    return s.copy(
        navHomeJson = hidden(s.navHomeJson),
        navWorkJson = hidden(s.navWorkJson),
        navOcmApiKey = hidden(s.navOcmApiKey),
        // The rider's own tiles: links, phone numbers, whatever they typed.
        dashboardCustomTiles = hidden(s.dashboardCustomTiles.takeIf { it != "{}" }.orEmpty()),
        share = s.share.copy(lastSessionName = hidden(s.share.lastSessionName)),
        advanced = s.advanced.copy(kingsongUnlockCode = 0, kingsongPassword = 0, inmotionV1Pin = 0),
    ).toString()
}
