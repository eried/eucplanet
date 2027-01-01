package com.eried.eucplanet.data

import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.VoiceReportSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.reflect.full.primaryConstructor

/**
 * Guard for the JVM's 255-parameter-slot limit on [AppSettings].
 *
 * Kotlin generates a static `copy$default` taking the receiver, every property,
 * one int bitmask per 32 properties, and a marker. Cross 255 slots and the class
 * fails to verify AT RUNTIME with an ART VerifyError: it compiles perfectly and
 * then crashes the moment anything calls `copy()`, which is every settings
 * write. Long and Double count as two slots each.
 *
 * This is the mechanism behind rule 8 in CLAUDE.md, and the reason 46 advanced
 * fields were moved into [com.eried.eucplanet.data.model.AdvancedSettings].
 *
 * If this test fails, do NOT delete a field to make room. Move a related group
 * into a nested data class, the way [VoiceReportSettings] does.
 */
class AppSettingsArgLimitTest {

    private fun copyDefaultSlots(): Int {
        val ctor = AppSettings::class.primaryConstructor
            ?: error("AppSettings must have a primary constructor")
        val params = ctor.parameters
        // Long and Double occupy two slots; everything else occupies one.
        val valueSlots: Int = params.fold(0) { acc, p ->
            acc + when (p.type.classifier) {
                Long::class, Double::class -> 2
                else -> 1
            }
        }
        val masks = (params.size + 31) / 32
        return 1 /* receiver */ + valueSlots + masks + 1 /* marker */
    }

    @Test fun copyDefault_staysUnderTheJvmParameterLimit() {
        val slots = copyDefaultSlots()
        assertTrue(
            "AppSettings.copy\$default needs $slots parameter slots, over the JVM's 255. " +
                "copy() will throw VerifyError at runtime. Move a group of fields into a " +
                "nested data class instead of adding another top-level one.",
            slots <= 255
        )
    }

    @Test fun copyDefault_keepsAWorkingMargin() {
        // The hard limit is 255; 240 keeps room for a few single flags
        // between nestings, so nobody adds the field that crashes the app.
        val slots = copyDefaultSlots()
        assertTrue(
            "AppSettings.copy\$default needs $slots parameter slots; keep it at 240 or " +
                "below by nesting a group of fields into a data class.",
            slots <= 240
        )
    }

    @Test fun theRemainingHeadroomIsStatedOutLoud() {
        // Not a correctness check: a deliberate tripwire. AppSettings sits a known number of
        // slots under the JVM's 255, so anyone adding a field has to look at
        // this number and decide consciously rather than discover it in a
        // crash report. 253 was the voice cues nested as one group; 254 is the
        // watch map (PR #25), nested as WatchMapSettings so four fields cost
        // one slot. 243 was the twelve motor sound fields moved out into
        // EngineSoundSettings, freeing eleven; 244 is the horn group; 245 is
        // crewsDevServerEnabled and 246 voiceVolumePercent, single flags that
        // sit beside their neighbours; 247 dropboxSettingsBaseHash, the two-way
        // sync baseline; 249 chargingNotifyCustom and its level, beside the
        // other two charge alerts; 250 the Android Auto slots, nested as
        // AndroidAutoSettings; 251 the navigator view, nested as
        // NavigatorViewSettings; 252 navValhallaUrl, beside navRouterUrl; 253
        // offline routing, nested as OfflineRoutingSettings; 254
        // volumeKeysScreenOff, a single flag beside the other volume key
        // fields; 253 is that minus navPlacesHintShown, a one-time hint flag
        // that went with its hint; 250 is the last settings backup time and name
        // gone: the backup file says when it was written; 251 unitAltitude,
        // beside the other three unit fields; 252 the ENGO glasses HUD group,
        // nested as EngoHudSettings; 250 the HUD map style, contrast and
        // brightness nested with the new HUD autostart flag as
        // HudDisplaySettings; 251 watchShowClock, a single flag beside the
        // other watch dial toggles; 227 the twenty-four watch companion fields
        // nested as WatchSettings (one slot, one bitmask fewer); 228 knownWheels,
        // the Bluetooth devices list, one list in one slot; 229 tripCombinedCharts,
        // beside the other trip layout lists. Keep nesting: the
        // next group goes in one slot, not one per field, and the volume key
        // fields are the next candidates to nest when it is needed.
        val expectedSlots = 229
        assertEquals(
            "AppSettings slot usage changed. Prefer nesting a group of fields over " +
                "spending headroom, and update this number deliberately.",
            expectedSlots, copyDefaultSlots()
        )
    }

    @Test fun voiceExtras_defaultsAreAllOff() {
        val v = VoiceReportSettings()
        assertEquals(false, v.periodicCurrent)
        assertEquals(false, v.periodicPower)
        assertEquals(false, v.triggerCurrent)
        assertEquals(false, v.triggerPower)
    }

    @Test fun voiceExtras_survivesACopy() {
        // The whole point of nesting: copy() must still work.
        val s = AppSettings().copy(
            voiceReports = VoiceReportSettings(periodicCurrent = true, triggerPower = true)
        )
        assertEquals(true, s.voiceReports.periodicCurrent)
        assertEquals(true, s.voiceReports.triggerPower)
        assertEquals(false, s.voiceReports.periodicPower)
    }
}
