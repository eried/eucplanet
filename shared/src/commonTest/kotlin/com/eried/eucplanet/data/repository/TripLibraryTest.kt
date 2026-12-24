package com.eried.eucplanet.data.repository

import com.eried.eucplanet.data.sync.FolderTestPhone
import com.eried.eucplanet.data.sync.MemoryBackupFolder
import com.eried.eucplanet.data.sync.SyncTestPhone
import com.eried.eucplanet.data.sync.FakeDropbox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Deleting a trip and sending an edited one up, as both phones now do it
 * (Android's TripRepository and the iPhone's IosTrips run this one copy).
 */
class TripLibraryTest {

    private val csv = "time,speed\n1,2\n"

    private fun library(
        phone: FolderTestPhone,
        scope: CoroutineScope,
        recording: Long? = null,
        forgotten: MutableList<Long> = mutableListOf(),
        dropbox: SyncTestPhone? = null,
    ) = TripLibrary(
        phone.dao,
        recordingTripId = { recording },
        forgetPending = { forgotten += it },
        settings = { phone.settings.get() },
        folderSync = { phone.sync },
        dropboxTrips = { (dropbox ?: SyncTestPhone(FakeDropbox(), phone.dao)).sync },
        fileExists = { phone.files.file(it).exists() },
        deleteFile = { phone.files.file(it).delete() },
        scope = scope,
        tag = "t",
    )

    @Test fun aDeletedTripLeavesItsRowItsFileAndTheDiscardGrace() = runBlocking {
        val phone = FolderTestPhone()
        val trip = phone.record("trip_a.csv", csv)
        val forgotten = mutableListOf<Long>()
        assertTrue(library(phone, this, forgotten = forgotten).delete(trip))
        assertNull(phone.dao.getById(trip.id))
        assertFalse(phone.files.file("trip_a.csv").exists())
        assertEquals(listOf(trip.id), forgotten)
    }

    @Test fun theTripBeingRecordedIsNeverDeleted() = runBlocking {
        val phone = FolderTestPhone()
        val trip = phone.record("trip_now.csv", csv)
        val forgotten = mutableListOf<Long>()
        assertFalse(library(phone, this, recording = trip.id, forgotten = forgotten).delete(trip))
        assertNotNull(phone.dao.getById(trip.id))
        assertTrue(phone.files.file("trip_now.csv").exists())
        assertEquals(emptyList(), forgotten)
    }

    @Test fun deletingEverythingKeepsOnlyTheRideBeingRecorded() = runBlocking {
        val phone = FolderTestPhone()
        val old = phone.record("trip_a.csv", csv)
        val now = phone.record("trip_now.csv", csv)
        phone.files.writeWhole("orphan.csv", csv.encodeToByteArray())
        phone.files.writeWhole("trips_export.zip", ByteArray(3))
        val forgotten = mutableListOf<Long>()
        library(phone, this, recording = now.id, forgotten = forgotten)
            .deleteAll(listOf(old, now)) { phone.files.files().map { it.name } }
        assertEquals(listOf("trip_now.csv"), phone.files.files().map { it.name })
        assertNull(phone.dao.getById(old.id))
        assertNotNull(phone.dao.getById(now.id))
        assertEquals(listOf(old.id), forgotten)
    }

    @Test fun withNoBackupSetAnEditMarksNothing() = runBlocking {
        val phone = FolderTestPhone()
        val trip = phone.record("trip_b.csv", csv, status = 2)
        library(phone, this).resyncEditedTrip(trip.id)
        assertEquals(2, phone.dao.getById(trip.id)!!.uploadStatus)
    }

    @Test fun anEditedTripGoesToTheFolderAtOnce() = runBlocking {
        val folder = MemoryBackupFolder()
        val phone = FolderTestPhone(folder = folder)
        phone.pickFolder()
        val trip = phone.record("trip_c.csv", csv, status = 2)
        val job = SupervisorJob()
        try {
            library(phone, CoroutineScope(coroutineContext + job)).resyncEditedTrip(trip.id)
            withTimeout(5_000) {
                while (folder.text("trips/trip_c.csv") == null) yield()
            }
            assertEquals(csv, folder.text("trips/trip_c.csv"))
        } finally {
            job.cancel()
        }
    }
}
