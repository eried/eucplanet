package com.eried.eucplanet.watch

import com.eried.eucplanet.data.model.PairedSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchInfoTest {

    @Test
    fun readsTheClockFieldFromEachWatchesInfoLine() {
        // Garmin Instinct (lens window), Garmin round, Amazfit, Wear OS.
        assertEquals(false, WatchInfo.clockSupported("model=006-B3888-00|fw=12.4|lang=1|clock=0"))
        assertEquals(true, WatchInfo.clockSupported("model=006-B4315-00|fw=20.1|lang=1|clock=1"))
        assertEquals(true, WatchInfo.clockSupported("model=T-Rex 3|fw=3.0|api=3.0|clock=1"))
        assertEquals(true, WatchInfo.clockSupported("model=Pixel Watch|mfr=Google|app=0.27.0 (100291)|clock=1"))
    }

    @Test
    fun anOlderWatchAppWithoutTheFieldIsUnknown() {
        assertNull(WatchInfo.clockSupported("model=006-B3888-00|fw=12.4|lang=1"))
        assertNull(WatchInfo.clockSupported(""))
        assertNull(WatchInfo.clockSupported("clock=yes"))
    }

    @Test
    fun theFieldCanSitAnywhereAndTolerateSpaces() {
        assertEquals(false, WatchInfo.clockSupported("clock=0|model=x"))
        assertEquals(false, WatchInfo.clockSupported("model=x| clock=0 "))
    }

    private fun garmin(name: String, clock: Boolean?) =
        PairedSurface(PairedSurface.Kind.GARMIN, name, active = true, clockSupported = clock)

    @Test
    fun theNoteNamesOnlyTheWatchesThatCantShowIt() {
        val surfaces = listOf(
            PairedSurface(PairedSurface.Kind.WEAR_OS, "Pixel Watch 3", true, clockSupported = true),
            garmin("Instinct 2", false),
            garmin("Forerunner 965", null),
            garmin("Instinct 3", false),
        )
        assertEquals(listOf("Instinct 2", "Instinct 3"), WatchInfo.clockUnavailableNames(surfaces))
    }

    @Test
    fun noNoteWhenEveryWatchCanOrNoneHasSaid() {
        assertEquals(emptyList<String>(), WatchInfo.clockUnavailableNames(emptyList()))
        assertEquals(
            emptyList<String>(),
            WatchInfo.clockUnavailableNames(listOf(garmin("Forerunner 965", null), garmin("fenix 8", true))),
        )
    }

    @Test
    fun aWatchListedTwiceIsNamedOnceAndBlankNamesAreSkipped() {
        assertEquals(
            listOf("Instinct 2"),
            WatchInfo.clockUnavailableNames(listOf(garmin("Instinct 2", false), garmin("Instinct 2", false), garmin("", false))),
        )
    }
}
