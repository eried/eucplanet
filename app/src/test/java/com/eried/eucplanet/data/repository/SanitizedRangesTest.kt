package com.eried.eucplanet.data.repository

import com.eried.eucplanet.data.model.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Values from an imported or synced settings file are clamped to what the UI
 * offers (CLAUDE.md rule 7). Both of these once slipped through: a voice
 * interval of 0 spun the voice loop, and the dashboard window sized the
 * history buffer with no upper bound.
 */
class SanitizedRangesTest {

    @Test fun `voice interval stays in the UI range`() {
        assertEquals(10, AppSettings(voiceIntervalSeconds = 0).sanitized().voiceIntervalSeconds)
        assertEquals(10, AppSettings(voiceIntervalSeconds = -5).sanitized().voiceIntervalSeconds)
        assertEquals(300, AppSettings(voiceIntervalSeconds = 100_000).sanitized().voiceIntervalSeconds)
        assertEquals(60, AppSettings(voiceIntervalSeconds = 60).sanitized().voiceIntervalSeconds)
    }

    @Test fun `dashboard window stays within the presets`() {
        assertEquals(30, AppSettings(dashboardRollingWindowSeconds = 0).sanitized().dashboardRollingWindowSeconds)
        assertEquals(3600, AppSettings(dashboardRollingWindowSeconds = 999_999).sanitized().dashboardRollingWindowSeconds)
        assertEquals(300, AppSettings(dashboardRollingWindowSeconds = 300).sanitized().dashboardRollingWindowSeconds)
    }
}
