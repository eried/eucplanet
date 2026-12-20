package com.eried.eucplanet.data

import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.WatchSettings
import com.eried.eucplanet.data.store.SettingsJson
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The watch fields moved from flat AppSettings fields into [WatchSettings].
 * They are still stored under the old flat `watch*` keys, so a rider's saved
 * settings and old backups must load into the nested group unchanged.
 */
class WatchSettingsJsonTest {

    /** Settings as an app from before the nesting wrote them: flat keys only. */
    private val storedFlat = JSONObject(
        """
        {
          "watchKeepScreenOn": false,
          "watchAutoStart": false,
          "watchCloseOnExit": false,
          "watchShowWheelBattery": false,
          "watchShowPhoneBattery": false,
          "watchShowWatchBattery": false,
          "watchPwmDisplay": "BAR",
          "watchShowSpeedUnit": false,
          "watchShowClock": true,
          "watchEnableGpsSpeed": true,
          "watchPrioritizePwm": true,
          "watchDialRotationDeg": -35,
          "watchStem1Click": "HORN",
          "watchStem1Hold": "LIGHT_TOGGLE",
          "watchStem2Click": "LOCK_TOGGLE",
          "watchStem3Click": "RECORD_TOGGLE",
          "watchStem2Hold": "HORN",
          "watchScreen1Click": "NONE",
          "watchScreen1Hold": "HORN",
          "watchScreen2Click": "NONE",
          "watchScreen2Hold": "LIGHT_TOGGLE",
          "watchHapticOnAction": false,
          "watchUpdateRate": "CONSERVATIVE",
          "watchShowNavigation": false
        }
        """.trimIndent()
    )

    private val expected = WatchSettings(
        keepScreenOn = false,
        autoStart = false,
        closeOnExit = false,
        showWheelBattery = false,
        showPhoneBattery = false,
        showWatchBattery = false,
        pwmDisplay = "BAR",
        showSpeedUnit = false,
        showClock = true,
        enableGpsSpeed = true,
        prioritizePwm = true,
        dialRotationDeg = -35,
        stem1Click = "HORN",
        stem1Hold = "LIGHT_TOGGLE",
        stem2Click = "LOCK_TOGGLE",
        stem3Click = "RECORD_TOGGLE",
        stem2Hold = "HORN",
        screen1Click = "NONE",
        screen1Hold = "HORN",
        screen2Click = "NONE",
        screen2Hold = "LIGHT_TOGGLE",
        hapticOnAction = false,
        updateRate = "CONSERVATIVE",
        showNavigation = false,
    )

    @Test fun flatStoredKeys_loadIntoTheNestedGroup() {
        val loaded = SettingsJson.fromJson(storedFlat, AppSettings())
        assertEquals(expected, loaded.watch)
        // The old flat names still read the same values.
        assertEquals(-35, loaded.watchDialRotationDeg)
        assertEquals("CONSERVATIVE", loaded.watchUpdateRate)
        assertEquals(true, loaded.watchShowClock)
    }

    @Test fun savedSettings_keepTheFlatKeys() {
        val json = SettingsJson.toJson(AppSettings(watch = expected))
        assertFalse("the group must not be written as a nested object", json.has("watch"))
        for (key in storedFlat.keys()) {
            assertEquals(key, storedFlat.get(key), json.get(key))
        }
    }

    @Test fun missingKeys_keepTheDefaults() {
        assertEquals(WatchSettings(), SettingsJson.fromJson(JSONObject("{}"), AppSettings()).watch)
    }

    @Test fun legacyFasterRefresh_stillMigrates() {
        val loaded = SettingsJson.fromJson(JSONObject("""{"fasterRefresh":true}"""), AppSettings())
        assertEquals("FAST", loaded.watch.updateRate)
    }
}
