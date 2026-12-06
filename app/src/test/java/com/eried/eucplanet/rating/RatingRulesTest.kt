package com.eried.eucplanet.rating

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The Play rating card is asked for once, quietly: a Play install, ten real
 * rides, nothing crashing lately. Each rule is checked here on its own.
 */
class RatingRulesTest {
    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun mayAsk(
        fromPlay: Boolean = true,
        alreadyAsked: Boolean = false,
        longRides: Int = 10,
        lastCrashAtMs: Long? = null,
        crashedOnThisVersion: Boolean = false,
    ) = RatingRules.mayAsk(fromPlay, alreadyAsked, longRides, lastCrashAtMs, crashedOnThisVersion, now)

    @Test fun `a Play rider with ten rides and no crash is asked`() = assertTrue(mayAsk())

    @Test fun `a sideloaded install is never asked`() = assertFalse(mayAsk(fromPlay = false))

    @Test fun `a rider is asked only once`() = assertFalse(mayAsk(alreadyAsked = true))

    @Test fun `nine rides are not enough, ten are`() {
        assertFalse(mayAsk(longRides = 9))
        assertTrue(mayAsk(longRides = RatingRules.RIDES_NEEDED))
    }

    @Test fun `a crash in the last 30 days holds it back`() {
        assertFalse(mayAsk(lastCrashAtMs = now - 10 * day))
        assertTrue(mayAsk(lastCrashAtMs = now - 31 * day))
    }

    @Test fun `a crash on this version holds it back however old`() =
        assertFalse(mayAsk(lastCrashAtMs = now - 90 * day, crashedOnThisVersion = true))

    @Test fun `a ride counts from one kilometre`() = assertEquals(1f, RatingRules.MIN_RIDE_KM)

    @Test fun `the version is read from a crash log header`() {
        val report = "Time: Mon Dec 01 10:00:00 CET 2026\nApp: com.eried.eucplanet 0.26.0\nAndroid: 16 (SDK 36)\n"
        assertEquals("0.26.0", RatingRules.crashVersion(report))
        assertNull(RatingRules.crashVersion("no header here"))
    }

    @Test fun `the crash header still writes the version where the rule reads it`() {
        val src = File("src/main/java/com/eried/eucplanet/util/CrashHandler.kt").readText()
        // The header line itself; CrashReport.report writes the lines it is given.
        assertTrue(src.contains("\"App: \${context.packageName} \$versionName\""))
    }
}
