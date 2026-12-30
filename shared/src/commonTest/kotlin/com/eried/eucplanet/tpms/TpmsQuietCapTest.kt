package com.eried.eucplanet.tpms

import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.voice.EXTRACTORS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The voice stops repeating a cap that should have spoken by now.
 *
 * On a 37 minute ride the phone heard a Wicarlink cap once, and every report
 * read that first pressure out again as if it were new. That cap speaks every
 * 200 seconds, so ten silent minutes means it is not being heard. A cap that
 * only speaks when the pressure moves keeps its hour.
 */
class TpmsQuietCapTest {

    private val t0 = 1_000_000L
    private val cap = "31:8E:AB:11:11:11"
    private val quietAfter = TpmsPolicy.CLOCKED_QUIET_AFTER_MS

    /** The packet from the ride's own log. */
    private val payload = "964E4C000A6C003628111111AB8E31".chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun `a Wicarlink cap speaks on a clock and the others are not known to`() {
        assertTrue(TpmsFamilies.speaksOnAClock(listOf(0x00AC to payload), cap))
        assertFalse(TpmsFamilies.speaksOnAClock(listOf(0x00AC to payload), "AA:BB:CC:DD:EE:FF"))
        assertFalse(TpmsFamilies.speaksOnAClock(listOf(0x0001 to payload), cap))
        assertFalse(TpmsFamilies.speaksOnAClock(emptyList(), cap))
    }

    @Test fun `a clocked cap is quiet after ten minutes but still shown`() {
        val repo = TpmsRepository()
        repo.submitPaired(245f, cap, t0, onClock = true)
        repo.refresh(t0 + quietAfter - 1)
        assertFalse(repo.current.value!!.quiet)

        repo.refresh(t0 + quietAfter)
        val reading = assertNotNull(repo.current.value, "tiles and alarms keep the hour")
        assertTrue(reading.quiet)
        assertEquals(245f, reading.kpa)
    }

    @Test fun `the next packet ends the quiet`() {
        val repo = TpmsRepository()
        repo.submitPaired(245f, cap, t0, onClock = true)
        repo.refresh(t0 + quietAfter)
        repo.submitPaired(245f, cap, t0 + quietAfter + 1, onClock = true)
        assertFalse(repo.current.value!!.quiet)
    }

    @Test fun `a cap that speaks on change is never quiet within its hour`() {
        val repo = TpmsRepository()
        repo.submitPaired(245f, cap, t0)
        repo.refresh(t0 + TpmsPolicy.PAIRED_STALE_AFTER_MS - 1)
        assertFalse(repo.current.value!!.quiet)
    }

    @Test fun `the clock survives a restart of the app`() {
        val saved = TpmsRepository.SensorState(cap, kpa = 245f, atMs = t0, onClock = true)
        assertEquals(
            listOf(saved),
            DataStoreTpmsReadingCache.fromJson(DataStoreTpmsReadingCache.toJson(listOf(saved))),
        )
    }

    @Test fun `the voice skips the tyre values of a quiet cap and nothing else`() {
        val heard = WheelData(
            voltage = 60f, hasTirePressure = true, tirePressureKpa = 245f, tireTempC = 21f, tpmsBatteryPercent = 75,
        )
        val quiet = heard.copy(tireReadingQuiet = true)
        for (key in listOf("TIRE_PRESSURE", "TIRE_TEMP", "TPMS_BATTERY")) {
            assertNotNull(EXTRACTORS.getValue(key)(heard), key)
            assertNull(EXTRACTORS.getValue(key)(quiet), key)
        }
        assertEquals(60f, EXTRACTORS.getValue("VOLTAGE")(quiet))
    }
}
