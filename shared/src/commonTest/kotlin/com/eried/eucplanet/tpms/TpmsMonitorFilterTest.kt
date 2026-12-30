package com.eried.eucplanet.tpms

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

/** The monitor asks the radio for every paired cap; a search hears everything. */
class TpmsMonitorFilterTest {

    private val a = "AA:BB:CC:DD:EE:01"
    private val b = "AA:BB:CC:DD:EE:02"
    private val two = listOf(TpmsRepository.SensorState(a), TpmsRepository.SensorState(b))

    @Test fun `two paired caps give two addresses`() {
        assertEquals(listOf(a, b), TpmsScanner.monitorFilterAddresses(asMonitor = true, sensors = two))
    }

    @Test fun `nothing paired gives no filter`() {
        assertNull(TpmsScanner.monitorFilterAddresses(asMonitor = true, sensors = emptyList()))
    }

    @Test fun `a search never filters`() {
        assertNull(TpmsScanner.monitorFilterAddresses(asMonitor = false, sensors = two))
    }

    @Test fun `the watch is balanced and filtered until a wheel connects`() {
        assertEquals(
            TpmsScanner.WatchPlan(lowPower = true, filtered = true),
            TpmsScanner.watchPlan(wheelConnected = false, serviceMode = false, slice = 0),
        )
        assertEquals(
            TpmsScanner.WatchPlan(lowPower = false, filtered = true),
            TpmsScanner.watchPlan(wheelConnected = true, serviceMode = false, slice = 0),
        )
    }

    @Test fun `only Service Mode drops the filter and only on every other slice`() {
        // A ride outside Service Mode never listens to everything.
        for (slice in 0..3) {
            assertEquals(true, TpmsScanner.watchPlan(wheelConnected = true, serviceMode = false, slice = slice).filtered)
        }
        assertEquals(
            listOf(true, false, true, false),
            (0..3).map { TpmsScanner.watchPlan(wheelConnected = false, serviceMode = true, slice = it).filtered },
        )
        // A capture listens at full duty with or without a wheel.
        assertEquals(false, TpmsScanner.watchPlan(wheelConnected = false, serviceMode = true, slice = 0).lowPower)
    }

    @Test fun `the filter stays on while the screen is off`() {
        // Android stops a scan with no filter when the screen turns off.
        for (slice in 0..3) {
            assertEquals(
                true,
                TpmsScanner.watchPlan(wheelConnected = true, serviceMode = true, slice = slice, screenOn = false).filtered,
            )
        }
    }

    @Test fun `a watch is reopened before Android turns it down`() {
        val start = 1_000_000L
        // Android 14 and 15 turn a filtered scan down after ten minutes. The
        // check runs on a 15 s tick, so it has to be due well before that.
        val androidLimit = 10 * 60_000L
        assertEquals(false, TpmsScanner.watchReopenDue(start + 7 * 60_000L, start))
        assertEquals(true, TpmsScanner.watchReopenDue(start + androidLimit - 60_000L, start))
    }

    @Test fun `a search outlasts the slowest cap`() {
        // Measured on a Wicarlink cap at steady pressure: one burst every 200.2 s.
        assertTrue(TpmsScanner.SCAN_WINDOW_S >= 200 + 30)
    }

    @Test fun `the tally names how the watch listened and every cap it heard`() {
        assertEquals(
            "TPMS radio (watch, low latency, no filter): 812 adverts in 60s, tyre caps: $a x3, $b x1",
            TpmsScanner.tallyLine(
                TpmsScanner.WatchPlan(lowPower = false, filtered = false), 812, linkedMapOf(a to 3, b to 1), 60,
            ),
        )
        assertEquals(
            "TPMS radio (watch, balanced, filter): 0 adverts in 60s, tyre caps: none",
            TpmsScanner.tallyLine(TpmsScanner.WatchPlan(lowPower = true, filtered = true), 0, emptyMap(), 60),
        )
    }
}
