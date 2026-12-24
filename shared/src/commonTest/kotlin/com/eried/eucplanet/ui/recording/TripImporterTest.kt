package com.eried.eucplanet.ui.recording

import com.eried.eucplanet.data.repository.TripToolsTest
import com.eried.eucplanet.util.TripCsv
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What a rider gets from Import: the rows in the list and the files in the trips folder. */
class TripImporterTest {
    private val trips = FakeRecordingTrips()

    /** One pick in the file picker: what is in the list then counts as known. */
    private fun import(vararg files: Pair<String, String>) = runBlocking {
        val importer = TripImporter(trips)
        for ((name, text) in files) importer.add(ImportedFile(name, text.encodeToByteArray()))
        importer.result
    }

    @Test
    fun aTripKeepsItsNameAndItsWheel() {
        val r = import("trip_1.csv" to TripToolsTest.ride(20, name = "Evening loop"))
        assertEquals(TripImportResult(imported = 1), r)
        val t = trips.rows.single()
        assertEquals("Evening loop", t.customName)
        assertTrue(assertNotNull(t.wheelMetaJson).contains("Master_1234"))
        assertEquals(20, t.sampleCount)
        assertEquals(19_000L, t.endTime!! - t.startTime)
    }

    @Test
    fun aZipWithFoldersGivesPlainFileNames() {
        val r = import(
            "trips/a.csv" to TripToolsTest.ride(5),
            "sub\\b.csv" to TripToolsTest.ride(5, startSec = 100),
            "../c.CSV" to TripToolsTest.ride(5, startSec = 200),
        )
        assertEquals(3, r.imported)
        assertEquals(setOf("a.csv", "b.csv", "c.csv"), trips.files.keys)
    }

    @Test
    fun anEntryWithNoNameOfItsOwnGetsOne() {
        assertEquals(1, import("trips/.csv" to TripToolsTest.ride(5)).imported)
        assertTrue(trips.files.keys.single().startsWith("imported_"))
    }

    @Test
    fun theSameTripTwiceIsOneTrip() {
        val ride = TripToolsTest.ride(10)
        import("a.csv" to ride)
        val again = import("a.csv" to ride, "a.csv" to ride)
        assertEquals(TripImportResult(skipped = 2), again)
        assertEquals(1, trips.rows.size)
    }

    @Test
    fun theSameNameWithAnotherRideIsAnotherTrip() {
        import("a.csv" to TripToolsTest.ride(10))
        val other = TripToolsTest.ride(12, startSec = 60)
        assertEquals(1, import("a.csv" to other).imported)
        assertEquals(setOf("a.csv", "a_1.csv"), trips.files.keys)
        // And that one is known under the name it got.
        assertEquals(1, import("a.csv" to other).skipped)
    }

    @Test
    fun oneFileThatCannotBeWrittenDoesNotStopTheRest() {
        trips.failWritesOf = "b"
        val r = import(
            "a.csv" to TripToolsTest.ride(5),
            "b.csv" to TripToolsTest.ride(5, startSec = 100),
            "c.csv" to TripToolsTest.ride(5, startSec = 200),
        )
        assertEquals(TripImportResult(imported = 2, failed = 1), r)
        assertFalse(trips.rows.any { it.fileName.startsWith("b") })
    }

    @Test
    fun aFileWithNoRowsIsNoTrip() {
        assertEquals(TripImportResult(failed = 2), import("a.csv" to TripToolsTest.HEADER, "b.csv" to ""))
        assertTrue(trips.rows.isEmpty())
        assertTrue(trips.files.isEmpty())
    }

    @Test
    fun aFileWithNoReadableTimesSaysSo() {
        val r = import("a.csv" to "Date,Speed\nyesterday,10\ntoday,20\n")
        assertEquals(TripImportResult(imported = 1, undated = 1), r)
    }

    @Test
    fun aWheelLogRideReadsAsItWasRidden() {
        val log = buildString {
            append("date,time,latitude,longitude,gps_speed,gps_alt,gps_heading,gps_distance,speed,voltage,phase_current,current,power,torque,pwm,battery_level,distance,totaldistance,system_temp,temp2,tilt,roll,mode,alert\n")
            for (i in 0 until 5) {
                append("2026-06-01,12:30:0$i.250,59.91${i}000,10.75000,31.5,45.0,90.0,${i * 10},30.${i}0,98.40,12.50,7.25,713.40,0.00,41.50,87,${i * 1000},${2_000_000 + i * 1000},38,35,0.10,0.20,2,\n")
            }
        }
        assertEquals(1, import("2026_06_01.csv" to log).imported)
        val t = trips.rows.single()
        assertEquals(TripCsv.parseDate("2026-06-01 12:30:00.250"), t.startTime)
        assertEquals(4_000L, t.endTime!! - t.startTime)
        assertTrue(abs(t.distanceKm - 4f) < 0.01f, "distance ${t.distanceKm}")
        val points = TripCsvPoints.readAll(trips.text(t.fileName).lineSequence())
        assertEquals(5, points.size)
        assertEquals(38f, points[0].temperature)
        assertEquals(98.4f, points[0].voltage)
        assertEquals(41.5f, points[0].pwm)
        assertEquals(59.914, points[4].latitude, absoluteTolerance = 1e-6)
    }

    @Test
    fun aWheelLogRideWithoutGpsReadsToo() {
        val log = "date,time,speed,voltage,phase_current,current,power,torque,pwm,battery_level,distance,totaldistance,system_temp,temp2,tilt,roll,mode,alert\n" +
            (0 until 4).joinToString("") { "2026-06-01,12:30:0$it.000,20.00,80.00,5.00,3.00,240.00,0.00,20.00,55,0,${500_000 + it * 500},30,29,0,0,0,\n" }
        assertEquals(1, import("ride.csv" to log).imported)
        assertTrue(abs(trips.rows.single().distanceKm - 1.5f) < 0.01f)
    }

    @Test
    fun anEucWorldRideIsStillConverted() {
        val log = "datetime,duration,distance,speed,voltage,current,battery,temp,distance_total,gps_lat,gps_lon,gps_alt,gps_speed,extra\n" +
            "2026-06-01T12:00:00.000+0200,0,0,10.0,84.0,1.0,90,30,100.0,59.9,10.7,5,9,euc.model=KS-18XL\n" +
            "2026-06-01T12:00:10.000+0200,10,0.5,12.0,84.0,1.0,90,30,100.5,59.901,10.7,5,9,\n"
        assertEquals(1, import("w.csv" to log).imported)
        val t = trips.rows.single()
        assertEquals(10_000L, t.endTime!! - t.startTime)
        assertTrue(abs(t.distanceKm - 0.5f) < 0.01f)
        assertTrue(trips.text(t.fileName).contains("wheel.model=KS-18XL"))
    }
}
