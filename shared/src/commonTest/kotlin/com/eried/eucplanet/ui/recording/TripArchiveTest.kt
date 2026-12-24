package com.eried.eucplanet.ui.recording

import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.TripRecord
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Archiving ends in deleting the phone's own copy, so it may only ever take
 * trips that a backup holds.
 */
class TripArchiveTest {
    private val trips = FakeRecordingTrips()

    private fun trip(name: String, uploadStatus: Int = 0, uploadedAt: Long? = null) = runBlocking {
        val row = TripRecord(fileName = name, uploadStatus = uploadStatus, uploadedAt = uploadedAt)
        row.copy(id = trips.insertTrip(row))
    }

    private fun archive(settings: AppSettings, vararg sources: TripRecord) = runBlocking {
        TripArchive(trips) { settings }.archive(sources.toList())
    }

    private val withFolder = AppSettings(syncFolderUri = "content://folder")

    @Test
    fun withNoBackupNothingIsTouched() {
        // The case behind it: no Dropbox and no folder, and a split deleted
        // the ride it said it would keep.
        val t = trip("a.csv", uploadStatus = 2)
        assertNull(archive(AppSettings(), t))
        assertTrue(trips.archived.isEmpty())
        assertEquals(1, trips.rows.size)
    }

    @Test
    fun aRideNoBackupHoldsStays() {
        val sent = trip("sent.csv", uploadStatus = 2)
        val edited = trip("edited.csv", uploadStatus = 1, uploadedAt = 5L)
        val never = trip("never.csv", uploadStatus = 1)
        assertEquals(2, archive(withFolder, sent, edited, never))
        assertEquals(listOf("never.csv"), trips.rows.map { it.fileName })
    }

    @Test
    fun theRowIsReadAgain() {
        // The list on screen can be older than the upload that just finished.
        val stale = trip("a.csv", uploadStatus = 1)
        runBlocking { trips.updateTrip(stale.copy(uploadStatus = 2)) }
        assertEquals(1, archive(withFolder, stale))
    }

    @Test
    fun dropboxAloneIsABackupToo() {
        val row = trip("a.csv")
        runBlocking { trips.updateTrip(row.copy(dropboxStatus = 2)) }
        assertEquals(1, archive(AppSettings(dropboxAccessToken = "t"), row))
    }
}
